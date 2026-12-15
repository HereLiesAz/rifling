package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DexClassInfo
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.2 (partial): class names, hierarchy and member counts are read from DEX class definitions. */
class DexClassesTest {

    /** Two classes: `com.ex.A extends java.lang.Object` (with member counts) and `com.ex.B extends com.ex.A`. */
    private fun dex(): ByteArray {
        val strings = listOf("Lcom/ex/A;", "Ljava/lang/Object;", "Lcom/ex/B;")
        val items = strings.map { byteArrayOf(it.length.toByte()) + it.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) }
        val stringIds = 112; val typeIds = stringIds + 12; val classDefs = typeIds + 12; val stringData = classDefs + 64
        val offsets = items.runningFold(stringData) { acc, item -> acc + item.size }
        val classData = offsets.last()
        val data = ByteArray(classData + 4)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, data.size); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, 3); b.putInt(60, stringIds)
        b.putInt(64, 3); b.putInt(68, typeIds)
        b.putInt(96, 2); b.putInt(100, classDefs)
        strings.indices.forEach { i ->
            b.putInt(stringIds + i * 4, offsets[i])
            b.putInt(typeIds + i * 4, i)
            items[i].copyInto(data, offsets[i])
        }
        // class A
        b.putInt(classDefs, 0); b.putInt(classDefs + 4, 1); b.putInt(classDefs + 8, 1)
        b.putInt(classDefs + 16, -1); b.putInt(classDefs + 24, classData)
        // class B
        val second = classDefs + 32
        b.putInt(second, 2); b.putInt(second + 4, 0x11); b.putInt(second + 8, 0)
        b.putInt(second + 16, -1)
        byteArrayOf(1, 2, 1, 3).copyInto(data, classData) // static fields, instance fields, direct and virtual methods
        return data
    }

    @Test
    fun `class names, superclasses, access flags and member counts are read`() {
        val (classes, truncated) = StaticArtifactReader.dexClasses(dex(), "classes.dex", 10)
        assertEquals(false, truncated)
        assertEquals(
            listOf(
                DexClassInfo("classes.dex", "com.ex.A", "java.lang.Object", 1, 1, 2, 1, 3),
                DexClassInfo("classes.dex", "com.ex.B", "com.ex.A", 0x11, 0, 0, 0, 0),
            ),
            classes
        )
    }

    @Test
    fun `the limit truncates and says so`() {
        val (classes, truncated) = StaticArtifactReader.dexClasses(dex(), "classes.dex", 1)
        assertEquals(1, classes.size)
        assertTrue(truncated)
    }

    @Test
    fun `a malformed table is refused rather than read out of bounds`() {
        val bad = dex()
        ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(100, bad.size - 8)
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexClasses(bad, "classes.dex", 10) }
        val badClass = dex()
        ByteBuffer.wrap(badClass).order(ByteOrder.LITTLE_ENDIAN).putInt(136, 99) // class type index out of range
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexClasses(badClass, "classes.dex", 10) }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexClasses(ByteArray(200), "classes.dex", 10) }
    }

    @Test
    fun `an overlong class data header is refused`() {
        val bad = dex()
        val offset = bad.size - 4
        bad[offset] = 0x80.toByte(); bad[offset + 1] = 0x80.toByte(); bad[offset + 2] = 0x80.toByte(); bad[offset + 3] = 0x80.toByte()
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexClasses(bad, "classes.dex", 10) }
    }

    private fun apk(): File {
        val file = File.createTempFile("dexclasses", ".apk")
        ZipOutputStream(file.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("classes.dex")); zip.write(dex()); zip.closeEntry() }
        return file
    }

    @Test
    fun `the inventory of an apk lists its classes and mcp serves them`() = runBlocking {
        val file = apk()
        try {
            val inventory = StaticArtifactReader.read(file)
            assertEquals(listOf("com.ex.A", "com.ex.B"), inventory.dexClasses!!.map { it.name })
            val session = DiagnosticSession("example.app", 10000L, stopped = true, staticArtifact = inventory)
            val page = McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:10000:null","section":"dex_classes"}}}"""
            ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals(2, page["total"]!!.jsonPrimitive.int)
            assertEquals("com.ex.A", page["items"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
        } finally {
            file.delete()
        }
    }
}
