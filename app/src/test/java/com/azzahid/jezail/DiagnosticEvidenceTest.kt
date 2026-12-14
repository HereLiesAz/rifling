package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DiagnosticCoverage
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.EvidenceStatus
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.2: sessions carry an identity, and exports say what was collected, imported or unavailable. */
class DiagnosticEvidenceTest {

    private fun status(session: DiagnosticSession, source: EvidenceSource) =
        DiagnosticCoverage.of(session).single { it.source == source }.status

    @Test
    fun `an empty session reports every source as unavailable`() {
        val coverage = DiagnosticCoverage.of(DiagnosticSession("example.app", 1L))
        assertEquals(EvidenceSource.values().toList(), coverage.map { it.source })
        assertTrue(coverage.all { it.status == EvidenceStatus.UNAVAILABLE })
        assertTrue(coverage.all { !it.note.isNullOrBlank() })
    }

    @Test
    fun `samples and opted-in ui events are collected with counts`() {
        val session = DiagnosticSession(
            "example.app", 1L,
            samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING), DiagnosticSample(5, ProcessObservation.RUNNING)),
            uiEvents = listOf(DiagnosticUiEvent(1, DiagnosticUiKind.CLICK))
        )
        val coverage = DiagnosticCoverage.of(session)
        assertEquals(EvidenceStatus.COLLECTED, status(session, EvidenceSource.PROCESS_SAMPLES))
        assertEquals(2, coverage.single { it.source == EvidenceSource.PROCESS_SAMPLES }.count)
        assertEquals(EvidenceStatus.COLLECTED, status(session, EvidenceSource.UI_EVENTS))
        assertEquals(1, coverage.single { it.source == EvidenceSource.UI_EVENTS }.count)
    }

    @Test
    fun `ui events that were never enabled are unavailable, not empty`() {
        val session = DiagnosticSession("example.app", 1L, uiEvents = null)
        assertEquals(EvidenceStatus.UNAVAILABLE, status(session, EvidenceSource.UI_EVENTS))
        val enabledButSilent = session.copy(uiEvents = emptyList())
        assertEquals(EvidenceStatus.COLLECTED, status(enabledButSilent, EvidenceSource.UI_EVENTS))
    }

    @Test
    fun `an operator-supplied profile is imported`() {
        val profile = DiagnosticFoldedProfileReader.read("root;work 5\n".byteInputStream())
        val session = DiagnosticSession("example.app", 1L, foldedProfile = profile)
        assertEquals(EvidenceStatus.IMPORTED, status(session, EvidenceSource.PROFILE))
    }

    @Test
    fun `logcat is collected only when the operator opted in`() {
        val off = DiagnosticSession("example.app", 1L, samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING)))
        assertEquals(EvidenceStatus.UNAVAILABLE, status(off, EvidenceSource.LOGCAT))
        val on = off.copy(logcat = emptyList())
        assertEquals(EvidenceStatus.COLLECTED, status(on, EvidenceSource.LOGCAT))
    }

    @Test
    fun `export carries coverage and the session id and round-trips`() {
        val session = DiagnosticSession(
            "example.app", 99L,
            samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING)),
            stopped = true, sessionId = "11111111-2222-3333-4444-555555555555"
        )
        val document = DiagnosticExport.toJson(session)
        assertEquals("11111111-2222-3333-4444-555555555555", document["sessionId"].asString)
        assertEquals(EvidenceSource.values().size, document["coverage"].asJsonArray.size())
        assertFalse(document.has("symbolAnalysis"))
        assertFalse(document.has("foldedProfileHotspots"))
        val parsed = Gson().fromJson(document, DiagnosticSession::class.java)
        assertEquals(session, parsed)
    }

    @Test
    fun `export includes hotspots when a profile is present`() {
        val profile = DiagnosticFoldedProfileReader.read("root;work 5\n".byteInputStream())
        val document = DiagnosticExport.toJson(DiagnosticSession("example.app", 1L, stopped = true, foldedProfile = profile))
        assertTrue(document.has("foldedProfileHotspots"))
    }

    @Test
    fun `a session stored before identifiers existed still reads, with no id`() {
        val old = """{"packageName":"example.app","startedAtEpochMillis":7,"samples":[],"stopped":true}"""
        val parsed = Gson().fromJson(old, DiagnosticSession::class.java)
        assertNull(parsed.sessionId)
        assertEquals("example.app", parsed.packageName)
    }

    @Test
    fun `mcp report id is the session id when present and the old composite otherwise`() = runBlocking {
        suspend fun reportId(session: DiagnosticSession) = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_summary","arguments":{}}}"""
        ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject["report_id"]!!.jsonPrimitive.content

        val base = DiagnosticSession("fixture.app", 1234, stopped = true)
        assertEquals("fixture.app:1234:null", reportId(base))
        val identified = base.copy(sessionId = "abc-123")
        assertEquals("abc-123", reportId(identified))
        assertNotEquals(reportId(identified), reportId(identified.copy(sessionId = "def-456")))
    }
}
