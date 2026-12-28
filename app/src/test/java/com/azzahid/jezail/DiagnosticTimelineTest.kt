package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTimeline
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.EvidenceStatus
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.TraceCategory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.3: one chronological view of samples, UI events and clock-aligned trace events, without invented times. */
class DiagnosticTimelineTest {

    // Session starts at epoch 10000 / elapsed 1000; the report at epoch 10100 / elapsed 1100: same boot, +100 ms.
    private val report = DiagnosticTraceReport(
        2, "example.app", 10100L,
        listOf(
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 0, durationNanos = 20),
            DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 50_000_000, parentEventIndex = 0),
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 100_000_000, durationNanos = 40),
            DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 200_000_000, parentEventIndex = 2),
            DiagnosticTraceEvent(TraceCategory.FILE, 9, 300_000_000)
        ), startedAtElapsedRealtimeMillis = 1100L
    )
    private val session = DiagnosticTestFixtures.session(
        traceReport = report,
        samples = listOf(DiagnosticSample(1000, ProcessObservation.RUNNING)),
        uiEvents = listOf(DiagnosticUiEvent(150, DiagnosticUiKind.CLICK))
    )

    @Test
    fun `entries are chronological with a fixed tie order and back-references`() {
        val timeline = DiagnosticTimeline.build(session)
        assertTrue(timeline.unalignedTraceEvents.isEmpty())
        val rows = timeline.entries.map { Triple(it.elapsedMillis, it.source, it.index) }
        assertEquals(
            listOf(
                Triple(100L, EvidenceSource.TRACE, 0),
                Triple(150L, EvidenceSource.UI_EVENTS, 0), // tie at 150: UI event before the trace event
                Triple(150L, EvidenceSource.TRACE, 1),
                Triple(200L, EvidenceSource.TRACE, 2),
                Triple(300L, EvidenceSource.TRACE, 3),
                Triple(400L, EvidenceSource.TRACE, 4),
                Triple(1000L, EvidenceSource.PROCESS_SAMPLES, 0),
            ),
            rows
        )
    }

    @Test
    fun `each entry says whether it was collected or imported`() {
        val statuses = DiagnosticTimeline.build(session).entries.associate { it.source to it.status }
        assertEquals(EvidenceStatus.COLLECTED, statuses[EvidenceSource.PROCESS_SAMPLES])
        assertEquals(EvidenceStatus.COLLECTED, statuses[EvidenceSource.UI_EVENTS])
        assertEquals(EvidenceStatus.IMPORTED, statuses[EvidenceSource.TRACE])
    }

    @Test
    fun `trace events without a clock claim are listed as unaligned, not placed`() {
        val noClaim = session.copy(traceReport = report.copy(startedAtElapsedRealtimeMillis = null))
        val timeline = DiagnosticTimeline.build(noClaim)
        assertEquals(listOf(EvidenceSource.UI_EVENTS, EvidenceSource.PROCESS_SAMPLES), timeline.entries.map { it.source })
        assertEquals(listOf(0, 1, 2, 3, 4), timeline.unalignedTraceEvents.map { it.index })
        assertEquals("NETWORK", timeline.unalignedTraceEvents[1].kind)
    }

    @Test
    fun `an inconsistent clock claim is not trusted`() {
        // Same elapsed origin but an epoch start an hour away: not the same session boot.
        val far = session.copy(traceReport = report.copy(startedAtEpochMillis = 10100L + 3_600_000L))
        val timeline = DiagnosticTimeline.build(far)
        assertEquals(5, timeline.unalignedTraceEvents.size)
        assertTrue(timeline.entries.none { it.source == EvidenceSource.TRACE })
    }

    @Test
    fun `a session with a single source still yields a timeline`() {
        val samplesOnly = DiagnosticSession(
            "example.app", 1L, samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING), DiagnosticSample(5, ProcessObservation.NOT_OBSERVED))
        )
        assertEquals(listOf(0L, 5L), DiagnosticTimeline.build(samplesOnly).entries.map { it.elapsedMillis })
        assertEquals(emptyList<Any>(), DiagnosticTimeline.build(DiagnosticSession("example.app", 1L)).entries)
    }

    @Test
    fun `export carries the timeline`() {
        val doc = DiagnosticExport.toJson(session)
        assertEquals(7, doc["timeline"].asJsonObject["entries"].asJsonArray.size())
    }

    @Test
    fun `mcp exposes aligned and unaligned timeline sections`() = runBlocking {
        suspend fun page(s: DiagnosticSession, section: String) = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"${s.sessionId ?: "${s.packageName}:${s.startedAtEpochMillis}:${s.startedAtElapsedRealtimeMillis ?: 0L}"}","section":"$section","limit":32}}}"""
        ) { s }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject

        val exported = session.copy(stopped = true)
        val aligned = page(exported, "timeline")
        assertEquals(7, aligned["total"]!!.jsonPrimitive.int)
        assertEquals(0, page(session.copy(stopped = true), "timeline_unaligned")["total"]!!.jsonPrimitive.int)
        val noClaim = session.copy(traceReport = report.copy(startedAtElapsedRealtimeMillis = null))
        assertEquals(5, page(noClaim.copy(stopped = true), "timeline_unaligned")["total"]!!.jsonPrimitive.int)
        assertEquals(2, page(noClaim.copy(stopped = true), "timeline")["items"]!!.jsonArray.size)
    }
}
