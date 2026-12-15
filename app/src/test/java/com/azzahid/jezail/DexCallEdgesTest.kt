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

    private fun dex(units: IntArray): ByteArray = DexFixtures.callDex(units)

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
