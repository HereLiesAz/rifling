package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.features.managers.PatchBuild
import com.azzahid.jezail.features.managers.PatchWorkspace
import com.azzahid.jezail.ui.app.PatchResultStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyStore

/** A built APK and its provenance survive process death: they are written beside each other and restored only if they still agree. */
class PatchResultStoreTest {

    private lateinit var dir: File
    private lateinit var store: File

    @Before
    fun setup() {
        dir = Files.createTempDirectory("result-store").toFile()
        store = File(dir, "patch-result")
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private val expectedHex = PatchFixtures.hex(PatchFixtures.dex().copyOfRange(120, 124))
    private val bundle = """{"format":"rifling-patch-set-1","id":"debug-variant","description":"test","ops":[
        {"type":"bytes","path":"classes.dex","offset":120,"expected":"$expectedHex","replacement":"09090909"}]}""".toByteArray()

    /** Built the way the view model builds: straight into the store directory. */
    private fun built(keystore: File? = null, pass: CharArray? = null): PatchBuild =
        PatchWorkspace.build(PatchFixtures.apk(dir), bundle, keystore, pass, null, store, minSdk = 24)

    @Test
    fun `a committed build is restored whole`() {
        val original = built()
        PatchResultStore.commit(store, original)
        val restored = PatchResultStore.restore(store)!!
        assertEquals(original.provenance, restored.provenance)
        assertEquals(original.comparison, restored.comparison)
        assertEquals(original.provenanceJson, restored.provenanceJson)
        assertEquals(File(store, "patched.apk"), restored.output)
        assertTrue(restored.output.isFile)
        assertNotNull(restored.comparison)
    }

    @Test
    fun `a signed build restores with its verification`() {
        val identity = PatchFixtures.testIdentity()
        val pass = "build-pass".toCharArray()
        val keystore = File(dir, "dev.p12")
        KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("dev", identity.privateKey, pass, identity.certificates.toTypedArray())
        }.also { ks -> keystore.outputStream().use { ks.store(it, pass) } }
        val original = built(keystore, pass)
        PatchResultStore.commit(store, original)
        val restored = PatchResultStore.restore(store)!!
        assertTrue(restored.provenance.signed)
        assertEquals(ApkSignatureStatus.VERIFIED, restored.provenance.signatureVerification!!.status)
        assertEquals(original.provenance, restored.provenance)
    }

    @Test
    fun `the saved record never contains a passphrase`() {
        val identity = PatchFixtures.testIdentity()
        val pass = "very-secret-build-pass".toCharArray()
        val keystore = File(dir, "dev.p12")
        KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("dev", identity.privateKey, pass, identity.certificates.toTypedArray())
        }.also { ks -> keystore.outputStream().use { ks.store(it, pass) } }
        PatchResultStore.commit(store, built(keystore, pass))
        store.listFiles()!!.forEach { assertFalse(it.name, it.readText(Charsets.ISO_8859_1).contains("very-secret-build-pass")) }
    }

    @Test
    fun `nothing is restored when there is nothing, or the build was never committed`() {
        assertNull(PatchResultStore.restore(store))
        built() // the APK exists but the provenance, which marks it complete, was never written
        assertNull(PatchResultStore.restore(store))
        assertFalse("a half-written result is removed", store.exists())
    }

    @Test
    fun `an APK that changed since it was committed is refused and removed`() {
        PatchResultStore.commit(store, built())
        File(store, "patched.apk").appendBytes(byteArrayOf(1))
        assertNull(PatchResultStore.restore(store))
        assertFalse(store.exists())
    }

    @Test
    fun `an APK with the same size but other bytes is refused`() {
        PatchResultStore.commit(store, built())
        val apk = File(store, "patched.apk")
        val bytes = apk.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        apk.writeBytes(bytes)
        assertNull(PatchResultStore.restore(store))
        assertFalse(store.exists())
    }

    @Test
    fun `a damaged provenance record is refused and removed`() {
        PatchResultStore.commit(store, built())
        File(store, "patched.apk.provenance.json").writeText("{ not json")
        assertNull(PatchResultStore.restore(store))
        assertFalse(store.exists())
    }

    @Test
    fun `a provenance record that lacks what the screen reads is refused`() {
        PatchResultStore.commit(store, built())
        File(store, "patched.apk.provenance.json").writeText("""{"tool":"x"}""")
        assertNull(PatchResultStore.restore(store))
    }

    @Test
    fun `clearing removes the APK, the record and any half-written file`() {
        PatchResultStore.commit(store, built())
        File(store, "patched.apk.provenance.json.part").writeText("x")
        PatchResultStore.clear(store)
        assertFalse(store.exists())
        PatchResultStore.clear(store) // clearing nothing is fine
    }

    @Test
    fun `commit refuses an APK that is not in the store`() {
        val elsewhere = PatchWorkspace.build(PatchFixtures.apk(dir), bundle, null, null, null, File(dir, "elsewhere"))
        assertThrows(IllegalArgumentException::class.java) { PatchResultStore.commit(store, elsewhere) }
    }

    @Test
    fun `committing leaves exactly the APK and its record`() {
        PatchResultStore.commit(store, built())
        assertEquals(setOf("patched.apk", "patched.apk.provenance.json"), store.list()!!.toSet())
    }
}
