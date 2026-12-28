package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor
import com.reandroid.arsc.chunk.TableBlock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One adaptive-icon layer resolved to an existing raster family or vector resource. */
data class AdaptiveIconLayerCandidate(
    val iconPath: String,
    val iconName: String,
    val layer: String,
    val resourceType: String,
    val resourceName: String,
    val resourceId: Int,
    val paths: List<String>,
    val isVector: Boolean,
) {
    val label: String get() = "$iconName · $layer · $resourceType/$resourceName"
}

/** Resolves adaptive-icon references and can replace vector layers with a new raster resource family. */
@OptIn(ExperimentalEncodingApi::class)
object AdaptiveIconPatchSetGenerator {
    private const val MAX_ENTRIES = 10_000
    private const val MAX_XML_BYTES = 8 * 1024 * 1024
    private const val MAX_TABLE_BYTES = 8 * 1024 * 1024
    private val ICON_XML = Regex("res/(?:mipmap|drawable)-anydpi-v[0-9]+/[a-z0-9_]+\\.xml")
    private val RESOURCE_XML = Regex("res/(mipmap|drawable)(?:-[A-Za-z0-9+-]+)?/[a-z0-9_]+\\.xml")
    val DENSITIES = listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")

    fun discover(apk: File): List<AdaptiveIconLayerCandidate> {
        val rasterPaths = ResourcePatchSetGenerator.discover(apk)
        val densityFamilies = ResourcePatchSetGenerator.discoverDensityFamilies(apk)
        val table = TableBlock.load(ByteArrayInputStream(readEntry(apk, "resources.arsc", MAX_TABLE_BYTES)))
        val iconEntries = ArrayList<Pair<String, ByteArray>>()
        val vectorResources = ArrayList<Triple<String, String, String>>()
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            var inspected = 0
            val seenIcons = HashSet<String>()
            val seenResources = HashSet<String>()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                require(++inspected <= MAX_ENTRIES) { "The APK has too many entries to inspect" }
                if (entry.isDirectory) continue
                if (entry.name.matches(ICON_XML)) {
                    require(seenIcons.add(entry.name)) { "The APK contains duplicate adaptive-icon XML: ${entry.name}" }
                    iconEntries += entry.name to readEntry(zip, entry, MAX_XML_BYTES)
                }
                if (entry.name.matches(RESOURCE_XML)) {
                    require(seenResources.add(entry.name)) { "The APK contains duplicate drawable XML: ${entry.name}" }
                    val xml = readEntry(zip, entry, MAX_XML_BYTES)
                    if (AxmlEditor.isVectorDrawable(xml)) {
                        val folder = entry.name.substringAfter("res/").substringBefore('/')
                        val type = folder.substringBefore('-')
                        val name = entry.name.substringAfterLast('/').substringBeforeLast('.')
                        vectorResources += Triple(type, name, entry.name)
                    }
                }
            }
        }
        val result = ArrayList<AdaptiveIconLayerCandidate>()
        iconEntries.forEach { (iconPath, xml) ->
            val layers = runCatching { AxmlEditor.adaptiveIconLayers(xml) }.getOrDefault(emptyList())
            layers.forEach layerLoop@ { layer ->
                val resource = table.getResource(layer.resourceId) ?: return@layerLoop
                val type = resource.getType()
                val name = resource.getName() ?: return@layerLoop
                if (type !in setOf("drawable", "mipmap") || name.isBlank()) return@layerLoop
                val matching = rasterPaths.filter { path ->
                    val folder = path.substringAfter("res/").substringBefore('/')
                    (folder == type || folder.startsWith("$type-")) &&
                        path.substringAfterLast('/').substringBeforeLast('.') == name
                }
                val family = densityFamilies.singleOrNull { it.type == type && it.name == name }
                val paths = when {
                    family != null && matching.toSet() == family.paths.toSet() -> family.paths
                    matching.size == 1 -> matching
                    else -> emptyList()
                }
                val vectors = vectorResources.filter { it.first == type && it.second == name }
                val isVector = paths.isEmpty() && vectors.size == 1
                if (paths.isNotEmpty() || isVector) {
                    result += AdaptiveIconLayerCandidate(
                        iconPath, iconPath.substringAfterLast('/').substringBeforeLast('.'),
                        layer.element, type, name, layer.resourceId, paths, isVector,
                    )
                }
            }
        }
        require(result.size <= 500) { "The APK has too many adaptive-icon layers to list safely" }
        return result.distinctBy { listOf(it.iconPath, it.layer, it.resourceType, it.resourceName) }
            .sortedWith(compareBy({ it.iconName }, { it.layer }))
    }

    /** Adds a five-density raster resource and redirects one existing vector-backed adaptive-icon layer to it. */
    fun renderNewRasterLayer(apk: File, candidate: AdaptiveIconLayerCandidate, extension: String, replacements: Map<String, ByteArray>): String {
        require(candidate.isVector && extension in setOf("png", "webp")) { "Choose a discovered vector-backed adaptive-icon layer and PNG/WebP output" }
        require(replacements.size == DENSITIES.size) { "A replacement is required for every adaptive-icon density" }
        val current = discover(apk).singleOrNull {
            it.iconPath == candidate.iconPath && it.layer == candidate.layer &&
                it.resourceId == candidate.resourceId && it.isVector
        } ?: throw IllegalArgumentException("The adaptive-icon layer is no longer a unique vector target")
        val tableBytes = readEntry(apk, "resources.arsc", MAX_TABLE_BYTES)
        val iconXml = readEntry(apk, current.iconPath, MAX_XML_BYTES)
        val table = TableBlock.load(ByteArrayInputStream(tableBytes))
        val packageId = (current.resourceId ushr 24) and 0xff
        val pkg = table.getPackages().asSequence().singleOrNull { it.getId() == packageId }
            ?: throw IllegalArgumentException("The adaptive-icon resource package is missing or ambiguous")
        var total = 0L
        replacements.values.forEach { bytes ->
            require(bytes.isNotEmpty() && bytes.size <= ResourcePatchSetGenerator.MAX_RESOURCE_BYTES) {
                "An adaptive-icon density image is empty or exceeds 8 MiB"
            }
            total += bytes.size
            require(total <= ResourcePatchSetGenerator.MAX_RESOURCE_BYTES) { "Adaptive-icon replacements exceed the 8 MiB family budget" }
        }
        val baseName = ("rifling_${current.iconName}_${current.layer}")
            .lowercase().replace(Regex("[^a-z0-9_]+"), "_").take(100).trim('_').ifEmpty { "rifling_icon_layer" }
        var resourceName = baseName
        var suffix = 1
        while (pkg.getResource(current.resourceType, resourceName) != null) {
            resourceName = "${baseName}_${suffix++}"
            require(suffix <= 1000) { "Could not allocate a unique adaptive-icon resource name" }
        }
        var newResourceId = 0
        val addOperations = DENSITIES.mapIndexed { index, density ->
            val path = "res/${current.resourceType}-${density}/${resourceName}.${extension}"
            ZipFile(apk).use { zip -> require(zip.getEntry(path) == null) { "The adaptive-icon resource path already exists: $path" } }
            val entry = pkg.getOrCreate("-$density", current.resourceType, resourceName)
            entry.setValueAsString(path)
            val id = entry.getResourceId()
            if (index == 0) newResourceId = id else require(id == newResourceId) { "Adaptive-icon density entries received different resource IDs" }
            buildJsonObject {
                put("type", "add")
                put("path", path)
                put("content", Base64.encode(requireNotNull(replacements[density]) { "Missing adaptive-icon image for $density" }))
            }
        }
        table.refreshFull()
        val updatedTable = table.getBytes()
        require(updatedTable.size in 1..MAX_TABLE_BYTES) { "The updated resources.arsc exceeds 8 MiB" }
        val updatedXml = AxmlEditor.setAdaptiveIconLayerReference(iconXml, current.layer, newResourceId)
        val operations = buildList {
            add(buildJsonObject {
                put("type", "replace"); put("path", "resources.arsc")
                put("expectedSha256", sha256(tableBytes)); put("content", Base64.encode(updatedTable))
            })
            add(buildJsonObject {
                put("type", "replace"); put("path", current.iconPath)
                put("expectedSha256", sha256(iconXml)); put("content", Base64.encode(updatedXml.bytes))
            })
            addAll(addOperations)
        }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "adaptive-icon-raster-layer")
            put("description", "Replace a vector-backed adaptive-icon layer with a new five-density raster resource.")
            put("ops", JsonArray(operations))
        }
        val text = root.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= PatchBundleReader.MAX_BYTES) { "The generated adaptive-icon patch set exceeds the document limit" }
        val bundle = PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        require(bundle.patchSet.ops.size == DENSITIES.size + 2)
        return text
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun readEntry(apk: File, path: String, maxBytes: Int): ByteArray = ZipFile(apk).use { zip ->
        var match: java.util.zip.ZipEntry? = null
        val entries = zip.entries()
        var count = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            require(count++ < MAX_ENTRIES) { "The APK has too many entries to inspect" }
            if (entry.name == path) {
                require(match == null) { "The APK contains duplicate $path entries" }
                match = entry
            }
        }
        val entry = requireNotNull(match) { "The APK is missing $path" }
        readEntry(zip, entry, maxBytes)
    }

    private fun readEntry(zip: ZipFile, entry: java.util.zip.ZipEntry, maxBytes: Int): ByteArray {
        require(entry.size in 1..maxBytes.toLong()) { "The entry is empty or exceeds its size limit: ${entry.name}" }
        zip.getInputStream(entry).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size().toLong() + count <= maxBytes) { "The entry exceeds its size limit: ${entry.name}" }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }
}
