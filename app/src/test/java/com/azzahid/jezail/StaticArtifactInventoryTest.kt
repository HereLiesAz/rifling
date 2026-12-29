package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.azzahid.jezail.core.data.models.StaticSymbol
import com.azzahid.jezail.core.data.models.StaticNameMappingReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.security.MessageDigest

class StaticArtifactInventoryTest {
    /** Small fixed-layout method reference fixture; no APK code is executed. */
    private fun dex(): ByteArray {
        val data = ByteArray(152)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, 152); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, 2); b.putInt(60, 112)
        b.putInt(64, 1); b.putInt(68, 120)
        b.putInt(88, 1); b.putInt(92, 124)
        b.putInt(112, 132); b.putInt(116, 140); b.putInt(120, 0)
        b.putShort(124, 0); b.putShort(126, 0); b.putInt(128, 1)
        byteArrayOf(5, 76, 120, 47, 121, 59, 0).copyInto(data, 132)
        byteArrayOf(4, 119, 111, 114, 107, 0).copyInto(data, 140)
        return data
    }


    /** One DEX class with one method whose code item and instruction bytes occupy known source ranges. */
    private fun classBytesDex(): ByteArray {
        val data = ByteArray(212)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\\n035\\u0000".toByteArray().copyInto(data)
        b.putInt(32, data.size); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, 1); b.putInt(60, 112)
        b.putInt(64, 1); b.putInt(68, 116)
        b.putInt(96, 1); b.putInt(100, 120)
        b.putInt(112, 152) // string_id -> string_data_item
        b.putInt(116, 0) // type_id -> descriptor string
        b.putInt(120, 0) // class_idx
        b.putInt(124, 1) // access_flags
        b.putInt(128, -1) // superclass_idx = NO_INDEX
        b.putInt(144, 160) // class_data_off
        data[152] = 5 // UTF-16 size of "Lx/y;"
        "Lx/y;".toByteArray().copyInto(data, 153)
        data[158] = 0
        byteArrayOf(0, 0, 1, 0, 0, 1, 0xC0.toByte(), 0x01).copyInto(data, 160)
        b.putInt(204, 2) // code_item.insns_size
        byteArrayOf(0x12, 0, 0x0e, 0).copyInto(data, 208)
        return data
    }

    /** ELF64 string table plus one defined function and one undefined import. */
    private fun elf(): ByteArray {
        val data = ByteArray(512)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyInto(data)
        b.putShort(16, 3); b.putShort(18, 183)
        b.putLong(40, 64); b.putShort(58, 64); b.putShort(60, 4)
        b.putInt(132, 3); b.putLong(152, 320); b.putLong(160, 32)
        b.putInt(196, 11); b.putLong(216, 352); b.putLong(224, 72)
        b.putInt(232, 1); b.putLong(248, 24)
        b.putInt(260, 1); b.putLong(264, 6); b.putLong(272, 0x1000)
        b.putLong(280, 480); b.putLong(288, 16)
        "\u0000owned_fn\u0000external_fn\u0000".toByteArray().copyInto(data, 320)
        b.putInt(376, 1); data[380] = 0x12; b.putShort(382, 3)
        b.putLong(384, 0x1004); b.putLong(392, 8)
        b.putInt(400, 10); data[404] = 0x12; b.putShort(406, 0)
        return data
    }


    @Test fun extractsExactDexClassAndMethodInstructionRangesWithIndependentDigests() {
        val data = classBytesDex()
        val (classes, truncated) = StaticArtifactReader.dexClassBytes(data, "classes.dex", 10, 1024, 1024)
        assertTrue(!truncated)
        val result = classes.single()
        assertEquals("x.y", result.name)
        assertEquals("classes.dex", result.dexFile)
        assertEquals(120L, result.classDefOffset)
        assertTrue(result.classDefBytes.contentEquals(data.copyOfRange(120, 152)))
        assertEquals(160L, result.classDataOffset)
        assertTrue(result.classDataBytes.contentEquals(data.copyOfRange(160, 168)))
        val method = result.methodCodeBytes.single()
        assertEquals(0L, method.methodIndex)
        assertEquals(192L, method.codeItemOffset)
        assertEquals(208L, method.instructionsOffset)
        assertTrue(method.instructionsBytes.contentEquals(data.copyOfRange(208, 212)))
        val methodHash = MessageDigest.getInstance("SHA-256").digest(data.copyOfRange(208, 212))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(methodHash, method.sha256)
        val classHash = MessageDigest.getInstance("SHA-256").apply {
            update(data.copyOfRange(120, 152))
            update(data.copyOfRange(160, 168))
            update(data.copyOfRange(208, 212))
        }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(classHash, result.sha256)
    }

    @Test fun classByteExtractionReportsBudgetTruncationInsteadOfPartialClasses() {
        val data = classBytesDex()
        val (classes, truncated) = StaticArtifactReader.dexClassBytes(data, "classes.dex", 10, 43, 1024)
        assertTrue(classes.isEmpty())
        assertTrue(truncated)
    }

    @Test fun malformedDexClassCodeRangeIsRejected() {
        val data = classBytesDex()
        // The method's ULEB128 code_off starts after the four class-data counts and two method fields.
        data[166] = 0xF0.toByte()
        data[167] = 0x01
        assertThrows(IllegalArgumentException::class.java) {
            StaticArtifactReader.dexClassBytes(data, "classes.dex", 10, 1024, 1024)
        }
    }

    @Test fun readsDexMethodReference() {
        assertEquals(listOf("x.y.work") to false, StaticArtifactReader.dexNames(dex(), 10))
        assertEquals(emptyList<String>() to true, StaticArtifactReader.dexNames(dex(), 0))
    }

    @Test fun readsOnlyDefinedElfFunction() {
        val result = StaticArtifactReader.elfSymbols(elf(), "lib/arm64-v8a/libsample.so", 10)
        assertEquals(listOf(StaticSymbol("lib/arm64-v8a/libsample.so", "owned_fn",
            "ELF_DEFINED_FUNCTION", 0x1004L, 8L)) to false, result)
    }

    @Test fun exactLibraryAndHalfOpenRangesPreserveAliases() {
        val library = "lib/arm64-v8a/libsample.so"
        val other = "lib/x86_64/libsample.so"
        val one = StaticSymbol(library, "one", "ELF_DEFINED_FUNCTION", 0x1000, 8)
        val alias = one.copy(name = "alias")
        val zero = one.copy(name = "zero", virtualAddress = 0x1008, byteSize = 0)
        val unknown = one.copy(name = "unknown", virtualAddress = null, byteSize = null)
        val report = StaticArtifactInventory("fingerprint", emptyList(), listOf(library, other),
            listOf(one, alias, zero, unknown, one.copy(container = other)), emptyList(), false)
        assertEquals(listOf("alias", "one"), report.resolveNative(library, 0x1007).map { it.name })
        assertEquals(listOf("zero"), report.resolveNative(library, 0x1008).map { it.name })
        assertTrue(report.resolveNative(library, 0x1009).isEmpty())
        assertTrue(report.resolveNative("libsample.so", 0x1000).isEmpty())
        assertTrue(report.resolveNative(library, -1).isEmpty())
    }

    @Test fun nonExecutableSectionRetainsNameWithoutAddressRange() {
        val data = elf()
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putLong(264, 2)
        val symbol = StaticArtifactReader.elfSymbols(data, "libsample.so", 10).first.single()
        assertEquals("owned_fn", symbol.name)
        assertEquals(null, symbol.virtualAddress)
        assertEquals(null, symbol.byteSize)
    }

    @Test fun malformedOffsetsAreRejected() {
        val badDex = dex()
        ByteBuffer.wrap(badDex).order(ByteOrder.LITTLE_ENDIAN).putInt(92, -1)
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexNames(badDex, 10) }
        val badElf = elf()
        ByteBuffer.wrap(badElf).order(ByteOrder.LITTLE_ENDIAN).putLong(216, Long.MAX_VALUE)
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.elfSymbols(badElf, "libsample.so", 10) }
    }

    @Test fun archiveRetainsBothKindsAndOmitsOtherEntries() {
        val file = File.createTempFile("inventory-test", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                listOf("classes.dex" to dex(), "lib/arm64-v8a/libsample.so" to elf(),
                    "assets/ignored" to byteArrayOf(1)).forEach { (name, data) ->
                    zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
                }
            }
            val report = StaticArtifactReader.read(file)
            assertEquals(listOf("classes.dex"), report.dexFiles)
            assertEquals(listOf("lib/arm64-v8a/libsample.so"), report.nativeLibraries)
            assertEquals(listOf("arm64-v8a"), report.abis)
            assertEquals(setOf("x.y.work", "owned_fn"), report.symbols.map { it.name }.toSet())
            assertEquals(64, report.sha256.length)
            assertTrue(report.skippedEntries.isEmpty())
        } finally { file.delete() }
    }

    @Test fun mappingRetainsAmbiguousOriginalsAndQualifiedInlineNames() {
        val mapping = StaticNameMappingReader.read("""
            sample.Controller -> a:
                int count -> a
                1:4:void refresh():10:13 -> b
                1:4:void sample.Helper.update():20:23 -> b
                void close() -> c
        """.trimIndent().byteInputStream())
        assertEquals(listOf("sample.Controller"), mapping.originals("a"))
        assertEquals(listOf("sample.Controller.refresh", "sample.Helper.update"), mapping.originals("a.b"))
        assertEquals(listOf("sample.Controller.close"), mapping.originals("a.c"))
        assertTrue(mapping.originals("a.a").isEmpty())
    }
}
