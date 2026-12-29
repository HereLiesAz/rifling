package com.azzahid.jezail

import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticProcess
import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticRedactionPolicy
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.DiagnosticStack
import com.azzahid.jezail.core.data.models.DiagnosticStackFrame
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.core.data.models.StaticNameMapping
import com.azzahid.jezail.core.data.models.StaticNameCandidate
import com.azzahid.jezail.core.data.models.MappingMethodLine
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProcessObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.6: free-form text is redacted before persistence and export, and the export says so. */
class DiagnosticRedactionTest {

    private val r = TextRedactor.REDACTED

    @Test
    fun `built-in detectors replace common sensitive shapes`() {
        val t = TextRedactor()
        // The bearer value goes first, then the sensitive key takes the whole pair with it.
        assertEquals(r, t.redact("Authorization: Bearer abc.def-123"))
        assertEquals("sent $r ok", t.redact("sent Bearer abc.def-123 ok"))
        assertEquals("x $r y", t.redact("x eyJhbGciOi.eyJzdWIiOiIx.sig_nature y"))
        assertEquals("login $r ok", t.redact("login password=hunter2 ok"))
        assertEquals("login $r ok", t.redact("login api_key: abcdef ok"))
        assertEquals("mail $r now", t.redact("mail someone@example.com now"))
    }

    @Test
    fun `symbol mode keeps long mangled symbols and free text mode redacts opaque blobs`() {
        val mangled = "_ZNSt3__112basic_stringIcNS_11char_traitsIcEENS_9allocatorIcEEE6appendEPKc"
        assertTrue(mangled.length >= 40)
        assertEquals(mangled, TextRedactor().redact(mangled, TextRedactor.Mode.SYMBOL))
        assertEquals(r, TextRedactor().redact(mangled, TextRedactor.Mode.FREE_TEXT))
    }

    @Test
    fun `namespaced symbols are not mistaken for key-value pairs`() {
        val t = TextRedactor()
        listOf("Auth::check", "Foo::token", "com.example.Auth.token(java.lang.String)").forEach {
            assertEquals(it, t.redact(it, TextRedactor.Mode.SYMBOL))
        }
    }

    @Test
    fun `custom patterns apply in both modes and bad ones are skipped`() {
        val t = TextRedactor.fromPatterns(listOf("""order-\d+""", "(", "", "x".repeat(TextRedactor.MAX_PATTERN_LENGTH + 1)))
        assertEquals(1, t.customPatternCount)
        assertEquals("id $r", t.redact("id order-4412", TextRedactor.Mode.SYMBOL))
        assertEquals("id $r", t.redact("id order-4412", TextRedactor.Mode.FREE_TEXT))
    }

    @Test
    fun `replacements are counted`() {
        val t = TextRedactor()
        t.redact("a@b.co and c@d.io")
        assertEquals(2, t.replacements)
        t.resetCount()
        assertEquals(0, t.replacements)
    }

    private fun session() = DiagnosticSession(
        "example.app", 1L, stopped = true,
        samples = listOf(
            DiagnosticSample(
                0, ProcessObservation.RUNNING,
                processSnapshot = DiagnosticProcessSnapshot(
                    listOf(DiagnosticProcess(10, "example.app:user@example.com", null, null, null)), 1
                )
            ),
            DiagnosticSample(
                1000, ProcessObservation.RUNNING,
                processSnapshot = DiagnosticProcessSnapshot(
                    listOf(DiagnosticProcess(10, "example.app:user@example.com", null, null, null)), 1
                )
            )
        ),
        foldedProfile = DiagnosticFoldedProfileReader.read(
            "thread;root;one@example.com 5\nthread;root;two@example.org 3\nthread;root;plain 2\n".byteInputStream()
        )
    )

    @Test
    fun `process names are redacted and the input session is untouched`() {
        val original = session()
        val result = DiagnosticRedaction.apply(original, TextRedactor())
        val names = result.session.samples.flatMap { it.processSnapshot!!.processes.map { p -> p.name } }
        assertEquals(listOf("example.app:$r", "example.app:$r"), names)
        assertEquals("example.app:user@example.com", original.samples[0].processSnapshot!!.processes[0].name)
    }

    @Test
    fun `profile stacks that become identical are merged and the profile still validates`() {
        val result = DiagnosticRedaction.apply(session(), TextRedactor())
        val profile = result.session.foldedProfile!!
        profile.validate()
        assertEquals(10L, profile.totalWeight)
        assertEquals(listOf(listOf("root", r), listOf("root", "plain")), profile.stacks.map { it.frames })
        assertEquals(listOf(8L, 2L), profile.stacks.map { it.weight })
    }

    @Test
    fun `the report states the policy and counts`() {
        val result = DiagnosticRedaction.apply(session(), TextRedactor.fromPatterns(listOf("plain")))
        assertEquals(TextRedactor.POLICY_ID, result.report.policy)
        assertEquals(1, result.report.customPatterns)
        assertTrue(result.report.replacements >= 3)
    }

    @Test
    fun `export of a redacted session declares the redaction and contains no original text`() {
        val result = DiagnosticRedaction.apply(session(), TextRedactor())
        val text = DiagnosticExport.toJson(result.session, redaction = result.report).toString()
        assertTrue(text.contains("\"redaction\""))
        assertTrue(text.contains(TextRedactor.POLICY_ID))
        assertFalse(text, text.contains("example.com"))
        assertFalse(text, text.contains("example.org"))
    }

    @Test
    fun `optional field policies redact trace and mapping symbols and declare the loss`() {
        val trace = DiagnosticTraceReport(
            schemaVersion = 5,
            packageName = "example.app",
            startedAtEpochMillis = 100,
            events = listOf(DiagnosticTraceEvent(
                category = TraceCategory.JAVA_KOTLIN,
                siteId = 7,
                elapsedNanos = 10,
                symbolName = "com.example.Secret.method",
                entryStack = DiagnosticStack(listOf(DiagnosticStackFrame(symbol = "com.example.Secret.method")), false),
            )),
        )
        val mapping = StaticNameMapping(
            sha256 = "a".repeat(64),
            candidates = listOf(StaticNameCandidate("a.b", "com.example.Secret")),
            truncated = false,
            methodLines = listOf(MappingMethodLine("a", "b", "com.example.Secret", "method")),
        )
        val original = session().copy(traceReport = trace, staticMapping = mapping)
        val result = DiagnosticRedaction.apply(
            original,
            TextRedactor.fromPatterns(listOf("Secret")),
            DiagnosticRedactionPolicy(traceSymbols = true, staticMappingSymbols = true),
        )
        val redactedTrace = requireNotNull(result.session.traceReport)
        val redactedMapping = requireNotNull(result.session.staticMapping)
        assertTrue(redactedTrace.symbolsRedacted)
        assertTrue(redactedMapping.symbolsRedacted)
        assertEquals("com.example.$r.method", redactedTrace.events.single().symbolName)
        assertEquals("com.example.$r.method", redactedTrace.events.single().entryStack!!.frames.single().symbol)
        assertEquals("com.example.$r", redactedMapping.candidates.single().original)
        assertEquals("com.example.$r", redactedMapping.methodLines!!.single().originalClass)
        assertFalse(requireNotNull(original.traceReport).symbolsRedacted)
        assertFalse(requireNotNull(original.staticMapping).symbolsRedacted)
        assertTrue(result.report.traceSymbolsRedacted)
        assertTrue(result.report.staticMappingSymbolsRedacted)
    }

    @Test
    fun `a session with nothing to redact is unchanged`() {
        val plain = DiagnosticSession("example.app", 1L, stopped = true)
        val result = DiagnosticRedaction.apply(plain, TextRedactor())
        assertEquals(plain, result.session)
        assertEquals(0, result.report.replacements)
    }
}
