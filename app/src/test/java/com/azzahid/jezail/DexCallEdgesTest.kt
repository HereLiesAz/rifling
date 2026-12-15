package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DexCallEdge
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

/** P3.2: a static call graph from the `invoke-*` instructions of DEX code, walked with exact instruction widths. */
class DexCallEdgesTest {
    private val invokeB = intArrayOf(0x0071, 1, 0) // invoke-static {}, method@1 (com.ex.B.get)

    /**
     * `com.ex.A.run` (method 0) with the given code units, calling `com.ex.B.get` (method 1).
     * Layout: header 0, string ids 112, type ids 128, method ids 136, class defs 152, class data 184, code item 192.
     */
    private fun dex(units: IntArray): ByteArray {
        val strings = listOf("Lcom/ex/A;", "Lcom/ex/B;", "run", "get")
        val items = strings.map { byteArrayOf(it.length.toByte()) + it.toByteArray(Charsets.US_ASCII) + byteArrayOf(0) }
        val codeItem = 192
        val stringData = (codeItem + 16 + units.size * 2 + 3) / 4 * 4
        val offsets = items.runningFold(stringData) { acc, item -> acc + item.size }
        val data = ByteArray(offsets.last())
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, data.size); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, 4); b.putInt(60, 112)
        b.putInt(64, 2); b.putInt(68, 128)
        b.putInt(88, 2); b.putInt(92, 136)
        b.putInt(96, 1); b.putInt(100, 152)
        strings.indices.forEach { b.putInt(112 + it * 4, offsets[it]) }
        items.forEachIndexed { i, item -> item.copyInto(data, offsets[i]) }
        b.putInt(128, 0); b.putInt(132, 1)                                   // type 0 -> A, type 1 -> B
        b.putShort(136, 0); b.putShort(138, 0); b.putInt(140, 2)             // method 0: A.run
        b.putShort(144, 1); b.putShort(146, 0); b.putInt(148, 3)             // method 1: B.get
        b.putInt(152, 0); b.putInt(152 + 24, 184)                            // class A, class data at 184
        // class data: 0 static fields, 0 instance fields, 1 direct method, 0 virtual; method 0, public static, code at 192
        byteArrayOf(0, 0, 1, 0, 0, 9, 0xC0.toByte(), 0x01).copyInto(data, 184)
        b.putShort(codeItem, 1); b.putShort(codeItem + 2, 0); b.putShort(codeItem + 4, 0); b.putShort(codeItem + 6, 0)
        b.putInt(codeItem + 8, 0); b.putInt(codeItem + 12, units.size)
        units.forEachIndexed { i, u -> b.putShort(codeItem + 16 + i * 2, u.toShort()) }
        return data
    }

    @Test fun `repeated calls to one method are counted on one edge`() {
        val (edges, cut) = StaticArtifactReader.dexCallEdges(dex(invokeB + invokeB + intArrayOf(0x000e)), "classes.dex", 10)
        assertEquals(listOf(DexCallEdge("classes.dex", "com.ex.A.run", "com.ex.B.get", 2)), edges)
        assertEquals(false, cut)
    }

    @Test fun `a switch payload is skipped by its size so later calls are still found`() {
        val payload = intArrayOf(0x0100, 1, 0, 0, 0, 0) // packed-switch-payload: one target
        val units = invokeB + invokeB + intArrayOf(0x000e) + payload + invokeB
        assertEquals(3, StaticArtifactReader.dexCallEdges(dex(units), "classes.dex", 10).first.single().count)
        val sparse = intArrayOf(0x0200, 1, 0, 0, 0, 0)   // sparse-switch-payload: one key and one target
        assertEquals(2, StaticArtifactReader.dexCallEdges(dex(invokeB + intArrayOf(0x000e) + sparse + invokeB), "classes.dex", 10).first.single().count)
        val fill = intArrayOf(0x0300, 2, 3, 0, 0x0102, 0x0304) // fill-array-data: 2-byte elements, 3 of them = 6 bytes = 3 units... plus one pad unit
        assertEquals(2, StaticArtifactReader.dexCallEdges(dex(invokeB + intArrayOf(0x000e) + fill + intArrayOf(0) + invokeB), "classes.dex", 10).first.single().count)
    }

    @Test fun `an unknown opcode ends the scan of that method instead of guessing`() {
        val units = invokeB + intArrayOf(0x0073, 0, 0) + invokeB // 0x73 is not an instruction
        assertEquals(1, StaticArtifactReader.dexCallEdges(dex(units), "classes.dex", 10).first.single().count)
    }

    @Test fun `instructions that are not calls add no edges and a stream longer than declared is cut`() {
        val noCalls = intArrayOf(0x0012, 0x0013, 5, 0x000e) // const/4, const/16, return-void
        assertTrue(StaticArtifactReader.dexCallEdges(dex(noCalls), "classes.dex", 10).first.isEmpty())
        // The last instruction claims three units but only one remains inside the declared size.
        assertEquals(1, StaticArtifactReader.dexCallEdges(dex(invokeB + intArrayOf(0x0071)), "classes.dex", 10).first.single().count)
    }

    @Test fun `the number of distinct edges is bounded`() {
        val (edges, cut) = StaticArtifactReader.dexCallEdges(dex(invokeB + intArrayOf(0x0071, 0, 0)), "classes.dex", 1)
        assertEquals(1, edges.size)
        assertTrue(cut)
    }

    @Test fun `known instruction widths follow the published formats`() {
        val expected = mapOf(
            0x00 to 1, 0x0e to 1, 0x12 to 1, 0x1a to 2, 0x13 to 2, 0x14 to 3, 0x18 to 5, 0x1b to 3, 0x26 to 3, 0x28 to 1,
            0x29 to 2, 0x2a to 3, 0x2b to 3, 0x32 to 2, 0x44 to 2, 0x52 to 2, 0x60 to 2, 0x6e to 3, 0x74 to 3,
            0x7b to 1, 0x90 to 2, 0xb0 to 1, 0xd0 to 2, 0xd8 to 2, 0xfa to 4, 0xfc to 3, 0xfe to 2
        )
        for ((opcode, width) in expected) assertEquals("opcode 0x${opcode.toString(16)}", width, StaticArtifactReader.dexInstructionWidth(opcode))
        for (invalid in listOf(0x3e, 0x43, 0x73, 0x79, 0xe3, 0xf9)) assertNull("0x${invalid.toString(16)}", StaticArtifactReader.dexInstructionWidth(invalid))
    }

    @Test fun `a malformed dex is refused and the inventory of an apk carries the edges to MCP`() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactReader.dexCallEdges(ByteArray(40), "classes.dex", 10) }
        val file = File.createTempFile("calls", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip -> zip.putNextEntry(ZipEntry("classes.dex")); zip.write(dex(invokeB + intArrayOf(0x000e))); zip.closeEntry() }
            val inventory = StaticArtifactReader.read(file)
            assertEquals(1, inventory.dexCalls!!.size)
            val session = DiagnosticSession("example.app", 1L, stopped = true, staticArtifact = inventory)
            val page = McpDiagnosticProtocol.handle(
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:1:null","section":"dex_calls"}}}"""
            ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals("com.ex.B.get", page["items"]!!.jsonArray.single().jsonObject["callee"]!!.jsonPrimitive.content)
        } finally {
            file.delete()
        }
    }
}
