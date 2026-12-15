package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DexMethodRef
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

/** P3.2: method references with their return and parameter types, from the DEX method, proto and type-list tables. */
class DexMethodRefsTest {

    /**
     * `com.ex.A.run(int, String): void` and `com.ex.A.get(): int`, laid out by hand:
     * header 0-112, string ids 112, type ids 140, proto ids 156, method ids 180, parameter type list 196 (room for 16 entries), strings 260.
     */
    private fun dex(runParams: List<Int> = listOf(2, 3), protoReturn: Int = 1): ByteArray {
        val strings = listOf("Lcom/ex/A;", "V", "I", "Ljava/lang/String;", "run", "VIL", "get")
        val items = strings.map { byteArrayOf(it.length.toByte()) + it.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) }
        val stringIds = 112; val typeIds = 140; val protoIds = 156; val methodIds = 180; val typeList = 196; val stringData = 260
        val offsets = items.runningFold(stringData) { acc, item -> acc + item.size }
        val data = ByteArray(offsets.last())
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, data.size); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, strings.size); b.putInt(60, stringIds)
        b.putInt(64, 4); b.putInt(68, typeIds)
        b.putInt(72, 2); b.putInt(76, protoIds)
        b.putInt(88, 2); b.putInt(92, methodIds)
        strings.indices.forEach { b.putInt(stringIds + it * 4, offsets[it]) }
        items.forEachIndexed { i, item -> item.copyInto(data, offsets[i]) }
        listOf(0, 1, 2, 3).forEach { b.putInt(typeIds + it * 4, it) } // type i is string i
        // proto 0: shorty "VIL", returns V (or another type), parameters from the type list; proto 1: shorty "I", returns int, none
        b.putInt(protoIds, 5); b.putInt(protoIds + 4, protoReturn); b.putInt(protoIds + 8, typeList)
        b.putInt(protoIds + 12, 2); b.putInt(protoIds + 16, 2); b.putInt(protoIds + 20, 0)
        b.putInt(methodIds, 0); b.putShort(methodIds + 2, 0); b.putInt(methodIds + 4, 4)       // A.run, proto 0
        b.putShort(methodIds + 8, 0); b.putShort(methodIds + 10, 1); b.putInt(methodIds + 12, 6) // A.get, proto 1
        b.putInt(typeList, runParams.size); runParams.forEachIndexed { i, t -> b.putShort(typeList + 4 + i * 2, t.toShort()) }
        return data
    }

    @Test fun `method references carry their return and parameter types`() {
        val (found, cut) = StaticArtifactReader.dexMethodRefs(dex(), "classes.dex", 10)
        assertEquals(false, cut)
        assertEquals(listOf(
            DexMethodRef("classes.dex", "com.ex.A", "run", "void", listOf("int", "java.lang.String")),
            DexMethodRef("classes.dex", "com.ex.A", "get", "int", emptyList()),
        ), found)
    }

    @Test fun `the limit truncates and says so`() {
        val (found, cut) = StaticArtifactReader.dexMethodRefs(dex(), "classes.dex", 1)
        assertEquals(1, found.size)
        assertTrue(cut)
    }

    @Test fun `a parameter list over sixteen is skipped and a bad type index is refused`() {
        assertEquals(listOf("get"), StaticArtifactReader.dexMethodRefs(dex(runParams = List(17) { 2 }), "classes.dex", 10).first.map { it.name })
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexMethodRefs(dex(runParams = listOf(2, 99)), "classes.dex", 10) }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexMethodRefs(ByteArray(40), "classes.dex", 10) }
    }

    @Test fun `descriptors become readable java types`() {
        assertEquals("int", StaticArtifactReader.readableType("I"))
        assertEquals("void", StaticArtifactReader.readableType("V"))
        assertEquals("long[][]", StaticArtifactReader.readableType("[[J"))
        assertEquals("java.lang.String[]", StaticArtifactReader.readableType("[Ljava/lang/String;"))
        assertEquals("com.ex.A\$Inner", StaticArtifactReader.readableType("Lcom/ex/A\$Inner;"))
        for (bad in listOf("", "X", "L;", "Lcom/ex/A", "[V", "[[[[[I", "Lcom/ex/A b;", "[")) assertNull(bad, StaticArtifactReader.readableType(bad))
    }

    @Test fun `the inventory of an apk records method references and MCP serves them`() = runBlocking {
        val file = File.createTempFile("methods", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("classes.dex")); zip.write(dex()); zip.closeEntry() }
            val inventory = StaticArtifactReader.read(file)
            assertEquals(2, inventory.dexMethods!!.size)
            val session = DiagnosticSession("example.app", 1L, stopped = true, staticArtifact = inventory)
            val page = McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:1:null","section":"dex_methods"}}}"""
            ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            val first = page["items"]!!.jsonArray[0].jsonObject
            assertEquals("run", first["name"]!!.jsonPrimitive.content)
            assertEquals("void", first["returnType"]!!.jsonPrimitive.content)
            assertEquals(2, first["parameters"]!!.jsonArray.size)
        } finally {
            file.delete()
        }
    }
}
