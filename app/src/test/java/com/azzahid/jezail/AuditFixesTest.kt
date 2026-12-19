package com.azzahid.jezail

import com.azzahid.jezail.core.api.isAuditedOperation
import com.azzahid.jezail.core.api.routes.isSingleSelect
import com.azzahid.jezail.core.data.TextRedactor
import com.azzahid.jezail.core.data.models.CallCollector
import com.azzahid.jezail.core.data.models.CallKind
import com.azzahid.jezail.core.data.models.CaptureLine
import com.azzahid.jezail.core.data.models.CaptureLineParser
import com.azzahid.jezail.core.update.AppVersion
import com.azzahid.jezail.features.managers.XapkPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixes that came out of the audits: each input here was a way in before. */
class AuditFixesTest {
    // ---- XAPK expansion paths (a root copy of text from inside an untrusted archive) ----------------------------------------------

    @Test fun `an expansion goes only into the package's own obb or data folder`() {
        val pkg = "com.example.game"
        assertTrue(XapkPaths.isAllowedInstallPath("/sdcard/Android/obb/$pkg/main.1.com.example.game.obb", pkg))
        assertTrue(XapkPaths.isAllowedInstallPath("/storage/emulated/0/Android/data/$pkg/files.bin", pkg))
        for (bad in listOf(
            "/x'; id > /data/local/tmp/p; '", "/data/adb/modules/evil/service.sh", "/sdcard/Android/obb/other.pkg/a.obb",
            "/sdcard/Android/obb/$pkg/../../../../data/x", "/sdcard/Android/obb/$pkg/sub/dir.obb", "/sdcard/Android/obb/$pkg/a b.obb",
            "/sdcard/Android/obb/$pkg/", "/sdcard/Android/obb/$pkg/..", "", "relative/path.obb",
        )) assertFalse(bad, XapkPaths.isAllowedInstallPath(bad, pkg))
        assertFalse(XapkPaths.isAllowedInstallPath("/sdcard/Android/obb/x'y/a.obb", "x'y"))
    }

    // ---- redaction ------------------------------------------------------------------------------------------------------------

    private val r = TextRedactor()

    @Test fun `credentials with a prefix before the key word are redacted`() {
        for (s in listOf("access_token=abc123", "{\"access_token\":\"abc123\"}", "client_secret=xyz", "refresh_token=abcd", "user_password=hunter2", "X-Api-Key: k123")) {
            val out = r.redact(s)
            assertFalse("$s -> $out", out.contains("abc123") || out.contains("xyz") || out.contains("abcd") || out.contains("hunter2") || out.contains("k123"))
        }
    }

    @Test fun `authorization and cookie headers lose their credentials as well as their scheme`() {
        assertFalse(r.redact("Authorization: Basic dXNlcjpwYXNz").contains("dXNlcjpwYXNz"))
        val cookie = r.redact("Cookie: sid=abc; csrf=def")
        assertFalse(cookie, cookie.contains("abc") || cookie.contains("csrf=def"))
        assertFalse(r.redact("Set-Cookie: session=zzz; Path=/").contains("zzz"))
    }

    @Test fun `credentials in a url and a query string are redacted`() {
        assertFalse(r.redact("https://user:s3cret@example.com/x").contains("s3cret"))
        assertFalse(r.redact("https://x.test/a?access_token=tok99&b=1").contains("tok99"))
    }

    @Test fun `ordinary text is left alone`() {
        assertEquals("connect 10.0.0.2:443 (connect)", r.redact("connect 10.0.0.2:443 (connect)"))
        assertEquals("GET https://x.test/index.html", r.redact("GET https://x.test/index.html"))
    }

    @Test fun `a catastrophic operator pattern withholds the text instead of hanging`() {
        val evil = TextRedactor.fromPatterns(listOf("(a+)+\$"))
        val started = System.nanoTime()
        val out = evil.redact("a".repeat(40) + "!")
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", (System.nanoTime() - started) < 5_000_000_000L)
        assertTrue(out, out.startsWith(TextRedactor.REDACTED))
    }

    // ---- the read-only query ------------------------------------------------------------------------------------------------

    @Test fun `only a single select statement is read-only`() {
        assertTrue(isSingleSelect("SELECT * FROM t"))
        assertTrue(isSingleSelect("  select 1"))
        for (bad in listOf("SELECT 1; DROP TABLE t", "SELECT 1\n.shell id", "SELECT 1\r\n.read x", "DROP TABLE t", "")) assertFalse(bad, isSingleSelect(bad))
    }

    // ---- the audit trail --------------------------------------------------------------------------------------------------

    @Test fun `reads of files and another app's data are audited like writes`() {
        assertTrue(isAuditedOperation("GET", "/api/files/read"))
        assertTrue(isAuditedOperation("GET", "/api/appdata/com.x/databases/a.db/query"))
        assertFalse(isAuditedOperation("GET", "/api/status"))
        assertFalse(isAuditedOperation("GET", "/not-api/files"))
    }

    // ---- call collection --------------------------------------------------------------------------------------------------------

    @Test fun `a script event with many fields is cut to the saved limit`() {
        val many = (1..30).joinToString(",") { "\"f$it\":\"v\"" }
        val line = CaptureLineParser.parse("""RIFLING:{"k":"net","t":5,$many}""") as CaptureLine.Call
        assertEquals(CaptureLineParser.MAX_FIELDS, line.fields.size)
    }

    @Test fun `a clock step backwards never makes call times go backwards`() {
        val c = CallCollector(1000)
        c.accept(CaptureLine.Call(2000, CallKind.NET, mapOf("addr" to "a")))
        c.accept(CaptureLine.Call(1500, CallKind.NET, mapOf("addr" to "b")))
        assertEquals(listOf(1000L, 1000L), c.entries().map { it.elapsedMillis })
    }

    // ---- versions ---------------------------------------------------------------------------------------------------------------

    @Test fun `a pre-release comes before its release`() {
        val beta = AppVersion.parse("2.3.0-beta")!!
        val final = AppVersion.parse("2.3.0")!!
        assertTrue(final > beta)
        assertTrue(AppVersion.parse("2.3.1")!! > final)
        assertTrue(AppVersion.parse("2.3.0-beta")!! < AppVersion.parse("2.3.0.1")!!)
    }
}
