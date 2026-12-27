package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DexClassInfo
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.google.gson.Gson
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
    private fun dex(applicationSuperclass: Boolean = false): ByteArray {
        val strings = listOf("Lcom/ex/A;", "Ljava/lang/Object;", "Lcom/ex/B;", "Landroid/app/Application;")
        val items = strings.map { byteArrayOf(it.length.toByte()) + it.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) }
        val stringIds = 112; val typeIds = stringIds + 16; val classDefs = typeIds + 16; val stringData = classDefs + 64
        val offsets = items.runningFold(stringData) { acc, item -> acc + item.size }
        val classData = offsets.last()
        val data = ByteArray(classData + 22)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, data.size); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, 4); b.putInt(60, stringIds)
        b.putInt(64, 4); b.putInt(68, typeIds)
        b.putInt(96, 2); b.putInt(100, classDefs)
        strings.indices.forEach { i ->
            b.putInt(stringIds + i * 4, offsets[i])
            b.putInt(typeIds + i * 4, i)
            items[i].copyInto(data, offsets[i])
        }
        // class A
        b.putInt(classDefs, 0); b.putInt(classDefs + 4, 1); b.putInt(classDefs + 8, if (applicationSuperclass) 3 else 1)
        b.putInt(classDefs + 16, -1); b.putInt(classDefs + 24, classData)
        // class B
        val second = classDefs + 32
        b.putInt(second, 2); b.putInt(second + 4, 0x11); b.putInt(second + 8, 0)
        b.putInt(second + 16, -1)
        byteArrayOf(1, 2, 1, 3, 0, 1, 0, 1, 1, 1, 0, 1, 0, 0, 1, 0, 1, 1, 0, 1, 1, 0).copyInto(data, classData)
        return data
    }

    private fun dexWithCodeItem(): ByteArray {
        val original = dex()
        val b = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        val classDefs = b.getInt(100)
        val classData = b.getInt(classDefs + 24)
        val codeOffset = (classData + 23 + 3) and -4
        val out = ByteArray(codeOffset + 18)
        original.copyInto(out, 0, 0, classData + 12)
        out[classData + 12] = (codeOffset and 0x7f or 0x80).toByte()
        out[classData + 13] = (codeOffset ushr 7).toByte()
        original.copyInto(out, classData + 14, classData + 13, original.size)
        val data = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        data.putInt(32, out.size)
        data.putShort(codeOffset, 1)
        data.putShort(codeOffset + 2, 0)
        data.putShort(codeOffset + 4, 0)
        data.putShort(codeOffset + 6, 0)
        data.putInt(codeOffset + 8, 0)
        data.putInt(codeOffset + 12, 1)
        data.putShort(codeOffset + 16, 0x000e)
        return out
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
    fun `class byte records are exact source ranges with independently reproducible digests`() {
        val dex = dex()
        val (records, truncated) = StaticArtifactReader.dexClassBytes(dex, "classes.dex", 10, 1024 * 1024, 1024 * 1024)
        assertEquals(false, truncated)
        assertEquals(listOf("com.ex.A", "com.ex.B"), records.map { it.name })
        records.forEach { record ->
            assertEquals(32, record.classDefBytes.size)
            assertEquals(dex.copyOfRange(record.classDefOffset.toInt(), record.classDefOffset.toInt() + 32).toList(),
                record.classDefBytes.toList())
            val dataOffset = record.classDataOffset
            if (dataOffset == null) assertTrue(record.classDataBytes.isEmpty())
            else assertEquals(record.classDataBytes.toList(),
                dex.copyOfRange(dataOffset.toInt(), dataOffset.toInt() + record.classDataBytes.size).toList())
            val digest = java.security.MessageDigest.getInstance("SHA-256").apply {
                update(record.classDefBytes); update(record.classDataBytes)
                record.methodCodeBytes.forEach { update(it.instructionsBytes) }
            }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(digest, record.sha256)
        }
        assertEquals(22, records.first().classDataBytes.size)
        assertTrue(records.first().classDataOffset != null)
    }

    @Test
    fun `class records retain exact method instruction bytes and offsets`() {
        val source = dexWithCodeItem()
        val record = StaticArtifactReader.dexClassBytes(source, "classes.dex", 10, 1024 * 1024, 1024 * 1024).first.first()
        val method = record.methodCodeBytes.single()
        assertEquals(0L, method.methodIndex)
        assertEquals(source.copyOfRange(method.instructionsOffset.toInt(), method.instructionsOffset.toInt() + 2).toList(),
            method.instructionsBytes.toList())
        assertEquals(listOf(0x0e.toByte(), 0.toByte()), method.instructionsBytes.toList())
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(method.instructionsBytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }, method.sha256)
        assertEquals(source.copyOfRange(method.codeItemOffset.toInt() + 16, method.codeItemOffset.toInt() + 18).toList(),
            method.instructionsBytes.toList())
    }

    @Test
    fun `class byte extraction reports a bounded result as truncated`() {
        val (records, truncated) = StaticArtifactReader.dexClassBytes(dex(), "classes.dex", 1, 1024, 1024)
        assertEquals(1, records.size)
        assertTrue(truncated)
    }

    @Test
    fun `manifest declared Application subclass resolves through DEX superclass hierarchy`() {
        val file = File.createTempFile("application-class", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(AxmlFixtures.manifestWithApplicationClass("com.ex.A"))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("classes.dex"))
                zip.write(dex(applicationSuperclass = true))
                zip.closeEntry()
            }
            val inventory = StaticArtifactReader.read(file)
            assertEquals("CUSTOM_APPLICATION_SUBCLASS", inventory.applicationClass?.status)
            assertEquals("com.ex.A", inventory.applicationClass?.resolvedName)
            assertEquals(listOf("com.ex.A", "android.app.Application"), inventory.applicationClass?.superclassChain)
        } finally { file.delete() }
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
        val classDefs = ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).getInt(100)
        val offset = ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).getInt(classDefs + 24)
        repeat(6) { bad[offset + it] = 0x80.toByte() }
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
            val bytePage = McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:10000:null","section":"dex_class_bytes"}}}"""
            ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals(2, bytePage["total"]!!.jsonPrimitive.int)
            val applicationPage = McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:10000:null","section":"application_class"}}}"""
            ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals("MANIFEST_MISSING",
                applicationPage["items"]!!.jsonArray[0].jsonObject["status"]!!.jsonPrimitive.content)
            val roundTrip = Gson().fromJson(Gson().toJson(inventory), com.azzahid.jezail.core.data.models.StaticArtifactInventory::class.java)
            assertEquals(inventory.dexClassBytes!!.map { it.sha256 }, roundTrip.dexClassBytes!!.map { it.sha256 })
            assertEquals(inventory.dexClassBytes!!.first().classDataBytes.toList(),
                roundTrip.dexClassBytes!!.first().classDataBytes.toList())
            val abiPage = McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:10000:null","section":"abis"}}}"""
            ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals(0, abiPage["total"]!!.jsonPrimitive.int)
        } finally {
            file.delete()
        }
    }
}
