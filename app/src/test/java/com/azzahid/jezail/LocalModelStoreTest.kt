package com.azzahid.jezail

import android.content.Context
import com.azzahid.jezail.core.assistant.LocalModelAsset
import com.azzahid.jezail.core.assistant.LocalModelStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** P4.1: weights are accepted only when size, GGUF magic and SHA-256 all match; URLs are strictly validated. */
class LocalModelStoreTest {

    private lateinit var dir: File
    private lateinit var context: Context

    @Before
    fun setup() {
        dir = Files.createTempDirectory("models").toFile()
        context = mockk()
        every { context.noBackupFilesDir } returns dir
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private val magic = byteArrayOf(71, 71, 85, 70) // "GGUF"

    private fun checksum(bytes: ByteArray) =
        "sha256-" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun asset(bytes: ByteArray, size: Long = bytes.size.toLong(), sum: String = checksum(bytes)) =
        LocalModelAsset("https://models.example.org/m.gguf", sum, size, "MIT", null)

    /** Place [bytes] where the store looks for [asset]. */
    private fun store(asset: LocalModelAsset, bytes: ByteArray): File {
        val file = File(File(dir, "assistant-models"), asset.checksum + ".gguf")
        file.parentFile!!.mkdirs()
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun `a cached model with matching size magic and digest is accepted`() = runBlocking {
        val bytes = magic + ByteArray(5000) { (it % 251).toByte() }
        val a = asset(bytes)
        val file = store(a, bytes)
        assertEquals(file, LocalModelStore.verified(context, a))
    }

    @Test
    fun `a missing model is not verified`() = runBlocking {
        val bytes = magic + ByteArray(10)
        assertNull(LocalModelStore.verified(context, asset(bytes)))
    }

    @Test
    fun `wrong magic is rejected even when size and digest match`() = runBlocking {
        val bytes = byteArrayOf(71, 71, 85, 88) + ByteArray(100) // "GGUX"
        val a = asset(bytes)
        store(a, bytes)
        assertNull(LocalModelStore.verified(context, a))
    }

    @Test
    fun `a size mismatch is rejected`() = runBlocking {
        val bytes = magic + ByteArray(100)
        val a = asset(bytes, size = bytes.size + 1L)
        store(a, bytes)
        assertNull(LocalModelStore.verified(context, a))
    }

    @Test
    fun `tampered bytes with the right size and magic are rejected by the digest`() = runBlocking {
        val original = magic + ByteArray(1000) { 1 }
        val a = asset(original)
        val tampered = original.copyOf().also { it[500] = 9 }
        store(a, tampered)
        assertNull(LocalModelStore.verified(context, a))
    }

    @Test
    fun `an asset is found only under its own checksum`() = runBlocking {
        val bytes = magic + ByteArray(64) { 7 }
        val other = magic + ByteArray(64) { 8 }
        store(asset(bytes), bytes)
        assertNull(LocalModelStore.verified(context, asset(other)))
        assertNotNull(LocalModelStore.verified(context, asset(bytes)))
    }

    @Test
    fun `verification is cancellable`() {
        val bytes = magic + ByteArray(1000)
        val a = asset(bytes)
        store(a, bytes)
        val cancelled = Job().apply { cancel() }
        assertThrows(CancellationException::class.java) {
            runBlocking { withContext(cancelled) { LocalModelStore.verified(context, a) } }
        }
    }

    @Test
    fun `ram requirement is enforced only when declared and sane`() {
        val gib = 1024L * 1024 * 1024
        assertEquals(true, LocalModelStore.hasEnoughRam(2 * gib, null))
        assertEquals(true, LocalModelStore.hasEnoughRam(4 * gib, 4096))
        assertEquals(false, LocalModelStore.hasEnoughRam(4 * gib - 1, 4096))
        assertEquals(false, LocalModelStore.hasEnoughRam(64 * gib, 0))
        assertEquals(false, LocalModelStore.hasEnoughRam(64 * gib, -1))
        assertEquals(false, LocalModelStore.hasEnoughRam(Long.MAX_VALUE, 65537))
    }

    @Test
    fun `only plain https destinations are accepted`() {
        LocalModelAsset.validateUrl("https://models.example.org/model.gguf")
        LocalModelAsset.validateUrl("https://models.example.org:443/model.gguf")
        listOf(
            "http://models.example.org/model.gguf",
            "ftp://models.example.org/model.gguf",
            "https://user:pw@models.example.org/model.gguf",
            "https://models.example.org/model.gguf#frag",
            "https://models.example.org:8443/model.gguf",
            "https:///model.gguf",
            "file:///data/model.gguf",
            "https://models.example.org/" + "a".repeat(5000),
        ).forEach { url ->
            assertThrows("must reject $url", Exception::class.java) { LocalModelAsset.validateUrl(url) }
        }
    }
}
