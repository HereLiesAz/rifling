package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.LocalInference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4.1: native output cut at a byte limit is decoded without a broken trailing character. */
class LocalInferenceOutputTest {

    @Test
    fun `complete text decodes unchanged`() {
        assertEquals("héllo ✓ 😀", LocalInference.decodeBounded("héllo ✓ 😀".toByteArray()))
        assertEquals("", LocalInference.decodeBounded(ByteArray(0)))
    }

    @Test
    fun `a cut in the middle of a multi-byte character drops only that character`() {
        val full = "ab✓".toByteArray() // 'a','b', then 3 bytes
        assertEquals("ab", LocalInference.decodeBounded(full.copyOf(full.size - 1)))
        assertEquals("ab", LocalInference.decodeBounded(full.copyOf(full.size - 2)))
        assertEquals("ab✓", LocalInference.decodeBounded(full))
        val emoji = "x😀".toByteArray()
        for (cut in 1..3) assertEquals("x", LocalInference.decodeBounded(emoji.copyOf(emoji.size - cut)))
        assertEquals("x😀", LocalInference.decodeBounded(emoji))
    }

    @Test
    fun `no replacement character is ever produced by the cut`() {
        val text = "é".repeat(10).toByteArray()
        for (n in 1..text.size) assertFalse(LocalInference.decodeBounded(text.copyOf(n)).contains('�'))
    }

    @Test
    fun `the output is bounded in characters`() {
        assertEquals(32768, LocalInference.decodeBounded(ByteArray(40000) { 'a'.code.toByte() }).length)
    }

    @Test
    fun `the timeout is finite and generous`() {
        assertTrue(LocalInference.TIMEOUT_MILLIS in 60_000L..600_000L)
    }
}
