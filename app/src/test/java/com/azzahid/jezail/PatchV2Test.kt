package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchPrecondition
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.features.managers.ApkPatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PatchV2Test {
    @Test
    fun `v1 patch documents retain their original shape and semantics`() {
        val bundle = PatchBundleReader.read(
            """{"format":"rifling-patch-set-1","id":"legacy","description":"v1","ops":[{"type":"add","path":"assets/a","content":"YQ=="}]}"""
                .toByteArray()
        )
        assertEquals(1, bundle.patchSet.formatVersion)
        assertTrue(bundle.patchSet.preconditions.isEmpty())
    }

    @Test
    fun `v2 reader requires and retains class and containing DEX fingerprints`() {
        val dex = dexWithOneClass()
        val classHash = StaticArtifactReader.dexClassBytes(dex, "classes.dex", 10, 1024, 1024).first.single().sha256
        val dexHash = sha(dex)
        val document = """
            {
              "format":"rifling-patch-set-2",
              "id":"guarded",
              "description":"v2",
              "preconditions":[
                {"type":"dexClass","path":"classes.dex","class":"Lx;","dexSha256":"$dexHash","classSha256":"$classHash"}
              ],
              "ops":[{"type":"add","path":"assets/a","content":"YQ=="}]
            }
        """.trimIndent()
        val patch = PatchBundleReader.read(document.toByteArray()).patchSet
        assertEquals(2, patch.formatVersion)
        assertEquals(
            PatchPrecondition("classes.dex", "Lx;", dexHash, classHash),
            patch.preconditions.single(),
        )
    }

    @Test
    fun `v2 patch applies only while both the selected class and whole DEX still match`() {
        val dir = Files.createTempDirectory("patch-v2").toFile()
        try {
            val dex = dexWithOneClass()
            val classHash = StaticArtifactReader.dexClassBytes(dex, "classes.dex", 10, 1024, 1024).first.single().sha256
            val precondition = PatchPrecondition("classes.dex", "Lx;", sha(dex), classHash)
            val input = apk(dir, dex)
            val valid = PatchSet(
                "guarded", "v2", listOf(PatchOp.AddEntry("assets/a", "payload")),
                formatVersion = 2, preconditions = listOf(precondition),
            )
            val output = File(dir, "out.apk")
            ApkPatcher.apply(input, valid, mapOf("payload" to byteArrayOf(1)), output, null)
            assertTrue(output.isFile)

            val wrongClass = valid.copy(preconditions = listOf(precondition.copy(expectedClassSha256 = "0".repeat(64))))
            assertThrows(IllegalArgumentException::class.java) {
                ApkPatcher.apply(input, wrongClass, mapOf("payload" to byteArrayOf(1)), File(dir, "wrong-class.apk"), null)
            }
            val changedDex = dex.copyOf().also { it[it.lastIndex - 1] = (it[it.lastIndex - 1].toInt() xor 1).toByte() }
            val changedInput = apk(dir, changedDex, "changed.apk")
            assertThrows(IllegalArgumentException::class.java) {
                ApkPatcher.apply(changedInput, valid, mapOf("payload" to byteArrayOf(1)), File(dir, "wrong-dex.apk"), null)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun apk(dir: File, dex: ByteArray, name: String = "input.apk"): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(dex)
            zip.closeEntry()
        }
        return file
    }

    private fun dexWithOneClass(): ByteArray {
        val data = ByteArray(161)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, data.size)
        b.putInt(36, 112)
        b.putInt(40, 0x12345678)
        b.putInt(56, 1); b.putInt(60, 112)
        b.putInt(64, 1); b.putInt(68, 116)
        b.putInt(96, 1); b.putInt(100, 120)
        b.putInt(112, 152)
        b.putInt(116, 0)
        b.putInt(120, 0)
        b.putInt(124, 1)
        b.putInt(128, -1)
        b.putInt(132, 0)
        b.putInt(136, -1)
        b.putInt(140, 0)
        b.putInt(144, 157)
        b.putInt(148, 0)
        byteArrayOf(3, 'L'.code.toByte(), 'x'.code.toByte(), ';'.code.toByte(), 0).copyInto(data, 152)
        byteArrayOf(0, 0, 0, 0).copyInto(data, 157)
        return data
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
