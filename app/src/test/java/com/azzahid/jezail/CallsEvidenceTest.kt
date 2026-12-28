package com.azzahid.jezail

import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.CallEntry
import com.azzahid.jezail.core.data.models.CallKind
import com.azzahid.jezail.core.data.models.CaptureConfig
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTimeline
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.EvidenceStatus
import com.azzahid.jezail.core.services.RecorderRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Call capture in a session: opt-in, replaced by the capture's view, redacted, on the timeline, in the coverage list and the export. */
class CallsEvidenceTest {
    private fun call(t: Long, summary: String, kind: CallKind = CallKind.NET, detail: Map<String, String> = emptyMap()) = CallEntry(t, kind, summary, detail)

    @Test
    fun `a session that did not opt in never gains calls`() {
        val off = DiagnosticSession("example.app", 1L)
        assertSame(off, off.withCalls(listOf(call(1, "x")), false, 0, emptyList()))
        assertNull(off.calls)
    }

    @Test
    fun `an opted-in session takes the capture's current view and an unchanged view is the same session`() {
        val on = DiagnosticSession("example.app", 1L, calls = emptyList())
        val one = on.withCalls(listOf(call(1, "a")), false, 0, listOf("capture ready, 2 hooks"))
        assertEquals(1, one.calls!!.size)
        assertEquals(listOf("capture ready, 2 hooks"), one.callNotes)
        assertSame(one, one.withCalls(listOf(call(1, "a")), false, 0, listOf("capture ready, 2 hooks")))
        val two = one.withCalls(listOf(call(1, "a"), call(2, "b")), true, 9, listOf("capture ready, 2 hooks"))
        assertEquals(2, two.calls!!.size)
        assertTrue(two.callsTruncated)
        assertEquals(9L, two.callsDropped)
    }

    @Test
    fun `nothing is added after the session stopped`() {
        val stopped = DiagnosticSession("example.app", 1L, calls = emptyList(), stopped = true)
        assertSame(stopped, stopped.withCalls(listOf(call(1, "a")), false, 0, emptyList()))
    }

    @Test
    fun `summaries and detail values are redacted, the kind and the time are not`() {
        val s = DiagnosticSession(
            "example.app", 1L, stopped = true,
            calls = listOf(call(5, "GET https://x.test/?token=abc123 for someone@example.com", CallKind.HTTP, mapOf("url" to "https://x.test/?token=abc123"))),
            callNotes = listOf("no class user@example.com"),
        )
        val out = DiagnosticRedaction.apply(s, TextRedactor()).session
        val c = out.calls!!.single()
        assertEquals(CallKind.HTTP, c.kind)
        assertEquals(5L, c.elapsedMillis)
        assertFalse(c.summary, "abc123" in c.summary || "someone@example.com" in c.summary)
        assertFalse(c.detail.getValue("url"), "abc123" in c.detail.getValue("url"))
        assertFalse(out.callNotes!!.single().contains("user@example.com"))
    }

    @Test
    fun `a redacted export contains no original call text`() {
        val s = DiagnosticSession("example.app", 1L, stopped = true, calls = listOf(call(1, "connect token=secret99 host")))
        val r = DiagnosticRedaction.apply(s, TextRedactor())
        val text = DiagnosticExport.toJson(r.session, redaction = r.report).toString()
        assertFalse(text, text.contains("secret99"))
        assertTrue(text.contains("\"calls\""))
    }

    @Test
    fun `calls join the timeline as collected entries in time order`() {
        val s = DiagnosticSession("example.app", 1L, calls = listOf(call(40, "b", CallKind.DNS), call(10, "a", CallKind.JAVA)))
        val entries = DiagnosticTimeline.build(s).entries
        assertEquals(listOf(10L, 40L), entries.map { it.elapsedMillis })
        assertTrue(entries.all { it.source == EvidenceSource.CALLS && it.status == EvidenceStatus.COLLECTED })
        assertEquals(listOf("JAVA", "DNS"), entries.map { it.kind })
    }

    @Test
    fun `coverage says unavailable until enabled and notes what was dropped`() {
        fun coverage(s: DiagnosticSession) = com.azzahid.jezail.core.data.models.DiagnosticCoverage.of(s).single { it.source == EvidenceSource.CALLS }
        assertEquals(EvidenceStatus.UNAVAILABLE, coverage(DiagnosticSession("a", 1L)).status)
        val on = coverage(DiagnosticSession("a", 1L, calls = listOf(call(1, "x")), callsTruncated = true, callsDropped = 4))
        assertEquals(EvidenceStatus.COLLECTED, on.status)
        assertEquals(1, on.count)
        assertTrue(on.note!!, "truncated" in on.note!! && "4 dropped" in on.note!!)
    }

    @Test
    fun `call capture needs root and a valid configuration before a recording starts`() {
        val config = CaptureConfig()
        assertNull(RecorderRules.captureRefusal(false, false, null, false, true, config))
        assertEquals("Call capture requires root.", RecorderRules.captureRefusal(false, false, null, false, false, config)?.message)
        val bad = RecorderRules.captureRefusal(false, false, null, false, true, CaptureConfig(javaMethods = listOf("a;b")))
        assertTrue(bad!!.message, "not a class" in bad.message)
    }
}
