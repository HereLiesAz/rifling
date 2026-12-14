package com.azzahid.jezail.core.assistant

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.DiagnosticSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** A claim a model made about one specific row of the exported report, with its stated uncertainty. */
internal data class Finding(
    val claim: String,
    val section: String,
    val index: Int,
    val confidence: String,
    val limitation: String,
)

/** A finding whose cited row exists in the report; [evidence] is that row, taken from Rifling and not from the model. */
internal data class ResolvedFinding(val finding: Finding, val evidence: JsonElement)

internal data class FindingsResult(val resolved: List<ResolvedFinding>, val rejected: Int)

/**
 * Validates model-proposed findings against the report. Model output is untrusted text: it is parsed strictly,
 * every finding must cite an existing (section, index) and state a limitation, and anything else is dropped and
 * counted. A finding is a claim to check against the shown evidence row, not a verified conclusion.
 */
internal object FindingsParser {
    const val MAX_FINDINGS = 16
    const val MAX_CLAIM = 500
    const val MAX_LIMITATION = 300
    private val confidences = setOf("low", "medium", "high")
    private val allowedKeys = setOf("claim", "section", "index", "confidence", "limitation")

    fun parse(text: String, report: DiagnosticSession): FindingsResult {
        val array = findingsArray(text) ?: return FindingsResult(emptyList(), 0)
        val resolved = mutableListOf<ResolvedFinding>()
        var rejected = 0
        val seen = mutableSetOf<Pair<String, Int>>()
        array.take(MAX_FINDINGS).forEach { element ->
            val finding = finding(element)
            val evidence = finding?.let { McpDiagnosticProtocol.rowAt(report, it.section, it.index) }
            if (finding == null || evidence == null || !seen.add(finding.section to finding.index)) rejected++
            else resolved += ResolvedFinding(finding, evidence)
        }
        rejected += (array.size - MAX_FINDINGS).coerceAtLeast(0)
        return FindingsResult(resolved, rejected)
    }

    /** Accept a JSON object with a `findings` array, optionally inside a code fence. Anything else yields no findings. */
    private fun findingsArray(text: String): JsonArray? {
        val body = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val root = try { Json.parseToJsonElement(body) } catch (_: Exception) { return null }
        if (root !is JsonObject || root.keys != setOf("findings")) return null
        return root["findings"] as? JsonArray
    }

    private fun finding(element: JsonElement): Finding? {
        val o = element as? JsonObject ?: return null
        if (!allowedKeys.containsAll(o.keys) || o.keys.size != allowedKeys.size) return null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val claim = text("claim")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_CLAIM } ?: return null
        val section = text("section")?.takeIf { McpDiagnosticProtocol.isSection(it) } ?: return null
        val index = (o["index"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it >= 0 } ?: return null
        val confidence = text("confidence")?.lowercase()?.takeIf { it in confidences } ?: return null
        val limitation = text("limitation")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_LIMITATION } ?: return null
        return Finding(claim, section, index, confidence, limitation)
    }
}
