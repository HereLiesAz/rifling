package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.FridaPin

/** Evidence paths Rifling can offer. Presence here describes the device and target, not that data was collected. */
enum class DiagnosticBackend {
    PROCESS_ACCOUNTING, UI_METADATA, COOPERATING_TRACE, PROFILE_IMPORT, STATIC_ANALYSIS, LIVE_PROFILING, LOGCAT, FRIDA_SERVER, PERFETTO_EXECUTABLE
}

enum class Availability { AVAILABLE, UNSUPPORTED, UNKNOWN }

data class BackendCapability(val backend: DiagnosticBackend, val availability: Availability, val reason: String)

/** Facts about the device and target at session start. Null means "could not be determined". */
data class CapabilityInputs(
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val targetBuildKind: DiagnosticBuildKind?,
    val accessibilityConnected: Boolean,
    val notificationsAvailable: Boolean,
    val rootAvailable: Boolean?,
    val simpleperfAvailable: Boolean? = null,
    val perfettoAvailable: Boolean? = null,
)

/** A snapshot stored with the session so an export records what was possible and why something was not. */
data class DiagnosticCapabilityReport(
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val targetBuildKind: DiagnosticBuildKind?,
    val backends: List<BackendCapability>,
)

/**
 * Decides, per backend, whether it can run for this device and target, and says why not. Selection is by
 * permission only: nothing is reported as available because a schema or a UI label exists. Pure and deterministic.
 */
object DiagnosticCapabilities {

    fun resolve(i: CapabilityInputs): DiagnosticCapabilityReport {
        val kind = i.targetBuildKind
        fun cap(b: DiagnosticBackend, a: Availability, reason: String) = BackendCapability(b, a, reason)

        val backends = listOf(
            if (i.notificationsAvailable) {
                cap(DiagnosticBackend.PROCESS_ACCOUNTING, Availability.AVAILABLE, "process-name sampling for any installed app")
            } else {
                cap(DiagnosticBackend.PROCESS_ACCOUNTING, Availability.UNSUPPORTED, "recording notifications are disabled")
            },
            when {
                kind == null -> cap(DiagnosticBackend.UI_METADATA, Availability.UNKNOWN, "target build type unknown")
                kind != DiagnosticBuildKind.DEBUGGABLE ->
                    cap(DiagnosticBackend.UI_METADATA, Availability.UNSUPPORTED, "target is not a debuggable build")
                !i.accessibilityConnected ->
                    cap(DiagnosticBackend.UI_METADATA, Availability.UNSUPPORTED, "accessibility service is not enabled")
                else -> cap(DiagnosticBackend.UI_METADATA, Availability.AVAILABLE, "content-free accessibility metadata")
            },
            when (kind) {
                null -> cap(DiagnosticBackend.COOPERATING_TRACE, Availability.UNKNOWN, "target build type unknown")
                DiagnosticBuildKind.DEBUGGABLE ->
                    cap(DiagnosticBackend.COOPERATING_TRACE, Availability.AVAILABLE, "debug app may supply a trace to import")
                else -> cap(
                    DiagnosticBackend.COOPERATING_TRACE, Availability.UNSUPPORTED,
                    "the trace producer refuses to run in a non-debuggable app"
                )
            },
            cap(DiagnosticBackend.PROFILE_IMPORT, Availability.AVAILABLE, "operator-supplied Simpleperf or Perfetto export"),
            cap(DiagnosticBackend.STATIC_ANALYSIS, Availability.AVAILABLE, "operator-supplied APK; no target access needed"),
            when {
                i.rootAvailable == false -> cap(DiagnosticBackend.LIVE_PROFILING, Availability.UNSUPPORTED, "root is not available")
                i.rootAvailable == null -> cap(DiagnosticBackend.LIVE_PROFILING, Availability.UNKNOWN, "root availability not determined")
                i.simpleperfAvailable == true -> cap(DiagnosticBackend.LIVE_PROFILING, Availability.AVAILABLE, "system Simpleperf executable verified; explicit opt-in required")
                i.simpleperfAvailable == false -> cap(DiagnosticBackend.LIVE_PROFILING, Availability.UNSUPPORTED, "/system/bin/simpleperf is not executable")
                else -> cap(DiagnosticBackend.LIVE_PROFILING, Availability.UNKNOWN, "Simpleperf executable has not been probed")
            },
            when (i.rootAvailable) {
                true -> cap(DiagnosticBackend.LOGCAT, Availability.AVAILABLE, "target-process log lines through root; opt-in, redacted before saving")
                false -> cap(DiagnosticBackend.LOGCAT, Availability.UNSUPPORTED, "root is not available")
                null -> cap(DiagnosticBackend.LOGCAT, Availability.UNKNOWN, "root availability not determined")
            },
            when (i.perfettoAvailable) {
                true -> cap(DiagnosticBackend.PERFETTO_EXECUTABLE, Availability.AVAILABLE, "system Perfetto executable is present; live collection is not implemented, external trace import is supported")
                false -> cap(DiagnosticBackend.PERFETTO_EXECUTABLE, Availability.UNSUPPORTED, "system Perfetto executable is not available; external trace import remains supported")
                null -> cap(DiagnosticBackend.PERFETTO_EXECUTABLE, Availability.UNKNOWN, "Perfetto executable has not been probed")
            },
            when {
                i.supportedAbis.none { FridaPin.abiFor(it) != null } ->
                    cap(DiagnosticBackend.FRIDA_SERVER, Availability.UNSUPPORTED, "no pinned Frida build for this device's ABI")
                i.rootAvailable == false -> cap(DiagnosticBackend.FRIDA_SERVER, Availability.UNSUPPORTED, "root is not available")
                i.rootAvailable == null -> cap(DiagnosticBackend.FRIDA_SERVER, Availability.UNKNOWN, "root availability not determined")
                else -> cap(
                    DiagnosticBackend.FRIDA_SERVER, Availability.AVAILABLE,
                    "pinned server can be installed and run; Rifling does not consume its events"
                )
            },
        )
        return DiagnosticCapabilityReport(i.sdkInt, i.supportedAbis, kind, backends)
    }
}
