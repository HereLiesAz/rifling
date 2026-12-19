package com.azzahid.jezail

import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTimeline
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.LogcatCollector
import com.azzahid.jezail.core.data.models.LogcatEntry
import com.azzahid.jezail.core.data.models.LogcatParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.3 (logcat): target-only, bounded, de-duplicated log lines that are redacted before they are saved. */
class LogcatTest {

    private fun line(sec: Long, ms: Int, pid: Int, tid: Int, prio: String, tag: String, msg: String) =
        "%d.%03d %5d %5d %s %s: %s".format(sec, ms, pid, tid, prio, tag, msg)

    @Test
    fun `a threadtime line with the epoch modifier is parsed`() {
        val p = LogcatParser.parse(listOf("1700000000.123  1234  1250 I ActivityManager: Start proc"))
        assertEquals(1, p.size)
        assertEquals(1_700_000_000_123L, p[0].epochMillis)
        assertEquals(1234, p[0].pid)
        assertEquals(1250, p[0].tid)
        assertEquals("I", p[0].priority)
        assertEquals("ActivityManager", p[0].tag)
        assertEquals("Start proc", p[0].message)
    }

    @Test
    fun `headers, buffer markers and malformed lines are skipped`() {
        val parsed = LogcatParser.parse(
            listOf("--------- beginning of main", "", "garbage", "1700000000.123  12  13 X Tag: bad priority", "1700000000.12  12 13 I Tag: short ms")
        )
        assertTrue(parsed.isEmpty())
    }

    @Test
    fun `tag and message are bounded`() {
        val p = LogcatParser.parse(listOf(line(1_700_000_000, 1, 1, 1, "D", "T", "m".repeat(2000))))
        assertEquals(LogcatParser.MAX_MESSAGE, p.single().message.length)
    }

    @Test
    fun `only target pids at or after the session start are kept, with offsets from the start`() {
        val start = 1_700_000_010_000L
        val c = LogcatCollector(start)
        val added = c.accept(
            listOf(
                line(1_700_000_009, 999, 100, 100, "I", "T", "before start"),
                line(1_700_000_010, 250, 100, 100, "I", "T", "mine"),
                line(1_700_000_011, 0, 200, 200, "I", "T", "someone else"),
                line(1_700_000_012, 500, 101, 105, "E", "T", "mine too"),
            ),
            setOf(100, 101)
        )
        assertEquals(listOf(250L, 2500L), added.map { it.elapsedMillis })
        assertEquals(listOf("mine", "mine too"), added.map { it.message })
    }

    @Test
    fun `repeated dumps add each line once, including lines that share a millisecond`() {
        val c = LogcatCollector(1_700_000_000_000L)
        val dump = listOf(
            line(1_700_000_001, 0, 5, 5, "I", "T", "a"),
            line(1_700_000_001, 0, 5, 6, "I", "T", "b"),
            line(1_700_000_002, 0, 5, 5, "I", "T", "c"),
        )
        assertEquals(3, c.accept(dump, setOf(5)).size)
        assertEquals(0, c.accept(dump, setOf(5)).size)
        val later = dump + line(1_700_000_002, 0, 5, 7, "W", "T", "d") + line(1_700_000_003, 0, 5, 5, "I", "T", "e")
        assertEquals(listOf("d", "e"), c.accept(later, setOf(5)).map { it.message })
        assertEquals(listOf("a", "b", "c", "d", "e"), c.entries().map { it.message })
    }

    @Test
    fun `an older line that appears later is not inserted out of order`() {
        val c = LogcatCollector(0)
        c.accept(listOf(line(1_700_000_005, 0, 5, 5, "I", "T", "new")), setOf(5))
        assertEquals(0, c.accept(listOf(line(1_700_000_001, 0, 5, 5, "I", "T", "old")), setOf(5)).size)
    }

    @Test
    fun `the collector is bounded and says so`() {
        val c = LogcatCollector(0, maxEntries = 3)
        val lines = (1..5).map { line(1_700_000_000L + it, 0, 5, 5, "I", "T", "m$it") }
        assertEquals(3, c.accept(lines, setOf(5)).size)
        assertTrue(c.truncated)
        assertEquals(listOf("m1", "m2", "m3"), c.entries().map { it.message })
    }

    @Test
    fun `a session that did not opt in never gains log lines`() {
        val off = DiagnosticSession("example.app", 1L)
        assertSame(off, off.withLogcat(listOf(LogcatEntry(1, "I", 5, "T", "x")), false))
        assertNull(off.logcat)
        val on = off.copy(logcat = emptyList()).withLogcat(listOf(LogcatEntry(1, "I", 5, "T", "x")), true)
        assertEquals(1, on.logcat!!.size)
        assertTrue(on.logcatTruncated)
        // Nothing is appended after the session stopped.
        val stoppedSession = on.copy(stopped = true)
        assertSame(stoppedSession, stoppedSession.withLogcat(listOf(LogcatEntry(2, "I", 5, "T", "y")), false))
    }

    @Test
    fun `message text is redacted with the free-text detectors and tags keep symbols`() {
        val s = DiagnosticSession(
            "example.app", 1L, stopped = true,
            logcat = listOf(
                LogcatEntry(1, "I", 5, "Auth::Client", "login password=hunter2 for someone@example.com"),
                LogcatEntry(2, "D", 5, "Net", "blob " + "A1b2".repeat(12))
            )
        )
        val out = DiagnosticRedaction.apply(s, TextRedactor()).session.logcat!!
        assertEquals("Auth::Client", out[0].tag)
        assertEquals("login ${TextRedactor.REDACTED} for ${TextRedactor.REDACTED}", out[0].message)
        assertFalse(out[1].message.contains("A1b2A1b2"))
    }

    @Test
    fun `redacted export contains no original log text`() {
        val s = DiagnosticSession(
            "example.app", 1L, stopped = true,
            logcat = listOf(LogcatEntry(1, "I", 5, "T", "token=abc123 user@example.com"))
        )
        val r = DiagnosticRedaction.apply(s, TextRedactor())
        val text = DiagnosticExport.toJson(r.session, redaction = r.report).toString()
        assertFalse(text, text.contains("abc123"))
        assertFalse(text, text.contains("user@example.com"))
        assertTrue(text.contains("\"logcat\""))
    }

    @Test
    fun `log lines join the timeline as collected entries`() {
        val s = DiagnosticSession(
            "example.app", 1L, logcat = listOf(LogcatEntry(40, "W", 5, "T", "x"), LogcatEntry(10, "I", 5, "T", "y"))
        )
        val entries = DiagnosticTimeline.build(s).entries
        assertEquals(listOf(10L, 40L), entries.map { it.elapsedMillis })
        assertTrue(entries.all { it.source == EvidenceSource.LOGCAT })
        assertEquals(listOf("I", "W"), entries.map { it.kind })
    }

    @Test
    fun `identical lines in one millisecond are kept, and a repeated dump adds nothing`() {
        val l = line(1700000000, 123, 5, 6, "I", "T", "spam")
        val c = LogcatCollector(1_699_999_000_000L)
        assertEquals(2, c.accept(listOf(l, l), setOf(5)).size)
        assertEquals("the same dump again adds nothing", 0, c.accept(listOf(l, l), setOf(5)).size)
        assertEquals("a third copy in a later dump is new", 1, c.accept(listOf(l, l, l), setOf(5)).size)
    }
}
