package com.azzahid.jezail

import com.azzahid.jezail.ui.model.DeviceRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRowsTest {
    @Test fun flattensNestedMapsWithDottedNames() {
        val rows = DeviceRows.flatten(mapOf("a" to 1, "b" to mapOf("c" to "x", "d" to null)))
        assertEquals(listOf("a" to "1", "b.c" to "x", "b.d" to "—"), rows)
    }

    @Test fun flattensListsWithIndexes() {
        val rows = DeviceRows.flatten(mapOf("abis" to listOf("arm64", "x86"), "mounts" to listOf(mapOf("p" to "/data"))))
        assertEquals(listOf("abis[0]" to "arm64", "abis[1]" to "x86", "mounts[0].p" to "/data"), rows)
    }

    @Test fun processesDropRowsWithoutPidAndSortByMemory() {
        val rows = DeviceRows.processes(
            listOf(
                mapOf("pid" to 1, "user" to "root", "name" to "init", "rss" to 100L),
                mapOf("user" to "x", "name" to "nopid"),
                mapOf("pid" to 7, "user" to "u0_a1", "name" to "app", "rss" to 900L),
                mapOf("pid" to 9, "user" to "root", "name" to "unknown"),
            ),
        )
        assertEquals(listOf(7, 1, 9), rows.map { it.pid })
        assertTrue(rows.none { it.name == "nopid" })
    }
}

class FileRowsTest {
    @Test fun parentWalksUpAndStopsAtRoot() {
        assertEquals("/sdcard", com.azzahid.jezail.ui.model.FileRows.parent("/sdcard/Download"))
        assertEquals("/", com.azzahid.jezail.ui.model.FileRows.parent("/sdcard"))
        assertEquals("/", com.azzahid.jezail.ui.model.FileRows.parent("/"))
        assertEquals("/a", com.azzahid.jezail.ui.model.FileRows.parent("/a/b/"))
    }

    @Test fun childJoinsWithoutDoubleSlash() {
        assertEquals("/x", com.azzahid.jezail.ui.model.FileRows.child("/", "x"))
        assertEquals("/a/b", com.azzahid.jezail.ui.model.FileRows.child("/a/", "b"))
    }

    @Test fun namesCannotEscapeTheFolder() {
        val v = com.azzahid.jezail.ui.model.FileRows::validName
        assertTrue(v("notes.txt"))
        assertTrue(!v("") && !v("..") && !v(".") && !v("a/b") && !v("a\u0000b"))
    }

    @Test fun rowsReadTheBridgeMaps() {
        val r = com.azzahid.jezail.ui.model.FileRows.rows(
            listOf(mapOf("path" to "/d/f", "name" to "f", "isDirectory" to false, "sizeFormatted" to "1 KB", "permissions" to "-rw-r--r--", "owner" to "root", "group" to "root"), mapOf("name" to "x")),
        )
        assertEquals(1, r.size)
        assertEquals("root:root", r[0].owner)
    }
}

class PackageRowsTest {
    private fun row(n: String, p: String, running: Boolean = false) = com.azzahid.jezail.ui.model.PackageRow(p, n, running, true, false)

    @Test fun filterMatchesNameOrPackageAndPutsRunningFirst() {
        val rows = listOf(row("Zed", "a.zed"), row("Alpha", "b.alpha"), row("Beta", "c.beta", running = true))
        assertEquals(listOf("Beta", "Alpha", "Zed"), com.azzahid.jezail.ui.model.PackageRows.filter(rows, "").map { it.name })
        assertEquals(listOf("Alpha"), com.azzahid.jezail.ui.model.PackageRows.filter(rows, "B.ALP").map { it.name })
    }

    @Test fun permissionsListGrantedFirstWithoutDuplicates() {
        val p = com.azzahid.jezail.ui.model.PackageRows.permissions(listOf("b", "a", "c", "a"), listOf("c"))
        assertEquals(listOf("c" to true, "a" to false, "b" to false), p)
    }
}

class CertRowsTest {
    @Test fun rowsSortBySubjectAndKeepParseErrors() {
        val r = com.azzahid.jezail.ui.model.CertRows.rows(
            listOf(mapOf("hash" to "b", "subject" to "CN=Zed"), mapOf("hash" to "a", "file" to "a.0", "error" to "Failed to parse: x")),
        )
        assertEquals(listOf("a", "b"), r.map { it.hash })
        assertEquals("Failed to parse: x", r[0].problem)
    }
}

class IntentFieldsTest {
    @Test fun blankFieldsAreLeftOut() {
        val s = com.azzahid.jezail.ui.model.ControlsUiState(action = " android.intent.action.VIEW ", pkg = "", data = "https://x")
        assertEquals(mapOf("action" to "android.intent.action.VIEW", "data" to "https://x"), com.azzahid.jezail.ui.model.IntentFields.toMap(s))
        assertTrue(com.azzahid.jezail.ui.model.IntentFields.toMap(com.azzahid.jezail.ui.model.ControlsUiState()).isEmpty())
    }
}

class LiveTextTest {
    @Test fun liveLogKeepsOnlyTheNewestLines() {
        var lines = emptyList<String>()
        repeat(com.azzahid.jezail.ui.model.LiveLog.MAX_LINES + 25) { lines = com.azzahid.jezail.ui.model.LiveLog.append(lines, "l$it") }
        assertEquals(com.azzahid.jezail.ui.model.LiveLog.MAX_LINES, lines.size)
        assertEquals("l25", lines.first())
        assertEquals("l${com.azzahid.jezail.ui.model.LiveLog.MAX_LINES + 24}", lines.last())
    }

    @Test fun terminalTextStripsTheMarkerAndReportsTheDirectory() {
        val m = com.azzahid.jezail.ui.model.TerminalText.MARKER
        val (out, cwd) = com.azzahid.jezail.ui.model.TerminalText.append("a\n", "hello\n${m}/data/local${m}\n")
        assertEquals("a\nhello\n\n", out)
        assertEquals("/data/local", cwd)
        assertEquals(null, com.azzahid.jezail.ui.model.TerminalText.append("", "plain").second)
    }

    @Test fun terminalTextIsBounded() {
        val big = "x".repeat(com.azzahid.jezail.ui.model.TerminalText.MAX_CHARS + 500)
        assertEquals(com.azzahid.jezail.ui.model.TerminalText.MAX_CHARS, com.azzahid.jezail.ui.model.TerminalText.append("", big).first.length)
    }
}

class FridaExtensionTest {
    private val ext = com.azzahid.jezail.core.data.models.FridaExtension

    @Test fun disabledOrBlankLeavesTheBundleAlone() {
        assertEquals("B", ext.compose("B", "x()", enabled = false))
        assertEquals("B", ext.compose("B", "  \n", enabled = true))
    }

    @Test fun enabledAppendsAfterAStatementBreak() {
        val out = ext.compose("(function(){})()\n", "rifling.emit({k:'java'})", enabled = true)
        assertTrue(out.startsWith("(function(){})()\n;\n"))
        assertTrue(out.endsWith("rifling.emit({k:'java'})\n"))
    }

    @Test fun oversizeAndNulAreRefused() {
        assertTrue(ext.problem("a".repeat(ext.MAX_CHARS + 1)) != null)
        assertTrue(ext.problem("a\u0000b") != null)
        assertEquals(null, ext.problem(""))
        assertEquals(null, ext.problem(ext.EXAMPLE))
    }
}
