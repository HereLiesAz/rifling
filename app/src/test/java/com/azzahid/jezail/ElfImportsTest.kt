package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.NativeLibraryNeeds
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.2: undefined dynamic symbols (what a native library expects another object to provide), names only. */
class ElfImportsTest {
    private data class Sym(val name: String?, val info: Int, val shndx: Int)

    private val globalFunc = 0x12   // GLOBAL, FUNC
    private val weakNotype = 0x20   // WEAK, NOTYPE
    private val localFunc = 0x02    // LOCAL, FUNC
    private val globalObject = 0x11 // GLOBAL, OBJECT
    private val globalSection = 0x13 // GLOBAL, SECTION (not a name we report)

    /** ELF64: a .dynsym (section 0) linked to a .dynstr (section 1); symbol 0 is the reserved null symbol. */
    private fun elf(symbols: List<Sym>, link: Int = 1): ByteArray {
        val strings = java.io.ByteArrayOutputStream().apply { write(0) }
        val offsets = symbols.map { s ->
            if (s.name == null) 0 else strings.size().also { strings.write(s.name.toByteArray(Charsets.US_ASCII)); strings.write(0) }
        }
        val str = strings.toByteArray()
        val dynstr = 64
        val dynsym = (dynstr + str.size + 7) / 8 * 8
        val symSize = 24 * (symbols.size + 1)
        val sections = dynsym + symSize
        val data = ByteArray(sections + 2 * 64)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyInto(data)
        b.putLong(40, sections.toLong()); b.putShort(58, 64); b.putShort(60, 2)
        str.copyInto(data, dynstr)
        symbols.forEachIndexed { i, s ->
            val at = dynsym + 24 * (i + 1)
            b.putInt(at, offsets[i]); data[at + 4] = s.info.toByte(); b.putShort(at + 6, s.shndx.toShort())
        }
        b.putInt(sections + 4, 11); b.putLong(sections + 24, dynsym.toLong()); b.putLong(sections + 32, symSize.toLong()); b.putInt(sections + 40, link); b.putLong(sections + 56, 24)
        val strSection = sections + 64
        b.putInt(strSection + 4, 3); b.putLong(strSection + 24, dynstr.toLong()); b.putLong(strSection + 32, str.size.toLong())
        return data
    }

    @Test
    fun `undefined global and weak symbols are listed sorted and distinct`() {
        val imports = StaticArtifactReader.elfImports(elf(listOf(
            Sym("malloc", globalFunc, 0),
            Sym("__cxa_finalize", weakNotype, 0),
            Sym("malloc", globalFunc, 0),
            Sym("environ", globalObject, 0),
        )))
        assertEquals(listOf("__cxa_finalize", "environ", "malloc"), imports)
    }

    @Test
    fun `defined local section and unnamed symbols are not imports`() {
        val imports = StaticArtifactReader.elfImports(elf(listOf(
            Sym("defined_here", globalFunc, 1),
            Sym("local_undefined", localFunc, 0),
            Sym("a_section", globalSection, 0),
            Sym(null, globalFunc, 0),
            Sym("free", globalFunc, 0),
        )))
        assertEquals(listOf("free"), imports)
    }

    @Test
    fun `names that are not plain identifiers are skipped`() {
        assertEquals(listOf("ok_name"), StaticArtifactReader.elfImports(elf(listOf(
            Sym("ok_name", globalFunc, 0), Sym("has space", globalFunc, 0), Sym("semi;colon", globalFunc, 0),
        ))))
    }

    @Test
    fun `the list is bounded and deterministic`() {
        val many = (0 until 400).map { Sym("fn%04d".format(it), globalFunc, 0) }
        val imports = StaticArtifactReader.elfImports(elf(many))
        assertEquals(StaticArtifactReader.MAX_ELF_IMPORTS, imports.size)
        assertEquals("fn0000", imports.first())
        assertEquals("fn0255", imports.last())
        assertEquals(imports, StaticArtifactReader.elfImports(elf(many.reversed())))
    }

    @Test
    fun `no dynamic symbol table or no sections means no imports and malformed input is refused`() {
        val none = elf(listOf(Sym("malloc", globalFunc, 0)))
        ByteBuffer.wrap(none).order(ByteOrder.LITTLE_ENDIAN).putShort(60, 0)
        assertTrue(StaticArtifactReader.elfImports(none).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.elfImports(elf(listOf(Sym("x", globalFunc, 0)), link = 9)) }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.elfImports(ByteArray(100)) }
    }

    @Test
    fun `the inventory of an apk records imports with the needs`() {
        val file = File.createTempFile("imports", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("lib/arm64-v8a/libx.so")); zip.write(elf(listOf(Sym("malloc", globalFunc, 0)))); zip.closeEntry()
            }
            val inventory = StaticArtifactReader.read(file)
            assertEquals(listOf(NativeLibraryNeeds("lib/arm64-v8a/libx.so", emptyList(), listOf("malloc"))), inventory.nativeNeeds)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a library without imports keeps the previous shape`() {
        assertNull(NativeLibraryNeeds("lib/x.so", listOf("libc.so")).imports)
    }

    private val weakObject = 0x21 // WEAK, OBJECT
    private val globalNotype = 0x10

    @Test
    fun `defined global and weak functions and objects are the exports`() {
        val exports = StaticArtifactReader.elfExports(elf(listOf(
            Sym("api_init", globalFunc, 1),
            Sym("table", weakObject, 1),
            Sym("api_init", globalFunc, 1),
            Sym("hidden_helper", localFunc, 1),
            Sym("no_type", globalNotype, 1),
            Sym("absolute", globalFunc, 0xfff1),
            Sym("malloc", globalFunc, 0),
            Sym(null, globalFunc, 1),
        )))
        assertEquals(listOf("api_init", "table"), exports)
    }

    @Test
    fun `imports and exports of one library do not overlap`() {
        val symbols = listOf(Sym("malloc", globalFunc, 0), Sym("api_init", globalFunc, 1))
        assertEquals(listOf("malloc"), StaticArtifactReader.elfImports(elf(symbols)))
        assertEquals(listOf("api_init"), StaticArtifactReader.elfExports(elf(symbols)))
    }

    @Test
    fun `exports are bounded and an elf without a symbol table has none`() {
        val many = (0 until 400).map { Sym("fn%04d".format(it), globalFunc, 1) }
        assertEquals(StaticArtifactReader.MAX_ELF_IMPORTS, StaticArtifactReader.elfExports(elf(many)).size)
        val none = elf(listOf(Sym("x", globalFunc, 1)))
        ByteBuffer.wrap(none).order(ByteOrder.LITTLE_ENDIAN).putShort(60, 0)
        assertTrue(StaticArtifactReader.elfExports(none).isEmpty())
    }

    @Test
    fun `the inventory of an apk records exports next to imports`() {
        val file = File.createTempFile("exports", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("lib/arm64-v8a/libx.so"))
                zip.write(elf(listOf(Sym("malloc", globalFunc, 0), Sym("api_init", globalFunc, 1)))); zip.closeEntry()
            }
            assertEquals(
                listOf(NativeLibraryNeeds("lib/arm64-v8a/libx.so", emptyList(), listOf("malloc"), listOf("api_init"))),
                StaticArtifactReader.read(file).nativeNeeds
            )
        } finally {
            file.delete()
        }
    }
}
