package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticSession

/** The recorder's state flags at one instant, as plain values so the rules below can be tested without Android. */
internal data class RecorderFlags(
    val starting: Boolean = false,
    val serviceActive: Boolean = false,
    val restoring: Boolean = false,
    val restoreFailed: Boolean = false,
    val saving: Boolean = false,
    val checkpointFailed: Boolean = false,
    val exporting: Boolean = false,
    val importing: Boolean = false,
    val recordingActive: Boolean = false,
    val hasSession: Boolean = false,
    val exported: Boolean = false,
)

/**
 * The recorder's admission rules, separate from the coroutines and Android services that carry them out. Every rule is
 * deliberately conservative: when anything is in flight, unsaved, unrecovered or unexported, the answer is no.
 */
internal object RecorderRules {

    /** A new recording may be requested only from a quiet recorder whose previous session, if any, was exported. */
    fun mayRequestStart(f: RecorderFlags): Boolean =
        !(f.starting || f.serviceActive || f.restoring || f.restoreFailed || f.saving || f.checkpointFailed) &&
            !(f.exporting || f.importing || f.recordingActive) &&
            !(f.hasSession && !f.exported)

    /** The explicitly exported, checkpointed, completed session is the only one MCP and the assistant may read. */
    fun mayServeExport(session: DiagnosticSession, f: RecorderFlags): Boolean =
        session.stopped && f.exported && !f.restoring && !f.restoreFailed && !f.saving && !f.checkpointFailed

    /** Importing evidence into, claiming on, or exporting a session needs it stopped, not yet exported, and no other job running. */
    fun mayModifyStopped(session: DiagnosticSession, f: RecorderFlags): Boolean =
        session.stopped && !f.exported && !f.exporting && !f.importing

    /** Why optional capture cannot start, or null when it can. */
    fun captureRefusal(
        captureUi: Boolean,
        accessibilityConnected: Boolean,
        buildKind: DiagnosticBuildKind?,
        captureLogcat: Boolean,
        rootAvailable: Boolean,
    ): String? = when {
        captureUi && (!accessibilityConnected || buildKind != DiagnosticBuildKind.DEBUGGABLE) ->
            "UI event recording requires accessibility and an authorized debug build."
        captureLogcat && !rootAvailable -> "Logcat capture requires root."
        else -> null
    }
}
