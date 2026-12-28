package com.azzahid.jezail.ui.app.record

import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTarget
import com.azzahid.jezail.core.data.models.ProfileBuildClaim
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.ui.model.UiMessage

/** What pressing Record does: start, or say why not. */
sealed interface StartPlan {
    data class Start(
        val packageName: String, val captureUi: Boolean, val captureLogcat: Boolean, val captureCalls: CaptureConfig? = null,
        val captureSimpleperf: Boolean = false,
    ) : StartPlan
    data class Refuse(val notice: RecordNotice) : StartPlan
}

/** What flipping one of the two opt-ins does: apply the new value, or say what is missing. Turning one off always applies. */
sealed interface TogglePlan {
    data class Apply(val value: Boolean) : TogglePlan
    data class Refuse(val notice: RecordNotice) : TogglePlan
}

/** What pressing an import row does: open the document picker, read directly, or say why not. */
sealed interface ImportPlan {
    data class Pick(val kind: ImportKind, val mimeTypes: List<String>) : ImportPlan
    data class Read(val kind: ImportKind) : ImportPlan
    data class Refuse(val notice: RecordNotice) : ImportPlan
}

/** What pressing Export does: open the "save as" picker under [fileName], or say why not. */
sealed interface ExportPlan {
    data class Pick(val fileName: String) : ExportPlan
    data class Refuse(val notice: RecordNotice) : ExportPlan
}

/**
 * The decisions behind the Record screen's buttons, with no Android in them. Each says what to do or why not, in the same order the
 * old screen checked: the app first, then what the build allows, then the opt-ins. The recorder's admission rules (`RecorderRules`)
 * still decide last and report their own reasons; nothing here replaces them.
 */
object RecordCommands {

    private fun attention(text: String, action: NoticeAction? = null) = RecordNotice(UiMessage.Kind.Attention, text, action)

    /**
     * The opt-ins are passed on only when they can work: UI events for a debuggable build with the accessibility service connected,
     * logcat with root. That is exactly what the screen shows as on, so what is recorded is what the switches said.
     */
    fun planStart(
        apps: List<DiagnosticTarget>,
        selectedPackage: String?,
        captureUi: Boolean,
        captureLogcat: Boolean,
        accessibilityConnected: Boolean,
        rootGranted: Boolean,
        captureCalls: Boolean = false,
        callTargets: String = "",
        callNetwork: Boolean = true,
        injectorReady: Boolean = false,
        captureSimpleperf: Boolean = false,
    ): StartPlan {
        if (selectedPackage == null) return StartPlan.Refuse(attention("Choose an app to record first."))
        val target = apps.firstOrNull { it.app.packageName == selectedPackage }
            ?: return StartPlan.Refuse(attention("That app is not in the list any more. Refresh the list and choose it again.", NoticeAction.RefreshApps))
        if (target.buildKind == null) {
            return StartPlan.Refuse(
                RecordNotice(
                    UiMessage.Kind.Problem,
                    "The build of ${target.app.name} could not be read, so what can be recorded is not known. Refresh the list or pick another app.",
                    NoticeAction.RefreshApps,
                )
            )
        }
        if (captureSimpleperf && !rootGranted) return StartPlan.Refuse(attention("Live Simpleperf profiling needs root. Grant root to Rifling, then switch this on."))
        val calls = if (captureCalls && rootGranted) callConfig(callTargets, callNetwork) else null
        if (calls != null) {
            calls.problem()?.let { return StartPlan.Refuse(attention(it)) }
            if (!injectorReady) return StartPlan.Refuse(attention("Install the Frida injector first (What to capture, Call capture)."))
        }
        return StartPlan.Start(
            selectedPackage,
            captureUi && target.buildKind == DiagnosticBuildKind.DEBUGGABLE && accessibilityConnected,
            captureLogcat && rootGranted,
            calls,
            captureSimpleperf && rootGranted,
        )
    }

    /** The capture configuration for what the user typed: names separated by commas, spaces or new lines. */
    fun callConfig(targets: String, network: Boolean): CaptureConfig =
        CaptureConfig(javaMethods = targets.split(Regex("[,\\s]+")).filter { it.isNotBlank() }.distinct(), network = network)

    fun planSimpleperf(on: Boolean, rootGranted: Boolean): TogglePlan = when {
        !on -> TogglePlan.Apply(false)
        !rootGranted -> TogglePlan.Refuse(attention("Live Simpleperf profiling needs root, and root is not available. Grant root to Rifling, then switch this on."))
        else -> TogglePlan.Apply(true)
    }

    fun planCalls(on: Boolean, rootGranted: Boolean): TogglePlan = when {
        !on -> TogglePlan.Apply(false)
        !rootGranted -> TogglePlan.Refuse(attention("Call capture needs root, and root is not available. Grant root to Rifling, then switch this on."))
        else -> TogglePlan.Apply(true)
    }

    fun planLogcat(on: Boolean, rootGranted: Boolean): TogglePlan = when {
        !on -> TogglePlan.Apply(false)
        !rootGranted -> TogglePlan.Refuse(attention("Logcat needs root, and root is not available. Grant root to Rifling, then switch this on."))
        else -> TogglePlan.Apply(true)
    }

    fun planUiEvents(on: Boolean, selected: DiagnosticTarget?, accessibilityConnected: Boolean): TogglePlan = when {
        !on -> TogglePlan.Apply(false)
        selected?.buildKind != DiagnosticBuildKind.DEBUGGABLE -> TogglePlan.Refuse(
            attention(
                if (selected == null) "Choose a debuggable app first. UI events are only recorded for debuggable builds."
                else "UI events are only recorded for debuggable builds, and ${selected.app.name} is not one."
            )
        )
        !accessibilityConnected -> TogglePlan.Refuse(
            attention("UI events need the accessibility service. Turn it on in Settings, then switch this on.", NoticeAction.OpenAccessibilitySettings)
        )
        else -> TogglePlan.Apply(true)
    }

    fun planImport(kind: ImportKind, ctx: ImportContext?, exported: Boolean): ImportPlan {
        if (ctx == null || !ctx.session.stopped) {
            return ImportPlan.Refuse(attention("Stop the recording before adding evidence to it."))
        }
        if (exported) {
            return ImportPlan.Refuse(attention("This recording was exported, so it cannot take more evidence. Clear it and record again to add some."))
        }
        val blocked = RecordImports.blockedReason(kind, ctx)
        val mimeTypes = RecordImports.spec(kind).mimeTypes
        return when {
            blocked != null -> ImportPlan.Refuse(attention(blocked))
            mimeTypes == null -> ImportPlan.Read(kind)
            else -> ImportPlan.Pick(kind, mimeTypes)
        }
    }

    fun planExport(session: DiagnosticSession?, exported: Boolean, exporting: Boolean, importing: Boolean): ExportPlan = when {
        session == null || !session.stopped -> ExportPlan.Refuse(attention("Stop the recording before exporting it."))
        exported -> ExportPlan.Refuse(attention("This recording was already exported."))
        exporting -> ExportPlan.Refuse(attention("An export is already running."))
        importing -> ExportPlan.Refuse(attention("Wait for the current import to finish, then export."))
        else -> ExportPlan.Pick(RecordFormat.exportName(session.startedAtEpochMillis))
    }
}

/** What saving a build claim or clearing the comparison does: do it, or say why not. */
sealed interface EditPlan {
    /** [done] is the confirmation to show once it has been asked of the recorder. */
    data class Apply(val done: String) : EditPlan
    data class Refuse(val notice: RecordNotice) : EditPlan
}

/** The two edits to a stopped recording that are not imports. Same gate as an import: stopped, not exported, nothing running. */
object RecordEdits {
    private fun attention(text: String) = EditPlan.Refuse(RecordNotice(UiMessage.Kind.Attention, text))

    private fun gate(session: DiagnosticSession?, exported: Boolean, exporting: Boolean, importing: Boolean): EditPlan.Refuse? = when {
        session == null || !session.stopped -> attention("Stop the recording first.")
        exported -> attention("This recording was exported, so it can no longer be changed. Clear it and record again.")
        exporting -> attention("Wait for the export to finish.")
        importing -> attention("Wait for the current import to finish.")
        else -> null
    }

    /** A blank [text] clears the claim; anything else must be a SHA-256 digest (64 hex digits), which the recorder would otherwise drop silently. */
    fun planClaim(text: String, session: DiagnosticSession?, exported: Boolean, exporting: Boolean, importing: Boolean): EditPlan {
        gate(session, exported, exporting, importing)?.let { return it }
        if (session?.foldedProfile == null) return attention("Add a CPU profile first.")
        if (text.isBlank()) return EditPlan.Apply("Build claim cleared.")
        if (ProfileBuildClaim.normalize(text) == null) return attention("That is not a SHA-256 digest. It is 64 hexadecimal characters.")
        return EditPlan.Apply("Build claim saved. It is your claim; nothing verifies it.")
    }

    fun planClearComparison(session: DiagnosticSession?, exported: Boolean, exporting: Boolean, importing: Boolean): EditPlan {
        gate(session, exported, exporting, importing)?.let { return it }
        if (session?.comparisonCandidate == null) return attention("There is no comparison APK to clear.")
        return EditPlan.Apply("Comparison cleared. The build APK is kept.")
    }
}
