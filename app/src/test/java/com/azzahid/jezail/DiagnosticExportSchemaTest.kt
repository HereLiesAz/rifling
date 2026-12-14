package com.azzahid.jezail

import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.CapabilityInputs
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticCapabilities
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticProcess
import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.LogcatEntry
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.TraceCategory
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the shape of the exported document. Adding fields is allowed (a reader ignores unknown keys); removing or
 * renaming one is a breaking change and must be a deliberate edit of this list together with a documented migration.
 */
class DiagnosticExportSchemaTest {

    private val session = DiagnosticSession(
        "example.app", 10000L, stopped = true, sessionId = "11111111-2222-3333-4444-555555555555",
        startedAtElapsedRealtimeMillis = 1000L,
        samples = listOf(
            DiagnosticSample(
                0, ProcessObservation.RUNNING,
                processSnapshot = DiagnosticProcessSnapshot(listOf(DiagnosticProcess(10, "example.app", 2048, 4, "0:01.00")), 1)
            )
        ),
        uiEvents = listOf(DiagnosticUiEvent(5, DiagnosticUiKind.CLICK)),
        traceReport = DiagnosticTraceReport(
            2, "example.app", 10100L, listOf(DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 0, durationNanos = 5)),
            startedAtElapsedRealtimeMillis = 1100L
        ),
        foldedProfile = DiagnosticFoldedProfileReader.read("t;root;work 5\n".byteInputStream()),
        logcat = listOf(LogcatEntry(3, "I", 10, "Tag", "hello")),
        capabilities = DiagnosticCapabilities.resolve(
            CapabilityInputs(34, listOf("arm64-v8a"), DiagnosticBuildKind.DEBUGGABLE, true, true, true)
        ),
        targetBuildKind = DiagnosticBuildKind.DEBUGGABLE
    )

    @Test
    fun `the export keeps every documented top-level key`() {
        val r = DiagnosticRedaction.apply(session, TextRedactor())
        val doc = DiagnosticExport.toJson(r.session, redaction = r.report)
        val expected = setOf(
            // the session itself
            "packageName", "startedAtEpochMillis", "samples", "stopped", "traceReport", "startedAtElapsedRealtimeMillis",
            "uiEvents", "foldedProfile", "targetBuildKind", "sessionId", "capabilities", "logcat",
            // derived sections
            "symbolAnalysis", "foldedProfileHotspots", "flameGraph", "memoryTrend", "timeline", "coverage", "redaction"
        )
        val missing = expected - doc.keySet()
        assertTrue("export lost keys: $missing", missing.isEmpty())
    }

    @Test
    fun `coverage lists every evidence source in a fixed order`() {
        val doc = DiagnosticExport.toJson(session)
        val sources = doc["coverage"].asJsonArray.map { it.asJsonObject["source"].asString }
        assertEquals(EvidenceSource.values().map { it.name }, sources)
    }

    @Test
    fun `sample, ui event, trace and log rows keep their field names`() {
        val redacted = DiagnosticRedaction.apply(session, TextRedactor())
        val doc = DiagnosticExport.toJson(redacted.session, redaction = redacted.report)
        assertTrue(doc["samples"].asJsonArray[0].asJsonObject.keySet().containsAll(setOf("elapsedMillis", "observation", "processSnapshot")))
        assertTrue(doc["uiEvents"].asJsonArray[0].asJsonObject.keySet().containsAll(setOf("elapsedMillis", "kind")))
        assertTrue(doc["traceReport"].asJsonObject["events"].asJsonArray[0].asJsonObject.keySet().containsAll(setOf("category", "siteId", "elapsedNanos")))
        assertTrue(doc["logcat"].asJsonArray[0].asJsonObject.keySet().containsAll(setOf("elapsedMillis", "priority", "pid", "tag", "message")))
        assertTrue(doc["timeline"].asJsonObject.keySet().containsAll(setOf("entries", "unalignedTraceEvents")))
        assertTrue(doc["redaction"].asJsonObject.keySet().containsAll(setOf("policy", "customPatterns", "replacements")))
    }

    @Test
    fun `an unredacted export carries no redaction marker, and the document parses back to the session`() {
        val doc = DiagnosticExport.toJson(session)
        assertTrue(!doc.has("redaction"))
        assertEquals(session, Gson().fromJson(doc, DiagnosticSession::class.java))
    }
}
