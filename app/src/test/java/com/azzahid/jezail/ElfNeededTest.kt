package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.NativeLibraryNeeds
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.2 (partial): the shared libraries a native library asks for, from its dynamic section. */
class ElfNeededTest {

    /** ELF64 with a dynamic section: DT_NEEDED libc.so, DT_SONAME (ignored), DT_NEEDED libm.so, then the terminator. */
    private fun elf(needed1: Long = 1, needed2: Long = 9): ByteArray {
        val strings = "\u0000libc.so\u0000libm.so\u0000".toByteArray(Charsets.US_ASCII)
        val data = ByteArray(64 + 24 + 64 /* dynamic: 4 entries */ + 3 * 64)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyInto(data)
        val dynstr = 64L; val dynamic = 88L; val sections = dynamic + 64
        b.putLong(40, sections); b.putShort(58, 64); b.putShort(60, 3)
        strings.copyInto(data, dynstr.toInt())
        fun entry(i: Int, tag: Long, value: Long) { b.putLong((dynamic + i * 16).toInt(), tag); b.putLong((dynamic + i * 16 + 8).toInt(), value) }
        entry(0, 1, needed1); entry(1, 14, 1); entry(2, 1, needed2); entry(3, 0, 0)
        val dynSection = (sections + 64).toInt()
        b.putInt(dynSection + 4, 6); b.putLong(dynSection + 24, dynamic); b.putLong(dynSection + 32, 64); b.putInt(dynSection + 40, 2)
        val strSection = (sections + 128).toInt()
        b.putInt(strSection + 4, 3); b.putLong(strSection + 24, dynstr); b.putLong(strSection + 32, strings.size.toLong())
        return data
    }

    @Test
    fun `needed libraries are read in order and other dynamic tags are ignored`() {
        assertEquals(listOf("libc.so", "libm.so"), StaticArtifactReader.elfNeeded(elf()))
    }

    @Test
    fun `a name offset outside the string table is skipped`() {
        assertEquals(listOf("libm.so"), StaticArtifactReader.elfNeeded(elf(needed1 = 9999)))
    }

    @Test
    fun `an elf without sections has no needs, and a malformed one is refused`() {
        val none = elf()
        ByteBuffer.wrap(none).order(ByteOrder.LITTLE_ENDIAN).putShort(60, 0)
        assertTrue(StaticArtifactReader.elfNeeded(none).isEmpty())
        val bad = elf()
        ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putLong(40, bad.size.toLong() - 10)
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.elfNeeded(bad) }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.elfNeeded(ByteArray(100)) }
    }

    @Test
    fun `the inventory of an apk records the needs per native library`() {
        val file = File.createTempFile("needs", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("lib/arm64-v8a/libx.so")); zip.write(elf()); zip.closeEntry()
            }
            val inventory = StaticArtifactReader.read(file)
            assertEquals(listOf(NativeLibraryNeeds("lib/arm64-v8a/libx.so", listOf("libc.so", "libm.so"))), inventory.nativeNeeds)
        } finally {
            file.delete()
        }
    }
}
