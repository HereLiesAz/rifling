package com.azzahid.jezail.features.managers

/**
 * Where the debuggable device mode stands. [EnablePending] and [DisablePending] mean the change is made but the phone has not been
 * restarted yet: the system property is read once, when the system starts.
 */
enum class DebugModeState { Off, EnablePending, Active, DisablePending }

/** The persistent reminder for a state: what the notification says. */
internal data class DebugModeReminder(val title: String, val text: String)

/** The reminder to show while the mode is anything but [DebugModeState.Off], or null when there is nothing to remind. */
internal fun DebugModeState.reminder(): DebugModeReminder? = when (this) {
    DebugModeState.Off -> null
    DebugModeState.EnablePending -> DebugModeReminder(
        "Debuggable mode: restart to apply",
        "Turned on. After the next restart every app on this device can be debugged. Open Rifling to restart or turn it off.",
    )
    DebugModeState.Active -> DebugModeReminder(
        "Debuggable mode is ON",
        "Every app on this device can be debugged (ro.debuggable=1). Turn it off in Rifling, Bridge, then restart.",
    )
    DebugModeState.DisablePending -> DebugModeReminder(
        "Debuggable mode: restart to turn off",
        "Turned off, but every app stays debuggable until the next restart. Open Rifling to restart.",
    )
}

/** What the feature remembers between launches. The app backs it with preferences; tests use memory. */
internal interface DebugModeStore {
    /** The user turned the mode on and has not turned it off. */
    var requested: Boolean

    /** The user turned it off while the property was still on: a restart is still owed. */
    var pendingDisable: Boolean
}

internal sealed interface DebugModeResult {
    data object Done : DebugModeResult
    data class Refused(val reason: String) : DebugModeResult
}

/**
 * Debuggable device mode: `ro.debuggable=1`, so Android starts every app process with a debugger port (`adb jdwp`, Android Studio and
 * `jdb` can attach) whether or not the app's manifest says debuggable. The property is read-only and is applied while the system starts,
 * so it is set the way Magisk (and KernelSU and APatch) set early properties: a small module whose `system.prop` the root manager loads
 * at boot. Turning the mode on writes that module; the phone must then be restarted. Turning it off removes the module; another restart
 * is needed. Nothing here changes a running system, and nothing restarts the phone unless [reboot] is called, which the screen offers only
 * behind a press-and-hold.
 *
 * The mode weakens the whole device (every app becomes debuggable), so it refuses to turn on unless the reminder notification can be
 * shown, and every change is audit-logged. This does not make `run-as` work for other apps: that reads the package's own flag.
 */
internal class DebugMode(
    private val shell: ShellRunner,
    private val store: DebugModeStore,
    /** Whether `ro.debuggable` is 1 right now; needs no root. */
    private val propertyOn: () -> Boolean,
    /** Whether the reminder can be shown (notifications allowed for the app and its channel). */
    private val notificationsAvailable: () -> Boolean,
    private val audit: (event: String, outcome: String, detail: Map<String, String?>) -> Unit,
) {
    /** The state to show, and the bookkeeping that follows from it: a restart that has happened settles a pending turn-off. */
    fun state(): DebugModeState {
        val on = propertyOn()
        val state = stateOf(store.requested, store.pendingDisable, on)
        if (store.pendingDisable && !on && !store.requested) store.pendingDisable = false
        return state
    }

    /** Turn the mode on. Returns [DebugModeResult.Refused] with a reason, changing nothing, when it cannot be done safely. */
    fun enable(): DebugModeResult {
        if (!store.requested && propertyOn()) {
            return refuse("enable", "This device is already debuggable (a userdebug build, or another module sets ro.debuggable). Nothing to change.")
        }
        if (!notificationsAvailable()) {
            return refuse("enable", "Allow notifications for this app first: the mode shows a reminder for as long as it is on, and it will not be turned on without one.")
        }
        if (!isRoot()) return refuse("enable", "Root is needed.")
        if (!shell.run("test -d $MODULES_DIR").isSuccess) {
            return refuse("enable", "No Magisk, KernelSU or APatch module directory ($MODULES_DIR) was found. The mode needs one of them.")
        }
        val written = shell.run(writeCommand())
        val verified = written.isSuccess && shell.run(verifyCommand()).isSuccess
        if (!verified) {
            shell.run("rm -rf $MODULE_DIR")
            return refuse("enable", "The module could not be written, so nothing was changed.")
        }
        store.requested = true
        store.pendingDisable = false
        audit("debugmode.enable", "success", mapOf("module" to MODULE_ID))
        return DebugModeResult.Done
    }

    /** Turn the mode off by removing the module. The property stays on until the next restart. */
    fun disable(): DebugModeResult {
        if (!isRoot()) return refuse("disable", "Root is needed.")
        shell.run("rm -rf $MODULE_DIR")
        if (!shell.run("test ! -e $MODULE_DIR").isSuccess) {
            return refuse("disable", "The module could not be removed.")
        }
        store.requested = false
        store.pendingDisable = propertyOn()
        audit("debugmode.disable", "success", mapOf("module" to MODULE_ID, "restartOwed" to store.pendingDisable.toString()))
        return DebugModeResult.Done
    }

    /** Restart the phone to apply a pending change. Refused when there is nothing to apply, so it is never a bare reboot button. */
    fun reboot(): DebugModeResult {
        val state = state()
        if (state != DebugModeState.EnablePending && state != DebugModeState.DisablePending) {
            return refuse("reboot", "There is no pending change to apply, so the phone was not restarted.")
        }
        if (!isRoot()) return refuse("reboot", "Root is needed.")
        // Logged before the command: a successful restart ends this process.
        audit("debugmode.reboot", "requested", mapOf("state" to state.name))
        shell.run("reboot")
        return DebugModeResult.Done
    }

    private fun isRoot(): Boolean = shell.run("id -u").out.firstOrNull()?.trim() == "0"

    private fun refuse(event: String, reason: String): DebugModeResult {
        audit("debugmode.$event", "refused", mapOf("reason" to reason))
        return DebugModeResult.Refused(reason)
    }

    companion object {
        const val MODULE_ID = "rifling_debuggable"
        const val MODULES_DIR = "/data/adb/modules"
        const val MODULE_DIR = "$MODULES_DIR/$MODULE_ID"
        const val SYSTEM_PROP_LINE = "ro.debuggable=1"

        /** `module.prop` lines: no quotes or shell syntax, since they are written with printf. */
        val MODULE_PROP_LINES = listOf(
            "id=$MODULE_ID",
            "name=Rifling debuggable device",
            "version=1",
            "versionCode=1",
            "author=Rifling",
            "description=Sets ro.debuggable=1 so every app can be debugged. Installed by Rifling; turn it off in the app.",
        )

        /** Pure: the mode's state from what was asked for and what the system property says. */
        fun stateOf(requested: Boolean, pendingDisable: Boolean, propertyOn: Boolean): DebugModeState = when {
            requested && propertyOn -> DebugModeState.Active
            requested -> DebugModeState.EnablePending
            pendingDisable && propertyOn -> DebugModeState.DisablePending
            else -> DebugModeState.Off
        }

        internal fun writeCommand(): String {
            val prop = MODULE_PROP_LINES.joinToString(" ") { "'$it'" }
            return "mkdir -p $MODULE_DIR && " +
                "printf '%s\\n' $prop > $MODULE_DIR/module.prop && " +
                "printf '%s\\n' '$SYSTEM_PROP_LINE' > $MODULE_DIR/system.prop && " +
                "chmod 755 $MODULE_DIR && chmod 644 $MODULE_DIR/module.prop $MODULE_DIR/system.prop"
        }

        internal fun verifyCommand(): String =
            "grep -qx '$SYSTEM_PROP_LINE' $MODULE_DIR/system.prop && grep -qx 'id=$MODULE_ID' $MODULE_DIR/module.prop"

        /** Reads `ro.debuggable` with `getprop`; no root needed. Anything unexpected reads as off. */
        fun readProperty(): Boolean = try {
            val process = ProcessBuilder("getprop", "ro.debuggable").redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().use { it.readText() }.trim()
            process.waitFor()
            text == "1"
        } catch (_: Exception) {
            false
        }
    }
}
