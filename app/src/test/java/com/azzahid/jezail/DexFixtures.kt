package com.azzahid.jezail

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Hand-built DEX files with real code for tests. */
internal object DexFixtures {
    /**
     * `com.ex.A.run` (method 0) with the given code units, calling `com.ex.B.get` (method 1).
     * Layout: header 0, string ids 112, type ids 128, method ids 136, class defs 152, class data 184, code item 192.
     */
    fun callDex(units: IntArray): ByteArray {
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

}
