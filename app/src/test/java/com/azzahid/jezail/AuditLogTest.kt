package com.azzahid.jezail

import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.AuditLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P0.6: the audit log records decisions and never records sensitive values. */
class AuditLogTest {

    private lateinit var dir: File
    private lateinit var file: File

    @Before
    fun setup() {
        dir = Files.createTempDirectory("audit").toFile()
        file = File(dir, "audit.log")
    }

    @After
    fun teardown() {
        Audit.override = null
        dir.deleteRecursively()
    }

    @Test
    fun `records event outcome time and detail as one json line`() {
        val log = AuditLog(file, clock = { 42L })
        log.record("auth.pair", "success", mapOf("peer" to "127.0.0.1"))
        val lines = log.entries()
        assertEquals(1, lines.size)
        assertEquals("""{"t":42,"event":"auth.pair","outcome":"success","peer":"127.0.0.1"}""", lines[0])
    }

    @Test
    fun `sensitive keys never keep their value`() {
        val log = AuditLog(file)
        log.record(
            "auth.pair", "failure",
            mapOf("pin" to "123456", "Token" to "abcdef", "Authorization" to "Bearer x", "cookie" to "c")
        )
        val text = file.readText()
        assertFalse(text, text.contains("123456"))
        assertFalse(text, text.contains("abcdef"))
        assertEquals(4, Regex(Regex.escape(AuditLog.REDACTED)).findAll(text).count())
    }

    @Test
    fun `sensitive-shaped text in ordinary values is redacted`() {
        val log = AuditLog(file)
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        log.record(
            "http.request", "allowed",
            mapOf(
                "path" to "/api/x?token=$uuid",
                "h" to "Bearer $uuid",
                "c" to "jezail_token=$uuid; other=1",
                "id" to uuid,
                "body" to """{"pin":"654321"}"""
            )
        )
        val text = file.readText()
        assertFalse(text, text.contains(uuid))
        assertFalse(text, text.contains("654321"))
    }

    @Test
    fun `control characters cannot forge extra log lines`() {
        val log = AuditLog(file)
        log.record("http.request", "denied", mapOf("path" to "/api/x\n{\"event\":\"forged\"}\r\n"))
        assertEquals(1, log.entries().size)
        assertEquals(1, file.readLines().size)
    }

    @Test
    fun `values are length capped`() {
        val log = AuditLog(file)
        log.record("e", "o", mapOf("k" to "a".repeat(5000)))
        assertTrue(file.length() < 400)
    }

    @Test
    fun `the log is bounded and keeps the newest entries`() {
        val log = AuditLog(file, maxBytes = 2_000)
        repeat(200) { log.record("e", "o", mapOf("n" to it.toString())) }
        assertTrue("size ${file.length()}", file.length() <= 2_000 + 200)
        val last = log.entries().last()
        assertTrue(last, last.contains("\"n\":\"199\""))
        assertFalse(log.entries().any { it.contains("\"n\":\"0\"") })
    }

    @Test
    fun `entry retention is configurable and export is bounded JSONL`() {
        val log = AuditLog(file, clock = { 42L }, maxEntries = 3)
        repeat(5) { log.record("event", "success", mapOf("n" to it.toString())) }
        assertEquals(3, log.entries(100).size)
        assertTrue(log.entries().first().contains("\\\"n\\\":\\\"2\\\""))
        val exported = log.export(2)
        assertEquals(2, exported.lineSequence().count { it.isNotBlank() })
        assertTrue(exported.contains("\\\"n\\\":\\\"4\\\""))
        assertFalse(exported.contains("\\\"n\\\":\\\"1\\\""))
    }

    @Test
    fun `facade writes to the override and never throws without a context`() {
        Audit.record("noop", "ignored") // no app context, no override: must not throw
        val log = AuditLog(file)
        Audit.override = log
        Audit.record("auth.revoke", "success")
        assertEquals(1, log.entries().size)
    }
}
