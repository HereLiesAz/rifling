package com.azzahid.jezail.core.data.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
 *         {"type":"remove","path":"assets/old.txt","expectedSha256":"<64 hex>"}]}
 * ```
 */
@OptIn(ExperimentalEncodingApi::class)
object PatchBundleReader {
    const val FORMAT = "rifling-patch-set-1"
    const val MAX_BYTES = 16 * 1024 * 1024
    const val MAX_CONTENT_BYTES = 8 * 1024 * 1024

    fun read(bytes: ByteArray): PatchBundle {
        require(bytes.size in 2..MAX_BYTES) { "Unsupported patch document size" }
        val root = try {
            Json.parseToJsonElement(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw IllegalArgumentException("Not a JSON document")
        }
        require(root is JsonObject && root.keys == setOf("format", "id", "description", "ops")) { "Unexpected document fields" }
        require(text(root["format"]) == FORMAT) { "Unsupported format" }
        val id = requireNotNull(text(root["id"])) { "Missing id" }
        val description = requireNotNull(text(root["description"])) { "Missing description" }
        val array = root["ops"] as? JsonArray ?: throw IllegalArgumentException("ops must be an array")
        require(array.size in 1..PatchSet.MAX_OPS) { "Unsupported number of operations" }
        val contents = LinkedHashMap<String, ByteArray>()
        val ops = array.mapIndexed { index, element -> op(element, index, contents) }
        return PatchBundle(PatchSet(id, description, ops).also { it.validate() }, contents)
    }

    private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun number(e: JsonElement?): Long? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

    private fun content(e: JsonElement?): ByteArray {
        val encoded = requireNotNull(text(e)) { "Missing content" }
        val bytes = try { Base64.decode(encoded) } catch (_: Exception) { throw IllegalArgumentException("Content is not base64") }
        require(bytes.size <= MAX_CONTENT_BYTES) { "Content too large" }
        return bytes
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
