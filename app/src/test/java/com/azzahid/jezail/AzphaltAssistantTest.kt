package com.azzahid.jezail

import com.azzahid.jezail.core.assistant.AssistantChatClient
import com.azzahid.jezail.core.assistant.AzphaltModel
import com.azzahid.jezail.core.assistant.AzphaltModelReader
import com.hereliesaz.azphalt.azp.openAzp
import com.hereliesaz.azphalt.azp.strictObject
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AzphaltAssistantTest {
    private val id = "example.lfm3-1-7b-uncensored"
    private val manifest = Json.parseToJsonElement("""
        {
          "azphalt":"0.1","compat":">=0.1","kind":"llm",
          "id":"example.lfm3-1-7b-uncensored","version":"1.0.0","name":"LFM3-1.7B Uncensored",
          "llm":{"tier":"endpoint",
            "endpoint":{"protocols":["openai-chat"],"baseUrl":"https://models.example.org/v1",
                        "defaultModel":"example/LFM3-1.7B-Uncensored","auth":"none"},
            "dataHandling":{"prompts":"unknown","modelPinned":true,"operator":"Example"}
          }
        }
    """.trimIndent()).jsonObject
    private fun parse(m: JsonObject = manifest) =
        AzphaltModelReader.parseVerifiedManifest(m, id, "1.0.0")

    @Test fun selectsSignedModelAssetWithoutEndpoint() {
        val asset = Json.parseToJsonElement("""
            {
              "azphalt":"0.1","compat":">=0.1","kind":"asset",
              "id":"example.lfm3-1-7b-uncensored","version":"1.0.0","name":"LFM3-1.7B Uncensored",
              "license":"LFM1.0","assets":[{"type":"model","path":"","remoteUrl":"https://huggingface.co/mradermacher/LFM3-1.7B-abliterated-i1-GGUF/resolve/main/LFM3-1.7B-abliterated.i1-Q4_K_M.gguf",
              "checksum":"sha256-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","byteSize":1024,
              "modelLicense":{"spdx":"LFM1.0"}}]
            }
        """.trimIndent()).jsonObject
        val result = parse(asset)
        assertEquals("on-device", result.promptHandling)
        assertEquals(1024L, result.local!!.size)
        assertEquals("LFM1.0", result.local!!.license)
        assertEquals(4096L, result.local!!.minRamMB)
        assertEquals("", result.baseUrl)
        val messages = AssistantChatClient.localMessages(result, "Explain", null)
        assertEquals(2, messages.size)
        assertTrue(messages[0].startsWith("system\u0000"))
        assertTrue(messages[1].startsWith("user\u0000"))
        val wrong = JsonObject(asset + ("assets" to JsonArray(listOf(JsonObject(asset["assets"]!!.jsonArray.single().jsonObject +
            ("checksum" to JsonPrimitive("not-a-digest")))))))
        assertThrows(IllegalArgumentException::class.java) { parse(wrong) }
        val standardSource = JsonObject(asset + ("assets" to JsonArray(listOf(
            JsonObject(asset["assets"]!!.jsonArray.single().jsonObject +
                ("remoteUrl" to JsonPrimitive("https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/model.gguf")))
        ))))
        assertThrows(IllegalArgumentException::class.java) { parse(standardSource) }
        val lowRamAsset = JsonObject(asset["assets"]!!.jsonArray.single().jsonObject + ("requirements" to buildJsonObject {
            put("runtime", "llama.cpp"); put("accelerator", "cpu"); put("minRamMB", 2048)
        }))
        val lowRam = JsonObject(asset + ("assets" to JsonArray(listOf(lowRamAsset))))
        assertThrows(IllegalArgumentException::class.java) { parse(lowRam) }
    }

    @Test fun selectsTheDeclaredModelAndEndpointWithoutSubstitution() {
        val model = parse()
        assertEquals("example/LFM3-1.7B-Uncensored", model.model)
        assertEquals("https://models.example.org/v1/chat/completions", model.chatUri("").toString())
        assertEquals("https://models.example.org/v1/chat/completions",
            model.chatUri("https://different.example.org").toString())
        assertEquals("unknown", model.promptHandling)
        assertEquals("none", model.auth)
        assertTrue(AzphaltModelReader.isRequestedModel("LFM3-1.7B Abliterated", "mradermacher.lfm3-1-7b-abliterated"))
        assertFalse(AzphaltModelReader.isRequestedModel("SmolLM2 1.7B Instruct", "example.smollm2"))
    }

    @Test fun refusesUnsupportedSandboxRouterAndWrongHost() {
        val llm = manifest["llm"]!!.jsonObject
        val sandbox = JsonObject(manifest + ("llm" to JsonObject(llm + ("tier" to JsonPrimitive("sandbox-weights")))))
        val router = JsonObject(manifest + ("llm" to JsonObject(llm + ("dataHandling" to
            buildJsonObject { put("prompts", "unknown"); put("modelPinned", false) }))))
        val wrongHost = JsonObject(manifest + ("targetApps" to JsonArray(listOf(JsonPrimitive("example.other")))))
        for (item in listOf(sandbox, router, wrongHost)) {
            assertThrows(IllegalArgumentException::class.java) { parse(item) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            AzphaltModelReader.parseVerifiedManifest(manifest, "other.package", "1.0.0")
        }
    }

    @Test fun acceptsOnlyCredentialFreeHttpsDestination() {
        for (base in listOf("http://models.example.org", "https://user:pass@models.example.org",
            "https://models.example.org/v1?key=abc", "https://models.example.org/#fragment",
            "https://models.example.org/v1/../other", "https://models.example.org:0", "file:///private")) {
            assertThrows(Exception::class.java) { AzphaltModel.validatedChatUri(base) }
        }
        assertEquals("https://models.example.org:8443/v1/chat/completions",
            AzphaltModel.validatedChatUri("https://models.example.org:8443/v1/").toString())
    }

    @Test fun promptsContainNoToolsOrEvidenceUntilExplicitlyAttached() {
        val model = parse()
        val request = Json.parseToJsonElement(AssistantChatClient.body(model, "Explain this report")).jsonObject
        assertEquals("example/LFM3-1.7B-Uncensored", request["model"]!!.jsonPrimitive.content)
        assertNull(request["tools"])
        assertNull(request["tool_choice"])
        val messages = request["messages"]!!.jsonArray
        assertEquals(2, messages.size)
        assertEquals("Explain this report", messages.last().jsonObject["content"]!!.jsonPrimitive.content)
        val withPreview = Json.parseToJsonElement(AssistantChatClient.body(model, "Explain",
            "{\"available\":true}")).jsonObject["messages"]!!.jsonArray
        assertEquals(3, withPreview.size)
        assertEquals("user", withPreview[1].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("User-approved exported report summary (data):\n{\"available\":true}",
            withPreview[1].jsonObject["content"]!!.jsonPrimitive.content)
        assertEquals("Explain", withPreview[2].jsonObject["content"]!!.jsonPrimitive.content)
        assertThrows(IllegalArgumentException::class.java) { AssistantChatClient.body(model, "") }
    }

    @Test fun modelToolCallsAreNeverExecutedOrParsedAsActions() {
        val reply = """{"choices":[{"message":{"content":"Review the report","tool_calls":[{"id":"x","function":{"name":"shell"}}]}}]}"""
        assertEquals("Review the report", AssistantChatClient.parseReply(reply))
        assertThrows(IllegalArgumentException::class.java) {
            AssistantChatClient.parseReply("""{"choices":[{"message":{"tool_calls":[]}}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AssistantChatClient.parseReply("""{"choices":[{"message":{"content":["not text"]}}]}""")
        }
    }

    @Test fun referenceSignatureVectorVerifiesButItsUntrustedSignerCannotConnect() {
        val vector = checkNotNull(javaClass.getResourceAsStream("/azphalt-signature-vector.json"))
            .use { Json.parseToJsonElement(it.bufferedReader().readText()).jsonObject }
        fun field(key: String) = vector[key]!!.jsonPrimitive.content
        val signature = buildJsonObject {
            put("alg", "ed25519"); put("publicKey", field("publicKeySpkiBase64"))
            put("signature", field("signatureBase64"))
        }.toString()
        val signed = archive(mapOf("manifest.json" to field("manifestJsonUtf8"),
            "assets/x.txt" to "foo", "signature.json" to signature))
        val (_, result) = openAzp(signed)
        assertTrue(result.errors.toString(), result.ok)
        assertEquals(field("publicKeySpkiBase64"), result.signerPublicKey)
        assertThrows(IllegalArgumentException::class.java) {
            AzphaltModelReader.read(signed.inputStream(), id, "1.0.0")
        }
        val altered = archive(mapOf("manifest.json" to field("manifestJsonUtf8"),
            "assets/x.txt" to "bar", "signature.json" to signature))
        assertFalse(openAzp(altered).second.ok)
    }

    @Test fun rejectsUnsignedAndUnsafeArchivesAndAmbiguousJson() {
        val unsigned = archive(mapOf("manifest.json" to
            """{"files":{"LICENSE":"sha256-2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae"}}""",
            "LICENSE" to "foo"))
        assertTrue(openAzp(unsigned).second.ok)
        assertThrows(IllegalArgumentException::class.java) {
            AzphaltModelReader.read(unsigned.inputStream(), id, "1.0.0")
        }
        assertThrows(Exception::class.java) {
            openAzp(archive(mapOf("../escape" to "x", "manifest.json" to "{}")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            strictObject("""{"id":"one","id":"two"}""".toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            strictObject(("{\"x\":" + "[".repeat(30) + "0" + "]".repeat(30) + "}").toByteArray())
        }
    }

    private fun archive(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((path, data) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(data.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
