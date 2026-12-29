package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.Availability
import com.azzahid.jezail.core.data.models.CapabilityInputs
import com.azzahid.jezail.core.data.models.DiagnosticBackend
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticCapabilities
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.1: which backends can run for this device and target, and why not; never implied by a schema or label. */
class DiagnosticCapabilitiesTest {

    private fun inputs(
        kind: DiagnosticBuildKind? = DiagnosticBuildKind.DEBUGGABLE,
        accessibility: Boolean = true,
        notifications: Boolean = true,
        root: Boolean? = true,
        abis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
    ) = CapabilityInputs(34, abis, kind, accessibility, notifications, root)

    private fun availability(i: CapabilityInputs, b: DiagnosticBackend) =
        DiagnosticCapabilities.resolve(i).backends.single { it.backend == b }.availability

    @Test
    fun `every backend is always reported with a reason`() {
        val report = DiagnosticCapabilities.resolve(inputs())
        assertEquals(DiagnosticBackend.values().toList(), report.backends.map { it.backend })
        assertTrue(report.backends.all { it.reason.isNotBlank() })
        assertEquals(34, report.sdkInt)
    }

    @Test
    fun `a debuggable target with accessibility offers ui metadata and a trace`() {
        val i = inputs()
        assertEquals(Availability.AVAILABLE, availability(i, DiagnosticBackend.UI_METADATA))
        assertEquals(Availability.AVAILABLE, availability(i, DiagnosticBackend.COOPERATING_TRACE))
    }

    @Test
    fun `ordinary and profileable release builds cannot supply ui metadata or a trace`() {
        listOf(DiagnosticBuildKind.ORDINARY_RELEASE, DiagnosticBuildKind.PROFILEABLE_RELEASE).forEach {
            assertEquals(Availability.UNSUPPORTED, availability(inputs(kind = it), DiagnosticBackend.UI_METADATA))
            assertEquals(Availability.UNSUPPORTED, availability(inputs(kind = it), DiagnosticBackend.COOPERATING_TRACE))
            assertEquals(Availability.AVAILABLE, availability(inputs(kind = it), DiagnosticBackend.PROCESS_ACCOUNTING))
        }
    }

    @Test
    fun `an unknown build type is unknown, not assumed false`() {
        val i = inputs(kind = null)
        assertEquals(Availability.UNKNOWN, availability(i, DiagnosticBackend.UI_METADATA))
        assertEquals(Availability.UNKNOWN, availability(i, DiagnosticBackend.COOPERATING_TRACE))
    }

    @Test
    fun `ui metadata needs the accessibility service`() {
        assertEquals(Availability.UNSUPPORTED, availability(inputs(accessibility = false), DiagnosticBackend.UI_METADATA))
    }

    @Test
    fun `process accounting needs notifications`() {
        assertEquals(Availability.UNSUPPORTED, availability(inputs(notifications = false), DiagnosticBackend.PROCESS_ACCOUNTING))
    }

    @Test
    fun `imports and static analysis never depend on the target`() {
        val worst = inputs(kind = DiagnosticBuildKind.ORDINARY_RELEASE, accessibility = false, root = false)
        assertEquals(Availability.AVAILABLE, availability(worst, DiagnosticBackend.PROFILE_IMPORT))
        assertEquals(Availability.AVAILABLE, availability(worst, DiagnosticBackend.STATIC_ANALYSIS))
    }

    @Test
    fun `live profiling requires a verified system executable and root`() {
        assertEquals(Availability.UNKNOWN, availability(inputs(), DiagnosticBackend.LIVE_PROFILING))
        assertEquals(Availability.AVAILABLE, availability(inputs().copy(simpleperfAvailable = true), DiagnosticBackend.LIVE_PROFILING))
        assertEquals(Availability.UNSUPPORTED, availability(inputs().copy(simpleperfAvailable = false), DiagnosticBackend.LIVE_PROFILING))
        assertEquals(Availability.UNSUPPORTED, availability(inputs(root = false).copy(simpleperfAvailable = true), DiagnosticBackend.LIVE_PROFILING))
    }

    @Test
    fun `Perfetto executable availability is reported independently from live capture`() {
        assertEquals(Availability.UNKNOWN, availability(inputs(), DiagnosticBackend.PERFETTO_EXECUTABLE))
        assertEquals(Availability.AVAILABLE, availability(inputs().copy(perfettoAvailable = true), DiagnosticBackend.PERFETTO_EXECUTABLE))
        assertEquals(Availability.UNSUPPORTED, availability(inputs().copy(perfettoAvailable = false), DiagnosticBackend.PERFETTO_EXECUTABLE))
        assertTrue(DiagnosticCapabilities.resolve(inputs().copy(perfettoAvailable = true))
            .backends.single { it.backend == DiagnosticBackend.PERFETTO_EXECUTABLE }.reason.contains("live collection is not implemented"))
    }

    @Test
    fun `logcat needs root`() {
        assertEquals(Availability.AVAILABLE, availability(inputs(root = true), DiagnosticBackend.LOGCAT))
        assertEquals(Availability.UNSUPPORTED, availability(inputs(root = false), DiagnosticBackend.LOGCAT))
        assertEquals(Availability.UNKNOWN, availability(inputs(root = null), DiagnosticBackend.LOGCAT))
        // Independent of the target's build type: the log lines are the target's own.
        assertEquals(
            Availability.AVAILABLE,
            availability(inputs(kind = DiagnosticBuildKind.ORDINARY_RELEASE, root = true), DiagnosticBackend.LOGCAT)
        )
    }

    @Test
    fun `frida needs root and a pinned abi`() {
        assertEquals(Availability.AVAILABLE, availability(inputs(), DiagnosticBackend.FRIDA_SERVER))
        assertEquals(Availability.AVAILABLE, availability(inputs(abis = listOf("x86_64")), DiagnosticBackend.FRIDA_SERVER))
        assertEquals(Availability.UNSUPPORTED, availability(inputs(root = false), DiagnosticBackend.FRIDA_SERVER))
        assertEquals(Availability.UNKNOWN, availability(inputs(root = null), DiagnosticBackend.FRIDA_SERVER))
        assertEquals(
            Availability.UNSUPPORTED,
            availability(inputs(abis = listOf("armeabi-v7a", "x86")), DiagnosticBackend.FRIDA_SERVER)
        )
    }

    @Test
    fun `the report is stored with the session and exported`() {
        val report = DiagnosticCapabilities.resolve(inputs())
        val session = DiagnosticSession("example.app", 1L, stopped = true, capabilities = report)
        val doc = DiagnosticExport.toJson(session)
        assertEquals(DiagnosticBackend.values().size, doc["capabilities"].asJsonObject["backends"].asJsonArray.size())
        assertEquals(session, Gson().fromJson(doc, DiagnosticSession::class.java))
    }

    @Test
    fun `a session stored before capabilities existed still reads`() {
        val old = """{"packageName":"example.app","startedAtEpochMillis":7,"samples":[],"stopped":true}"""
        assertEquals(null, Gson().fromJson(old, DiagnosticSession::class.java).capabilities)
    }
}
