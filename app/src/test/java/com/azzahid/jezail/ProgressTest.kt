package com.azzahid.jezail

import com.azzahid.jezail.core.utils.downloadFile
import com.azzahid.jezail.ui.app.PatchUiMapper
import com.azzahid.jezail.ui.app.PatchWorkspaceState
import com.azzahid.jezail.ui.app.RecordInputs
import com.azzahid.jezail.ui.app.RecordUiMapper
import com.azzahid.jezail.ui.components.percentLabel
import com.azzahid.jezail.ui.model.InjectorUi
import com.azzahid.jezail.ui.model.PatchTaskKind
import com.azzahid.jezail.ui.model.PatchTaskUi
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

/** Downloads and long steps are tracked on the control that started them: the words, the fractions and where they come from. */
class ProgressTest {
    @Test fun `a known fraction becomes a whole percent and an unknown one is just the words`() {
        assertEquals("Downloading 42%", percentLabel("Downloading", 0.425f))
        assertEquals("Copying 0%", percentLabel("Copying", 0f))
        assertEquals("Merging 100%", percentLabel("Merging", 1f))
        assertEquals("Building", percentLabel("Building", null))
        assertEquals("a fraction outside 0 to 1 is held to it", "Saving 100%", percentLabel("Saving", 1.7f))
        assertEquals("Saving 0%", percentLabel("Saving", -3f))
    }

    @Test fun `the patch workspace passes its running step to the screen`() {
        assertNull(PatchUiMapper.map(PatchWorkspaceState()).task)
        val task = PatchTaskUi(PatchTaskKind.Apk, "Copying 2 of 3", 0.3f)
        assertEquals(task, PatchUiMapper.map(PatchWorkspaceState(busy = true, task = task)).task)
    }

    @Test fun `the Record screen is given the injector install step and fraction`() {
        val calls = RecordUiMapper.map(
            RecordInputs(restoring = false, rootGranted = true, captureCalls = true, injector = InjectorUi.Installing, injectorStage = "Downloading", injectorProgress = 0.4f),
            emptyList(),
        ).options.calls
        assertEquals("Downloading", calls.installStage)
        assertEquals(0.4f, calls.installProgress)
        assertNull(RecordUiMapper.map(RecordInputs(restoring = false), emptyList()).options.calls.installProgress)
    }

    @Test fun `a download reports its progress and the total the server declared`() {
        val payload = ByteArray(3_000_000) { (it % 251).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/f") { ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        val dir = Files.createTempDirectory("dl").toFile()
        try {
            val seen = ArrayList<Pair<Long, Long>>()
            val target = File(dir, "out.bin")
            downloadFile("http://127.0.0.1:${server.address.port}/f", target, onProgress = { received, total -> seen += received to total })
            assertEquals(payload.size.toLong(), target.length())
            assertTrue("progress is reported at least at the end", seen.isNotEmpty())
            assertEquals(payload.size.toLong() to payload.size.toLong(), seen.last())
            assertTrue("never backwards", seen.zipWithNext().all { (a, b) -> b.first >= a.first })
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }

    @Test fun `a download without a progress callback still works`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/f") { ex -> ex.sendResponseHeaders(200, 3); ex.responseBody.use { it.write(byteArrayOf(1, 2, 3)) } }
        server.start()
        val dir = Files.createTempDirectory("dl").toFile()
        try {
            val target = File(dir, "out.bin")
            downloadFile("http://127.0.0.1:${server.address.port}/f", target)
            assertEquals(3L, target.length())
        } finally {
            server.stop(0)
            dir.deleteRecursively()
        }
    }
}
