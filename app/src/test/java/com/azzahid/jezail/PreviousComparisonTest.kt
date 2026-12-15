package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.assistant.EvidenceSelector
import com.azzahid.jezail.core.assistant.FindingsParser
import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSessionComparison
import com.azzahid.jezail.core.data.models.HotspotShareDelta
import com.azzahid.jezail.core.data.models.ProcessObservation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.3: the comparison with the previous archived session is part of the exported session, citable like any other rows. */
class PreviousComparisonTest {
    private fun session(samples: Int, profile: String? = null) = DiagnosticSession(
        "example.app", 1L, stopped = true, sessionId = "123e4567-e89b-42d3-a456-42661417400${samples % 10}",
        samples = List(samples) { DiagnosticSample(it * 1000L, ProcessObservation.RUNNING) },
        foldedProfile = profile?.let { DiagnosticFoldedProfileReader.read(it.byteInputStream()) },
    )

    private val previous = session(2)
    private val current = session(10)
    private val comparison = DiagnosticSessionComparison.compare(previous, current)
    private val withComparison = current.copy(previousComparison = comparison)

    @Test fun `the comparison has a metric outside tolerance to talk about`() {
        assertTrue(comparison.metrics.any { it.name == "process samples" && it.withinTolerance == false })
    }

    @Test fun `redaction cleans hotspot labels in the stored comparison and leaves the metrics alone`() {
        val labelled = comparison.copy(hotspotShareDeltas = listOf(HotspotShareDelta("Bearer abc.def-123", 0.1, 0.5)))
        val redacted = DiagnosticRedaction.apply(current.copy(previousComparison = labelled), TextRedactor()).session
        assertEquals(TextRedactor.REDACTED, redacted.previousComparison!!.hotspotShareDeltas.single().label)
        assertEquals(comparison.metrics, redacted.previousComparison!!.metrics)
        assertEquals("Bearer abc.def-123", labelled.hotspotShareDeltas.single().label) // the input is untouched
    }

    private suspend fun page(section: String) = McpDiagnosticProtocol.handle(
        """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"${withComparison.sessionId}","section":"$section"}}}"""
    ) { withComparison }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject

    @Test fun `the comparison is served as report sections`() = runBlocking {
        val metrics = page("comparison_metrics")
        assertEquals(true, metrics["available"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(metrics["items"]!!.jsonArray.any { it.jsonObject["name"]!!.jsonPrimitive.content == "process samples" })
        for (section in listOf("comparison_coverage", "comparison_sites", "comparison_hotspots")) {
            assertEquals(section, true, page(section)["available"]!!.jsonPrimitive.content.toBoolean())
        }
    }

    @Test fun `a session without a previous one reports the sections as unavailable`() = runBlocking {
        val response = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"${current.sessionId}","section":"comparison_metrics"}}}"""
        ) { current }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(false, response["available"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test fun `the assistant is offered the metrics outside tolerance and can cite them`() {
        val items = EvidenceSelector.select(withComparison, 8000)
        val offered = items.filter { it.section == "comparison_metrics" }
        assertTrue(offered.isNotEmpty())
        val index = comparison.metrics.indexOfFirst { it.name == "process samples" }
        assertTrue(offered.any { it.index == index })
        val doc = """{"findings":[{"claim":"c","section":"comparison_metrics","index":$index,"confidence":"low","limitation":"l"}]}"""
        assertEquals(1, FindingsParser.parse(doc, withComparison).resolved.size)
    }

    @Test fun `metrics within tolerance are not pushed at the assistant`() {
        val same = DiagnosticSessionComparison.compare(current, current)
        val items = EvidenceSelector.select(current.copy(previousComparison = same), 8000)
        assertTrue(items.none { it.section == "comparison_metrics" })
    }

    @Test fun `the export carries the comparison once`() {
        val json = DiagnosticExport.toJson(withComparison, previous = previous)
        assertNotNull(json.get("sessionComparison"))
        assertNull(json.get("previousComparison"))
        val stored = DiagnosticExport.toJson(withComparison)
        assertNotNull(stored.get("previousComparison"))
        assertFalse(stored.has("sessionComparison"))
    }
}
