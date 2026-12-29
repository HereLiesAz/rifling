package com.azzahid.jezail.core.data.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class AllocationEvidenceEntry(
    val elapsedMillis: Long,
    val className: String,
    val allocationCount: Long,
    val allocatedBytes: Long,
)

data class AllocationEvidence(
    val source: String,
    val capturedAtEpochMillis: Long,
    val entries: List<AllocationEvidenceEntry>,
)

data class ContentionEvidenceEntry(
    val elapsedMillis: Long,
    val lockClass: String,
    val ownerThread: String?,
    val waiterThread: String?,
    val durationNanos: Long,
)

data class ContentionEvidence(
    val source: String,
    val capturedAtEpochMillis: Long,
    val entries: List<ContentionEvidenceEntry>,
)

data class AnrEvidence(
    val source: String,
    val capturedAtEpochMillis: Long,
    val reason: String,
    val mainThread: String,
    val stack: List<String>,
)

sealed interface ImportedDiagnosticEvidence {
    data class Allocation(val value: AllocationEvidence) : ImportedDiagnosticEvidence
    data class Contention(val value: ContentionEvidence) : ImportedDiagnosticEvidence
    data class Anr(val value: AnrEvidence) : ImportedDiagnosticEvidence
}

/**
 * Bounded normalized evidence interchange. Raw OS dumps are not guessed or parsed heuristically; external collectors
 * must first normalize them to one of these versioned schemas with the owning package and provenance intact.
 */
object DiagnosticExternalEvidenceReader {
    const val MAX_BYTES = 1024 * 1024
    const val MAX_ENTRIES = 4096
    const val MAX_STACK_LINES = 256
    const val MAX_TEXT = 1024
    private const val MAX_EPOCH = 4_102_444_800_000L
    private const val MAX_ELAPSED_MILLIS = 604_800_000L
    private const val MAX_TOTAL_ALLOCATIONS = 1_000_000_000_000L
    private const val MAX_TOTAL_BYTES = 1_000_000_000_000_000L
    private const val MAX_TOTAL_DURATION_NANOS = 86_400_000_000_000L
    private val json = Json { isLenient = false; ignoreUnknownKeys = false }

    fun read(bytes: ByteArray, expectedPackage: String): ImportedDiagnosticEvidence {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Evidence file must be 1 byte to 1 MiB." }
        val root = json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject
            ?: error("Evidence document must be a JSON object.")
        val schema = text(root, "schema", 64)
        val packageName = text(root, "packageName", 255)
        require(packageName == expectedPackage) { "Evidence belongs to a different package." }
        val source = text(root, "source", 64)
        require(source in setOf("perfetto", "simpleperf", "anr-traces", "external")) { "Unsupported evidence source." }
        val capturedAt = number(root, "capturedAtEpochMillis", 0..MAX_EPOCH)

        return when (schema) {
            "rifling-allocation-1" -> {
                require(source in setOf("perfetto", "simpleperf", "external")) { "Allocation evidence has an incompatible source." }
                exactKeys(root, setOf("schema", "packageName", "source", "capturedAtEpochMillis", "entries"))
                val entries = array(root, "entries").map { item ->
                    val row = item.jsonObject
                    exactKeys(row, setOf("elapsedMillis", "className", "allocationCount", "allocatedBytes"))
                    AllocationEvidenceEntry(
                        number(row, "elapsedMillis", 0..MAX_ELAPSED_MILLIS),
                        text(row, "className", MAX_TEXT),
                        number(row, "allocationCount", 0..MAX_TOTAL_ALLOCATIONS),
                        number(row, "allocatedBytes", 0..MAX_TOTAL_BYTES),
                    )
                }
                require(entries.isNotEmpty() && entries.size <= MAX_ENTRIES) { "Allocation entry count is outside the supported range." }
                require(entries.fold(0L) { total, row -> Math.addExact(total, row.allocationCount) } <= MAX_TOTAL_ALLOCATIONS)
                require(entries.fold(0L) { total, row -> Math.addExact(total, row.allocatedBytes) } <= MAX_TOTAL_BYTES)
                ImportedDiagnosticEvidence.Allocation(AllocationEvidence(source, capturedAt, entries))
            }
            "rifling-contention-1" -> {
                require(source in setOf("perfetto", "simpleperf", "external")) { "Contention evidence has an incompatible source." }
                exactKeys(root, setOf("schema", "packageName", "source", "capturedAtEpochMillis", "entries"))
                val entries = array(root, "entries").map { item ->
                    val row = item.jsonObject
                    exactKeys(row, setOf("elapsedMillis", "lockClass", "ownerThread", "waiterThread", "durationNanos"))
                    ContentionEvidenceEntry(
                        number(row, "elapsedMillis", 0..Long.MAX_VALUE),
                        text(row, "lockClass", MAX_TEXT),
                        optionalText(row, "ownerThread", MAX_TEXT),
                        optionalText(row, "waiterThread", MAX_TEXT),
                        number(row, "durationNanos", 0..MAX_TOTAL_DURATION_NANOS),
                    )
                }
                require(entries.isNotEmpty() && entries.size <= MAX_ENTRIES) { "Contention entry count is outside the supported range." }
                require(entries.fold(0L) { total, row -> Math.addExact(total, row.durationNanos) } <= MAX_TOTAL_DURATION_NANOS)
                ImportedDiagnosticEvidence.Contention(ContentionEvidence(source, capturedAt, entries))
            }
            "rifling-anr-1" -> {
                require(source in setOf("anr-traces", "external")) { "ANR evidence has an incompatible source." }
                exactKeys(root, setOf("schema", "packageName", "source", "capturedAtEpochMillis", "reason", "mainThread", "stack"))
                val stack = array(root, "stack").map { value ->
                    require(value is JsonPrimitive && value.isString) { "ANR stack entries must be strings." }
                    value.content.also { require(it.isNotBlank() && it.length <= MAX_TEXT && it.none(Char::isISOControl)) }
                }
                require(stack.isNotEmpty() && stack.size <= MAX_STACK_LINES) { "ANR stack line count is outside the supported range." }
                require(stack.sumOf { it.length.toLong() } <= 64 * 1024) { "ANR stack text exceeds the supported size." }
                ImportedDiagnosticEvidence.Anr(AnrEvidence(
                    source, capturedAt, text(root, "reason", MAX_TEXT), text(root, "mainThread", MAX_TEXT), stack
                ))
            }
            else -> error("Unsupported diagnostic evidence schema.")
        }
    }

    private fun exactKeys(value: JsonObject, expected: Set<String>) {
        require(value.keys == expected) { "Evidence document has missing or unexpected fields." }
    }

    private fun array(value: JsonObject, key: String): JsonArray =
        value[key]?.jsonArray ?: error("Missing $key array.")

    private fun text(value: JsonObject, key: String, max: Int): String {
        val item = value[key] as? JsonPrimitive ?: error("Missing $key text.")
        require(item.isString) { "$key must be text." }
        return item.content.also { require(it.isNotBlank() && it.length <= max && it.none(Char::isISOControl)) { "Invalid $key." } }
    }

    private fun optionalText(value: JsonObject, key: String, max: Int): String? {
        val item = value[key] ?: return null
        if (item == JsonNull) return null
        if (item is JsonPrimitive && item.isString && item.content.isEmpty()) return null
        return text(value, key, max)
    }

    private fun number(value: JsonObject, key: String, range: LongRange): Long {
        val item = value[key] as? JsonPrimitive ?: error("Missing $key number.")
        require(!item.isString) { "$key must be a number." }
        val parsed = item.content.toLongOrNull() ?: throw IllegalArgumentException("Invalid $key.")
        require(parsed in range) { "Invalid $key." }
        return parsed
    }
}
