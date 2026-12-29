package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.AgentMcpToolAdapter
import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMcpToolAdapterTest {
    private val id = "123e4567-e89b-12d3-a456-426614174000"
    private val report = DiagnosticSession(
        packageName = "com.example.target",
        startedAtEpochMillis = 1_000,
        startedAtElapsedRealtimeMillis = 10,
        sessionId = id,
        stopped = true,
        samples = listOf(DiagnosticSample(100, ProcessObservation.RUNNING)),
    )
    private val adapter = AgentMcpToolAdapter(
        loadReport = { report },
        loadArchived = { requested -> if (requested == id) report else null },
        listArchived = {
            listOf(ArchiveEntry(id, report.packageName, 1_000, 2_000, 128, "a".repeat(64), true))
        },
    )

    @Test fun summaryAndArchiveListUseTheSharedMcpProtocol() = runBlocking {
        val summary = adapter.call("rifling_report_summary", buildJsonObject { })
        assertNotNull(summary)
        assertEquals(id, summary!!["report_id"]!!.toString().trim('"'))
        val archives = adapter.call("rifling_archive_list", buildJsonObject { })
        assertNotNull(archives)
        assertEquals(1, archives!!["archived"]!!.let { it.toString().count { ch -> ch == '{' } })
    }

    @Test fun pageAndSearchReadOnlyUseTheRequestedArchivedReport() = runBlocking {
        val page = adapter.call("rifling_report_page", buildJsonObject {
            put("report_id", id); put("section", "process_samples"); put("offset", 0); put("limit", 4)
        })
        assertNotNull(page)
        val search = adapter.call("rifling_report_search", buildJsonObject {
            put("report_id", id); put("section", "process_samples"); put("query", "RUNNING")
            put("offset", 0); put("limit", 4)
        })
        assertNotNull(search)
        assertTrue(search.toString().contains("RUNNING"))
    }

    @Test fun unknownSectionsAndReportIdsFailClosed() = runBlocking {
        assertNull(adapter.call("rifling_report_page", buildJsonObject {
            put("report_id", id); put("section", "../files"); put("offset", 0); put("limit", 4)
        }))
        assertNull(adapter.call("rifling_report_page", buildJsonObject {
            put("report_id", "not-an-id"); put("section", "process_samples"); put("offset", 0); put("limit", 4)
        }))
    }
}
