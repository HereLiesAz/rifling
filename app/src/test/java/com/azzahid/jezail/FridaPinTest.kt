package com.azzahid.jezail

import com.azzahid.jezail.core.utils.downloadFile
import com.azzahid.jezail.features.managers.FridaPin
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files

/** P0.5: only the pinned Frida build is installed, and every byte is verified before it is used. */
class FridaPinTest {

    private lateinit var dir: File
    private var server: HttpServer? = null

    @Before
    fun setup() {
        dir = Files.createTempDirectory("frida-pin").toFile()
    }

    @After
    fun teardown() {
        server?.stop(0)
        dir.deleteRecursively()
    }

    @Test
    fun `the pin is 17-31-1 for exactly the supported ABIs`() {
        assertEquals("17.31.1", FridaPin.VERSION)
        assertEquals(setOf("arm64", "x86_64"), FridaPin.builds.keys)
    }

    @Test
    fun `every pinned digest is a distinct lowercase sha-256`() {
        val hex = Regex("^[0-9a-f]{64}$")
        val all = FridaPin.builds.values.flatMap { listOf(it.archiveSha256, it.binarySha256) }
        all.forEach { assertTrue(it, hex.matches(it)) }
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    fun `device abi maps only to pinned builds`() {
        assertEquals("arm64", FridaPin.abiFor("arm64-v8a"))
        assertEquals("x86_64", FridaPin.abiFor("x86_64"))
        assertEquals("x86_64", FridaPin.abiFor(" x86_64\n"))
        assertNull(FridaPin.abiFor("armeabi-v7a"))
        assertNull(FridaPin.abiFor("x86"))
        assertNull(FridaPin.abiFor(""))
    }

    @Test
    fun `download url is pinned to the version and asset`() {
        assertEquals(
            "https://github.com/frida/frida/releases/download/17.31.1/frida-server-17.31.1-android-arm64.xz",
            FridaPin.downloadUrl("arm64")
        )
    }

    @Test
    fun `sha256 matches the standard test vector`() {
        val f = File(dir, "abc").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", FridaPin.sha256Hex(f))
    }

    @Test
    fun `a file that is not the pinned build is rejected`() {
        val f = File(dir, "evil").apply { writeText("not frida") }
        assertFalse(FridaPin.verifyArchive("arm64", f))
        assertFalse(FridaPin.verifyBinary("x86_64", f))
    }

    @Test
    fun `an unpinned abi never verifies`() {
        val f = File(dir, "x").apply { writeText("x") }
        assertFalse(FridaPin.verifyArchive("arm", f))
        assertFalse(FridaPin.verifyBinary("x86", f))
    }

    @Test
    fun `digest comparison is case-insensitive and exact`() {
        val a = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertTrue(FridaPin.matches(a.uppercase(), a))
        assertFalse(FridaPin.matches(a.dropLast(1) + "0", a))
        assertNotEquals(FridaPin.builds["arm64"]!!.archiveSha256, FridaPin.builds["arm64"]!!.binarySha256)
    }

    @Test
    fun `sha256sum output is parsed strictly`() {
        val hex = "a".repeat(64)
        assertEquals(hex, FridaPin.parseSha256Sum("$hex  /data/local/tmp/.jezail/frida/frida-server\n"))
        assertNull(FridaPin.parseSha256Sum(""))
        assertNull(FridaPin.parseSha256Sum("sha256sum: not found"))
        assertNull(FridaPin.parseSha256Sum("${"a".repeat(63)}  file"))
        assertNull(FridaPin.parseSha256Sum("${"g".repeat(64)}  file"))
    }

    private fun serve(bytes: ByteArray): String {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/f") { ex ->
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/f"
    }

    @Test
    fun `download within the cap succeeds`() {
        val url = serve(ByteArray(1000) { 1 })
        val out = File(dir, "ok")
        downloadFile(url, out, maxBytes = 2000)
        assertEquals(1000L, out.length())
    }

    @Test
    fun `download over the cap is aborted`() {
        val url = serve(ByteArray(1000) { 1 })
        val out = File(dir, "big")
        try {
            downloadFile(url, out, maxBytes = 100)
            fail("expected IOException")
        } catch (_: IOException) {
        }
        assertFalse("no oversized file may remain", out.exists() && out.length() > 100)
    }
}
