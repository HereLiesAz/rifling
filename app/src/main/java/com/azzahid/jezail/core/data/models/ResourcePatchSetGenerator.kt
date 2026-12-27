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

    data class DensityFamily(val type: String, val name: String, val extension: String, val paths: List<String>) {
        val label: String get() = "$type/$name.$extension (${paths.size} density variants)"
    }

    /** Groups only matching drawable/mipmap resources in distinct density buckets. */
    fun discoverDensityFamilies(apk: File): List<DensityFamily> {
        val densities = setOf("ldpi", "mdpi", "tvdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
        val grouped = LinkedHashMap<Pair<String, String>, MutableList<Pair<String, String>>>()
        discover(apk).forEach { path ->
            val folder = path.substringAfter("res/").substringBefore('/')
            val match = Regex("(mipmap|drawable)(?:-([a-z0-9-]+))?").matchEntire(folder) ?: return@forEach
            val qualifier = match.groupValues[2]
            if (qualifier.isNotEmpty() && qualifier !in densities) return@forEach
            val file = path.substringAfterLast('/')
            val name = file.substringBeforeLast('.')
            val extension = file.substringAfterLast('.')
            grouped.getOrPut(match.groupValues[1] to "$name.$extension") { mutableListOf() } += qualifier to path
        }
        return grouped.mapNotNull { (key, entries) ->
            if (entries.map { it.first }.distinct().size < 2) return@mapNotNull null
            DensityFamily(key.first, key.second.substringBeforeLast('.'), key.second.substringAfterLast('.'), entries.map { it.second }.sorted())
        }.sortedBy { it.label }
    }

    /** Replace a complete density family in one hash-bound resources archive patch set. */
    fun renderDensityFamily(apk: File, replacements: Map<String, ByteArray>): String {
        require(replacements.size in 2..PatchSet.MAX_OPS) { "Choose a density family with at least two variants" }
        val families = discoverDensityFamilies(apk)
        val family = families.singleOrNull { it.paths.toSet() == replacements.keys }
            ?: throw IllegalArgumentException("Choose one complete density family discovered in the selected APK")
        var total = 0L
        val operations = family.paths.sorted().map { path ->
            val original = readOriginal(apk, path)
            val replacement = requireNotNull(replacements[path]) { "A density replacement is missing: $path" }
            require(replacement.size in 1..MAX_RESOURCE_BYTES) { "A replacement image is empty or exceeds 8 MiB" }
            total += replacement.size
            require(total <= MAX_RESOURCE_BYTES) { "The complete density family exceeds the 8 MiB replacement budget" }
            buildJsonObject {
                put("type", "replace")
                put("path", path)
                put("expectedSha256", sha256(original))
                put("content", Base64.encode(replacement))
            }
        }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "native-density-family")
            put("description", "Coordinated replacement of all existing density variants for one raster resource.")
            put("ops", JsonArray(operations))
        }
        val text = root.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= PatchBundleReader.MAX_BYTES) {
            "The generated density-family patch set exceeds the 16 MiB document limit"
        }
        val bundle = PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        require(bundle.patchSet.ops.size == replacements.size)
        require(bundle.contents.size == replacements.size)
        return text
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
