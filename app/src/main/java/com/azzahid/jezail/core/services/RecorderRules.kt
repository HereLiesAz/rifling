package com.azzahid.jezail.core.services

import com.azzahid.jezail.core.data.models.CaptureConfig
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
internal enum class CaptureRefusalCode {
    UI_ACCESSIBILITY_REQUIRED,
    UI_DEBUGGABLE_TARGET_REQUIRED,
    LOGCAT_ROOT_REQUIRED,
    CALL_CAPTURE_ROOT_REQUIRED,
    CALL_CAPTURE_CONFIGURATION_INVALID,
    SIMPLEPERF_ROOT_REQUIRED,
    SIMPLEPERF_EXECUTABLE_UNAVAILABLE,
}

/** A stable machine-readable refusal with the exact operator-facing explanation. */
internal data class CaptureRefusal(val code: CaptureRefusalCode, val message: String)

internal object RecorderRules {

    /** A new recording may be requested only from a quiet recorder whose previous session, if any, was exported. */
    fun mayRequestStart(f: RecorderFlags): Boolean =
        !(f.starting || f.serviceActive || f.restoring || f.restoreFailed || f.saving || f.checkpointFailed) &&
            !(f.exporting || f.importing || f.recordingActive) &&
            !(f.hasSession && !f.exported)

    /**
     * Why [mayRequestStart] says no, in the words the user reads, or null when a start is allowed. The reason named is the first that
     * applies, from "something is running" to "the last recording is unexported", so it is the one to fix first.
     */
    fun startRefusal(f: RecorderFlags): String? = when {
        mayRequestStart(f) -> null
        f.restoring -> "The last recording is still being recovered."
        f.restoreFailed -> "The last recording could not be recovered. Retry the recovery first."
        f.starting || f.serviceActive || f.recordingActive -> "A recording is already running."
        f.exporting -> "An export is still running."
        f.importing -> "An import is still running."
        f.saving -> "The last recording is still being saved."
        f.checkpointFailed -> "Saving the last recording failed. Retry the save before recording again."
        f.hasSession && !f.exported -> "The last recording has not been exported. Export it or discard it first."
        else -> "A new recording cannot start right now."
    }

    /**
     * Why a stopped, unexported session cannot be thrown away now, or null when it can. Discarding is refused while anything is in
     * flight or unsaved, and for an exported session (that one is already safe and a new recording may replace it). A failed
     * checkpoint does not block it: throwing the session away is the way out of an unsaveable one.
     */
    fun discardRefusal(session: DiagnosticSession?, f: RecorderFlags): String? = when {
        session == null -> "There is no recording to discard."
        !session.stopped -> "Stop the recording before discarding it."
        f.exported -> "This recording was exported. Clear it from the screen."
        f.restoring || f.restoreFailed -> "The last recording is still being recovered."
        f.exporting -> "An export is still running."
        f.importing -> "An import is still running."
        f.starting || f.serviceActive || f.recordingActive || f.saving -> "The recording is still being saved. Try again in a moment."
        else -> null
    }

    fun mayDiscard(session: DiagnosticSession?, f: RecorderFlags): Boolean = discardRefusal(session, f) == null

    /** The explicitly exported, checkpointed, completed session is the only one MCP and the assistant may read. */
    fun mayServeExport(session: DiagnosticSession, f: RecorderFlags): Boolean =
        session.stopped && f.exported && !f.restoring && !f.restoreFailed && !f.saving && !f.checkpointFailed

    /** Importing evidence into, claiming on, or exporting a session needs it stopped, not yet exported, and no other job running. */
    fun mayModifyStopped(session: DiagnosticSession, f: RecorderFlags): Boolean =
        session.stopped && !f.exported && !f.exporting && !f.importing

    /** A post-admission Simpleperf probe can fail independently of root authorization. */
    fun simpleperfRefusal(executableAvailable: Boolean?): CaptureRefusal? = when (executableAvailable) {
        false -> CaptureRefusal(
            CaptureRefusalCode.SIMPLEPERF_EXECUTABLE_UNAVAILABLE,
            "/system/bin/simpleperf is not executable; live profiling was not started."
        )
        true, null -> null
    }

    /** Why optional capture cannot start, or null when it can. */
    fun captureRefusal(
        captureUi: Boolean,
        accessibilityConnected: Boolean,
        buildKind: DiagnosticBuildKind?,
        captureLogcat: Boolean,
        rootAvailable: Boolean,
        captureCalls: CaptureConfig? = null,
        captureSimpleperf: Boolean = false,
    ): CaptureRefusal? = when {
        captureUi && !accessibilityConnected ->
            CaptureRefusal(CaptureRefusalCode.UI_ACCESSIBILITY_REQUIRED, "UI event recording requires accessibility.")
        captureUi && buildKind != DiagnosticBuildKind.DEBUGGABLE ->
            CaptureRefusal(CaptureRefusalCode.UI_DEBUGGABLE_TARGET_REQUIRED, "UI event recording requires an authorized debug build.")
        captureLogcat && !rootAvailable ->
            CaptureRefusal(CaptureRefusalCode.LOGCAT_ROOT_REQUIRED, "Logcat capture requires root.")
        captureCalls != null && !rootAvailable ->
            CaptureRefusal(CaptureRefusalCode.CALL_CAPTURE_ROOT_REQUIRED, "Call capture requires root.")
        captureCalls?.problem() != null ->
            CaptureRefusal(CaptureRefusalCode.CALL_CAPTURE_CONFIGURATION_INVALID, requireNotNull(captureCalls.problem()))
        captureSimpleperf && !rootAvailable ->
            CaptureRefusal(CaptureRefusalCode.SIMPLEPERF_ROOT_REQUIRED, "Live Simpleperf profiling requires root.")
        else -> null
    }
}
