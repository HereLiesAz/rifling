package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.features.managers.ApkPatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.Adler32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.4-P3.6: replacing whole instructions of one named method, with the same checks a byte patch gets and more. */
class DexMethodPatchTest {
    private lateinit var dir: File
    private val invokeB = intArrayOf(0x0071, 1, 0)
    private val units = invokeB + invokeB + intArrayOf(0x000e) // two calls then return-void
    private val dex = DexFixtures.callDex(units)

    private val firstInvokeHex = "710001000000"
    private val nops = "000000000000"

    @Before fun setup() { dir = Files.createTempDirectory("dex-method").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    private fun apk(): File {
        val file = File(dir, "app.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(PatchFixtures.manifest); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(dex); zip.closeEntry()
        }
        return file
    }

    private fun op(offset: Long = 0, expected: String = firstInvokeHex, replacement: String = nops, method: String = "com.ex.A.run") =
        PatchOp.DexMethodPatch("classes.dex", method, offset, expected, replacement)

    private fun set(vararg ops: PatchOp) = PatchSet("dex-method", "nops a call", ops.toList())

    private fun callCount(out: File): Int =
        StaticArtifactReader.dexCallEdges(PatchFixtures.readEntry(out, "classes.dex")!!, "classes.dex", 10).first.sumOf { it.count }

    @Test fun `a call is replaced by nops, the header is fixed and everything else is untouched`() {
        val out = File(dir, "out.apk")
        assertEquals(2, StaticArtifactReader.dexCallEdges(dex, "classes.dex", 10).first.single().count)
        val provenance = ApkPatcher.apply(apk(), set(op()), emptyMap(), out, signing = null)
        assertEquals(1, callCount(out))
        val patched = PatchFixtures.readEntry(out, "classes.dex")!!
        val adler = Adler32().apply { update(patched, 12, patched.size - 12) }.value
        assertEquals(adler, ByteBuffer.wrap(patched).order(ByteOrder.LITTLE_ENDIAN).getInt(8).toLong() and 0xffffffffL)
        val changed = dex.indices.filter { dex[it] != patched[it] }
        assertTrue("only the call's six bytes and the header digests differ: ${changed.size}", changed.size <= 6 + 4 + 20)
        assertEquals("classes.dex", provenance.applied.single().path)
        assertEquals("dex-method", provenance.applied.single().type)
        assertTrue(provenance.applied.single().detail!!.contains("com.ex.A.run @0 (3 units)"))
    }

    @Test fun `several patches on one dex entry apply in order`() {
        val out = File(dir, "out.apk")
        ApkPatcher.apply(apk(), set(op(offset = 0), op(offset = 3)), emptyMap(), out, signing = null)
        assertEquals(0, callCount(out))
    }

    @Test fun `bytes that are not the expected ones abort without output`() {
        val out = File(dir, "out.apk")
        assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(apk(), set(op(expected = "720001000000")), emptyMap(), out, signing = null)
        }
        assertFalse(out.exists())
    }

    @Test fun `a range that starts or ends inside an instruction is refused`() {
        val out = File(dir, "out.apk")
        for (bad in listOf(op(offset = 1, expected = "010000000000", replacement = nops), op(offset = 0, expected = "7100", replacement = "0000"))) {
            assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(apk(), set(bad), emptyMap(), out, signing = null) }
            assertFalse(out.exists())
        }
    }

    @Test fun `a patch past the end of the method is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(apk(), set(op(offset = 5, expected = "0e000000", replacement = "00000000")), emptyMap(), File(dir, "o.apk"), signing = null)
        }
    }

    @Test fun `an unknown method is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(apk(), set(op(method = "com.ex.A.missing")), emptyMap(), File(dir, "o.apk"), signing = null)
        }
    }

    @Test fun `only well formed method patches pass validation and they cannot be mixed with others on the entry`() {
        assertThrows(IllegalArgumentException::class.java) { set(op(expected = "71000100000", replacement = "0000000000")).validate() }  // odd hex
        assertThrows(IllegalArgumentException::class.java) { set(op(expected = "710001", replacement = "000000")).validate() }          // not whole units
        assertThrows(IllegalArgumentException::class.java) { set(op(replacement = "0000")).validate() }                                  // length differs
        assertThrows(IllegalArgumentException::class.java) { set(op(replacement = firstInvokeHex)).validate() }                         // changes nothing
        assertThrows(IllegalArgumentException::class.java) { set(op(method = "com.ex.A.run; reboot")).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.DexMethodPatch("assets/a.txt", "a.B.c", 0, firstInvokeHex, nops)).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(op(), PatchOp.BytePatch("classes.dex", 120, "00", "01")).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(op(offset = -1)).validate() }
        set(op(), op(offset = 3)).validate()
    }

    @Test fun `the patch document can carry the operation and refuses malformed ones`() {
        fun doc(vararg o: String) = """{"format":"rifling-patch-set-1","id":"d","description":"d","ops":[${o.joinToString(",")}]}""".toByteArray()
        val good = """{"type":"dexMethod","path":"classes.dex","method":"com.ex.A.run","unitOffset":0,"expected":"$firstInvokeHex","replacement":"$nops"}"""
        val read = PatchBundleReader.read(doc(good)).patchSet.ops.single() as PatchOp.DexMethodPatch
        assertEquals(listOf("com.ex.A.run", 0L), listOf(read.method, read.unitOffset))
        for (bad in listOf(
            good.replace("\"unitOffset\":0", "\"unitOffset\":\"0\""),
            good.replace("\"method\":\"com.ex.A.run\",", ""),
            good.dropLast(1) + ""","extra":1}""",
            good.replace("classes.dex", "assets/a.txt"),
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { PatchBundleReader.read(doc(bad)) }
        }
    }
}
