package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.FindingsParser
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.2: a finding counts only if it cites a real row and states its limitation; everything else is dropped. */
class FindingsParserTest {

    private val report = DiagnosticSession(
        "example.app", 1L, stopped = true,
        samples = listOf(DiagnosticSample(0, ProcessObservation.RUNNING), DiagnosticSample(1000, ProcessObservation.NOT_OBSERVED))
    )

    private fun finding(
        claim: String = "The process disappeared after one second.", section: String = "process_samples",
        index: String = "1", confidence: String = "medium", limitation: String = "Name match only; not proof the app exited.",
    ) = """{"claim":"$claim","section":"$section","index":$index,"confidence":"$confidence","limitation":"$limitation"}"""

    private fun doc(vararg findings: String) = """{"findings":[${findings.joinToString(",")}]}"""

    @Test
    fun `a finding that cites an existing row resolves to that row, taken from the report`() {
        val result = FindingsParser.parse(doc(finding()), report)
        assertEquals(0, result.rejected)
        val f = result.resolved.single()
        assertEquals("process_samples", f.finding.section)
        assertEquals("NOT_OBSERVED", f.evidence.jsonObject["observation"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a code fence around the json is tolerated`() {
        val result = FindingsParser.parse("```json\n" + doc(finding()) + "\n```", report)
        assertEquals(1, result.resolved.size)
    }

    @Test
    fun `findings that cite a missing row or section are dropped and counted`() {
        val result = FindingsParser.parse(
            doc(finding(index = "9"), finding(section = "../private"), finding(section = "trace_events", index = "0"), finding()),
            report
        )
        assertEquals(1, result.resolved.size)
        assertEquals(3, result.rejected)
    }

    @Test
    fun `a finding without a stated limitation or with a bad confidence is dropped`() {
        val result = FindingsParser.parse(
            doc(finding(limitation = ""), finding(confidence = "certain"), finding(confidence = "HIGH")),
            report
        )
        assertEquals(1, result.resolved.size) // "HIGH" is accepted case-insensitively
        assertEquals("high", result.resolved.single().finding.confidence)
        assertEquals(2, result.rejected)
    }

    @Test
    fun `unknown fields, non-integer indexes and oversized claims are dropped`() {
        val extra = finding().replace("}", ",\"action\":\"run shell\"}")
        val stringIndex = finding().replace("\"index\":1", "\"index\":\"1\"")
        val fractional = finding().replace("\"index\":1", "\"index\":1.5")
        val negative = finding(index = "-1")
        val long = finding(claim = "x".repeat(FindingsParser.MAX_CLAIM + 1))
        val result = FindingsParser.parse(doc(extra, stringIndex, fractional, negative, long), report)
        assertTrue(result.resolved.isEmpty())
        assertEquals(5, result.rejected)
    }

    @Test
    fun `the same row cited twice counts once`() {
        val result = FindingsParser.parse(doc(finding(), finding(claim = "Same row again.")), report)
        assertEquals(1, result.resolved.size)
        assertEquals(1, result.rejected)
    }

    @Test
    fun `anything that is not the expected document yields no findings`() {
        listOf("", "not json", "[]", """{"findings":"x"}""", """{"findings":[],"extra":1}""", """{"answer":1}""").forEach {
            val r = FindingsParser.parse(it, report)
            assertTrue("'$it'", r.resolved.isEmpty())
        }
    }

    @Test
    fun `no more than the maximum number of findings are considered`() {
        val many = List(FindingsParser.MAX_FINDINGS + 4) { finding() }
        val result = FindingsParser.parse(doc(*many.toTypedArray()), report)
        assertEquals(1, result.resolved.size) // duplicates collapse
        assertEquals(FindingsParser.MAX_FINDINGS - 1 + 4, result.rejected)
    }
}
