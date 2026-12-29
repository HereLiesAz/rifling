package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.AxmlEditor
import com.azzahid.jezail.features.managers.DexFixup
import com.azzahid.jezail.features.managers.KeystoreSigner
import com.azzahid.jezail.features.managers.SigningConfig
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** P3.4-P3.6: patches apply only to the exact bytes they name, the input is never touched, and output is signed and reproducible. */
class ApkPatcherTest {

    private lateinit var dir: File

    @Before
    fun setup() {
        dir = Files.createTempDirectory("patcher").toFile()
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    // ---- fixtures -------------------------------------------------------------------------------------------------

    private fun dex(): ByteArray {
        val data = ByteArray(152)
        "dex\n035\u0000".toByteArray().copyInto(data)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(32, 152)
        for (i in 112 until 152) data[i] = (i % 7).toByte()
        return data
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private val arsc = ByteArray(1000) { 3 }
    private val lib = ByteArray(5000) { 5 }
    private val asset = "hello assets".toByteArray()
    private val manifest = byteArrayOf(3, 0, 8, 0, 1, 2, 3, 4)

    /** An APK-shaped zip with stored and deflated entries and leftover signature files. */
    private fun apk(name: String = "app.apk"): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(n: String, data: ByteArray, stored: Boolean) {
                val e = ZipEntry(n)
                if (stored) {
                    e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = CRC32().apply { update(data) }.value
                }
                zip.putNextEntry(e); zip.write(data); zip.closeEntry()
            }
            put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), false)
            put("META-INF/CERT.SF", "Signature-Version: 1.0\n".toByteArray(), false)
            put("AndroidManifest.xml", manifest, false)
            put("classes.dex", dex(), false)
            put("resources.arsc", arsc, true)
            put("lib/arm64-v8a/libx.so", lib, true)
            put("lib/x86_64/libx.so", lib, true)
            put("assets/a.txt", asset, false)
        }
        return file
    }

    private fun readEntry(file: File, name: String): ByteArray? = ZipFile(file).use { z -> z.getEntry(name)?.let { z.getInputStream(it).readBytes() } }
    private fun names(file: File): List<String> = ZipFile(file).use { z -> z.entries().toList().map { it.name } }

    private fun der(tag: Int, content: ByteArray): ByteArray {
        val len = content.size
        val header = when {
            len < 128 -> byteArrayOf(tag.toByte(), len.toByte())
            len < 256 -> byteArrayOf(tag.toByte(), 0x81.toByte(), len.toByte())
            else -> byteArrayOf(tag.toByte(), 0x82.toByte(), (len shr 8).toByte(), len.toByte())
        }
        return header + content
    }

    private fun seq(vararg parts: ByteArray) = der(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })

    /** A minimal self-signed RSA certificate built by hand, so tests need no certificate library. */
    private fun testIdentity(cn: String = "Rifling Test"): SigningConfig {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val sigAlg = seq(der(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)), der(0x05, ByteArray(0)))
        val name = seq(der(0x31, seq(der(0x06, byteArrayOf(0x55, 0x04, 0x03)), der(0x0C, cn.toByteArray()))))
        val validity = seq(der(0x17, "100101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray()))
        val tbs = seq(
            der(0xA0, der(0x02, byteArrayOf(2))), der(0x02, BigInteger.valueOf(1).toByteArray()),
            sigAlg, name, validity, name, kp.public.encoded
        )
        val signature = Signature.getInstance("SHA256withRSA").apply { initSign(kp.private); update(tbs) }.sign()
        val cert = seq(tbs, sigAlg, der(0x03, byteArrayOf(0) + signature))
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()) as X509Certificate
        return SigningConfig(kp.private as PrivateKey, listOf(certificate))
    }

    private fun patchBytes(offset: Long, expected: ByteArray, replacement: ByteArray) =
        PatchSet("p1", "test", listOf(PatchOp.BytePatch("classes.dex", offset, hex(expected), hex(replacement))))

    // ---- tests ----------------------------------------------------------------------------------------------------

    @Test
    fun `a byte patch changes only the named bytes, fixes the dex header and leaves the input untouched`() {
        val input = apk()
        val inputBefore = ApkPatcher.sha256(input)
        val out = File(dir, "out.apk")
        val original = dex()
        val expected = original.copyOfRange(120, 124)
        val prov = ApkPatcher.apply(input, patchBytes(120, expected, byteArrayOf(9, 9, 9, 9)), emptyMap(), out, signing = null)

        val patched = readEntry(out, "classes.dex")!!
        assertArrayEquals(byteArrayOf(9, 9, 9, 9), patched.copyOfRange(120, 124))
        assertArrayEquals(original.copyOfRange(124, 152), patched.copyOfRange(124, 152))
        // The header now matches the new bytes.
        val adler = Adler32().apply { update(patched, 12, patched.size - 12) }.value
        assertEquals(adler, ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN).getInt(8).toLong() and 0xffffffffL)
        assertArrayEquals(MessageDigest.getInstance("SHA-1").digest(patched.copyOfRange(32, patched.size)), patched.copyOfRange(12, 32))
        // Everything else is carried over unchanged, and the input is untouched.
        assertArrayEquals(arsc, readEntry(out, "resources.arsc"))
        assertArrayEquals(lib, readEntry(out, "lib/arm64-v8a/libx.so"))
        assertArrayEquals(asset, readEntry(out, "assets/a.txt"))
        assertEquals(inputBefore, ApkPatcher.sha256(input))
        // The record says what happened.
        assertEquals(inputBefore, prov.inputSha256)
        assertEquals(ApkPatcher.sha256(out), prov.outputSha256)
        val applied = prov.applied.single()
        assertEquals("bytes", applied.type)
        assertEquals(sha(original), applied.beforeSha256)
        assertEquals(sha(patched), applied.afterSha256)
        assertFalse(prov.signed)
        assertTrue(prov.notes.any { it.contains("Unsigned") })
    }

    @Test
    fun `manifest component operation is applied through the APK patch pipeline`() {
        val originalManifest = AxmlFixtures.manifestWithComponents(
            "example.app.App", emptyList(), emptyList(), receivers = listOf(".BootReceiver"),
        )
        val input = File(dir, "components.apk")
        ZipOutputStream(input.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(originalManifest); zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/keep.txt")); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry()
        }
        val patch = PatchSet(
            "component-toggle", "Disable one receiver",
            listOf(PatchOp.SetManifestComponentEnabled(sha(originalManifest), "receiver", "example.app.BootReceiver", false)),
        )
        val output = File(dir, "components-patched.apk")
        val provenance = ApkPatcher.apply(input, patch, emptyMap(), output, signing = null)
        assertTrue(AxmlEditor.patchableComponentDeclarations(readEntry(output, "AndroidManifest.xml")!!).single().let { !it.enabled })
        assertArrayEquals(originalManifest, readEntry(input, "AndroidManifest.xml"))
        assertArrayEquals(byteArrayOf(1, 2, 3), readEntry(output, "assets/keep.txt"))
        assertEquals("manifest", provenance.applied.single().type)
        assertTrue(provenance.applied.single().detail!!.contains("android:enabled = false"))
    }

    @Test
    fun `bytes that are not the expected ones abort without output`() {
        val out = File(dir, "out.apk")
        val wrong = byteArrayOf(8, 8, 8, 8) // the fixture holds 1, 2, 3, 4 at offset 120
        val error = assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(apk(), patchBytes(120, wrong, byteArrayOf(9, 9, 9, 9)), emptyMap(), out, signing = null)
        }
        assertTrue(error.message, error.message!!.contains("not the expected"))
        assertFalse(out.exists())
        assertEquals(emptyList<String>(), dir.listFiles { f -> f.name.startsWith("rifling-patch-") }!!.map { it.name })
    }

    @Test
    fun `a patch outside the entry or on a missing entry is refused`() {
        val out = File(dir, "out.apk")
        assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(apk(), patchBytes(150, byteArrayOf(0, 0, 0, 0), byteArrayOf(1, 1, 1, 1)), emptyMap(), out, null)
        }
        val missing = PatchSet("p2", "x", listOf(PatchOp.BytePatch("classes2.dex", 0, "00", "01")))
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(apk(), missing, emptyMap(), out, null) }
        assertFalse(out.exists())
    }

    @Test
    fun `replace needs the exact original hash and the supplied content`() {
        val out = File(dir, "out.apk")
        val good = PatchSet("p3", "swap manifest", listOf(PatchOp.ReplaceEntry("AndroidManifest.xml", sha(manifest), "new-manifest")))
        val prov = ApkPatcher.apply(apk(), good, mapOf("new-manifest" to byteArrayOf(7, 7, 7)), out, null)
        assertArrayEquals(byteArrayOf(7, 7, 7), readEntry(out, "AndroidManifest.xml"))
        assertEquals("replace", prov.applied.single().type)

        val bad = PatchSet("p4", "wrong", listOf(PatchOp.ReplaceEntry("AndroidManifest.xml", sha(byteArrayOf(0)), "c")))
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(apk(), bad, mapOf("c" to byteArrayOf(1)), File(dir, "o2.apk"), null) }
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(apk(), good, emptyMap(), File(dir, "o3.apk"), null) }
    }

    @Test
    fun `add and remove work, and add refuses an existing entry`() {
        val out = File(dir, "out.apk")
        val set = PatchSet(
            "p5", "add and remove",
            listOf(PatchOp.AddEntry("assets/probe.json", "probe"), PatchOp.RemoveEntry("assets/a.txt", sha(asset)))
        )
        ApkPatcher.apply(apk(), set, mapOf("probe" to "{}".toByteArray()), out, null)
        assertTrue(names(out).contains("assets/probe.json"))
        assertFalse(names(out).contains("assets/a.txt"))
        val exists = PatchSet("p6", "dup", listOf(PatchOp.AddEntry("assets/a.txt", "probe")))
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(apk(), exists, mapOf("probe" to ByteArray(1)), File(dir, "o2.apk"), null) }
        val removeWrong = PatchSet("p7", "wrong", listOf(PatchOp.RemoveEntry("assets/a.txt", sha(byteArrayOf(1)))))
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(apk(), removeWrong, emptyMap(), File(dir, "o3.apk"), null) }
    }

    @Test
    fun `old signature files are dropped`() {
        val out = File(dir, "out.apk")
        ApkPatcher.apply(apk(), patchBytes(120, dex().copyOfRange(120, 122), byteArrayOf(0, 0)), emptyMap(), out, null)
        assertTrue(names(out).none { it.startsWith("META-INF/") })
    }

    @Test
    fun `stored entries are aligned for the platform`() {
        val out = File(dir, "out.apk")
        ApkPatcher.apply(apk(), patchBytes(120, dex().copyOfRange(120, 122), byteArrayOf(0, 0)), emptyMap(), out, null)
        val bytes = out.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = bytes.size - 22
        while (buf.getInt(eocd) != 0x06054b50) eocd--
        var p = buf.getInt(eocd + 16)
        val count = buf.getShort(eocd + 10).toInt()
        val offsets = mutableMapOf<String, Long>()
        repeat(count) {
            val nameLen = buf.getShort(p + 28).toInt(); val extraLen = buf.getShort(p + 30).toInt(); val commentLen = buf.getShort(p + 32).toInt()
            val local = buf.getInt(p + 42)
            val name = String(bytes, p + 46, nameLen)
            val method = buf.getShort(local + 8).toInt()
            val localName = buf.getShort(local + 26).toInt(); val localExtra = buf.getShort(local + 28).toInt()
            if (method == 0) offsets[name] = (local + 30 + localName + localExtra).toLong()
            p += 46 + nameLen + extraLen + commentLen
        }
        assertEquals(0L, offsets.getValue("resources.arsc") % 4)
        assertEquals(0L, offsets.getValue("lib/arm64-v8a/libx.so") % 16384)
        assertEquals(0L, offsets.getValue("lib/x86_64/libx.so") % 16384)
    }

    @Test
    fun `signed output verifies and the record names the signer`() {
        val identity = testIdentity()
        val out = File(dir, "signed.apk")
        val prov = ApkPatcher.apply(apk(), patchBytes(120, dex().copyOfRange(120, 124), byteArrayOf(9, 9, 9, 9)), emptyMap(), out, identity, minSdk = 24)
        assertTrue(prov.signed)
        assertEquals(1, prov.signerCertificateSha256.size)
        assertEquals(ApkSignatureStatus.VERIFIED, prov.signatureVerification!!.status)
        assertTrue(prov.signatureVerification!!.verifiedSchemes.isNotEmpty())
        assertEquals(ApkPatcher.sha256(out), prov.outputSha256)
    }


    @Test
    fun `signed provenance export records patch hashes signer verification and timestamp`() {
        val input = apk()
        val identity = testIdentity()
        val out = File(dir, "provenance.apk")
        val prov = ApkPatcher.apply(
            input,
            patchBytes(120, dex().copyOfRange(120, 124), byteArrayOf(9, 9, 9, 9)),
            emptyMap(), out, identity, minSdk = 24, clock = { 123456789L },
        )
        val record = ApkPatcher.writeProvenance(out, prov).readText()
        assertTrue(record.contains("\"inputSha256\": \"${prov.inputSha256}\""))
        assertTrue(record.contains("\"outputSha256\": \"${prov.outputSha256}\""))
        assertTrue(record.contains("\"signed\": true"))
        assertTrue(record.contains(sha(identity.certificates.single().encoded)))
        assertTrue(record.contains("\"status\": \"VERIFIED\""))
        assertTrue(record.contains("\"createdAtEpochMillis\": 123456789"))
        assertTrue(record.contains("\"beforeSha256\": \"${prov.applied.single().beforeSha256}\""))
        assertTrue(record.contains("\"afterSha256\": \"${prov.applied.single().afterSha256}\""))
    }

    @Test
    fun `the same inputs give identical signed bytes`() {
        val identity = testIdentity()
        val set = patchBytes(120, dex().copyOfRange(120, 124), byteArrayOf(9, 9, 9, 9))
        val a = File(dir, "a.apk"); val b = File(dir, "b.apk")
        val input = apk()
        ApkPatcher.apply(input, set, emptyMap(), a, identity, minSdk = 24)
        ApkPatcher.apply(input, set, emptyMap(), b, identity, minSdk = 24)
        assertEquals(ApkPatcher.sha256(a), ApkPatcher.sha256(b))
    }

    @Test
    fun `a different patch gives a different artifact`() {
        val identity = testIdentity()
        val a = File(dir, "a.apk"); val b = File(dir, "b.apk")
        val input = apk()
        ApkPatcher.apply(input, patchBytes(120, dex().copyOfRange(120, 124), byteArrayOf(9, 9, 9, 9)), emptyMap(), a, identity, minSdk = 24)
        ApkPatcher.apply(input, patchBytes(120, dex().copyOfRange(120, 124), byteArrayOf(8, 8, 8, 8)), emptyMap(), b, identity, minSdk = 24)
        assertNotEquals(ApkPatcher.sha256(a), ApkPatcher.sha256(b))
    }

    @Test
    fun `the output must be a different file from the input`() {
        val input = apk()
        assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(input, patchBytes(120, dex().copyOfRange(120, 122), byteArrayOf(0, 0)), emptyMap(), input, null)
        }
    }

    @Test
    fun `provenance is written next to the artifact`() {
        val out = File(dir, "out.apk")
        val prov = ApkPatcher.apply(apk(), patchBytes(120, dex().copyOfRange(120, 122), byteArrayOf(0, 0)), emptyMap(), out, null)
        val file = ApkPatcher.writeProvenance(out, prov)
        assertEquals("out.apk.provenance.json", file.name)
        val text = file.readText()
        assertTrue(text.contains(prov.inputSha256) && text.contains(prov.outputSha256) && text.contains("\"bytes\""))
    }

    @Test
    fun `a pkcs12 keystore loads, and a wrong passphrase or alias fails`() {
        val identity = testIdentity()
        val pass = "store-pass".toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("dev", identity.privateKey, pass, identity.certificates.toTypedArray())
        }
        val file = File(dir, "dev.p12")
        file.outputStream().use { store.store(it, pass) }
        val loaded = KeystoreSigner.load(file, pass)
        assertEquals(identity.certificates[0], loaded.certificates[0])
        assertThrows(Exception::class.java) { KeystoreSigner.load(file, "wrong".toCharArray()) }
        assertThrows(IllegalArgumentException::class.java) { KeystoreSigner.load(file, pass, alias = "other") }
        val out = File(dir, "signed.apk")
        ApkPatcher.apply(apk(), patchBytes(120, dex().copyOfRange(120, 122), byteArrayOf(0, 0)), emptyMap(), out, loaded, minSdk = 24)
        assertEquals(ApkSignatureStatus.VERIFIED, com.azzahid.jezail.features.managers.ApkSignatureInspector.inspect(out, 30).status)
    }

    @Test
    fun `patch sets reject paths and shapes that could escape or confuse`() {
        fun bad(op: PatchOp) = assertThrows(IllegalArgumentException::class.java) { PatchSet("p", "d", listOf(op)).validate() }
        bad(PatchOp.BytePatch("../x", 0, "00", "01"))
        bad(PatchOp.BytePatch("/abs", 0, "00", "01"))
        bad(PatchOp.BytePatch("META-INF/CERT.RSA", 0, "00", "01"))
        bad(PatchOp.BytePatch("a//b", 0, "00", "01"))
        bad(PatchOp.BytePatch("a", -1, "00", "01"))
        bad(PatchOp.BytePatch("a", 0, "00", "0102"))
        bad(PatchOp.BytePatch("a", 0, "0", "1"))
        bad(PatchOp.BytePatch("a", 0, "00", "00"))
        bad(PatchOp.ReplaceEntry("a", "nothex", "c"))
        bad(PatchOp.AddEntry("a", "bad id!"))
        assertThrows(IllegalArgumentException::class.java) { PatchSet("p", "d", emptyList()).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            PatchSet("p", "d", listOf(PatchOp.BytePatch("a", 0, "00", "01"), PatchOp.BytePatch("a", 4, "00", "01"))).validate()
        }
        PatchSet("p", "d", listOf(PatchOp.BytePatch("lib/arm64-v8a/libx.so", 0, "00", "01"))).validate()
    }

    @Test
    fun `dex fixup rewrites checksum and signature and refuses other files`() {
        val fixed = DexFixup.fix(dex())
        val adler = Adler32().apply { update(fixed, 12, fixed.size - 12) }.value
        assertEquals(adler, ByteBuffer.wrap(fixed).order(ByteOrder.LITTLE_ENDIAN).getInt(8).toLong() and 0xffffffffL)
        assertThrows(IllegalArgumentException::class.java) { DexFixup.fix(ByteArray(200)) }
        assertThrows(IllegalArgumentException::class.java) { DexFixup.fix(ByteArray(10)) }
        assertTrue(DexFixup.isDex("classes.dex") && DexFixup.isDex("classes12.dex") && !DexFixup.isDex("lib/classes.dex"))
    }
}
