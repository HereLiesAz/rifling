package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.features.managers.PatchWorkspace
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** The patch-set document and the workspace runner that ties reading, patching, signing and provenance together. */
@OptIn(ExperimentalEncodingApi::class)
class PatchWorkspaceTest {

    private lateinit var dir: File

    @Before
    fun setup() {
        dir = Files.createTempDirectory("workspace").toFile()
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private fun b64(bytes: ByteArray) = Base64.encode(bytes)
    private val expectedHex = PatchFixtures.hex(PatchFixtures.dex().copyOfRange(120, 124))

    private fun bundle(vararg ops: String, format: String = "rifling-patch-set-1", extra: String = "") =
        """{"format":"$format","id":"debug-variant","description":"test","ops":[${ops.joinToString(",")}]$extra}""".toByteArray()

    private val bytesOp = """{"type":"bytes","path":"classes.dex","offset":120,"expected":"$expectedHex","replacement":"09090909"}"""

    @Test
    fun `all four operation types are read, with content ids for the supplied bytes`() {
        val m = PatchFixtures.manifest
        val doc = bundle(
            bytesOp,
            """{"type":"replace","path":"AndroidManifest.xml","expectedSha256":"${PatchFixtures.sha(m)}","content":"${b64(byteArrayOf(7, 7))}"}""",
            """{"type":"add","path":"assets/probe.json","content":"${b64("{}".toByteArray())}"}""",
            """{"type":"remove","path":"assets/a.txt","expectedSha256":"${PatchFixtures.sha(PatchFixtures.asset)}"}"""
        )
        val read = PatchBundleReader.read(doc)
        assertEquals("debug-variant", read.patchSet.id)
        assertEquals(4, read.patchSet.ops.size)
        assertTrue(read.patchSet.ops[0] is PatchOp.BytePatch)
        assertEquals(setOf("c1", "c2"), read.contents.keys)
        assertArrayEquals(byteArrayOf(7, 7), read.contents["c1"])
    }

    @Test
    fun `a document with the wrong shape is refused`() {
        listOf(
            "not json".toByteArray(),
            "[]".toByteArray(),
            bundle(bytesOp, format = "other"),
            bundle(bytesOp, extra = ""","run":"x""""),
            bundle(),
            bundle("""{"type":"bytes","path":"classes.dex","offset":"120","expected":"00","replacement":"01"}"""),
            bundle("""{"type":"bytes","path":"classes.dex","offset":1,"expected":"00","replacement":"01","extra":1}"""),
            bundle("""{"type":"exec","path":"x"}"""),
            bundle("""{"type":"add","path":"a","content":"!!!not base64!!!"}"""),
            bundle("""{"type":"add","path":"../a","content":"AA=="}"""),
            bundle("""{"type":"add","path":"META-INF/x.SF","content":"AA=="}"""),
        ).forEachIndexed { i, doc ->
            assertThrows("document $i", IllegalArgumentException::class.java) { PatchBundleReader.read(doc) }
        }
    }

    @Test
    fun `an unsigned build produces the artifact and a provenance document`() {
        val apk = PatchFixtures.apk(dir)
        val result = PatchWorkspace.build(apk, bundle(bytesOp), null, null, null, File(dir, "scratch"))
        assertTrue(result.output.isFile)
        assertFalse(result.provenance.signed)
        assertTrue(result.provenanceJson.contains(result.provenance.outputSha256))
        assertArrayEquals(byteArrayOf(9, 9, 9, 9), PatchFixtures.readEntry(result.output, "classes.dex")!!.copyOfRange(120, 124))
    }

    @Test
    fun `the result is compared with its input through the build comparison and the record carries it`() {
        val result = PatchWorkspace.build(PatchFixtures.apk(dir), bundle(bytesOp), null, null, null, File(dir, "scratch"))
        val comparison = result.comparison!!
        assertFalse(comparison.identicalArchives)
        val kinds = comparison.entries.associate { it.path to it.kind }
        assertEquals(com.azzahid.jezail.core.data.models.BuildEntryChangeKind.MODIFIED, kinds["classes.dex"])
        assertEquals(com.azzahid.jezail.core.data.models.BuildEntryChangeKind.UNCHANGED, kinds["AndroidManifest.xml"])
        assertEquals(com.azzahid.jezail.core.data.models.BuildEntryChangeKind.UNCHANGED, kinds["lib/arm64-v8a/libx.so"])
        assertTrue(result.provenanceJson.contains("\"buildComparison\""))
        assertEquals(result.provenance.inputSha256, comparison.baselineSha256)
        assertEquals(result.provenance.outputSha256, comparison.candidateSha256)
    }

    @Test
    fun `a signed build with a pkcs12 keystore verifies`() {
        val identity = PatchFixtures.testIdentity()
        val pass = "build-pass".toCharArray()
        val keystore = File(dir, "dev.p12")
        KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("dev", identity.privateKey, pass, identity.certificates.toTypedArray())
        }.also { store -> keystore.outputStream().use { store.store(it, pass) } }
        val result = PatchWorkspace.build(PatchFixtures.apk(dir), bundle(bytesOp), keystore, pass, null, File(dir, "scratch"), minSdk = 24)
        assertTrue(result.provenance.signed)
        assertEquals(ApkSignatureStatus.VERIFIED, result.provenance.signatureVerification!!.status)
    }

    @Test
    fun `a keystore without a passphrase, or a passphrase without a keystore, is refused`() {
        val apk = PatchFixtures.apk(dir)
        assertThrows(IllegalArgumentException::class.java) {
            PatchWorkspace.build(apk, bundle(bytesOp), File(dir, "k.p12"), null, null, File(dir, "s"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PatchWorkspace.build(apk, bundle(bytesOp), null, "x".toCharArray(), null, File(dir, "s"))
        }
    }

    @Test
    fun `a patch that does not match the apk produces nothing`() {
        val apk = PatchFixtures.apk(dir)
        val wrong = """{"type":"bytes","path":"classes.dex","offset":120,"expected":"ffffffff","replacement":"09090909"}"""
        val scratch = File(dir, "scratch")
        assertThrows(IllegalArgumentException::class.java) { PatchWorkspace.build(apk, bundle(wrong), null, null, null, scratch) }
        assertFalse(File(scratch, "patched.apk").exists())
    }

    @Test
    fun `the output name is restricted`() {
        val apk = PatchFixtures.apk(dir)
        listOf("../x.apk", "x.txt", "a b.apk", "").forEach {
            assertThrows("name '$it'", IllegalArgumentException::class.java) {
                PatchWorkspace.build(apk, bundle(bytesOp), null, null, null, File(dir, "s"), outputName = it)
            }
        }
    }
}
