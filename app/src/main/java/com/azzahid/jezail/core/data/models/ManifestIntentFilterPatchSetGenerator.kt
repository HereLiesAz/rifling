package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class ManifestIntentFilterDraft(
    val componentType: String,
    val componentName: String,
    val filterIndex: Int,
    val mode: String,
    val actions: List<String>,
    val categories: List<String>,
    val dataRules: List<Map<String, String>>,
)

data class ManifestIntentFilterComponent(val type: String, val name: String, val filterCount: Int) {
    val key: String get() = "$type $name"
}

/** Generates one strict, original-manifest-hash-bound intent-filter operation. */
object ManifestIntentFilterPatchSetGenerator {
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024
    private const val MAX_APK_ENTRIES = 10_000

    fun discover(apk: File): List<ManifestIntentFilterComponent> {
        val manifest = readManifest(apk)
        val components = AxmlEditor.patchableComponentDeclarations(manifest)
        return components.groupingBy { it.type to it.name }.eachCount()
            .filterValues { it == 1 }.keys.map { (type, name) ->
                ManifestIntentFilterComponent(type, name, AxmlEditor.intentFilterCount(manifest, type, name))
            }.sortedWith(compareBy({ it.type }, { it.name }))
    }

    fun render(apk: File, draft: ManifestIntentFilterDraft): String {
        val manifest = readManifest(apk)
        AxmlEditor.setIntentFilter(
            manifest, draft.componentType, draft.componentName, draft.filterIndex, draft.mode,
            draft.actions, draft.categories, draft.dataRules,
        )
        val expected = MessageDigest.getInstance("SHA-256").digest(manifest).joinToString("") { "%02x".format(it) }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "native-intent-filter")
            put("description", "Hash-bound intent-filter edit on one existing manifest component.")
            put("ops", JsonArray(listOf(buildJsonObject {
                put("type", "manifestIntentFilter")
                put("path", PatchOp.MANIFEST_PATH)
                put("expectedSha256", expected)
                put("componentType", draft.componentType)
                put("componentName", draft.componentName)
                put("filterIndex", draft.filterIndex)
                put("mode", draft.mode)
                put("actions", JsonArray(draft.actions.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                put("categories", JsonArray(draft.categories.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                put("data", JsonArray(draft.dataRules.map { rule ->
                    buildJsonObject { rule.toSortedMap().forEach { (key, value) -> put(key, value) } }
                }))
            })))
        }
        val text = root.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= PatchBundleReader.MAX_BYTES) { "The generated patch set exceeds the document limit" }
        val bundle = PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        require(bundle.patchSet.ops.single() is PatchOp.SetManifestIntentFilter)
        return text
    }

    private fun readManifest(apk: File): ByteArray = ZipFile(apk).use { zip ->
        var match: java.util.zip.ZipEntry? = null
        val entries = zip.entries()
        var count = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            require(++count <= MAX_APK_ENTRIES) { "The APK has too many entries to inspect" }
            if (entry.name == PatchOp.MANIFEST_PATH) {
                require(match == null) { "The APK contains duplicate compiled manifests" }
                match = entry
            }
        }
        val entry = requireNotNull(match) { "The APK has no compiled manifest" }
        require(entry.size in 40..MAX_MANIFEST_BYTES.toLong()) { "The compiled manifest is empty or exceeds 8 MiB" }
        zip.getInputStream(entry).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(output.size().toLong() + n <= MAX_MANIFEST_BYTES) { "The compiled manifest exceeds 8 MiB" }
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        }
    }
}
