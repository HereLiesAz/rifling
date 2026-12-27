package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Converts native editor values to the existing strict patch-set contract. */
object ManifestPatchSetGenerator {

    /** SHA-256 of the exact uncompressed AndroidManifest.xml entry in an APK, with a bounded read. */
    fun manifestSha256(apk: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        ZipFile(apk).use { zip ->
            var match: java.util.zip.ZipEntry? = null
            val entries = zip.entries()
            var inspected = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                inspected++
                require(inspected <= 10_000) { "The APK has too many entries to inspect" }
                if (entry.name == PatchOp.MANIFEST_PATH) {
                    require(match == null) { "The APK contains duplicate compiled manifests" }
                    match = entry
                }
            }
            val entry = requireNotNull(match) { "The APK has no compiled AndroidManifest.xml" }
            require(entry.size in 1..MAX_MANIFEST_BYTES.toLong()) { "The compiled manifest is empty or exceeds the 8 MiB editor limit" }
            var total = 0L
            zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_MANIFEST_BYTES) { "The compiled manifest exceeds the 8 MiB editor limit" }
                    digest.update(buffer, 0, count)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private const val MAX_MANIFEST_BYTES = 8 * 1024 * 1024

    fun render(expectedManifestSha256: String, draft: ManifestPatchDraft): String {
        require(expectedManifestSha256.matches(Regex("[a-f0-9]{64}"))) { "The selected manifest fingerprint is invalid" }
        val operations = buildList<JsonObject> {
            draft.applicationLabel?.takeIf(String::isNotBlank)?.let {
                add(manifestString(expectedManifestSha256, "application", "label", it))
            }
            draft.versionName?.takeIf(String::isNotBlank)?.let {
                add(manifestString(expectedManifestSha256, "manifest", "versionName", it))
            }
            draft.versionCode?.takeIf(String::isNotBlank)?.let { raw ->
                val value = raw.toIntOrNull() ?: throw IllegalArgumentException("Version code must be a whole number")
                require(value >= 0) { "Version code cannot be negative" }
                add(manifestInt(expectedManifestSha256, "manifest", "versionCode", value))
            }
            draft.applicationFlags.toSortedMap().forEach { (attribute, value) ->
                require(attribute in AxmlEditor.BOOLEAN_ATTRIBUTES) { "Unsupported application flag: $attribute" }
                add(buildJsonObject {
                    put("type", "manifestBoolean"); put("path", PatchOp.MANIFEST_PATH)
                    put("expectedSha256", expectedManifestSha256); put("element", "application")
                    put("attribute", attribute); put("value", value)
                })
            }

            val sdkValues = listOf(
                "minSdkVersion" to draft.minSdkVersion,
                "targetSdkVersion" to draft.targetSdkVersion,
                "maxSdkVersion" to draft.maxSdkVersion,
            ).mapNotNull { (attribute, raw) ->
                raw?.takeIf(String::isNotBlank)?.let { attribute to (it.toIntOrNull() ?: throw IllegalArgumentException("$attribute must be a whole number")) }
            }
            sdkValues.forEach { (attribute, value) ->
                require(value > 0) { "$attribute must be greater than zero" }
                add(manifestInt(expectedManifestSha256, "uses-sdk", attribute, value))
            }
            val minSdk = sdkValues.firstOrNull { it.first == "minSdkVersion" }?.second
            val targetSdk = sdkValues.firstOrNull { it.first == "targetSdkVersion" }?.second
            val maxSdk = sdkValues.firstOrNull { it.first == "maxSdkVersion" }?.second
            require(minSdk == null || targetSdk == null || minSdk <= targetSdk) { "Minimum SDK cannot exceed target SDK" }
            require(targetSdk == null || maxSdk == null || targetSdk <= maxSdk) { "Target SDK cannot exceed maximum SDK" }
            require(minSdk == null || maxSdk == null || minSdk <= maxSdk) { "Minimum SDK cannot exceed maximum SDK" }

            val setMetadata = draft.metadataToSet.toSortedMap()
            val removeMetadata = draft.metadataToRemove.map(String::trim).filter(String::isNotEmpty)
            require(setMetadata.keys.intersect(removeMetadata.toSet()).isEmpty()) {
                "A metadata name cannot be both set and removed"
            }
            require(removeMetadata.distinct().size == removeMetadata.size) { "Duplicate metadata removal" }
            setMetadata.forEach { (name, value) ->
                add(buildJsonObject {
                    put("type", "manifestMetaData"); put("path", PatchOp.MANIFEST_PATH)
                    put("expectedSha256", expectedManifestSha256); put("name", name); put("value", value)
                })
            }
            removeMetadata.forEach { name ->
                add(buildJsonObject {
                    put("type", "manifestMetaData"); put("path", PatchOp.MANIFEST_PATH)
                    put("expectedSha256", expectedManifestSha256); put("name", name)
                    put("value", kotlinx.serialization.json.JsonNull)
                })
            }
            val addPermissions = draft.permissionsToAdd.map(String::trim).filter(String::isNotEmpty)
            val removePermissions = draft.permissionsToRemove.map(String::trim).filter(String::isNotEmpty)
            require(addPermissions.distinct().size == addPermissions.size && removePermissions.distinct().size == removePermissions.size) {
                "Duplicate permission in the editor"
            }
            require(addPermissions.intersect(removePermissions.toSet()).isEmpty()) {
                "A permission cannot be both added and removed"
            }
            (addPermissions.map { it to true } + removePermissions.map { it to false }).forEach { (name, present) ->
                add(buildJsonObject {
                    put("type", "manifestPermission"); put("path", PatchOp.MANIFEST_PATH)
                    put("expectedSha256", expectedManifestSha256); put("name", name); put("present", present)
                })
            }
        }
        require(operations.isNotEmpty()) { "Choose at least one manifest change" }
        require(operations.size <= PatchSet.MAX_OPS) { "Too many manifest changes" }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT); put("id", "native-manifest")
            put("description", "Point-and-click manifest edits generated for the selected APK.")
            put("ops", JsonArray(operations))
        }
        val text = root.toString()
        PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        return text
    }

    private fun manifestString(sha: String, element: String, attribute: String, value: String): JsonObject =
        buildJsonObject {
            put("type", "manifestString"); put("path", PatchOp.MANIFEST_PATH); put("expectedSha256", sha)
            put("element", element); put("attribute", attribute); put("value", value)
        }

    private fun manifestInt(sha: String, element: String, attribute: String, value: Int): JsonObject =
        buildJsonObject {
            put("type", "manifestInt"); put("path", PatchOp.MANIFEST_PATH); put("expectedSha256", sha)
            put("element", element); put("attribute", attribute); put("value", value)
        }
}
