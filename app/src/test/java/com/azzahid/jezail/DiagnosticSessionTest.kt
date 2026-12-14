package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSessionTest {
    @Test fun buildCapabilitiesDistinguishUnknownFromOrdinaryRelease() {
        assertEquals(DiagnosticBuildKind.DEBUGGABLE, DiagnosticBuildKind.classify(true, null))
        assertEquals(DiagnosticBuildKind.DEBUGGABLE, DiagnosticBuildKind.classify(true, false))
        assertEquals(DiagnosticBuildKind.DEBUGGABLE, DiagnosticBuildKind.classify(true, true))
        assertEquals(DiagnosticBuildKind.PROFILEABLE_RELEASE, DiagnosticBuildKind.classify(false, true))
        assertEquals(DiagnosticBuildKind.ORDINARY_RELEASE, DiagnosticBuildKind.classify(false, false))
        assertEquals(DiagnosticBuildKind.PROFILEABILITY_UNKNOWN, DiagnosticBuildKind.classify(false, null))
    }

    @Test fun recordingRetainsTheBuildCapabilityAcrossSamplesAndStop() {
        val session = DiagnosticSession("a.b", 100L,
            targetBuildKind = DiagnosticBuildKind.PROFILEABLE_RELEASE, targetLastUpdateTime = 55L)
            .append(DiagnosticSample(10L, ProcessObservation.RUNNING)).copy(stopped = true)
        assertEquals(DiagnosticBuildKind.PROFILEABLE_RELEASE, session.targetBuildKind)
        assertEquals(55L, session.targetLastUpdateTime)
    }

    @Test fun exactAndPrivateProcessNamesMatch() {
        assertEquals(ProcessObservation.RUNNING, DiagnosticSession.classify("a.b", setOf("a.b")))
        assertEquals(ProcessObservation.RUNNING, DiagnosticSession.classify("a.b", setOf("a.b:worker")))
        assertEquals(ProcessObservation.NOT_OBSERVED, DiagnosticSession.classify("a.b", setOf("a.bc", "a.b.fake")))
    }

    @Test fun missingObservationIsNotReportedAsStopped() {
        assertEquals(ProcessObservation.UNAVAILABLE, DiagnosticSession.classify("a.b", null))
        assertEquals(ProcessObservation.NOT_OBSERVED, DiagnosticSession.classify("a.b", emptySet()))
    }

    @Test fun samplesAreBoundedAndStoppedSessionsAreImmutable() {
        var session = DiagnosticSession("a.b", 100L)
        repeat(601) { index ->
            session = session.append(DiagnosticSample(index.toLong(), ProcessObservation.RUNNING))
        }
        assertTrue(session.stopped)
        assertEquals(600, session.samples.size)
        assertEquals(599L, session.samples.last().elapsedMillis)
    }

    @Test fun uiEventsRequireOptInAndAnActiveSession() {
        val event = DiagnosticUiEvent(12L, DiagnosticUiKind.CLICK)
        val disabled = DiagnosticSession("a.b", 100L)
        assertEquals(disabled, disabled.appendUiEvent(event))
        val enabled = disabled.copy(uiEvents = emptyList())
        assertEquals(listOf(event), enabled.appendUiEvent(event).uiEvents)
        val stopped = enabled.copy(stopped = true)
        assertEquals(stopped, stopped.appendUiEvent(event))
    }

    @Test fun uiEventsHaveTheirOwnBoundedCapacity() {
        var session = DiagnosticSession("a.b", 100L, uiEvents = emptyList())
        repeat(2049) { i ->
            session = session.appendUiEvent(DiagnosticUiEvent(i.toLong(), DiagnosticUiKind.SCROLL))
        }
        assertEquals(2048, session.uiEvents!!.size)
        assertEquals(2047L, session.uiEvents!!.last().elapsedMillis)
        assertTrue(session.uiEventsTruncated)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDecreasingElapsedTime() {
        DiagnosticSession("a.b", 100L)
            .append(DiagnosticSample(20, ProcessObservation.RUNNING))
            .append(DiagnosticSample(19, ProcessObservation.RUNNING))
    }
}
