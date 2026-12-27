package com.azzahid.jezail.core.data.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One literal value worth looking for in the APK's bytes: where it came from, and the text itself. */
data class DiscoveredLiteral(val source: String, val text: String)

/**
 * Pulls literal strings worth searching an APK for out of an exported recording: the hosts, addresses, URLs and Java-call arguments
 * the Frida capture saw at runtime. This is a starting point for a patch, not a patch: nothing here decides what to replace anything
 * with, or touches a file. [CallDiscovery] only reads the "calls" array of an exported session document (see docs/native-diagnostics.md);
 * it does not need the rest of the schema, so it tolerates older and newer exports alike.
 */
object CallDiscovery {
    /** Most literals kept; an export can hold thousands of calls, and only the first ones found are worth proposing. */
    const val MAX_LITERALS = 40

    /** Printable ASCII only, and a length a real host, URL or argument can plausibly be: 4 to 200 bytes once encoded as UTF-8. */
    private val ASCII_PRINTABLE = Regex("^[\\x20-\\x7e]{4,200}$")

    /** The fields worth reading from a call's detail map: where a host, address, URL or argument text is put by the capture script. */
    private val FIELDS = listOf("host", "addr", "url", "args")

    /** Reads only the top-level "calls" array of [exportedSessionJson] (an exported recording, or just its calls); never throws. */
    fun fromExportedSession(exportedSessionJson: ByteArray): List<DiscoveredLiteral> = runCatching {
        val root = Json.parseToJsonElement(String(exportedSessionJson, Charsets.UTF_8))
        val calls = (root as? JsonObject)?.get("calls")?.jsonArray ?: (root as? JsonArray) ?: return emptyList()
        literals(calls)
    }.getOrDefault(emptyList())

    private fun literals(calls: JsonArray): List<DiscoveredLiteral> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<DiscoveredLiteral>()
        for (call in calls) {
            if (out.size >= MAX_LITERALS) break
            val obj = call as? JsonObject ?: continue
            val detail = obj["detail"]?.jsonObject ?: continue
            for (field in FIELDS) {
                val text = detail[field]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
                for (candidate in text.split(", ")) {
                    if (out.size >= MAX_LITERALS) break
                    if (!ASCII_PRINTABLE.matches(candidate) || !seen.add(candidate)) continue
                    out += DiscoveredLiteral(field, candidate)
                }
            }
        }
        return out
    }
}

/** A literal the generator found in the APK, verified against the bytes at the moment it was found. */
data class SuggestedPatchOp(val path: String, val offset: Long, val expectedHex: String, val source: String, val text: String)

/**
 * Turns [SuggestedPatchOp]s into the same JSON a chosen patch-set document would be (`rifling-patch-set-1`), so it can be dropped
 * straight into the Patch screen's editor. Every suggestion's replacement defaults to its own bytes: built unedited, it changes
 * nothing. The operator decides what to replace it with and must keep the same byte length (the existing byte-patch rule); this
 * document only locates and verifies where a runtime-discovered value sits, it does not choose a new value for it.
 */
object PatchSuggestionDocument {
    fun render(ops: List<SuggestedPatchOp>, id: String = "frida-discoveries"): String {
        val opsJson = ops.joinToString(",\n") { op ->
            """    { "type": "bytes", "path": ${quote(op.path)}, "offset": ${op.offset}, "expected": ${quote(op.expectedHex)}, "replacement": ${quote(op.expectedHex)} }"""
        }
        val description = "Byte offsets where a value the Frida capture discovered (${ops.map { it.source }.distinct().sorted().joinToString(", ")}) " +
            "appears verbatim in the APK. Each replacement is the same bytes by default (building this unedited changes nothing); edit a " +
            "replacement to the same number of bytes to change what the app does with it."
        return """{
  "format": "rifling-patch-set-1",
  "id": ${quote(id)},
  "description": ${quote(description)},
  "ops": [
$opsJson
  ]
}
"""
    }

    private fun quote(text: String): String = JsonPrimitive(text).toString()
}
