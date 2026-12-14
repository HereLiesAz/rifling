package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.api.routes.McpAccess
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSample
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
