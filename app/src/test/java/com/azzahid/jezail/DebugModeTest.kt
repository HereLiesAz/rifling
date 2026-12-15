package com.azzahid.jezail

import com.azzahid.jezail.features.managers.DebugMode
import com.azzahid.jezail.features.managers.DebugModeResult
import com.azzahid.jezail.features.managers.DebugModeState
import com.azzahid.jezail.features.managers.DebugModeStore
import com.azzahid.jezail.features.managers.ShellResult
import com.azzahid.jezail.features.managers.ShellRunner
import com.azzahid.jezail.features.managers.reminder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The debuggable device mode: state, the module it writes, and every refusal, against a fake root shell. */
class DebugModeTest {
    private class Store(override var requested: Boolean = false, override var pendingDisable: Boolean = false) : DebugModeStore

    /** Records commands; [fail] names substrings of commands that should fail; [root] answers `id -u`. */
    private class FakeShell(var root: Boolean = true, val fail: MutableSet<String> = mutableSetOf()) : ShellRunner {
        val commands = ArrayList<String>()
        override fun run(vararg commands: String): ShellResult {
            val command = commands.joinToString(" ; ")
            this.commands += command
            if (command == "id -u") return ShellResult(true, listOf(if (root) "0" else "2000"), emptyList(), 0)
            val failed = fail.any { it in command }
            return ShellResult(!failed, emptyList(), emptyList(), if (failed) 1 else 0)
        }
    }

    private lateinit var shell: FakeShell
    private lateinit var store: Store
    private var property = false
    private var notifications = true
    private val audited = ArrayList<Triple<String, String, Map<String, String?>>>()

    private fun mode() = DebugMode(shell, store, { property }, { notifications }, { e, o, d -> audited += Triple(e, o, d) })

    @Before
    fun setUp() {
        shell = FakeShell()
        store = Store()
        property = false
        notifications = true
        audited.clear()
    }

    // ---- state ------------------------------------------------------------------------------------------------------------

    @Test
    fun stateFollowsWhatWasAskedAndWhatTheSystemSays() {
        assertEquals(DebugModeState.Off, DebugMode.stateOf(requested = false, pendingDisable = false, propertyOn = false))
        assertEquals(DebugModeState.EnablePending, DebugMode.stateOf(true, false, false))
        assertEquals(DebugModeState.Active, DebugMode.stateOf(true, false, true))
        assertEquals(DebugModeState.DisablePending, DebugMode.stateOf(false, true, true))
        assertEquals("a device that was debuggable already is not ours to report", DebugModeState.Off, DebugMode.stateOf(false, false, true))
    }

    @Test
    fun aRestartedPhoneSettlesAPendingTurnOff() {
        store.pendingDisable = true
        property = false
        assertEquals(DebugModeState.Off, mode().state())
        assertFalse(store.pendingDisable)
    }

    // ---- enable -----------------------------------------------------------------------------------------------------------

    @Test
    fun enablingWritesTheModuleAndVerifiesItBeforeRememberingIt() {
        assertEquals(DebugModeResult.Done, mode().enable())
        assertTrue(store.requested)
        assertFalse(store.pendingDisable)
        assertEquals(DebugModeState.EnablePending, mode().state())
        val write = shell.commands.first { "module.prop" in it && "mkdir" in it }
        assertTrue("/data/adb/modules/rifling_debuggable/system.prop" in write)
        assertTrue("'ro.debuggable=1'" in write)
        assertTrue("'id=rifling_debuggable'" in write)
        assertTrue("the module is checked after it is written", shell.commands.indexOfFirst { it.startsWith("grep") } > shell.commands.indexOf(write))
        assertEquals("debugmode.enable", audited.single().first)
        assertEquals("success", audited.single().second)
    }

    @Test
    fun theModulePropertyLinesNeedNoShellQuoting() {
        DebugMode.MODULE_PROP_LINES.forEach { assertFalse(it, '\'' in it || '"' in it || '$' in it || '`' in it || '\\' in it) }
        assertTrue(DebugMode.MODULE_PROP_LINES.any { it.startsWith("id=") })
    }

    @Test
    fun enablingNeedsRoot() {
        shell.root = false
        val result = mode().enable()
        assertEquals("Root is needed.", (result as DebugModeResult.Refused).reason)
        assertFalse(store.requested)
        assertTrue(shell.commands.none { "mkdir" in it })
    }

    @Test
    fun enablingNeedsAModuleDirectory() {
        shell.fail += "test -d /data/adb/modules"
        val reason = (mode().enable() as DebugModeResult.Refused).reason
        assertTrue("Magisk" in reason)
        assertFalse(store.requested)
        assertTrue(shell.commands.none { "mkdir" in it })
    }

    @Test
    fun enablingNeedsTheReminderToBeAbleToShow() {
        notifications = false
        val reason = (mode().enable() as DebugModeResult.Refused).reason
        assertTrue("notifications" in reason)
        assertFalse(store.requested)
        assertTrue("nothing at all is run on the device", shell.commands.isEmpty())
        assertEquals("refused", audited.single().second)
    }

    @Test
    fun enablingIsRefusedOnADeviceThatIsAlreadyDebuggable() {
        property = true
        val reason = (mode().enable() as DebugModeResult.Refused).reason
        assertTrue("already debuggable" in reason)
        assertFalse(store.requested)
        assertTrue(shell.commands.isEmpty())
    }

    @Test
    fun aFailedWriteIsCleanedUpAndNotRemembered() {
        shell.fail += "mkdir -p"
        assertTrue(mode().enable() is DebugModeResult.Refused)
        assertFalse(store.requested)
        assertTrue("the partial module is removed", shell.commands.any { it.startsWith("rm -rf /data/adb/modules/rifling_debuggable") })
    }

    @Test
    fun aModuleThatFailsVerificationIsRemovedAndNotRemembered() {
        shell.fail += "grep -qx"
        assertTrue(mode().enable() is DebugModeResult.Refused)
        assertFalse(store.requested)
        assertTrue(shell.commands.any { it.startsWith("rm -rf") })
    }

    @Test
    fun enablingAgainRepairsTheModule() {
        store.requested = true
        property = true
        assertEquals(DebugModeResult.Done, mode().enable())
        assertTrue(shell.commands.any { "mkdir -p" in it })
    }

    // ---- disable ----------------------------------------------------------------------------------------------------------

    @Test
    fun disablingRemovesOnlyOurModuleAndOwesARestartWhileThePropertyIsOn() {
        store.requested = true
        property = true
        assertEquals(DebugModeResult.Done, mode().disable())
        assertFalse(store.requested)
        assertTrue(store.pendingDisable)
        assertEquals(DebugModeState.DisablePending, mode().state())
        assertEquals("rm -rf /data/adb/modules/rifling_debuggable", shell.commands.first { it.startsWith("rm") })
    }

    @Test
    fun disablingBeforeARestartOwesNothing() {
        store.requested = true
        property = false
        mode().disable()
        assertFalse(store.pendingDisable)
        assertEquals(DebugModeState.Off, mode().state())
    }

    @Test
    fun aModuleThatCannotBeRemovedKeepsTheModeOn() {
        store.requested = true
        shell.fail += "test ! -e"
        assertTrue(mode().disable() is DebugModeResult.Refused)
        assertTrue(store.requested)
    }

    @Test
    fun disablingNeedsRoot() {
        store.requested = true
        shell.root = false
        assertTrue(mode().disable() is DebugModeResult.Refused)
        assertTrue(store.requested)
    }

    // ---- reboot -----------------------------------------------------------------------------------------------------------

    @Test
    fun rebootIsOnlyForAPendingChange() {
        for (case in listOf(Triple(false, false, false), Triple(true, false, true))) {
            store.requested = case.first; store.pendingDisable = case.second; property = case.third
            shell.commands.clear()
            val result = mode().reboot()
            assertTrue("reboot was refused for ${case}", result is DebugModeResult.Refused)
            assertTrue(shell.commands.none { it == "reboot" })
        }
    }

    @Test
    fun rebootAppliesAPendingEnableAndIsAuditedFirst() {
        store.requested = true
        property = false
        assertEquals(DebugModeResult.Done, mode().reboot())
        assertEquals("reboot", shell.commands.last())
        assertEquals("debugmode.reboot", audited.last().first)
    }

    @Test
    fun rebootAppliesAPendingDisable() {
        store.pendingDisable = true
        property = true
        assertEquals(DebugModeResult.Done, mode().reboot())
        assertEquals("reboot", shell.commands.last())
    }

    @Test
    fun rebootNeedsRoot() {
        store.requested = true
        shell.root = false
        assertTrue(mode().reboot() is DebugModeResult.Refused)
        assertTrue(shell.commands.none { it == "reboot" })
    }

    // ---- the reminder -----------------------------------------------------------------------------------------------------

    @Test
    fun thereIsAReminderInEveryStateButOff() {
        assertEquals(null, DebugModeState.Off.reminder())
        val texts = listOf(DebugModeState.EnablePending, DebugModeState.Active, DebugModeState.DisablePending).map { it.reminder() }
        texts.forEach { assertTrue(it != null && it.title.startsWith("Debuggable mode") && it.text.isNotBlank()) }
        assertEquals("the three reminders are told apart", 3, texts.map { it!!.title }.toSet().size)
        assertTrue("the active reminder says every app is debuggable", "Every app" in DebugModeState.Active.reminder()!!.text)
    }
}
