package com.azzahid.jezail.core.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest

/** Direct client for Azphalt's public Repository API. */
internal object AzphaltRepository {
    private const val BASE = "https://azphalt.store"
    private const val MAX_PACKAGE_BYTES = 64L * 1024 * 1024
    private const val MAX_PAGES = 200
    private const val TIMEOUT_MS = 20_000
    private val json = Json { ignoreUnknownKeys = true }

    data class ModelPackage(val id: String, val name: String, val version: String, val description: String?)
    internal data class Response(val bytes: ByteArray, val contentType: String?)

    private fun get(path: String): Response {
        require(path.startsWith("/") && !path.startsWith("//"))
        val uri = URI(BASE + path)
        require(uri.scheme == "https" && uri.host == "azphalt.store")
        val c = uri.toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = true
            c.setRequestProperty("Accept", "application/json, application/octet-stream")
            val status = c.responseCode
            if (status !in 200..299) {
                val detail = c.errorStream?.use { it.readBytes().decodeToString().take(200) }.orEmpty()
                throw java.io.IOException("Azphalt Repository HTTP $status: $detail")
            }
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size().toLong() + n <= MAX_PACKAGE_BYTES) { "Azphalt package exceeds download limit" }
                    out.write(buffer, 0, n)
                }
            }
            return Response(out.toByteArray(), c.contentType)
        } finally {
            c.disconnect()
        }
    }

    suspend fun listModels(): List<ModelPackage> = withContext(Dispatchers.IO) {
        val out = mutableListOf<ModelPackage>()
        var page = 1
        var pages = 1
        while (page <= pages && page <= MAX_PAGES) {
            val query = listOf(
                "app=${enc(AzphaltModelReader.HOST_ID)}",
                "mediaDomains=model",
                "kinds=asset,llm",
                "page=$page",
            ).joinToString("&")
            val root = parseJsonObject(get("/packages?$query"), "/packages")
            pages = root["pages"]?.jsonPrimitive?.intOrNull?.coerceIn(1, MAX_PAGES) ?: 1
            val items = root["packages"]?.jsonArray.orEmpty()
            for (item in items) {
                val p = item.jsonObject
                val id = p["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = p["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val version = p["version"]?.jsonPrimitive?.contentOrNull ?: continue
                val kind = p["kind"]?.jsonPrimitive?.contentOrNull ?: continue
                val price = p["priceStatus"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                if (kind in setOf("asset", "llm") && price == "free" &&
                    AzphaltModelReader.isRequestedModel(name, id)) {
                    out += ModelPackage(id, name, version, p["description"]?.jsonPrimitive?.contentOrNull)
                }
            }
            if (items.isEmpty()) break
            page++
        }
        out.distinctBy { it.id to it.version }
    }

    suspend fun acquire(model: ModelPackage): AzphaltModel = withContext(Dispatchers.IO) {
        val id = enc(model.id)
        val detail = parseJsonObject(get("/packages/$id"), "/packages/$id")
        val version = detail["versions"]?.jsonArray.orEmpty()
            .firstOrNull { it.jsonObject["version"]?.jsonPrimitive?.contentOrNull == model.version }
            ?.jsonObject ?: throw IllegalStateException("Azphalt package version is no longer available")
        val digest = version["fileDigest"]?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Azphalt repository did not publish a package file digest")
        require(Regex("^sha256-[a-f0-9]{64}$").matches(digest))
        val bytes = get("/packages/$id/versions/${enc(model.version)}/download").bytes
        val actual = "sha256-" + MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        check(actual == digest) { "Azphalt package failed repository SHA-256 verification" }
        AzphaltModelReader.read(ByteArrayInputStream(bytes), model.id, model.version)
    }

    /** Reject storefront HTML and other non-JSON responses before they reach the JSON parser. */
    internal fun parseJsonObject(response: Response, endpoint: String): JsonObject {
        val contentType = response.contentType.orEmpty().substringBefore(';').trim().lowercase()
        if (contentType != "application/json" && !contentType.endsWith("+json")) {
            val preview = String(response.bytes, Charsets.UTF_8).take(160)
            throw java.io.IOException("Azphalt Repository " + endpoint + " returned " +
                (contentType.ifBlank { "no content type" }) + " instead of JSON: " + preview)
        }
        return json.parseToJsonElement(String(response.bytes, Charsets.UTF_8)).jsonObject
    }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
}
