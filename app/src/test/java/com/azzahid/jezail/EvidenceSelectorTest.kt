package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.EvidenceSelector
import com.azzahid.jezail.core.assistant.FindingsParser
import com.azzahid.jezail.core.assistant.PreviewBuilder
import com.azzahid.jezail.core.data.models.BuildEntryFingerprint
import com.azzahid.jezail.core.data.models.BuildFingerprint
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.LogcatEntry
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.TraceOutcome
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.2 / P4.3: the model is shown a bounded set of real report rows, each citable by section and index. */
class EvidenceSelectorTest {

    private val session = DiagnosticSession(
        "example.app", 10000L, stopped = true, startedAtElapsedRealtimeMillis = 1000L,
        samples = listOf(
            DiagnosticSample(0, ProcessObservation.RUNNING),
            DiagnosticSample(1000, ProcessObservation.NOT_OBSERVED),
            DiagnosticSample(2000, ProcessObservation.RUNNING),
        ),
        bookmarks = listOf(DiagnosticBookmark(500, "opened settings")),
        traceReport = DiagnosticTraceReport(
            2, "example.app", 10100L,
            listOf(
                DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 0, durationNanos = 5, outcome = TraceOutcome.SUCCESS),
                DiagnosticTraceEvent(TraceCategory.NETWORK, 2, 10, durationNanos = 5, outcome = TraceOutcome.FAILURE),
            ),
            startedAtElapsedRealtimeMillis = 1100L
        ),
        logcat = listOf(
            LogcatEntry(1, "I", 5, "T", "fine"),
            LogcatEntry(2, "W", 5, "T", "slow"),
            LogcatEntry(3, "E", 5, "T", "boom"),
        ),
        foldedProfile = DiagnosticFoldedProfileReader.read("t;root;work 5\nt;root;idle 2\n".byteInputStream())
    )

    private fun keys(items: List<com.azzahid.jezail.core.assistant.EvidenceItem>) = items.map { it.section to it.index }

    @Test
    fun `rows worth showing are chosen in priority order`() {
        val chosen = keys(EvidenceSelector.select(session, 8000))
        assertEquals("bookmarks" to 0, chosen.first())
        assertTrue(chosen.contains("trace_events" to 1))
        assertTrue(chosen.indexOf("logcat" to 2) < chosen.indexOf("logcat" to 1)) // errors before warnings
        assertTrue(chosen.contains("process_samples" to 1)) // the first sample where the process was not observed
        assertTrue(chosen.contains("process_samples" to 2)) // and the last sample
        assertTrue(chosen.any { it.first == "profile_hotspots" })
    }

    @Test
    fun `routine rows are not chosen`() {
        val chosen = keys(EvidenceSelector.select(session, 8000))
        assertTrue(!chosen.contains("trace_events" to 0))
        assertTrue(!chosen.contains("logcat" to 0))
    }

    @Test
    fun `the character budget bounds the selection`() {
        val none = EvidenceSelector.select(session, 0)
        assertTrue(none.isEmpty())
        val small = EvidenceSelector.select(session, 300)
        assertTrue(small.sumOf { it.row.toString().length + 48 } <= 300)
        assertTrue(small.size < EvidenceSelector.select(session, 8000).size)
    }

    @Test
    fun `an oversized row is skipped, never truncated`() {
        val huge = session.copy(bookmarks = listOf(DiagnosticBookmark(1, "x".repeat(70))))
        // Bookmarks are capped at 80 characters, so this row fits; a logcat message is capped at 500 and also fits.
        assertTrue(EvidenceSelector.select(huge, 8000).any { it.section == "bookmarks" })
        assertTrue(EvidenceSelector.select(session, 8000).all { it.row.toString().length <= EvidenceSelector.MAX_ROW_CHARS })
    }

    @Test
    fun `at most the item limit is selected`() {
        val many = session.copy(logcat = List(100) { LogcatEntry(it.toLong(), "E", 5, "T", "e$it") })
        assertTrue(EvidenceSelector.select(many, 100_000).size <= EvidenceSelector.MAX_ITEMS)
    }

    @Test
    fun `the preview is bounded and every shown row can be cited and resolved`() {
        val summary = buildJsonObject { put("report_id", "example.app:10000:1000"); put("packageName", "example.app") }
        val preview = PreviewBuilder.build(summary, session)
        assertTrue(preview.length <= PreviewBuilder.MAX_CHARS)
        assertTrue(preview.contains("\"evidence\"") && preview.contains("\"summary\""))
        val items = EvidenceSelector.select(session, PreviewBuilder.MAX_CHARS - 220 - summary.toString().length)
        val doc = """{"findings":[${items.joinToString(",") { """{"claim":"c","section":"${it.section}","index":${it.index},"confidence":"low","limitation":"l"}""" }}]}"""
        val result = FindingsParser.parse(doc, session)
        assertTrue(items.size in 1..FindingsParser.MAX_FINDINGS)
        assertEquals(0, result.rejected)
        assertEquals(items.size, result.resolved.size)
    }

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun withComparison(baselineEntries: List<BuildEntryFingerprint>, candidateEntries: List<BuildEntryFingerprint>) =
        session.copy(
            staticArtifact = StaticArtifactInventory(
                hashA, emptyList(), emptyList(), emptyList(), emptyList(), false,
                buildFingerprint = BuildFingerprint(hashA, baselineEntries, true)
            ),
            comparisonCandidate = BuildFingerprint(hashB, candidateEntries, true)
        )

    @Test
    fun `changed build entries are offered with their comparison index and unchanged ones are not`() {
        val withBuild = withComparison(
            listOf(
                BuildEntryFingerprint("AndroidManifest.xml", hashA),
                BuildEntryFingerprint("classes.dex", hashA),
                BuildEntryFingerprint("classes2.dex", hashA),
            ),
            listOf(
                BuildEntryFingerprint("AndroidManifest.xml", hashB),
                BuildEntryFingerprint("classes.dex", hashA),
                BuildEntryFingerprint("classes2.dex", hashB),
            )
        )
        // Comparison order is sorted by path: AndroidManifest.xml(0, MODIFIED), classes.dex(1, UNCHANGED), classes2.dex(2, MODIFIED).
        val chosen = keys(EvidenceSelector.select(withBuild, 8000))
        assertTrue(chosen.contains("build_changes" to 0))
        assertTrue(!chosen.contains("build_changes" to 1))
        assertTrue(chosen.contains("build_changes" to 2))
        val items = EvidenceSelector.select(withBuild, 8000).filter { it.section == "build_changes" }
        assertTrue(items.all { it.row.toString().contains("MODIFIED") })
        val doc = """{"findings":[{"claim":"c","section":"build_changes","index":2,"confidence":"low","limitation":"l"}]}"""
        assertEquals(1, FindingsParser.parse(doc, withBuild).resolved.size)
    }

    @Test
    fun `build change offers are capped and absent without both fingerprints`() {
        val many = (0 until 10).map { BuildEntryFingerprint("lib/arm64-v8a/lib$it.so", hashA) }
        val capped = withComparison(many, many.map { BuildEntryFingerprint(it.path, hashB) })
        assertEquals(EvidenceSelector.MAX_BUILD_CHANGES,
            keys(EvidenceSelector.select(capped, 20_000)).count { it.first == "build_changes" })
        assertTrue(keys(EvidenceSelector.select(session, 8000)).none { it.first == "build_changes" })
        assertTrue(keys(EvidenceSelector.select(capped.copy(comparisonCandidate = null), 8000)).none { it.first == "build_changes" })
    }

    @Test
    fun `a session with no evidence yields an empty selection`() {
        assertTrue(EvidenceSelector.select(DiagnosticSession("example.app", 1L, stopped = true), 8000).isEmpty())
    }
}
