package com.azzahid.jezail

import com.azzahid.jezail.features.managers.FridaGadgetConfig
import com.azzahid.jezail.features.managers.FridaGadgetSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class FridaGadgetConfigTest {
    @Test
    fun `default config matches Frida documented listen defaults`() {
        val root = Json.parseToJsonElement(FridaGadgetConfig.generate().toString(Charsets.UTF_8)).jsonObject
        val interaction = root.getValue("interaction").jsonObject
        assertEquals("listen", interaction.getValue("type").jsonPrimitive.content)
        assertEquals("127.0.0.1", interaction.getValue("address").jsonPrimitive.content)
        assertEquals(27042, interaction.getValue("port").jsonPrimitive.content.toInt())
        assertEquals("fail", interaction.getValue("on_port_conflict").jsonPrimitive.content)
        assertEquals("wait", interaction.getValue("on_load").jsonPrimitive.content)
        assertEquals("minimal", root.getValue("teardown").jsonPrimitive.content)
        assertEquals("default", root.getValue("runtime").jsonPrimitive.content)
    }

    @Test
    fun `optional documented values are serialized only when supplied`() {
        val root = Json.parseToJsonElement(
            FridaGadgetConfig.generate(FridaGadgetSettings(onLoad = "resume", token = "local-token")).toString(Charsets.UTF_8)
        ).jsonObject
        val interaction = root.getValue("interaction").jsonObject
        assertEquals("resume", interaction.getValue("on_load").jsonPrimitive.content)
        assertEquals("local-token", interaction.getValue("token").jsonPrimitive.content)
        assertFalse(interaction.containsKey("certificate"))
    }

    @Test
    fun `non-default loopback configuration is serialized exactly`() {
        val root = Json.parseToJsonElement(FridaGadgetConfig.generate(
            FridaGadgetSettings(
                address = "::1", port = 28000, onPortConflict = "pick-next",
                onLoad = "resume", teardown = "full", runtime = "qjs",
            )
        ).toString(Charsets.UTF_8)).jsonObject
        val interaction = root.getValue("interaction").jsonObject
        assertEquals("::1", interaction.getValue("address").jsonPrimitive.content)
        assertEquals(28000, interaction.getValue("port").jsonPrimitive.content.toInt())
        assertEquals("pick-next", interaction.getValue("on_port_conflict").jsonPrimitive.content)
        assertEquals("resume", interaction.getValue("on_load").jsonPrimitive.content)
        assertEquals("full", root.getValue("teardown").jsonPrimitive.content)
        assertEquals("qjs", root.getValue("runtime").jsonPrimitive.content)
    }

    @Test
    fun `invalid settings are rejected before writing`() {
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetConfig.generate(FridaGadgetSettings(port = 70000))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetConfig.generate(FridaGadgetSettings(onLoad = "block"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetConfig.generate(FridaGadgetSettings(address = "0.0.0.0"))
        }
    }

    @Test
    fun `writes one correctly named config into each selected ABI directory`() {
        val root = createTempDirectory("gadget-config-").toFile()
        try {
            val files = FridaGadgetConfig.writeForAbis(root, listOf("arm64-v8a", "x86_64"))
            assertEquals(2, files.size)
            assertTrue(File(root, "lib/arm64-v8a/libgadget.config.so").isFile)
            assertTrue(File(root, "lib/x86_64/libgadget.config.so").isFile)
            assertEquals(files[0].readBytes().toList(), files[1].readBytes().toList())
        } finally {
            root.deleteRecursively()
        }
    }


    @Test
    fun `writes the full documented configuration to every explicitly supported ABI`() {
        val root = createTempDirectory("gadget-all-abis-").toFile()
        try {
            val settings = FridaGadgetSettings(
                address = "::1", port = 28080, onPortConflict = "pick-next",
                onLoad = "resume", teardown = "full", runtime = "v8",
                token = "operator-token", origin = "https://localhost",
                certificate = "cert.pem", assetRoot = "assets",
            )
            val files = FridaGadgetConfig.writeForAbis(
                root, listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"), settings,
            )
            assertEquals(4, files.size)
            val expected = FridaGadgetConfig.generate(settings).toList()
            files.forEach { file ->
                assertEquals(FridaGadgetConfig.FILE_NAME, file.name)
                assertEquals(expected, file.readBytes().toList())
            }
            assertEquals(
                setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"),
                files.map { it.parentFile.name }.toSet(),
            )
            assertTrue(root.walkTopDown().none { it.name.endsWith(".tmp") || it.name.endsWith(".bak") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `replaces an existing config with the selected settings without leaving staging files`() {
        val root = createTempDirectory("gadget-replace-").toFile()
        try {
            val target = File(root, "lib/arm64-v8a/" + FridaGadgetConfig.FILE_NAME)
            target.parentFile.mkdirs()
            target.writeText("stale config")
            val settings = FridaGadgetSettings(port = 29000, onLoad = "resume")
            val files = FridaGadgetConfig.writeForAbis(root, listOf("arm64-v8a"), settings)
            assertEquals(target, files.single())
            assertEquals(FridaGadgetConfig.generate(settings).toList(), target.readBytes().toList())
            assertEquals(setOf(FridaGadgetConfig.FILE_NAME), target.parentFile.listFiles()!!.map { it.name }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `does not infer or accept unsupported ABIs`() {
        val root = createTempDirectory("gadget-config-").toFile()
        try {
            assertThrows(IllegalArgumentException::class.java) { FridaGadgetConfig.writeForAbis(root, emptyList()) }
            assertThrows(IllegalArgumentException::class.java) { FridaGadgetConfig.writeForAbis(root, listOf("mips")) }
            assertFalse(File(root, "lib").exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
