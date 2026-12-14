package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticSymbolAnalysisTest {
    private val report = DiagnosticTraceReport(
        2, "example.app", 10100L,
        listOf(
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 0, durationNanos = 20, symbolName = "a.b"),
            DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 50_000_000, parentEventIndex = 0),
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 100_000_000, durationNanos = 40, outcome = TraceOutcome.FAILURE),
            DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 200_000_000, parentEventIndex = 2),
            DiagnosticTraceEvent(TraceCategory.FILE, 9, 300_000_000)
        ), startedAtElapsedRealtimeMillis = 1100L
    )
    private val session = DiagnosticSession(
        "example.app", 10000L, stopped = true, traceReport = report,
        startedAtElapsedRealtimeMillis = 1000L,
        samples = listOf(DiagnosticSample(1000, ProcessObservation.RUNNING)),
        uiEvents = listOf(DiagnosticUiEvent(150, DiagnosticUiKind.CLICK))
    )

    @Test fun aggregatesOnlyExplicitEdgesAndKeepsCategoryIdentity() {
        val result = DiagnosticSymbolAnalysis.analyze(session)!!
        val key = DiagnosticSiteKey(TraceCategory.JAVA_KOTLIN, 1)
        val site = result.sites.single { it.site == key }
        assertEquals(3, result.sites.size)
        assertEquals(listOf(DiagnosticCallEdge(key, DiagnosticSiteKey(TraceCategory.NETWORK, 1), 2)), result.suppliedEdges)
        assertEquals("a.b", site.suppliedSymbol)
        assertEquals("network caller candidate", site.suggestedRole)
        assertEquals(2, site.occurrences)
        assertEquals(1, site.failures)
        assertEquals(20L, site.lowerMedianNanos)
        assertEquals(40L, site.maxDurationNanos)
        assertEquals(3, result.behaviorGroups.size)
    }

    @Test fun associatesOnlyPrecedingUiWithinObservedInterval() {
        val result = DiagnosticSymbolAnalysis.analyze(session)!!
        assertEquals(DiagnosticClockAlignment.CONSISTENT_CLAIM, result.clockAlignment)
        assertEquals(listOf(
            DiagnosticUiAssociation(1, 0, 0),
            DiagnosticUiAssociation(2, 0, 50),
            DiagnosticUiAssociation(3, 0, 150),
            DiagnosticUiAssociation(4, 0, 250)
        ), result.uiAssociations)
    }

    @Test fun incompatibleClockDoesNotManufactureCorrelations() {
        val result = DiagnosticSymbolAnalysis.analyze(session.copy(
            traceReport = report.copy(startedAtEpochMillis = 50000L)
        ))!!
        assertEquals(DiagnosticClockAlignment.UNAVAILABLE, result.clockAlignment)
        assertTrue(result.uiAssociations.isEmpty())
    }

    @Test fun legacyReportHasNoInventedEdgesOrClock() {
        val legacy = report.copy(schemaVersion = 1, startedAtElapsedRealtimeMillis = null,
            events = report.events.map { it.copy(parentEventIndex = null, symbolName = null) })
        val result = DiagnosticSymbolAnalysis.analyze(session.copy(traceReport = legacy))!!
        assertTrue(result.suppliedEdges.isEmpty())
        assertTrue(result.uiAssociations.isEmpty())
        assertNull(result.sites.first().suppliedSymbol)
        assertEquals("unclassified function site", result.sites.first().suggestedRole)
    }
}
