package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.services.CaptureRefusalCode
import com.azzahid.jezail.core.services.RecorderFlags
import com.azzahid.jezail.core.services.RecorderRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.7 b/c: the recorder's admission rules, driven through every flag, without Android or coroutines. */
class RecorderRulesTest {
    private val quiet = RecorderFlags()
    private val stopped = DiagnosticSession("example.app", 1L, stopped = true)
    private val active = DiagnosticSession("example.app", 1L, stopped = false)

    @Test fun `a quiet recorder with no session may start`() {
        assertTrue(RecorderRules.mayRequestStart(quiet))
    }

    @Test fun `a previous session that was exported does not block a new start`() {
        assertTrue(RecorderRules.mayRequestStart(quiet.copy(hasSession = true, exported = true)))
    }

    @Test fun `each busy or unsafe flag alone blocks a start`() {
        val blockers = mapOf(
            "starting" to quiet.copy(starting = true), "serviceActive" to quiet.copy(serviceActive = true),
            "restoring" to quiet.copy(restoring = true), "restoreFailed" to quiet.copy(restoreFailed = true),
            "saving" to quiet.copy(saving = true), "checkpointFailed" to quiet.copy(checkpointFailed = true),
            "exporting" to quiet.copy(exporting = true), "importing" to quiet.copy(importing = true),
            "recordingActive" to quiet.copy(recordingActive = true),
            "unexported session" to quiet.copy(hasSession = true, exported = false),
        )
        for ((name, flags) in blockers) assertFalse(name, RecorderRules.mayRequestStart(flags))
    }

    @Test fun `every combination of flags with one blocker still blocks`() {
        // A property over all 2^11 flag combinations: start is allowed exactly for the quiet or exported-session states.
        for (bits in 0 until (1 shl 11)) {
            fun bit(i: Int) = bits shr i and 1 == 1
            val f = RecorderFlags(bit(0), bit(1), bit(2), bit(3), bit(4), bit(5), bit(6), bit(7), bit(8), bit(9), bit(10))
            val expected = !(f.starting || f.serviceActive || f.restoring || f.restoreFailed || f.saving ||
                f.checkpointFailed || f.exporting || f.importing || f.recordingActive) && (!f.hasSession || f.exported)
            assertEquals("flags $f", expected, RecorderRules.mayRequestStart(f))
        }
    }

    @Test fun `only an exported, saved, recovered and completed session is served`() {
        val ready = quiet.copy(hasSession = true, exported = true)
        assertTrue(RecorderRules.mayServeExport(stopped, ready))
        assertFalse("still recording", RecorderRules.mayServeExport(active, ready))
        assertFalse("not exported", RecorderRules.mayServeExport(stopped, ready.copy(exported = false)))
        assertFalse("restoring", RecorderRules.mayServeExport(stopped, ready.copy(restoring = true)))
        assertFalse("restore failed", RecorderRules.mayServeExport(stopped, ready.copy(restoreFailed = true)))
        assertFalse("checkpoint pending", RecorderRules.mayServeExport(stopped, ready.copy(saving = true)))
        assertFalse("checkpoint failed", RecorderRules.mayServeExport(stopped, ready.copy(checkpointFailed = true)))
    }

    @Test fun `serving an exported snapshot is unaffected by jobs on the next session`() {
        // Serving an already exported snapshot is read-only; running jobs on the next session do not revoke it.
        val ready = quiet.copy(hasSession = true, exported = true)
        assertTrue(RecorderRules.mayServeExport(stopped, ready.copy(importing = true, exporting = true)))
    }

    @Test fun `a stopped unexported session may be modified only while no job runs`() {
        assertTrue(RecorderRules.mayModifyStopped(stopped, quiet))
        assertFalse("active", RecorderRules.mayModifyStopped(active, quiet))
        assertFalse("exported", RecorderRules.mayModifyStopped(stopped, quiet.copy(exported = true)))
        assertFalse("exporting", RecorderRules.mayModifyStopped(stopped, quiet.copy(exporting = true)))
        assertFalse("importing", RecorderRules.mayModifyStopped(stopped, quiet.copy(importing = true)))
    }

    @Test fun `live Simpleperf requires root only when explicitly selected`() {
        val refused = RecorderRules.captureRefusal(false, false, DiagnosticBuildKind.ORDINARY_RELEASE, false, false, captureSimpleperf = true)
        assertEquals(CaptureRefusalCode.SIMPLEPERF_ROOT_REQUIRED, refused?.code)
        assertNull(RecorderRules.captureRefusal(false, false, DiagnosticBuildKind.ORDINARY_RELEASE, false, true, captureSimpleperf = true))
        assertNull(RecorderRules.captureRefusal(false, false, DiagnosticBuildKind.ORDINARY_RELEASE, false, false, captureSimpleperf = false))
    }

    @Test fun `Simpleperf executable failure is distinct from missing root`() {
        assertNull(RecorderRules.simpleperfRefusal(null))
        assertNull(RecorderRules.simpleperfRefusal(true))
        val refusal = RecorderRules.simpleperfRefusal(false)!!
        assertEquals(CaptureRefusalCode.SIMPLEPERF_EXECUTABLE_UNAVAILABLE, refusal.code)
        assertEquals("/system/bin/simpleperf is not executable; live profiling was not started.", refusal.message)
    }

    @Test fun `capture refusals name the missing requirement`() {
        val debug = DiagnosticBuildKind.DEBUGGABLE
        assertNull(RecorderRules.captureRefusal(false, false, null, false, false))
        assertNull(RecorderRules.captureRefusal(true, true, debug, false, false))
        assertNull(RecorderRules.captureRefusal(false, false, DiagnosticBuildKind.ORDINARY_RELEASE, true, true))
        val accessibility = RecorderRules.captureRefusal(true, false, debug, false, true)!!
        assertEquals(CaptureRefusalCode.UI_ACCESSIBILITY_REQUIRED, accessibility.code)
        assertEquals("UI event recording requires accessibility.", accessibility.message)
        val release = RecorderRules.captureRefusal(true, true, DiagnosticBuildKind.PROFILEABLE_RELEASE, false, true)!!
        assertEquals(CaptureRefusalCode.UI_DEBUGGABLE_TARGET_REQUIRED, release.code)
        val unknown = RecorderRules.captureRefusal(true, true, null, false, true)!!
        assertEquals(CaptureRefusalCode.UI_DEBUGGABLE_TARGET_REQUIRED, unknown.code)
        val logcat = RecorderRules.captureRefusal(false, true, debug, true, false)!!
        assertEquals(CaptureRefusalCode.LOGCAT_ROOT_REQUIRED, logcat.code)
        assertEquals("Logcat capture requires root.", logcat.message)
        val callsRoot = RecorderRules.captureRefusal(false, true, debug, false, false, CaptureConfig())!!
        assertEquals(CaptureRefusalCode.CALL_CAPTURE_ROOT_REQUIRED, callsRoot.code)
        val invalidCalls = RecorderRules.captureRefusal(
            false, true, debug, false, true, CaptureConfig(network = false)
        )!!
        assertEquals(CaptureRefusalCode.CALL_CAPTURE_CONFIGURATION_INVALID, invalidCalls.code)
        assertEquals("Choose something to capture: network activity or at least one Java class.", invalidCalls.message)
        // UI is reported before logcat when both are unmet.
        assertEquals(CaptureRefusalCode.UI_ACCESSIBILITY_REQUIRED,
            RecorderRules.captureRefusal(true, false, debug, true, false)!!.code)
    }
}
