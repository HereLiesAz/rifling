package com.azzahid.jezail.core.data.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** A patch set together with the replacement bytes it refers to. */
class PatchBundle(val patchSet: PatchSet, val contents: Map<String, ByteArray>)

/**
 * Reads the developer-supplied patch-set document. Strict: exact keys, no duplicates, bounded sizes, content inline
 * as base64. Nothing in the document is executed or interpreted beyond the operations defined in [PatchOp].
 *
 * ```
 * {"format":"rifling-patch-set-1","id":"debug-variant","description":"...",
 *  "ops":[{"type":"bytes","path":"classes.dex","offset":120,"expected":"01020304","replacement":"09090909"},
 *         {"type":"replace","path":"AndroidManifest.xml","expectedSha256":"<64 hex>","content":"<base64>"},
 *         {"type":"add","path":"assets/probe.json","content":"<base64>"},
 *         {"type":"remove","path":"assets/old.txt","expectedSha256":"<64 hex>"},
 *         {"type":"manifestPermission","path":"AndroidManifest.xml","expectedSha256":"<64 hex>","name":"android.permission.INTERNET","present":true},
 *         {"type":"smaliClass","path":"classes.dex","expectedSha256":"<64 hex>","mode":"replace","class":"Lcom/example/A;","smali":".class ..."}]}
 * ```
 */
@OptIn(ExperimentalEncodingApi::class)
object PatchBundleReader {
    const val FORMAT = "rifling-patch-set-1"
    const val FORMAT_V2 = "rifling-patch-set-2"
    const val MAX_BYTES = 16 * 1024 * 1024
    const val MAX_CONTENT_BYTES = 8 * 1024 * 1024

    fun read(bytes: ByteArray): PatchBundle {
        require(bytes.size in 2..MAX_BYTES) { "Unsupported patch document size" }
        val root = try {
            Json.parseToJsonElement(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw IllegalArgumentException("Not a JSON document")
        }
        require(root is JsonObject) { "Unexpected document fields" }
        val version = when (text(root["format"])) {
            FORMAT -> 1
            FORMAT_V2 -> 2
            else -> throw IllegalArgumentException("Unsupported format")
        }
        val expectedKeys = if (version == 1) setOf("format", "id", "description", "ops")
            else setOf("format", "id", "description", "preconditions", "ops")
        require(root.keys == expectedKeys) { "Unexpected document fields" }
        val id = requireNotNull(text(root["id"])) { "Missing id" }
        val description = requireNotNull(text(root["description"])) { "Missing description" }
        val preconditions = if (version == 2) {
            val values = root["preconditions"] as? JsonArray ?: throw IllegalArgumentException("preconditions must be an array")
            require(values.size in 1..PatchSet.MAX_PRECONDITIONS) { "Unsupported number of preconditions" }
            values.mapIndexed { index, element -> precondition(element, index) }
        } else emptyList()
        val array = root["ops"] as? JsonArray ?: throw IllegalArgumentException("ops must be an array")
        require(array.size in 1..PatchSet.MAX_OPS) { "Unsupported number of operations" }
        val contents = LinkedHashMap<String, ByteArray>()
        val ops = array.mapIndexed { index, element -> op(element, index, contents) }
        return PatchBundle(PatchSet(id, description, ops, version, preconditions).also { it.validate() }, contents)
    }

    private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun number(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

    private fun content(e: JsonElement?): ByteArray {
        val encoded = requireNotNull(text(e)) { "Missing content" }
        val bytes = try { Base64.decode(encoded) } catch (_: Exception) { throw IllegalArgumentException("Content is not base64") }
        require(bytes.size <= MAX_CONTENT_BYTES) { "Content too large" }
        return bytes
    }

    private fun precondition(element: JsonElement, index: Int): PatchPrecondition {
        val value = element as? JsonObject ?: throw IllegalArgumentException("Precondition $index is not an object")
        require(value.keys == setOf("type", "path", "class", "dexSha256", "classSha256")) {
            "Precondition $index has unexpected fields"
        }
        require(text(value["type"]) == "dexClass") { "Precondition $index has an unsupported type" }
        return PatchPrecondition(
            requireNotNull(text(value["path"])) { "Precondition $index has no DEX path" },
            requireNotNull(text(value["class"])) { "Precondition $index has no class descriptor" },
            requireNotNull(text(value["dexSha256"])) { "Precondition $index has no DEX SHA-256" },
            requireNotNull(text(value["classSha256"])) { "Precondition $index has no class SHA-256" },
        )
    }

    private fun op(element: JsonElement, index: Int, contents: MutableMap<String, ByteArray>): PatchOp {
        val o = element as? JsonObject ?: throw IllegalArgumentException("Operation $index is not an object")
        val path = requireNotNull(text(o["path"])) { "Operation $index has no path" }
        return when (text(o["type"])) {
            "bytes" -> {
                require(o.keys == setOf("type", "path", "offset", "expected", "replacement")) { "Operation $index has unexpected fields" }
                PatchOp.BytePatch(
                    path, requireNotNull(number(o["offset"])) { "Operation $index needs an integer offset" },
                    requireNotNull(text(o["expected"])), requireNotNull(text(o["replacement"]))
                )
            }
            "dexMethod" -> {
                require(o.keys == setOf("type", "path", "method", "unitOffset", "expected", "replacement")) { "Operation $index has unexpected fields" }
                PatchOp.DexMethodPatch(
                    path, requireNotNull(text(o["method"])), requireNotNull(number(o["unitOffset"])) { "Operation $index needs an integer unitOffset" },
                    requireNotNull(text(o["expected"])), requireNotNull(text(o["replacement"]))
                )
            }
            "manifestBoolean" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "element", "attribute", "value")) { "Operation $index has unexpected fields" }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                val value = (o["value"] as? JsonPrimitive)?.takeIf { !it.isString }?.content
                require(value == "true" || value == "false") { "Operation $index needs a true or false value" }
                PatchOp.SetManifestBoolean(
                    requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["element"])),
                    requireNotNull(text(o["attribute"])), value == "true"
                )
            }
            "manifestInt" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "element", "attribute", "value")) { "Operation $index has unexpected fields" }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                val value = requireNotNull(number(o["value"])) { "Operation $index needs an integer value" }
                require(value in 0..PatchSet.MAX_MANIFEST_INT.toLong()) { "Operation $index has an integer out of range" }
                PatchOp.SetManifestInt(
                    requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["element"])), requireNotNull(text(o["attribute"])), value.toInt()
                )
            }
            "manifestString" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "element", "attribute", "value")) { "Operation $index has unexpected fields" }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                PatchOp.SetManifestString(
                    requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["element"])), requireNotNull(text(o["attribute"])),
                    requireNotNull(text(o["value"])) { "Operation $index needs a string value" }
                )
            }
            "manifestMetaData" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "name", "value")) { "Operation $index has unexpected fields" }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                val raw = o["value"]
                val value = if (raw is kotlinx.serialization.json.JsonNull) null else requireNotNull(text(raw)) { "Operation $index needs a string value or null" }
                PatchOp.SetManifestMetaData(requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["name"])), value)
            }
            "manifestComponentEnabled" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "componentType", "componentName", "enabled")) { "Operation $index has unexpected fields" }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                val enabled = (o["enabled"] as? JsonPrimitive)?.takeIf { !it.isString }?.content
                require(enabled == "true" || enabled == "false") { "Operation $index needs a true or false enabled value" }
                PatchOp.SetManifestComponentEnabled(
                    requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["componentType"])),
                    requireNotNull(text(o["componentName"])), enabled == "true"
                )
            }
            "manifestActivityAlias" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "mode", "name", "targetActivity", "enabled", "exported", "label", "permission")) {
                    "Operation $index has unexpected fields"
                }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                fun nullableString(field: String): String? =
                    if (o[field] == JsonNull) null else requireNotNull(text(o[field])) { "Operation $index $field must be a string or null" }
                fun nullableBoolean(field: String): Boolean? {
                    val value = o[field]
                    if (value == JsonNull) return null
                    val content = (value as? JsonPrimitive)?.takeIf { !it.isString }?.content
                    require(content == "true" || content == "false") { "Operation $index $field must be a boolean or null" }
                    return content == "true"
                }
                PatchOp.SetManifestActivityAlias(
                    requireNotNull(text(o["expectedSha256"])),
                    requireNotNull(text(o["mode"])),
                    requireNotNull(text(o["name"])),
                    nullableString("targetActivity"),
                    nullableBoolean("enabled"),
                    nullableBoolean("exported"),
                    nullableString("label"),
                    nullableString("permission"),
                )
            }
            "manifestIntentFilter" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "componentType", "componentName", "filterIndex", "mode", "actions", "categories", "data")) {
                    "Operation $index has unexpected fields"
                }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                fun stringArray(field: String): List<String> {
                    val array = o[field] as? JsonArray ?: throw IllegalArgumentException("Operation $index $field must be an array")
                    return array.map { requireNotNull(text(it)) { "Operation $index $field must contain strings" } }
                }
                val dataArray = o["data"] as? JsonArray ?: throw IllegalArgumentException("Operation $index data must be an array")
                val dataRules = dataArray.map { element ->
                    val rule = element as? JsonObject ?: throw IllegalArgumentException("Operation $index data rule must be an object")
                    rule.mapValues { (_, value) ->
                        requireNotNull(text(value)) { "Operation $index data values must be strings" }
                    }
                }
                val filterIndex = requireNotNull(number(o["filterIndex"])) { "Operation $index needs an integer filterIndex" }
                require(filterIndex in 0..100) { "Operation $index has an invalid filterIndex" }
                PatchOp.SetManifestIntentFilter(
                    requireNotNull(text(o["expectedSha256"])),
                    requireNotNull(text(o["componentType"])),
                    requireNotNull(text(o["componentName"])),
                    filterIndex.toInt(),
                    requireNotNull(text(o["mode"])),
                    stringArray("actions"),
                    stringArray("categories"),
                    dataRules,
                )
            }
            "manifestPermission" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "name", "present")) { "Operation $index has unexpected fields" }
                require(path == PatchOp.MANIFEST_PATH) { "Manifest operations apply to ${PatchOp.MANIFEST_PATH}" }
                val present = (o["present"] as? JsonPrimitive)?.takeIf { !it.isString }?.content
                require(present == "true" || present == "false") { "Operation $index needs a true or false present" }
                PatchOp.SetManifestPermission(
                    requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["name"])), present == "true"
                )
            }
            "smaliClass" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "mode", "class", "smali")) { "Operation $index has unexpected fields" }
                val mode = text(o["mode"])
                require(mode == "replace" || mode == "add") { "Operation $index needs mode replace or add" }
                PatchOp.SmaliClassPatch(
                    path, requireNotNull(text(o["expectedSha256"])), requireNotNull(text(o["class"])),
                    mode == "replace", requireNotNull(text(o["smali"])) { "Operation $index needs smali text" }
                )
            }
            "replace" -> {
                require(o.keys == setOf("type", "path", "expectedSha256", "content")) { "Operation $index has unexpected fields" }
                val id = "c$index"
                contents[id] = content(o["content"])
                PatchOp.ReplaceEntry(path, requireNotNull(text(o["expectedSha256"])), id)
            }
            "add" -> {
                require(o.keys == setOf("type", "path", "content")) { "Operation $index has unexpected fields" }
                val id = "c$index"
                contents[id] = content(o["content"])
                PatchOp.AddEntry(path, id)
            }
            "remove" -> {
                require(o.keys == setOf("type", "path", "expectedSha256")) { "Operation $index has unexpected fields" }
                PatchOp.RemoveEntry(path, requireNotNull(text(o["expectedSha256"])))
            }
            else -> throw IllegalArgumentException("Operation $index has an unsupported type")
        }
    }
}
