package com.azzahid.jezail.core.assistant

import com.hereliesaz.azphalt.azp.openAzp
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI

/** A verified, explicitly selected Azphalt connection header, not installed local weights. */
internal data class AzphaltModel(
    val id: String,
    val version: String,
    val name: String,
    val model: String,
    val baseUrl: String,
    val urlInput: String?,
    val auth: String,
    val operator: String?,
    val promptHandling: String,
    val terms: String?,
    val local: LocalModelAsset? = null
) {
    /** Resolve only the single URL input declared by the signed package; require HTTPS. */
    fun chatUri(userUrl: String): URI {
        val base = if (urlInput == null) baseUrl else userUrl.trim()
        return validatedChatUri(base)
    }

    companion object {
        /** Do not accept credentials, query, fragment, path traversal or arbitrary protocols. */
        internal fun validatedChatUri(base: String): URI {
            require(base.length in 1..2048 && base.none(Char::isWhitespace))
            val uri = URI(base)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535))
            require(uri.rawPath.orEmpty().matches(Regex("/?[A-Za-z0-9_./~-]*")) &&
                uri.path.orEmpty().split('/').none { it == "." || it == ".." })
            return URI(base.trimEnd('/') + "/chat/completions")
        }
    }
}

/** Consume only signed first-party direct-chat packages; setup and arbitrary payloads are never run. */
internal object AzphaltModelReader {
    const val BROWSE_ACTION = "com.hereliesaz.azphalt.action.BROWSE"
    const val HOST_ID = "com.hereliesaz.rifling"
    private const val MAX_BYTES = 2 * 1024 * 1024
    // Public package signing key from Azphalt's worker configuration at the documented source revision.
    private const val STORE_SIGNER = "MCowBQYDK2VwAyEAWNptGhJCdyjabJ/pEnw+nh41woxC01z6mS8XnL8Cv+M="

    /** Re-verify the archive, never trust the intent's SIGNED or SIGNER_KEY extras. */
    fun read(input: InputStream, expectedId: String?, expectedVersion: String?): AzphaltModel {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(n > 0 && n <= MAX_BYTES - out.size()) { "Model package exceeds limit" }
            out.write(buffer, 0, n)
        }
        val (pkg, verification) = openAzp(out.toByteArray())
        require(verification.ok && verification.signed && verification.signerPublicKey == STORE_SIGNER) {
            "Model package is not signed by the pinned Azphalt store key"
        }
        require("LICENSE" in pkg.payload && pkg.payload.keys.none { it.startsWith("code/") })
        return parseVerifiedManifest(pkg.manifest, expectedId, expectedVersion)
    }

    /** Parse the narrow direct-chat contract only after archive signature and trust checks. */
    internal fun parseVerifiedManifest(m: JsonObject, expectedId: String?, expectedVersion: String?): AzphaltModel {
        require(m.str("azphalt") == "0.1" && m.str("compat") in setOf(">=0.1", ">=0.1.0", "0.1", "0.1.0"))
        if (m.str("kind") == "asset") return parseLocalAsset(m, expectedId, expectedVersion)
        require(m.str("kind") == "llm")
        require(listOf("entry", "runtime", "app", "mcp", "assets", "capabilities").all {
            m[it] == null || m[it] == JsonArray(emptyList())
        })
        val id = requireNotNull(m.str("id"))
        val version = requireNotNull(m.str("version"))
        val name = requireNotNull(m.str("name"))
        require(id == expectedId && version == expectedVersion)
        require(id.length <= 200 && version.length <= 64 && name.length <= 160 &&
            listOf(id, version, name).all { text -> text.none(Char::isISOControl) })
        val targets = m["targetApps"]?.jsonArray.orEmpty()
        require(targets.isEmpty() || targets.any { it.jsonPrimitive.content == HOST_ID })
        require(isRequestedModel(name, id)) { "Select the requested LFM3-1.7B Uncensored package" }
        val llm = requireNotNull(m["llm"]).jsonObject
        require(llm.str("tier") == "endpoint" && llm["weights"] == null) {
            "This package needs a separate weights runtime or private sandbox"
        }
        val endpoint = requireNotNull(llm["endpoint"]).jsonObject
        val protocols = endpoint["protocols"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
        require("openai-chat" in protocols) { "This package does not expose direct OpenAI-compatible chat" }
        val model = requireNotNull(endpoint.str("defaultModel"))
        require(model.length <= 200 && model.none(Char::isISOControl))
        val base = requireNotNull(endpoint.str("baseUrl"))
        val auth = requireNotNull(endpoint.str("auth"))
        require(auth in setOf("none", "optional-bearer", "required-bearer"))
        val inputs = llm["inputs"]?.jsonArray.orEmpty().map { it.jsonObject }
        if (auth != "none") {
            val authInput = requireNotNull(endpoint.str("authInput"))
            require(inputs.any { it.str("id") == authInput && it.str("type") == "promptString" &&
                it["password"]?.jsonPrimitive?.booleanOrNull == true })
        }
        val ref = Regex("^[$][{]input:([A-Za-z0-9_-]{1,128})[}]$").matchEntire(base)?.groupValues?.get(1)
        if (ref == null) AzphaltModel.validatedChatUri(base)
        else require(inputs.any { it.str("id") == ref && it.str("type") == "promptString" &&
            it["password"]?.jsonPrimitive?.booleanOrNull == false })
        val handling = requireNotNull(llm["dataHandling"]).jsonObject
        val prompts = requireNotNull(handling.str("prompts"))
        require(prompts in setOf("not-retained", "logged", "may-train", "unknown"))
        require(handling["modelPinned"]?.jsonPrimitive?.booleanOrNull == true) {
            "The selected endpoint does not pin the model"
        }
        return AzphaltModel(id, version, name, model, base, ref, auth,
            handling.str("operator")?.take(160), prompts, handling.str("terms")?.take(512))
    }

    /** Accept the signed, data-only on-device model header; never execute package code. */
    private fun parseLocalAsset(m: JsonObject, expectedId: String?, expectedVersion: String?): AzphaltModel {
        val id = requireNotNull(m.str("id"))
        val version = requireNotNull(m.str("version"))
        val name = requireNotNull(m.str("name"))
        require(id == expectedId && version == expectedVersion && isRequestedModel(name, id))
        require(listOf(id, version, name).all { it.length in 1..200 && it.none(Char::isISOControl) })
        require(m["targetApps"]?.jsonArray.orEmpty().let { it.isEmpty() || it.any { t -> t.jsonPrimitive.content == HOST_ID } })
        require(listOf("entry", "runtime", "app", "mcp", "llm", "capabilities", "contributes").all {
            m[it] == null || m[it] == JsonArray(emptyList())
        })
        val asset = m["assets"]!!.jsonArray.single().jsonObject
        require(asset.str("type") == "model" && asset["path"]?.jsonPrimitive?.content == "")
        require(asset["files"] == null)
        val url = requireNotNull(asset.str("remoteUrl"))
        LocalModelAsset.validateUrl(url)
        require(isAbliteratedSource(name, id, url)) {
            "The on-device LFM3 agent requires an abliterated model source"
        }
        val checksum = requireNotNull(asset.str("checksum"))
        require(checksum.matches(Regex("sha256-[a-f0-9]{64}")))
        val size = requireNotNull(asset["byteSize"]?.jsonPrimitive?.longOrNull)
        require(size in 4..LocalModelAsset.MAX_BYTES)
        val license = asset["modelLicense"]?.jsonObject
        val spdx = license?.str("spdx") ?: requireNotNull(m.str("license"))
        val licenseDisclosure = listOfNotNull(spdx, license?.str("attribution"), license?.str("url")).joinToString(" · ")
        val req = asset["requirements"]?.jsonObject
        require(req?.str("runtime") in listOf(null, "llama.cpp"))
        require(req?.str("accelerator") in listOf(null, "cpu"))
        val minRamMB = req?.get("minRamMB")?.jsonPrimitive?.longOrNull ?: 4096L
        require(minRamMB in 4096L..65536L) { "Abliterated LFM3 requires a declared minimum of at least 4 GiB RAM" }
        val local = LocalModelAsset(url, checksum, size, licenseDisclosure, minRamMB)
        return AzphaltModel(id, version, name, name, "", null, "none", null,
            "on-device", null, local)
    }

    /** Require the signed asset source URL or identity to identify an abliterated/Heretic checkpoint. */
    internal fun isAbliteratedSource(name: String, id: String, url: String): Boolean {
        val identity = "$name $id $url".lowercase()
        return "abliterated" in identity || "heretic" in identity
    }

    /** Use a conservative display-name match, not an invented store ID or a substitute model. */
    internal fun isRequestedModel(name: String, id: String): Boolean {
        val label = (name + " " + id).lowercase().replace(Regex("[^a-z0-9]"), "")
        return "lfm3" in label && "17b" in label &&
            ("uncensored" in label || "abliterated" in label || "heretic" in label)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
}
