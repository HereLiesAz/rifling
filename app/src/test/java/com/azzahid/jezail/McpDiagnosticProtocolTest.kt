package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.api.routes.McpAccess
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.AllocationEvidence
import com.azzahid.jezail.core.data.models.AllocationEvidenceEntry
import com.azzahid.jezail.core.data.models.ContentionEvidence
import com.azzahid.jezail.core.data.models.ContentionEvidenceEntry
import com.azzahid.jezail.core.data.models.AnrEvidence
import com.azzahid.jezail.core.data.models.CapabilityInputs
import com.azzahid.jezail.core.data.models.DiagnosticCapabilities
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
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

    @Test fun importedAllocationContentionAndAnrEvidenceHaveExplicitMcpSections() {
        val evidence = report.copy(
            allocationEvidence = AllocationEvidence("perfetto", 1000, listOf(
                AllocationEvidenceEntry(10, "example.Node", 4, 256)
            )),
            contentionEvidence = ContentionEvidence("simpleperf", 1000, listOf(
                ContentionEvidenceEntry(20, "example.Lock", "main", "worker", 5000)
            )),
            anrEvidence = AnrEvidence("anr-traces", 1000, "Input timeout", "main", listOf("at example.Main.run(Main.kt:1)")),
            capabilities = DiagnosticCapabilities.resolve(CapabilityInputs(
                sdkInt = 35, supportedAbis = listOf("arm64-v8a"), targetBuildKind = DiagnosticBuildKind.DEBUGGABLE,
                accessibilityConnected = false, notificationsAvailable = true, rootAvailable = false,
            )),
        )
        assertTrue(McpDiagnosticProtocol.sectionNames().containsAll(
            listOf("allocation_events", "contention_events", "anr_evidence")
        ))
        assertNotNull(McpDiagnosticProtocol.rowAt(evidence, "allocation_events", 0))
        assertNotNull(McpDiagnosticProtocol.rowAt(evidence, "contention_events", 0))
        assertNotNull(McpDiagnosticProtocol.rowAt(evidence, "anr_evidence", 0))
        assertNull(McpDiagnosticProtocol.rowAt(report, "anr_evidence", 0))
        val summary = runBlocking {
            McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"rifling_report_summary","arguments":{}}}"""
            ) { evidence }!!
        }["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        val coverage = summary["coverage"]!!.jsonArray
        assertTrue(coverage.any {
            it.jsonObject["source"]!!.jsonPrimitive.content == "ALLOCATIONS" &&
                it.jsonObject["status"]!!.jsonPrimitive.content == "IMPORTED"
        })
        val capabilities = summary["capabilities"]!!.jsonArray
        assertTrue(capabilities.any {
            it.jsonObject["backend"]!!.jsonPrimitive.content == "LOGCAT" &&
                it.jsonObject["availability"]!!.jsonPrimitive.content == "UNSUPPORTED"
        })
    }

    @Test fun initializeAndListOnlyReadOnlyTools() = runBlocking {
        val init = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"fixture","version":"1"}}}"""
        ) { error("Initialization must not access evidence") }!!
        assertEquals("2025-06-18", init["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        val list = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""
        ) { error("Discovery must not access evidence") }!!
        val tools = list["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(listOf("rifling_report_summary", "rifling_archive_list", "rifling_report_page", "rifling_report_search"),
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

    private val archivedId = "123e4567-e89b-42d3-a456-426614174000"
    private val archived = DiagnosticSession("old.app", 99, samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING)),
        stopped = true, sessionId = archivedId)
    private fun entry(id: String, pkg: String = "old.app") = com.azzahid.jezail.core.data.ArchiveEntry(id, pkg, 99, 1000, 2048, "a".repeat(64))

    private suspend fun call(name: String, arguments: String, load: suspend (String) -> DiagnosticSession? = { null },
                             list: suspend () -> List<com.azzahid.jezail.core.data.ArchiveEntry> = { emptyList() }) =
        McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$arguments}}""",
            loadArchived = load, listArchived = list, loadReport = { report })!!

    @Test fun archiveListIsEmptyByDefaultAndListsIdsWithoutContent() = runBlocking {
        val none = call("rifling_archive_list", "{}")["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertTrue(none["archived"]!!.jsonArray.isEmpty())
        val listed = call("rifling_archive_list", "{}", list = { listOf(entry(archivedId)) })["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        val row = listed["archived"]!!.jsonArray.single().jsonObject
        assertEquals(archivedId, row["report_id"]!!.jsonPrimitive.content)
        assertEquals("old.app", row["packageName"]!!.jsonPrimitive.content)
        assertFalse(listed.toString().contains("RUNNING"))
    }

    @Test fun archiveListRejectsArgumentsAndIsBounded() = runBlocking {
        val bad = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_archive_list","arguments":{"x":1}}}""") { report }!!
        assertEquals(-32602, bad["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        val many = List(80) { entry("123e4567-e89b-42d3-a456-%012d".format(it)) }
        val listed = call("rifling_archive_list", "{}", list = { many })["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(50, listed["archived"]!!.jsonArray.size)
    }

    @Test fun anArchivedSessionCanBePagedAndSearchedByItsId() = runBlocking {
        val paged = call("rifling_report_page", """{"report_id":"$archivedId","section":"process_samples"}""",
            load = { id -> archived.takeIf { id == archivedId } })["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(archivedId, paged["report_id"]!!.jsonPrimitive.content)
        assertEquals("RUNNING", paged["items"]!!.jsonArray.single().jsonObject["observation"]!!.jsonPrimitive.content)
        val found = call("rifling_report_search", """{"report_id":"$archivedId","section":"process_samples","query":"running"}""",
            load = { archived })["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(1, found["matches"]!!.jsonArray.size)
    }

    @Test fun archivedReadsFailClosed() = runBlocking {
        fun isError(r: JsonObject) = r["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean
        val args = """{"report_id":"$archivedId","section":"process_samples"}"""
        assertTrue(isError(call("rifling_report_page", args)))                                                  // unknown id
        assertTrue(isError(call("rifling_report_page", args, load = { archived.copy(stopped = false) })))        // not a completed session
        assertTrue(isError(call("rifling_report_page", args, load = { archived.copy(sessionId = "123e4567-e89b-42d3-a456-426614174999") }))) // loader returned another session
        assertTrue(isError(call("rifling_report_page", args, load = { null })))
        for (notAnId in listOf("fixture.app:1234:null-x", "../../etc/passwd", "123E4567-E89B-42D3-A456-426614174000", archivedId + "0")) {
            val response = call("rifling_report_page", """{"report_id":"$notAnId","section":"process_samples"}""",
                load = { error("a malformed id must not reach the archive: $notAnId") })
            assertTrue(notAnId, isError(response))
        }
    }

    @Test fun theCurrentReportStillWinsAndIsServedWithoutTouchingTheArchive() = runBlocking {
        val paged = call("rifling_report_page", """{"report_id":"fixture.app:1234:null","section":"process_samples"}""",
            load = { error("the archive must not be read for the current report") })["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(2, paged["total"]!!.jsonPrimitive.int)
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
