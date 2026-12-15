package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.LogcatEntry
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.ScenarioEvaluator
import com.azzahid.jezail.core.data.models.ScenarioReader
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** P5.2: developer-defined expectations over a recorded session, with no way to pass by missing evidence. */
class ScenarioTest {

    private fun spec(vararg assertions: String, format: String = "rifling-scenario-1") =
        """{"format":"$format","id":"smoke","description":"d","assertions":[${assertions.joinToString(",")}]}""".toByteArray()

    private val session = DiagnosticSession(
        "example.app", 1L, stopped = true,
        samples = List(6) { DiagnosticSample(it * 1000L, if (it < 5) ProcessObservation.RUNNING else ProcessObservation.NOT_OBSERVED) },
        traceReport = DiagnosticTraceReport(
            2, "example.app", 10100L,
            listOf(
                DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 0, outcome = TraceOutcome.SUCCESS),
                DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 5, outcome = TraceOutcome.FAILURE),
                DiagnosticTraceEvent(TraceCategory.FILE, 2, 9, outcome = TraceOutcome.SUCCESS),
            ),
            startedAtElapsedRealtimeMillis = 1100L
        ),
        startedAtElapsedRealtimeMillis = 1000L, uiEvents = null, logcat = listOf(LogcatEntry(1, "E", 5, "T", "boom"), LogcatEntry(2, "I", 5, "T", "ok"))
    )

    private fun run(vararg a: String) = ScenarioEvaluator.evaluate(ScenarioReader.read(spec(*a)), session)

    @Test
    fun `counts and ranges are checked and reported with the actual value`() {
        val r = run(
            """{"type":"samples","min":5}""",
            """{"type":"running_samples","min":3,"max":5}""",
            """{"type":"trace_events","category":"NETWORK","min":1,"max":2}""",
            """{"type":"trace_events","min":4}""",
            """{"type":"trace_failures","max":0}""",
            """{"type":"logcat_errors","max":1}""",
        )
        assertEquals(listOf(true, true, true, false, false, true), r.results.map { it.passed })
        assertEquals(listOf("6", "5", "2", "3", "1", "1"), r.results.map { it.actual })
        assertFalse(r.passed)
    }

    @Test
    fun `evidence that does not exist fails instead of counting as zero`() {
        val r = run("""{"type":"ui_events","max":0}""", """{"type":"coverage","source":"PROFILE","status":"IMPORTED"}""")
        assertFalse(r.results[0].passed)
        assertTrue(r.results[0].actual.startsWith("unavailable"))
        assertFalse(r.results[1].passed)
        assertEquals("UNAVAILABLE", r.results[1].actual)
        val noTrace = ScenarioEvaluator.evaluate(ScenarioReader.read(spec("""{"type":"trace_failures","max":0}""")), session.copy(traceReport = null))
        assertFalse(noTrace.passed)
    }

    @Test
    fun `coverage assertions compare the status`() {
        val r = run("""{"type":"coverage","source":"TRACE","status":"IMPORTED"}""", """{"type":"coverage","source":"LOGCAT","status":"COLLECTED"}""")
        assertTrue(r.passed)
    }

    @Test
    fun `a scenario passes only when every assertion passes`() {
        assertTrue(run("""{"type":"samples","min":1}""", """{"type":"samples","max":10}""").passed)
        assertFalse(run("""{"type":"samples","min":1}""", """{"type":"samples","max":1}""").passed)
    }

    @Test
    fun `malformed scenario documents are refused`() {
        listOf(
            "not json".toByteArray(), "[]".toByteArray(),
            spec("""{"type":"samples","min":1}""", format = "other"),
            spec(),
            spec("""{"type":"samples"}"""),
            spec("""{"type":"samples","min":"1"}"""),
            spec("""{"type":"samples","min":5,"max":1}"""),
            spec("""{"type":"samples","min":-1}"""),
            spec("""{"type":"samples","min":1,"extra":1}"""),
            spec("""{"type":"trace_events","category":"NOPE","min":1}"""),
            spec("""{"type":"coverage","source":"NOPE","status":"IMPORTED"}"""),
            spec("""{"type":"coverage","source":"TRACE","status":"MAYBE"}"""),
            spec("""{"type":"exec","min":1}"""),
        ).forEachIndexed { i, doc -> assertThrows("document $i", IllegalArgumentException::class.java) { ScenarioReader.read(doc) } }
        assertThrows(IllegalArgumentException::class.java) { ScenarioReader.readBounded(ByteArray(ScenarioReader.MAX_BYTES + 1).inputStream()) }
    }

    @Test
    fun `an attached scenario is evaluated into the export`() {
        val with = session.copy(scenario = ScenarioReader.read(spec("""{"type":"samples","min":1}""")))
        val doc = DiagnosticExport.toJson(with)
        assertTrue(doc["scenarioResult"].asJsonObject["passed"].asBoolean)
        assertEquals("smoke", doc["scenarioResult"].asJsonObject["scenarioId"].asString)
        assertFalse(DiagnosticExport.toJson(session).has("scenarioResult"))
    }
}
