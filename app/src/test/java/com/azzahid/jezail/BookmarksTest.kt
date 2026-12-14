package com.azzahid.jezail

import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticRedaction
import com.azzahid.jezail.core.data.models.DiagnosticSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1.4 (bookmarks): bounded, ordered, redacted operator notes on an active recording. */
class BookmarksTest {

    private val s = DiagnosticSession("example.app", 1L)

    @Test
    fun `a bookmark is added to an active session in order`() {
        val one = s.withBookmark(1000, "  login screen ").withBookmark(2500, "crash")
        assertEquals(listOf(DiagnosticBookmark(1000, "login screen"), DiagnosticBookmark(2500, "crash")), one.bookmarks)
        assertNull(s.bookmarks)
    }

    @Test
    fun `invalid, out of order or surplus bookmarks leave the session unchanged`() {
        val base = s.withBookmark(1000, "a")
        assertSame(base, base.withBookmark(2000, ""))
        assertSame(base, base.withBookmark(2000, "   "))
        assertSame(base, base.withBookmark(2000, "x".repeat(DiagnosticBookmark.MAX_LABEL + 1)))
        assertSame(base, base.withBookmark(2000, "bad\nlabel"))
        assertSame(base, base.withBookmark(500, "earlier than the last"))
        var full = s
        repeat(DiagnosticBookmark.MAX_BOOKMARKS) { full = full.withBookmark(it * 10L, "m$it") }
        assertEquals(DiagnosticBookmark.MAX_BOOKMARKS, full.bookmarks!!.size)
        assertSame(full, full.withBookmark(10_000, "one too many"))
    }

    @Test
    fun `a stopped session takes no bookmarks`() {
        val stopped = s.copy(stopped = true)
        assertSame(stopped, stopped.withBookmark(1, "late"))
    }

    @Test
    fun `labels are redacted before saving and exporting`() {
        val marked = s.copy(stopped = true, bookmarks = listOf(DiagnosticBookmark(5, "token=abc123 for user@example.com")))
        val r = DiagnosticRedaction.apply(marked, TextRedactor())
        assertEquals(TextRedactor.REDACTED + " for " + TextRedactor.REDACTED, r.session.bookmarks!!.single().label)
        val text = DiagnosticExport.toJson(r.session, redaction = r.report).toString()
        assertFalse(text, text.contains("abc123"))
        assertTrue(text.contains("\"bookmarks\""))
    }
}
