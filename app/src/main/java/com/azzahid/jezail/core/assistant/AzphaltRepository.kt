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

/** Direct, read-only client for Azphalt's public Repository API. No Azphalt Store activity required. */
internal object AzphaltRepository {
    private const val BASE = "https://www.azphalt.store"
    private const val MAX_HEADER_BYTES = 2 * 1024 * 1024
    private const val MAX_PAGES = 20
    private val json = Json { ignoreUnknownKeys = true }

    data class ModelPackage(val id: String, val name: String, val version: String, val description: String?)

    private fun get(path: String): Pair<ByteArray, Map<String, String>> {
        val uri = URI(BASE + path)
        require(uri.scheme == "https" && uri.host == "www.azphalt.store")
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json, application/octet-stream")
            val status = connection.responseCode
            if (status !in 200..299) throw java.io.IOException("Azphalt Repository returned HTTP $status")
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(count.toLong() <= MAX_HEADER_BYTES - output.size()) { "Azphalt package header exceeds limit" }
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray() to connection.headerFields.filterKeys { it != null }
                .mapKeys { it.key!!.lowercase() }.mapValues { it.value.firstOrNull().orEmpty() }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun listModels(): List<ModelPackage> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ModelPackage>()
        var page = 1
        var pages = 1
        while (page <= pages && page <= MAX_PAGES) {
            val query = "app=${enc(AzphaltModelReader.HOST_ID)}&kind=asset&mediaDomains=model&page=$page"
            val body = get("/packages?$query").first.decodeToString()
            val root = json.parseToJsonElement(body).jsonObject
            pages = root["pages"]?.jsonPrimitive?.intOrNull?.coerceIn(1, MAX_PAGES) ?: 1
            val items = root["packages"]?.jsonArray.orEmpty()
            items.forEach { item ->
                val p = item.jsonObject
                val id = p["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val name = p["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val version = p["version"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (AzphaltModelReader.isRequestedModel(name, id)) {
                    result += ModelPackage(id, name, version, p["description"]?.jsonPrimitive?.contentOrNull)
                }
            }
            if (items.isEmpty()) break
            page++
        }
        result.distinctBy { it.id to it.version }
    }

    suspend fun acquire(model: ModelPackage): AzphaltModel = withContext(Dispatchers.IO) {
        val id = enc(model.id)
        val detail = json.parseToJsonElement(get("/packages/$id").first.decodeToString()).jsonObject
        val digest = detail["versions"]?.jsonArray.orEmpty()
            .firstOrNull { it.jsonObject["version"]?.jsonPrimitive?.contentOrNull == model.version }
            ?.jsonObject?.get("fileDigest")?.jsonPrimitive?.contentOrNull
            ?: throw IllegalStateException("Azphalt did not publish a package file digest")
        require(Regex("^sha256-[a-f0-9]{64}$").matches(digest))
        val (bytes, _) = get("/packages/$id/versions/${enc(model.version)}/download")
        val actual = "sha256-" + MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        check(actual == digest) { "Azphalt package download failed its SHA-256 check" }
        AzphaltModelReader.read(ByteArrayInputStream(bytes), model.id, model.version)
    }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
}
