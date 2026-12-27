package com.azzahid.jezail.core.data.models

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Builds one strict ReplaceEntry operation for an existing raster resource. */
@OptIn(ExperimentalEncodingApi::class)
object ResourcePatchSetGenerator {
    const val MAX_RESOURCE_BYTES = 8 * 1024 * 1024
    private const val MAX_RESOURCE_CHOICES = 2_000
    private const val MAX_APK_ENTRIES = 10_000
    private val RESOURCE_PATH = Regex("res/(?:mipmap|drawable)(?:-[a-z0-9-]+)?/[a-z0-9_]+\\.(?:png|webp)")

    /** Existing raster resources only. Duplicate ZIP names are excluded rather than resolved ambiguously. */
    fun discover(apk: File): List<String> = ZipFile(apk).use { zip ->
        val entries = zip.entries().asSequence().toList()
        require(entries.size <= MAX_APK_ENTRIES) { "The APK has too many entries to inspect" }
        val counts = entries.groupingBy { it.name }.eachCount()
        entries.asSequence()
            .filter { !it.isDirectory && it.name.matches(RESOURCE_PATH) && counts[it.name] == 1 }
            .map { it.name }.distinct().sorted().take(MAX_RESOURCE_CHOICES).toList()
    }

    /** Read the exact existing entry, refusing duplicate names and expansion beyond the resource cap. */
    fun readOriginal(apk: File, path: String): ByteArray = ZipFile(apk).use { zip ->
        require(path.matches(RESOURCE_PATH)) { "Only existing PNG and WebP drawable/mipmap resources can be replaced" }
        val matches = zip.entries().asSequence().filter { it.name == path && !it.isDirectory }.toList()
        require(matches.size == 1) { "The selected resource is missing or duplicated in the APK" }
        val entry = matches.single()
        require(entry.size in 1..MAX_RESOURCE_BYTES.toLong()) { "The original resource is empty or exceeds 8 MiB" }
        zip.getInputStream(entry).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size().toLong() + count <= MAX_RESOURCE_BYTES) { "The original resource exceeds 8 MiB" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun render(path: String, expectedOriginalSha256: String, replacement: ByteArray): String {
        require(path.matches(RESOURCE_PATH)) { "Only existing PNG and WebP drawable/mipmap resources can be replaced" }
        require(expectedOriginalSha256.matches(Regex("[a-f0-9]{64}"))) { "The original resource fingerprint is invalid" }
        require(replacement.size in 1..MAX_RESOURCE_BYTES) { "The replacement image must be between 1 byte and 8 MiB" }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "native-resource")
            put("description", "Raster resource replacement generated for the selected APK.")
            put("ops", JsonArray(listOf(buildJsonObject {
                put("type", "replace"); put("path", path)
                put("expectedSha256", expectedOriginalSha256); put("content", Base64.encode(replacement))
            })))
        }
        val text = root.toString()
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= PatchBundleReader.MAX_BYTES) { "The generated patch set exceeds the 16 MiB document limit" }
        val bundle = PatchBundleReader.read(bytes)
        require(bundle.patchSet.ops.single() is PatchOp.ReplaceEntry)
        require(bundle.contents.values.single().contentEquals(replacement)) { "Replacement content did not survive patch-set validation" }
        return text
    }
}
