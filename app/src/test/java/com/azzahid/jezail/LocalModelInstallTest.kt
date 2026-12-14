package com.azzahid.jezail

import android.content.Context
import com.azzahid.jezail.core.assistant.LocalModelAsset
import com.azzahid.jezail.core.assistant.LocalModelStore
import com.azzahid.jezail.core.assistant.ModelDownloader
import com.azzahid.jezail.core.assistant.ModelResponse
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest

/**
 * P4.1: `LocalModelStore.install` through a fake network. Bytes are accepted only when the redirect chain stays on
 * plain HTTPS, the status is 200, the count equals the declared size and the digest matches; a failed or cancelled
 * install leaves no partial file and no file at the model's address.
 */
class LocalModelInstallTest {

    private lateinit var dir: File
    private lateinit var context: Context
    private val magic = byteArrayOf(71, 71, 85, 70)

    @Before
    fun setup() {
        dir = Files.createTempDirectory("install").toFile()
        context = mockk()
        every { context.noBackupFilesDir } returns dir
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private fun checksum(bytes: ByteArray) =
        "sha256-" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun asset(bytes: ByteArray, size: Long = bytes.size.toLong(), sum: String = checksum(bytes)) =
        LocalModelAsset("https://models.example.org/m.gguf", sum, size, "MIT", null)

    private fun models() = File(dir, "assistant-models")
    private fun leftovers() = models().listFiles().orEmpty().map { it.name }
    private fun installed(asset: LocalModelAsset) = File(models(), asset.checksum + ".gguf")

    private class Fake(private val answer: (URI) -> Triple<Int, String?, InputStream>) : ModelDownloader {
        val requested = mutableListOf<URI>()
        var closed = 0
        override fun open(uri: URI): ModelResponse {
            requested += uri
            val (code, where, stream) = answer(uri)
            return object : ModelResponse {
                override val status = code
                override val location = where
                override val body = stream
                override fun close() { closed++ }
            }
        }
    }

    private fun ok(bytes: ByteArray) = Triple(200, null as String?, ByteArrayInputStream(bytes) as InputStream)

    private val payload = magic + ByteArray(5000) { (it % 251).toByte() }

    @Test
    fun `a matching download is installed verified and leaves no partial file`() = runBlocking {
        val a = asset(payload)
        val net = Fake { ok(payload) }
        val file = LocalModelStore.install(context, a, net)
        assertEquals(installed(a), file)
        assertTrue(file.readBytes().contentEquals(payload))
        assertEquals(listOf(a.checksum + ".gguf"), leftovers())
        assertEquals(1, net.closed)
    }

    @Test
    fun `an already verified model is never downloaded again`() = runBlocking {
        val a = asset(payload)
        LocalModelStore.install(context, a, Fake { ok(payload) })
        val second = Fake { error("must not touch the network") }
        LocalModelStore.install(context, a, second)
        assertTrue(second.requested.isEmpty())
    }

    @Test
    fun `https redirects are followed one hop at a time and each hop is validated`() = runBlocking {
        val a = asset(payload)
        val net = Fake { uri ->
            when (uri.host) {
                "models.example.org" -> Triple(302, "https://cdn.example.org/blob", ByteArrayInputStream(ByteArray(0)))
                else -> ok(payload)
            }
        }
        LocalModelStore.install(context, a, net)
        assertEquals(listOf("models.example.org", "cdn.example.org"), net.requested.map { it.host })
        assertEquals(2, net.closed)
    }

    @Test
    fun `a redirect to plain http or to another scheme is refused and nothing is stored`() {
        for (target in listOf("http://cdn.example.org/blob", "ftp://cdn.example.org/blob", "https://u:p@cdn.example.org/blob")) {
            val a = asset(payload)
            val net = Fake { uri ->
                if (uri.host == "models.example.org") Triple(301, target, ByteArrayInputStream(ByteArray(0))) else ok(payload)
            }
            assertThrows(target, IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
            assertEquals(target, 1, net.requested.size)
            assertFalse(target, installed(a).exists())
            assertEquals(target, emptyList<String>(), leftovers())
        }
    }

    @Test
    fun `a redirect without a location is refused`() {
        val a = asset(payload)
        val net = Fake { Triple(302, null, ByteArrayInputStream(ByteArray(0))) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a redirect loop gives up after a bounded number of requests`() {
        val a = asset(payload)
        val net = Fake { Triple(302, "https://models.example.org/again", ByteArrayInputStream(ByteArray(0))) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertEquals(6, net.requested.size)
        assertEquals(6, net.closed)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a non 200 status is refused`() {
        for (code in listOf(204, 206, 403, 404, 500)) {
            val a = asset(payload)
            val net = Fake { Triple(code, null, ByteArrayInputStream(payload)) }
            assertThrows("status $code", IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
            assertFalse(installed(a).exists())
            assertEquals(emptyList<String>(), leftovers())
        }
    }

    @Test
    fun `bytes that do not match the declared digest are discarded`() {
        val a = asset(payload, sum = checksum(payload + 1.toByte()))
        val net = Fake { ok(payload) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertFalse(installed(a).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a body longer than the declared size is refused before it is fully read`() {
        val longer = payload + ByteArray(4096)
        val a = asset(payload)
        val net = Fake { ok(longer) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertFalse(installed(a).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a body shorter than the declared size is refused`() {
        val a = asset(payload)
        val net = Fake { ok(payload.copyOf(payload.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertFalse(installed(a).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `correct size and digest without GGUF magic is refused and not kept`() {
        val notGguf = byteArrayOf(71, 71, 85, 88) + ByteArray(2000)
        val a = asset(notGguf)
        val net = Fake { ok(notGguf) }
        assertThrows(IllegalStateException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertFalse(installed(a).exists())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a failing connection is surfaced and leaves nothing behind`() {
        val a = asset(payload)
        val net = ModelDownloader { throw java.io.IOException("connection reset") }
        assertThrows(java.io.IOException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `cancelling mid download removes the partial file`() {
        val a = asset(payload)
        val stream = object : InputStream() {
            private var served = 0
            override fun read(): Int = error("single byte reads are not used")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served == 0) { served = 1; b.fill(1, off, off + minOf(len, 100)); return minOf(len, 100) }
                throw CancellationException("cancelled mid download")
            }
        }
        val net = Fake { Triple(200, null, stream) }
        assertThrows(CancellationException::class.java) { runBlocking { LocalModelStore.install(context, a, net) } }
        assertFalse(installed(a).exists())
        assertEquals(emptyList<String>(), leftovers())
        assertEquals(1, net.closed)
    }
}
