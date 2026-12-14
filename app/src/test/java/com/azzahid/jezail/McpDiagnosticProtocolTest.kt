package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.api.routes.McpAccess
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.LogcatEntry
import com.azzahid.jezail.core.data.models.ProcessObservation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class McpDiagnosticProtocolTest {
    private val report = DiagnosticSession("fixture.app", 1234,
        samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING),
            DiagnosticSample(1000, ProcessObservation.NOT_OBSERVED)), stopped = true)

    @Test fun initializeAndListOnlyReadOnlyTools() = runBlocking {
        val init = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"fixture","version":"1"}}}"""
        ) { error("Initialization must not access evidence") }!!
        assertEquals("2025-06-18", init["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        val list = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""
        ) { error("Discovery must not access evidence") }!!
        val tools = list["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(listOf("rifling_report_summary", "rifling_report_page", "rifling_report_search"),
            tools.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        assertTrue(tools.all { it.jsonObject["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean })
    }

    @Test fun summaryAndPagesRetainMissingEvidenceAndOffsets() = runBlocking {
        val summary = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":"summary","method":"tools/call","params":{"name":"rifling_report_summary","arguments":{}}}"""
        ) { report }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals("fixture.app:1234:null", summary["report_id"]!!.jsonPrimitive.content)
        assertEquals("fixture.app", summary["packageName"]!!.jsonPrimitive.content)
        suspend fun page(section: String, offset: Int) = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"fixture.app:1234:null","section":"$section","offset":$offset,"limit":1}}}"""
        ) { report }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        val first = page("process_samples", 0)
        assertEquals(2, first["total"]!!.jsonPrimitive.int)
        assertEquals(1, first["next_offset"]!!.jsonPrimitive.int)
        assertEquals("RUNNING", first["items"]!!.jsonArray.single().jsonObject["observation"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, page("process_samples", 1)["next_offset"])
        val missing = page("trace_events", 0)
        assertFalse(missing["available"]!!.jsonPrimitive.boolean)
        assertEquals(JsonNull, missing["total"])
        assertTrue(missing["items"]!!.jsonArray.isEmpty())
    }

    @Test fun changedOrUnstoppedReportCannotBeRead() = runBlocking {
        val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"fixture.app:1234:null","section":"process_samples"}}}"""
        for (snapshot in listOf(null, report.copy(stopped = false), report.copy(startedAtEpochMillis = 1235))) {
            val response = McpDiagnosticProtocol.handle(request) { snapshot }!!
            assertTrue(response["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertFalse(response.toString().contains("RUNNING"))
        }
    }

    @Test fun rejectsUnknownToolsInvalidPagesAndNotificationsWithoutAccessingEvidence() = runBlocking {
        for (request in listOf(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"shell","arguments":{}}}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"x","section":"../private"}}}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"x","section":"trace_events","limit":33}}}""",
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"x","section":"trace_events","offset":-1}}}"""
        )) {
            val result = McpDiagnosticProtocol.handle(request) { error("Invalid request accessed evidence") }!!
            assertEquals(-32602, result["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
        assertNull(McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","method":"tools/call","params":{"name":"rifling_report_summary"}}"""
        ) { error("Notification accessed evidence") })
    }

    @Test fun searchReturnsOriginalIndicesAndContinuesAfterEmptyWindow() = runBlocking {
        val samples = List(300) { index ->
            DiagnosticSample(index.toLong(), if (index == 280 || index == 290)
                ProcessObservation.RUNNING else ProcessObservation.NOT_OBSERVED)
        }
        val large = report.copy(samples = samples)
        suspend fun search(offset: Int, query: String = "running") = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_search","arguments":{"report_id":"fixture.app:1234:null","section":"process_samples","query":"$query","offset":$offset,"limit":1}}}"""
        ) { large }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        val empty = search(0)
        assertEquals(256, empty["scanned"]!!.jsonPrimitive.int)
        assertTrue(empty["matches"]!!.jsonArray.isEmpty())
        assertEquals(256, empty["next_offset"]!!.jsonPrimitive.int)
        val first = search(256)
        assertEquals(280, first["matches"]!!.jsonArray.single().jsonObject["index"]!!.jsonPrimitive.int)
        assertEquals(281, first["next_offset"]!!.jsonPrimitive.int)
        val second = search(281)
        assertEquals(290, second["matches"]!!.jsonArray.single().jsonObject["index"]!!.jsonPrimitive.int)
        val last = search(291)
        assertEquals(JsonNull, last["next_offset"])
        assertTrue(last["matches"]!!.jsonArray.isEmpty())
        assertTrue(search(256, "observation")["matches"]!!.jsonArray.isEmpty())
        assertTrue(search(256, "RUN.*")["matches"]!!.jsonArray.isEmpty())
    }

    private val filterReport = report.copy(
        uiEvents = listOf(DiagnosticUiEvent(500, DiagnosticUiKind.CLICK)),
        logcat = listOf(LogcatEntry(700, "E", 1, "tag", "boom")),
        samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING), DiagnosticSample(1000, ProcessObservation.RUNNING)))

    private suspend fun filtered(section: String, extra: String, query: String = "collected"): JsonObject {
        val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_search","arguments":{"report_id":"fixture.app:1234:null","section":"$section","query":"$query"$extra}}}"""
        return McpDiagnosticProtocol.handle(request) { filterReport }!!
    }

    private suspend fun filteredIndices(section: String, extra: String, query: String = "collected") =
        filtered(section, extra, query)["result"]!!.jsonObject["structuredContent"]!!.jsonObject["matches"]!!
            .jsonArray.map { it.jsonObject["item"]!!.jsonObject["elapsedMillis"]!!.jsonPrimitive.long }

    @Test fun searchWithoutFiltersIsUnchanged() = runBlocking {
        assertEquals(listOf(0L, 500L, 700L, 1000L), filteredIndices("timeline", ""))
    }

    @Test fun searchFiltersBySourceCaseInsensitively() = runBlocking {
        assertEquals(listOf(700L), filteredIndices("timeline", ""","source":"logcat""""))
        assertEquals(listOf(0L, 1000L), filteredIndices("timeline", ""","source":"PROCESS_SAMPLES""""))
        assertEquals(emptyList<Long>(), filteredIndices("timeline", ""","source":"TRACE_EVENTS""""))
    }

    @Test fun searchFiltersByTimeRangeInclusively() = runBlocking {
        assertEquals(listOf(700L, 1000L), filteredIndices("timeline", ""","from_ms":600"""))
        assertEquals(listOf(0L, 500L, 700L), filteredIndices("timeline", ""","to_ms":700"""))
        assertEquals(listOf(500L, 700L), filteredIndices("timeline", ""","from_ms":500,"to_ms":700"""))
        assertEquals(listOf(500L), filteredIndices("timeline", ""","from_ms":500,"to_ms":500"""))
        assertEquals(listOf(1000L), filteredIndices("process_samples", ""","from_ms":1,"to_ms":1000""", "running"))
    }

    @Test fun searchFilterCombinationsNarrowTogether() = runBlocking {
        assertEquals(listOf(700L), filteredIndices("timeline", ""","source":"logcat","from_ms":600,"to_ms":900"""))
        assertEquals(emptyList<Long>(), filteredIndices("timeline", ""","source":"logcat","from_ms":701"""))
    }

    @Test fun rowsThatCannotAnswerAFilterNeverMatch() = runBlocking {
        // Sample rows have elapsedMillis but no source; a source filter must exclude them rather than ignore the filter.
        assertEquals(emptyList<Long>(), filteredIndices("process_samples", ""","source":"PROCESS_SAMPLES""""))
    }

    @Test fun filtersKeepOriginalIndicesAndScanCursor() = runBlocking {
        val structured = filtered("timeline", ""","source":"logcat"""")["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(2, structured["matches"]!!.jsonArray.single().jsonObject["index"]!!.jsonPrimitive.int)
        assertEquals(4, structured["scanned"]!!.jsonPrimitive.int)
        assertEquals(JsonNull, structured["next_offset"])
    }

    @Test fun invalidFiltersAreRejectedBeforeLoadingReport() = runBlocking {
        for (extra in listOf(
            ""","from_ms":-1""", ""","to_ms":-1""", ""","from_ms":"5"""", ""","to_ms":1.5""", ""","from_ms":900,"to_ms":100""",
            ""","source":""""", ""","source":" """", ""","source":"${"x".repeat(161)}"""", ""","source":5""", ""","from_ms":null"""
        )) {
            val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_search","arguments":{"report_id":"fixture.app:1234:null","section":"timeline","query":"a"$extra}}}"""
            val response = McpDiagnosticProtocol.handle(request) { error("Invalid filter accessed evidence: $extra") }!!
            assertEquals(extra, -32602, response["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
    }

    @Test fun pageToolRejectsSearchFilters() = runBlocking {
        val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"fixture.app:1234:null","section":"timeline","source":"LOGCAT"}}}"""
        val response = McpDiagnosticProtocol.handle(request) { error("Rejected page accessed evidence") }!!
        assertEquals(-32602, response["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun searchSchemaAdvertisesFiltersAsOptional() = runBlocking {
        val list = McpDiagnosticProtocol.handle("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""") { error("no evidence") }!!
        val search = list["result"]!!.jsonObject["tools"]!!.jsonArray
            .first { it.jsonObject["name"]!!.jsonPrimitive.content == "rifling_report_search" }.jsonObject["inputSchema"]!!.jsonObject
        assertTrue(listOf("source", "from_ms", "to_ms").all { it in search["properties"]!!.jsonObject })
        assertEquals(listOf("report_id", "section", "query"), search["required"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun searchRejectsInvalidQueriesBeforeLoadingReport() = runBlocking {
        for (query in listOf("", " ", "x".repeat(161))) {
            val request = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_search","arguments":{"report_id":"fixture.app:1234:null","section":"process_samples","query":"$query"}}}"""
            val response = McpDiagnosticProtocol.handle(request) { error("Invalid search accessed evidence") }!!
            assertEquals(-32602, response["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
    }

    @Test fun requiresLoopbackPeerDestinationHostAndNonBrowserRequest() {
        assertTrue(McpAccess.local("127.0.0.1", "127.0.0.1", "localhost:8080", null))
        assertTrue(McpAccess.local("::1", "::1", "[::1]:8080", null))
        assertFalse(McpAccess.local("192.168.1.8", "127.0.0.1", "localhost:8080", null))
        assertFalse(McpAccess.local("127.0.0.1", "192.168.1.9", "localhost:8080", null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", "localhost.evil.example", null))
        assertFalse(McpAccess.local("127.0.0.1", "127.0.0.1", "localhost", "https://example.org"))
        assertNull(McpAccess.bearer(null))
        assertNull(McpAccess.bearer("Basic abc"))
        assertNull(McpAccess.bearer("Bearer "))
        assertNull(McpAccess.bearer("Bearer x y"))
        assertEquals("test-token", McpAccess.bearer("Bearer test-token"))
    }
}
