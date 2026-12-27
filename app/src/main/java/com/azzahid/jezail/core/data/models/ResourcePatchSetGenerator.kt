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
        val counts = LinkedHashMap<String, Int>()
        var inspected = 0
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            inspected++
            require(inspected <= MAX_APK_ENTRIES) { "The APK has too many entries to inspect" }
            if (!entry.isDirectory && entry.name.matches(RESOURCE_PATH)) {
                counts[entry.name] = (counts[entry.name] ?: 0) + 1
            }
        }
        val candidates = counts.filterValues { it == 1 }.keys.sorted()
        require(candidates.size <= MAX_RESOURCE_CHOICES) { "The APK has too many raster resources to list safely" }
        candidates
    }

    /** Read the exact existing entry, refusing duplicate names and expansion beyond the resource cap. */
    fun readOriginal(apk: File, path: String): ByteArray = ZipFile(apk).use { zip ->
        require(path.matches(RESOURCE_PATH)) { "Only existing PNG and WebP drawable/mipmap resources can be replaced" }
        var match: java.util.zip.ZipEntry? = null
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.name == path && !entry.isDirectory) {
                require(match == null) { "The selected resource is duplicated in the APK" }
                match = entry
            }
        }
        val entry = requireNotNull(match) { "The selected resource is missing from the APK" }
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
