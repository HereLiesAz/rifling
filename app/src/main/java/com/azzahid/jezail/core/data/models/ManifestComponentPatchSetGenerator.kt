package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A requested enabled-state change for one existing manifest component. */
data class ManifestComponentEnabledDraft(val type: String, val name: String, val enabled: Boolean)

/** Discovers and generates hash-bound, validated component enabled-state operations. */
internal object ManifestComponentPatchSetGenerator {
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024

    fun discover(apk: File): List<AxmlEditor.PatchableManifestComponent> {
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            var manifest: java.util.zip.ZipEntry? = null
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                require(++count <= 10_000) { "The APK has too many entries to inspect" }
                if (entry.name == PatchOp.MANIFEST_PATH) {
                    require(manifest == null) { "The APK contains duplicate compiled manifests" }
                    manifest = entry
                }
            }
            val entry = requireNotNull(manifest) { "The APK has no compiled AndroidManifest.xml" }
            require(entry.size in 40..MAX_MANIFEST_BYTES.toLong()) { "The compiled manifest is outside the editor size limit" }
            val bytes = zip.getInputStream(entry).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= MAX_MANIFEST_BYTES) { "The compiled manifest exceeds the editor size limit" }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            return AxmlEditor.patchableComponentDeclarations(bytes)
        }
    }

    fun render(apk: File, changes: List<ManifestComponentEnabledDraft>): String {
        require(changes.isNotEmpty()) { "Choose at least one component change" }
        require(changes.size <= PatchSet.MAX_OPS) { "Too many component changes" }
        val discovered = discover(apk)
        val duplicateKeys = discovered.groupingBy { it.type to it.name }.eachCount().filterValues { it != 1 }.keys
        require(duplicateKeys.isEmpty()) { "The manifest contains ambiguous component declarations" }
        require(changes.map { it.type to it.name }.distinct().size == changes.size) { "A component may be changed only once" }
        val byKey = discovered.associateBy { it.type to it.name }
        changes.forEach { change ->
            require(change.type in setOf("activity", "service", "receiver", "provider")) { "Unsupported component type" }
            val current = requireNotNull(byKey[change.type to change.name]) { "Choose a component discovered in the selected APK" }
            require(current.enabled != change.enabled) { "The component already has the requested enabled state: ${change.name}" }
        }
        val manifestSha = ManifestPatchSetGenerator.manifestSha256(apk)
        val operations = changes.sortedWith(compareBy({ it.type }, { it.name })).map { change ->
            buildJsonObject {
                put("type", "manifestComponentEnabled")
                put("path", PatchOp.MANIFEST_PATH)
                put("expectedSha256", manifestSha)
                put("componentType", change.type)
                put("componentName", change.name)
                put("enabled", change.enabled)
            }
        }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "native-components")
            put("description", "Point-and-click component enabled-state changes for the selected APK.")
            put("ops", JsonArray(operations))
        }
        val text = root.toString()
        PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        return text
    }
}
