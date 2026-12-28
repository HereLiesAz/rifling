package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.CoverageDifference
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticSessionComparison
import com.azzahid.jezail.core.data.models.DiagnosticSiteKey
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.EvidenceStatus
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.Tolerance
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.4 / P5.3: two sessions are compared with explicit tolerances, and coverage differences come first. */
class DiagnosticSessionComparisonTest {

    private fun samples(n: Int) = List(n) { DiagnosticSample(it * 1000L, ProcessObservation.RUNNING) }

    private fun trace(failures: Int, total: Int) = DiagnosticTraceReport(
        2, "example.app", 10100L,
        List(total) { i ->
            DiagnosticTraceEvent(
                TraceCategory.JAVA_KOTLIN, 1, i * 1_000_000L,
                outcome = if (i < failures) TraceOutcome.FAILURE else TraceOutcome.SUCCESS, durationNanos = 10
            )
        },
        startedAtElapsedRealtimeMillis = 1100L
    )

    private fun session(
        id: String, samples: Int = 10, ui: Int? = null, trace: DiagnosticTraceReport? = null, pkg: String = "example.app",
    ) = DiagnosticSession(
        pkg, 10000L, samples = samples(samples), stopped = true, sessionId = id, traceReport = trace,
        startedAtElapsedRealtimeMillis = 1000L, uiEvents = ui?.let { n -> List(n) { DiagnosticUiEvent(it * 10L, DiagnosticUiKind.CLICK) } }
    )

    private fun metric(c: com.azzahid.jezail.core.data.models.SessionComparison, name: String) = c.metrics.single { it.name == name }

    @Test
    fun `identical sessions show no deltas`() {
        val s = session("a", trace = trace(1, 5))
        val c = DiagnosticSessionComparison.compare(s, s.copy(sessionId = "b"))
        assertTrue(c.samePackage)
        assertTrue(c.coverageDifferences.isEmpty())
        assertTrue(c.siteDeltas.isEmpty())
        assertTrue(c.metrics.filter { it.delta != null }.all { it.delta == 0L && it.withinTolerance == true })
        assertEquals("a", c.baselineSessionId)
        assertEquals("b", c.candidateSessionId)
    }

    @Test
    fun `a metric within tolerance passes and one outside is flagged`() {
        val c = DiagnosticSessionComparison.compare(session("a", samples = 100), session("b", samples = 105), Tolerance(relative = 0.10))
        assertEquals(5L, metric(c, "process samples").delta)
        assertEquals(true, metric(c, "process samples").withinTolerance)
        val d = DiagnosticSessionComparison.compare(session("a", samples = 100), session("b", samples = 130), Tolerance(relative = 0.10))
        assertEquals(false, metric(d, "process samples").withinTolerance)
    }

    @Test
    fun `an absolute allowance can cover small baselines`() {
        val c = DiagnosticSessionComparison.compare(session("a", samples = 2), session("b", samples = 4), Tolerance(relative = 0.0, absolute = 2))
        assertEquals(true, metric(c, "process samples").withinTolerance)
        val strict = DiagnosticSessionComparison.compare(session("a", samples = 2), session("b", samples = 4), Tolerance(relative = 0.0, absolute = 1))
        assertEquals(false, metric(strict, "process samples").withinTolerance)
    }

    @Test
    fun `a source one side never collected has no delta, and the coverage difference is reported`() {
        val c = DiagnosticSessionComparison.compare(session("a", ui = 3), session("b", ui = null))
        val ui = metric(c, "ui events")
        assertEquals(3L, ui.baseline)
        assertNull(ui.candidate)
        assertNull(ui.delta)
        assertNull(ui.withinTolerance)
        assertTrue(c.coverageDifferences.contains(CoverageDifference(EvidenceSource.UI_EVENTS, EvidenceStatus.COLLECTED, EvidenceStatus.UNAVAILABLE)))
        assertTrue(c.notes.any { it.contains("coverage differs") })
    }

    @Test
    fun `trace failures and per-site counts are compared`() {
        val c = DiagnosticSessionComparison.compare(session("a", trace = trace(1, 10)), session("b", trace = trace(4, 12)))
        assertEquals(3L, metric(c, "trace failures").delta)
        val site = c.siteDeltas.single()
        assertEquals(DiagnosticSiteKey(TraceCategory.JAVA_KOTLIN, 1), site.site)
        assertEquals(10, site.baselineOccurrences)
        assertEquals(12, site.candidateOccurrences)
        assertEquals(1, site.baselineFailures)
        assertEquals(4, site.candidateFailures)
    }

    @Test
    fun `different packages are flagged as not comparable`() {
        val c = DiagnosticSessionComparison.compare(session("a"), session("b", pkg = "other.app"))
        assertFalse(c.samePackage)
        assertTrue(c.notes.any { it.contains("not comparable") })
        assertTrue(c.metrics.all { it.delta == null && it.withinTolerance == null })
        assertTrue(c.siteDeltas.isEmpty())
        assertTrue(c.hotspotShareDeltas.isEmpty())
    }

    @Test
    fun `hotspot shares are compared as fractions of each profile's total`() {
        val a = session("a").copy(foldedProfile = DiagnosticFoldedProfileReader.read("t;x 50\nt;y 50\n".byteInputStream()))
        val b = session("b").copy(foldedProfile = DiagnosticFoldedProfileReader.read("t;x 150\nt;y 50\n".byteInputStream()))
        val c = DiagnosticSessionComparison.compare(a, b)
        val x = c.hotspotShareDeltas.single { it.label == "x" }
        assertEquals(0.5, x.baselineShare!!, 1e-9)
        assertEquals(0.75, x.candidateShare!!, 1e-9)
        assertEquals("x", c.hotspotShareDeltas.first().label) // the largest shift first
    }

    @Test
    fun `profiles from different sources are not compared`() {
        val simpleperf = DiagnosticFoldedProfileReader.read("t;x 5\n".byteInputStream())
        val perfetto = DiagnosticFoldedProfileReader.read(
            "\"rifling_stack_hex\",\"sample_count\"\n\"726F6F74\",7\n".byteInputStream()
        )
        val c = DiagnosticSessionComparison.compare(session("a").copy(foldedProfile = simpleperf), session("b").copy(foldedProfile = perfetto))
        assertTrue(c.hotspotShareDeltas.isEmpty())
        assertTrue(c.notes.any { it.contains("different sources") })
    }

    @Test
    fun `negative tolerances are refused`() {
        assertThrows(IllegalArgumentException::class.java) { Tolerance(relative = -0.1) }
        assertThrows(IllegalArgumentException::class.java) { Tolerance(absolute = -1) }
    }

    private fun assertGolden(name: String, comparison: com.azzahid.jezail.core.data.models.SessionComparison) {
        val expected = javaClass.getResourceAsStream("/fixtures/session-comparison-$name.json")
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: error("Missing session comparison golden fixture: $name")
        val gson = com.google.gson.GsonBuilder().serializeNulls().create()
        assertEquals(com.google.gson.JsonParser.parseString(expected), gson.toJsonTree(comparison))
    }

    @Test
    fun `identical session comparison matches the golden JSON contract`() {
        assertGolden(
            "identical",
            DiagnosticSessionComparison.compare(session("golden-baseline"), session("golden-candidate"))
        )
    }

    @Test
    fun `coverage change and unavailable evidence match the golden JSON contract`() {
        assertGolden(
            "coverage-change",
            DiagnosticSessionComparison.compare(session("coverage-baseline", ui = 3), session("coverage-candidate"))
        )
    }

    @Test
    fun `cross-package refusal matches the golden JSON contract`() {
        assertGolden(
            "different-packages",
            DiagnosticSessionComparison.compare(session("package-baseline"), session("package-candidate", pkg = "other.app"))
        )
    }

    @Test
    fun `trace site deltas match the golden JSON contract`() {
        assertGolden(
            "site-deltas",
            DiagnosticSessionComparison.compare(
                session("site-baseline", trace = trace(1, 2)),
                session("site-candidate", trace = trace(2, 3))
            )
        )
    }

    @Test
    fun `hotspot share deltas match the golden JSON contract`() {
        val baseline = session("hotspot-baseline").copy(
            foldedProfile = DiagnosticFoldedProfileReader.read("t;x 50\\nt;y 50\\n".byteInputStream())
        )
        val candidate = session("hotspot-candidate").copy(
            foldedProfile = DiagnosticFoldedProfileReader.read("t;x 150\\nt;y 50\\n".byteInputStream())
        )
        assertGolden("hotspot-shares", DiagnosticSessionComparison.compare(baseline, candidate))
    }

    @Test
    fun `export includes the comparison only when a previous session is supplied`() {
        val now = session("b", samples = 12)
        assertFalse(DiagnosticExport.toJson(now).has("sessionComparison"))
        val doc = DiagnosticExport.toJson(now, previous = session("a", samples = 10))
        assertTrue(doc.has("sessionComparison"))
        assertEquals("a", doc["sessionComparison"].asJsonObject["baselineSessionId"].asString)
    }
}
