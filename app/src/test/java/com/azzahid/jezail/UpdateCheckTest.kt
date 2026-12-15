package com.azzahid.jezail

import com.azzahid.jezail.core.update.AppVersion
import com.azzahid.jezail.core.update.UpdateCheck
import com.azzahid.jezail.core.update.UpdateOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The update check's decisions: versions, the release list, what counts as newer, and when a check is due. */
class UpdateCheckTest {
    private fun release(page: String, vararg assets: String, draft: Boolean = false, pre: Boolean = false, body: String = "notes") =
        """{"html_url":"$page","draft":$draft,"prerelease":$pre,"body":${kotlinx.serialization.json.JsonPrimitive(body)},"assets":[${assets.joinToString(",") { """{"name":"$it","size":123}""" }}]}"""

    private val base = "https://github.com/HereLiesAz/rifling/releases/tag"

    private fun list(vararg r: String) = "[" + r.joinToString(",") + "]"

    @Test fun `versions are parsed from their leading dotted number`() {
        assertEquals(listOf(2, 2, 0, 17), AppVersion.parse("2.2.0.17")!!.parts)
        assertEquals(listOf(2, 2, 0, 17), AppVersion.parse(" 2.2.0.17-debug ")!!.parts)
        assertNull(AppVersion.parse("unknown"))
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse(null))
    }

    @Test fun `versions compare part by part with missing parts as zero`() {
        fun v(t: String) = AppVersion.parse(t)!!
        assertTrue(v("2.2.0.17") > v("2.2.0.16"))
        assertTrue(v("2.10.0") > v("2.9.9.9"))
        assertEquals(0, v("2.2").compareTo(v("2.2.0.0")))
        assertTrue(v("3") > v("2.99.99"))
    }

    @Test fun `the newest build is the highest asset version across releases`() {
        val body = list(
            release("$base/2.2.0", "Rifling-2.2.0.17-release.apk"),
            release("$base/2.1.0", "Rifling-2.1.0.16-release.apk"),
            release("$base/2.0.15", "Rifling-2.0.15.15-release.apk", "Rifling-2.0.15.16-release.apk"),
        )
        val releases = UpdateCheck.parse(body)
        assertEquals(4, releases.size)
        assertEquals("2.2.0.17", UpdateCheck.newest(releases)!!.version.toString())
    }

    @Test fun `drafts and pre-releases are ignored`() {
        val body = list(
            release("$base/9.0.0", "Rifling-9.0.0.1-release.apk", draft = true),
            release("$base/8.0.0", "Rifling-8.0.0.1-release.apk", pre = true),
            release("$base/2.2.0", "Rifling-2.2.0.17-release.apk"),
        )
        assertEquals("2.2.0.17", UpdateCheck.newest(UpdateCheck.parse(body))!!.version.toString())
    }

    @Test fun `only this project's own release pages are offered`() {
        val body = list(
            release("https://evil.example/releases/1", "Rifling-9.9.9.9-release.apk"),
            release("https://github.com/someone/else/releases/tag/1", "Rifling-9.9.9.8-release.apk"),
            release("$base/2.2.0", "Rifling-2.2.0.17-release.apk"),
        )
        val releases = UpdateCheck.parse(body)
        assertEquals(listOf("2.2.0.17"), releases.map { it.version.toString() })
        assertTrue(releases.all { it.pageUrl.startsWith(UpdateCheck.TRUSTED_PREFIX) })
    }

    @Test fun `assets that are not release APKs are ignored`() {
        val body = list(release("$base/2.2.0", "Rifling-2.2.0.17-release.apk.sha256", "Rifling-debug.apk", "notes.txt", "Rifling-2.2.0.17-release.apk"))
        assertEquals(1, UpdateCheck.parse(body).size)
    }

    @Test fun `a malformed body gives nothing rather than a guess`() {
        for (bad in listOf("", "not json", "{}", "[1,2,3]", """[{"html_url":5}]""", """[{"html_url":"$base/x","assets":5}]""")) {
            assertEquals(bad, emptyList<Any>(), UpdateCheck.parse(bad))
        }
    }

    @Test fun `an older or equal installed build is told it is current, a newer build is offered`() {
        val releases = UpdateCheck.parse(list(release("$base/2.2.0", "Rifling-2.2.0.17-release.apk")))
        val behind = UpdateCheck.decide("2.2.0.16", releases) as UpdateOutcome.Available
        assertEquals("2.2.0.17", behind.release.version.toString())
        assertEquals("2.2.0.16", behind.installed)
        assertTrue(UpdateCheck.decide("2.2.0.17", releases) is UpdateOutcome.UpToDate)
        assertTrue("a build ahead of the newest is not offered a downgrade", UpdateCheck.decide("2.3.0.1", releases) is UpdateOutcome.UpToDate)
    }

    @Test fun `an unreadable installed version or an empty list is unknown, not an update`() {
        val releases = UpdateCheck.parse(list(release("$base/2.2.0", "Rifling-2.2.0.17-release.apk")))
        assertTrue(UpdateCheck.decide("custom", releases) is UpdateOutcome.Unknown)
        assertTrue(UpdateCheck.decide(null, releases) is UpdateOutcome.Unknown)
        assertTrue(UpdateCheck.decide("2.2.0.16", emptyList()) is UpdateOutcome.Unknown)
    }

    @Test fun `a check is due when never made, after the interval, or when the clock went backwards`() {
        val h = 60L * 60 * 1000
        assertTrue(UpdateCheck.due(0, 1_000 * h))
        assertTrue(UpdateCheck.due(100 * h, 100 * h + 12 * h))
        assertTrue(!UpdateCheck.due(100 * h, 100 * h + 11 * h))
        assertTrue(UpdateCheck.due(100 * h, 50 * h))
    }

    @Test fun `notes are trimmed, tidied and clipped`() {
        assertEquals("a\n\nb", UpdateCheck.clip("  a   \r\n\n\n\n\nb \n"))
        assertEquals("Rifling 2.2.0\n\nLatest build: 2.2.0.17", UpdateCheck.clip("# Rifling 2.2.0\n\nLatest build: **2.2.0.17**"))
        val long = UpdateCheck.clip("x".repeat(5000))
        assertEquals(UpdateCheck.MAX_NOTES, long.length)
        assertTrue(long.endsWith("…"))
        val release = UpdateCheck.parse(list(release("$base/2.2.0", "Rifling-2.2.0.17-release.apk", body = "y".repeat(5000)))).single()
        assertNotNull(release.notes)
        assertEquals(UpdateCheck.MAX_NOTES, release.notes.length)
    }
}
