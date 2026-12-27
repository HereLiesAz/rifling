package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor
import com.reandroid.arsc.chunk.TableBlock
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile

/** One raster-backed adaptive-icon layer whose referenced resource is resolved by the compiled resource table. */
data class AdaptiveIconLayerCandidate(
    val iconPath: String,
    val iconName: String,
    val layer: String,
    val resourceType: String,
    val resourceName: String,
    val paths: List<String>,
) {
    val label: String get() = "$iconName · $layer · $resourceType/$resourceName"
}

/** Discovers adaptive-icon XML and resolves only resource-backed raster layers. */
object AdaptiveIconPatchSetGenerator {
    private const val MAX_ENTRIES = 10_000
    private const val MAX_XML_BYTES = 8 * 1024 * 1024
    private const val MAX_TABLE_BYTES = 8 * 1024 * 1024
    private val ICON_XML = Regex("res/(?:mipmap|drawable)-anydpi-v[0-9]+/[a-z0-9_]+\\.xml")

    fun discover(apk: File): List<AdaptiveIconLayerCandidate> {
        val rasterPaths = ResourcePatchSetGenerator.discover(apk)
        val densityFamilies = ResourcePatchSetGenerator.discoverDensityFamilies(apk)
        val tableBytes = readEntry(apk, "resources.arsc", MAX_TABLE_BYTES)
        val table = TableBlock.load(ByteArrayInputStream(tableBytes))
        val xmlEntries = ArrayList<Pair<String, ByteArray>>()
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            var inspected = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                require(++inspected <= MAX_ENTRIES) { "The APK has too many entries to inspect" }
                if (!entry.isDirectory && entry.name.matches(ICON_XML)) {
                    xmlEntries += entry.name to readEntry(zip, entry, MAX_XML_BYTES)
                }
            }
        }
        val result = ArrayList<AdaptiveIconLayerCandidate>()
        xmlEntries.forEach xmlLoop@ { (iconPath, xml) ->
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
                if (paths.isNotEmpty()) {
                    result += AdaptiveIconLayerCandidate(
                        iconPath, iconPath.substringAfterLast('/').substringBeforeLast('.'),
                        layer.element, type, name, paths,
                    )
                }
            }
        }
        require(result.size <= 500) { "The APK has too many adaptive-icon layers to list safely" }
        return result.distinctBy { listOf(it.iconPath, it.layer, it.resourceType, it.resourceName) }
            .sortedWith(compareBy({ it.iconName }, { it.layer }))
    }

    private fun readEntry(apk: File, path: String, maxBytes: Int): ByteArray = ZipFile(apk).use { zip ->
        var match: java.util.zip.ZipEntry? = null
        val entries = zip.entries()
        var count = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            require(++count <= MAX_ENTRIES) { "The APK has too many entries to inspect" }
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
