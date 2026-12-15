package com.azzahid.jezail.core.data.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One expectation about a recorded session. Which fields apply depends on [type]; unused ones are null. */
data class ScenarioAssertion(
    val type: String,
    val source: String? = null,
    val status: String? = null,
    val category: String? = null,
    val min: Long? = null,
    val max: Long? = null,
)

/** A developer-defined set of expectations a recorded session must meet. It observes; it never drives the app. */
data class ScenarioSpec(val id: String, val description: String, val assertions: List<ScenarioAssertion>)

data class AssertionResult(val assertion: ScenarioAssertion, val passed: Boolean, val actual: String)

data class ScenarioResult(val scenarioId: String, val passed: Boolean, val results: List<AssertionResult>)

/**
 * Reads the scenario document strictly. Format:
 * `{"format":"rifling-scenario-1","id":"login-smoke","description":"...","assertions":[
 *   {"type":"coverage","source":"TRACE","status":"IMPORTED"},
 *   {"type":"samples","min":5},
 *   {"type":"running_samples","min":3},
 *   {"type":"trace_events","category":"NETWORK","min":1,"max":20},
 *   {"type":"trace_failures","max":0},
 *   {"type":"logcat_errors","max":0}]}`
 */
object ScenarioReader {
    const val FORMAT = "rifling-scenario-1"
    const val MAX_BYTES = 64 * 1024
    const val MAX_ASSERTIONS = 64
    private val id = Regex("[A-Za-z0-9_.-]{1,64}")
    private val countTypes = setOf("samples", "running_samples", "trace_events", "trace_failures", "logcat_lines", "logcat_errors", "ui_events")

    /** Read at most the document limit from a stream; a longer document is refused, not truncated. */
    fun readBounded(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(out.size() + n <= MAX_BYTES) { "Scenario document is too large" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    fun read(bytes: ByteArray): ScenarioSpec {
        require(bytes.size in 2..MAX_BYTES) { "Unsupported scenario size" }
        val root = try { Json.parseToJsonElement(String(bytes, Charsets.UTF_8)) } catch (e: Exception) { throw IllegalArgumentException("Not a JSON document") }
        require(root is JsonObject && root.keys == setOf("format", "id", "description", "assertions")) { "Unexpected document fields" }
        require(text(root["format"]) == FORMAT) { "Unsupported format" }
        val scenarioId = requireNotNull(text(root["id"])?.takeIf { id.matches(it) }) { "Invalid id" }
        val description = requireNotNull(text(root["description"])?.takeIf { it.length <= 500 }) { "Invalid description" }
        val array = root["assertions"] as? JsonArray ?: throw IllegalArgumentException("assertions must be an array")
        require(array.size in 1..MAX_ASSERTIONS) { "Unsupported number of assertions" }
        return ScenarioSpec(scenarioId, description, array.mapIndexed { i, e -> assertion(e, i) })
    }

    private fun text(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun number(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

    private fun assertion(e: JsonElement, index: Int): ScenarioAssertion {
        val o = e as? JsonObject ?: throw IllegalArgumentException("Assertion $index is not an object")
        val type = requireNotNull(text(o["type"])) { "Assertion $index has no type" }
        return when (type) {
            "coverage" -> {
                require(o.keys == setOf("type", "source", "status")) { "Assertion $index has unexpected fields" }
                val source = requireNotNull(text(o["source"])) { "Assertion $index needs a source" }
                val status = requireNotNull(text(o["status"])) { "Assertion $index needs a status" }
                require(EvidenceSource.values().any { it.name == source } && EvidenceStatus.values().any { it.name == status }) { "Assertion $index names an unknown source or status" }
                ScenarioAssertion(type, source = source, status = status)
            }
            in countTypes -> {
                val allowed = setOf("type", "min", "max") + if (type == "trace_events") setOf("category") else emptySet()
                require(o.keys.all { it in allowed }) { "Assertion $index has unexpected fields" }
                val min = o["min"]?.let { requireNotNull(number(it)) { "Assertion $index min must be an integer" } }
                val max = o["max"]?.let { requireNotNull(number(it)) { "Assertion $index max must be an integer" } }
                require(min != null || max != null) { "Assertion $index needs min or max" }
                require((min ?: 0L) >= 0L && (max ?: 0L) >= 0L && (min == null || max == null || min <= max)) { "Assertion $index has an invalid range" }
                val category = o["category"]?.let { requireNotNull(text(it)) { "Assertion $index category must be text" } }
                require(category == null || TraceCategory.values().any { it.name == category }) { "Assertion $index names an unknown category" }
                ScenarioAssertion(type, category = category, min = min, max = max)
            }
            else -> throw IllegalArgumentException("Assertion $index has an unsupported type")
        }
    }
}

/**
 * Checks a session against a scenario. An expectation about a source the session does not have fails with the reason;
 * "no failures" is never satisfied by the absence of a trace, and "unavailable" is never treated as zero.
 */
object ScenarioEvaluator {

    fun evaluate(spec: ScenarioSpec, session: DiagnosticSession): ScenarioResult {
        val coverage = DiagnosticCoverage.of(session).associateBy { it.source }
        val results = spec.assertions.map { a ->
            when (a.type) {
                "coverage" -> {
                    val actual = coverage.getValue(EvidenceSource.valueOf(requireNotNull(a.source))).status
                    AssertionResult(a, actual.name == a.status, actual.name)
                }
                else -> count(a, session)
            }
        }
        return ScenarioResult(spec.id, results.all { it.passed }, results)
    }

    private fun count(a: ScenarioAssertion, s: DiagnosticSession): AssertionResult {
        val value: Long? = when (a.type) {
            "samples" -> s.samples.size.toLong()
            "running_samples" -> s.samples.count { it.observation == ProcessObservation.RUNNING }.toLong()
            "ui_events" -> s.uiEvents?.size?.toLong()
            "trace_events" -> s.traceReport?.events?.count { a.category == null || it.category.name == a.category }?.toLong()
            "trace_failures" -> s.traceReport?.events?.count { it.outcome == TraceOutcome.FAILURE }?.toLong()
            "logcat_lines" -> s.logcat?.size?.toLong()
            "logcat_errors" -> s.logcat?.count { it.priority in "EFA" }?.toLong()
            else -> null
        }
        if (value == null) return AssertionResult(a, false, "unavailable: that evidence was not collected or imported")
        val ok = (a.min == null || value >= a.min) && (a.max == null || value <= a.max)
        return AssertionResult(a, ok, value.toString())
    }
}
