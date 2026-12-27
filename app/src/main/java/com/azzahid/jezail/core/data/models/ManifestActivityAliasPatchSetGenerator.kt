package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ManifestActivityAliasDraft(
    val mode: String,
    val name: String,
    val targetActivity: String? = null,
    val enabled: Boolean? = null,
    val exported: Boolean? = null,
    val label: String? = null,
    val permission: String? = null,
)

data class ManifestActivityAliasTargets(val activities: List<String>, val aliases: List<String>)

/** Discovers targets and generates hash-bound activity-alias operations. */
object ManifestActivityAliasPatchSetGenerator {
    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024
    private const val MAX_APK_ENTRIES = 10_000

    fun discover(apk: File): ManifestActivityAliasTargets {
        val manifest = readManifest(apk)
        val components = AxmlEditor.patchableComponentDeclarations(manifest)
            .groupingBy { it.type to it.name }.eachCount().filterValues { it == 1 }.keys
        return ManifestActivityAliasTargets(
            components.filter { it.first == "activity" }.map { it.second }.sorted(),
            components.filter { it.first == "activity-alias" }.map { it.second }.sorted(),
        )
    }

    fun render(apk: File, draft: ManifestActivityAliasDraft): String {
        val manifest = readManifest(apk)
        val edited = AxmlEditor.setActivityAlias(
            manifest, draft.mode, draft.name, draft.targetActivity, draft.enabled, draft.exported, draft.label, draft.permission,
        )
        require(!edited.bytes.contentEquals(manifest)) { "The activity-alias operation changes nothing" }
        val expected = MessageDigest.getInstance("SHA-256").digest(manifest).joinToString("") { "%02x".format(it) }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "native-activity-alias")
            put("description", "Hash-bound activity-alias ${draft.mode} operation.")
            put("ops", JsonArray(listOf(buildJsonObject {
                put("type", "manifestActivityAlias")
                put("path", PatchOp.MANIFEST_PATH)
                put("expectedSha256", expected)
                put("mode", draft.mode)
                put("name", draft.name)
                put("targetActivity", draft.targetActivity?.let(::JsonPrimitive) ?: JsonNull)
                put("enabled", draft.enabled?.let(::JsonPrimitive) ?: JsonNull)
                put("exported", draft.exported?.let(::JsonPrimitive) ?: JsonNull)
                put("label", draft.label?.let(::JsonPrimitive) ?: JsonNull)
                put("permission", draft.permission?.let(::JsonPrimitive) ?: JsonNull)
            })))
        }
        val text = root.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= PatchBundleReader.MAX_BYTES) { "The generated patch set exceeds the document limit" }
        val bundle = PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        require(bundle.patchSet.ops.single() is PatchOp.SetManifestActivityAlias)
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
