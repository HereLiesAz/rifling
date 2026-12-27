package com.azzahid.jezail

import com.azzahid.jezail.features.managers.FridaGadgetAssets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FridaGadgetAssetsTest {
    @Test
    fun `release assets are pinned to the published tag and exact ABI filenames`() {
        val expected = mapOf(
            "armeabi-v7a" to "frida-gadget-17.32.3-android-arm.so.xz",
            "arm64-v8a" to "frida-gadget-17.32.3-android-arm64.so.xz",
            "x86" to "frida-gadget-17.32.3-android-x86.so.xz",
            "x86_64" to "frida-gadget-17.32.3-android-x86_64.so.xz",
        )
        assertEquals(expected.keys, FridaGadgetAssets.supportedAbis())
        expected.forEach { (abi, fileName) ->
            val asset = FridaGadgetAssets.assetFor(abi)
            assertEquals(fileName, asset.fileName)
            assertTrue(asset.sha256.matches(Regex("[a-f0-9]{64}")))
            assertEquals(
                "https://github.com/HereLiesAz/rifling/releases/download/frida-gadget-v17.32/$fileName",
                FridaGadgetAssets.downloadUrl(abi),
            )
        }
        assertEquals(FridaGadgetAssets.VERSION, "17.32.3")
        assertEquals(FridaGadgetAssets.RELEASE_TAG, "frida-gadget-v17.32")
    }

    @Test
    fun `ELF header validation matches every Android ABI`() {
        val expected = mapOf(
            "armeabi-v7a" to (1 to 40),
            "arm64-v8a" to (2 to 183),
            "x86" to (1 to 3),
            "x86_64" to (2 to 62),
        )
        expected.forEach { (abi, identity) ->
            FridaGadgetAssets.verifyElfHeader(elfHeader(identity.first, identity.second), abi)
        }
    }

    @Test
    fun `ELF validation rejects wrong machine class byte order and magic`() {
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetAssets.verifyElfHeader(elfHeader(2, 62), "arm64-v8a")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetAssets.verifyElfHeader(elfHeader(1, 40), "arm64-v8a")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetAssets.verifyElfHeader(elfHeader(2, 183, littleEndian = false), "arm64-v8a")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetAssets.verifyElfHeader(ByteArray(20), "x86_64")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetAssets.verifyElfHeader(ByteArray(19), "x86_64")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetAssets.verifyElfHeader(elfHeader(2, 183).also { it[16] = 2 }, "arm64-v8a")
        }
    }

    @Test
    fun `unsupported ABI is rejected before a URL is produced`() {
        assertThrows(IllegalArgumentException::class.java) { FridaGadgetAssets.assetFor("mips") }
        assertNotEquals(FridaGadgetAssets.downloadUrl("x86"), FridaGadgetAssets.downloadUrl("x86_64"))
    }

    private fun elfHeader(elfClass: Int, machine: Int, littleEndian: Boolean = true): ByteArray =
        ByteArray(20).apply {
            this[0] = 0x7f.toByte()
            this[1] = 'E'.code.toByte()
            this[2] = 'L'.code.toByte()
            this[3] = 'F'.code.toByte()
            this[4] = elfClass.toByte()
            this[5] = (if (littleEndian) 1 else 2).toByte()
            this[6] = 1.toByte()
            this[16] = 3.toByte()
            this[18] = (machine and 0xff).toByte()
            this[19] = ((machine ushr 8) and 0xff).toByte()
        }
}
