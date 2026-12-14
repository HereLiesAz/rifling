package com.azzahid.jezail.core.data.models

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader

/** Categories emitted explicitly by a cooperating application's diagnostic instrumentation. */
enum class TraceCategory {
    JAVA_KOTLIN, NATIVE, FLUTTER, NETWORK, INTENT, BROADCAST, SERVICE,
    LOG, EXCEPTION, FILE, DATABASE, CALL_STACK
}

/** Outcomes and value shapes are deliberately independent of actual argument or payload contents. */
enum class TraceOutcome { SUCCESS, FAILURE, CANCELLED, UNKNOWN }
enum class TraceValueKind { VOID, NULL, BOOLEAN, NUMBER, TEXT, BYTES, OBJECT, UNKNOWN }

/** A structured JVM frame, without file names, exception messages or arbitrary stack text. */
data class DiagnosticStackFrame(val symbol: String, val lineNumber: Int? = null)

/** Frames are in supplied innermost-first order; truncated means the remainder is unknown. */
data class DiagnosticStack(val frames: List<DiagnosticStackFrame>, val truncated: Boolean)

/**
 * Metadata for a developer-assigned trace site. The site ID maps to the developer's source
 * catalog; no dynamic method arguments, URLs, log messages, raw stack strings or file names
 * are accepted by the reader.
 */
data class DiagnosticTraceEvent(
    val category: TraceCategory,
    val siteId: Int,
    val elapsedNanos: Long,
    val durationNanos: Long? = null,
    val argumentCount: Int? = null,
    val resultKind: TraceValueKind? = null,
    val outcome: TraceOutcome? = null,
    val httpStatus: Int? = null,
    val bytesTransferred: Long? = null,
    val stackDepth: Int? = null,
    val parentEventIndex: Int? = null,
    val symbolName: String? = null,
    val entryStack: DiagnosticStack? = null,
    val exceptionStack: DiagnosticStack? = null
)

/** A self-reported, local trace. Its claimed package and origin are not authentication. */
data class DiagnosticTraceReport(
    val schemaVersion: Int,
    val packageName: String,
    val startedAtEpochMillis: Long,
    val events: List<DiagnosticTraceEvent>,
    val startedAtElapsedRealtimeMillis: Long? = null
)

/**
 * Reads the versioned, bounded metadata format from an explicitly selected document.
 * Reject unknown/duplicate fields, wrong target identity, malformed values and oversized reports.
 * Never deserialize arbitrary objects or retain raw source JSON.
 */
object DiagnosticTraceReader {
    const val MAX_BYTES = 512 * 1024
    const val MAX_EVENTS = 4096
    const val MAX_STACK_DEPTH = 32
    const val MAX_STACK_FRAMES = 1024

    /** The caller owns the input stream. */
    fun read(input: InputStream, expectedPackage: String): DiagnosticTraceReport {
        val buffer = ByteArray(8192)
        val bytes = ByteArrayOutputStream()
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            require(bytes.size() + count <= MAX_BYTES) { "Trace document exceeds size limit" }
            bytes.write(buffer, 0, count)
        }
        return JsonReader(StringReader(bytes.toString(Charsets.UTF_8.name()))).use { reader ->
            reader.strictness = Strictness.STRICT
            var schema: Int? = null
            var pkg: String? = null
            var started: Long? = null
            var origin: Long? = null
            var events: List<DiagnosticTraceEvent>? = null
            fields(reader) { name ->
                when (name) {
                    "schemaVersion" -> schema = number(reader, 1, 3).toInt()
                    "packageName" -> {
                        require(reader.peek() == JsonToken.STRING)
                        pkg = reader.nextString()
                        require(pkg == expectedPackage) { "Trace target differs from selected app" }
                    }
                    "startedAtEpochMillis" -> started = number(reader, 1)
                    "startedAtElapsedRealtimeMillis" -> origin = number(reader, 0)
                    "events" -> {
                        val result = mutableListOf<DiagnosticTraceEvent>()
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(result.size < MAX_EVENTS) { "Too many trace events" }
                            val event = event(reader)
                            require(event.elapsedNanos >= (result.lastOrNull()?.elapsedNanos ?: 0))
                            result.add(event)
                        }
                        reader.endArray()
                        events = result.toList()
                    }
                    else -> throw IllegalArgumentException("Unsupported trace field")
                }
            }
            require(reader.peek() == JsonToken.END_DOCUMENT)
            DiagnosticTraceReport(
                requireNotNull(schema), requireNotNull(pkg), requireNotNull(started),
                requireNotNull(events), origin
            ).also { validateRelationships(it) }
        }
    }

    /** Read only known scalar fields and bounded structured JVM stacks. */
    private fun event(reader: JsonReader): DiagnosticTraceEvent {
        var category: TraceCategory? = null
        var site: Int? = null
        var elapsed: Long? = null
        var duration: Long? = null
        var arguments: Int? = null
        var result: TraceValueKind? = null
        var outcome: TraceOutcome? = null
        var status: Int? = null
        var bytes: Long? = null
        var depth: Int? = null
        var parent: Int? = null
        var symbol: String? = null
        var entryStack: DiagnosticStack? = null
        var exceptionStack: DiagnosticStack? = null
        fields(reader) { name ->
            when (name) {
                "category" -> category = enumValue<TraceCategory>(reader)
                "siteId" -> site = number(reader, 0, Int.MAX_VALUE.toLong()).toInt()
                "elapsedNanos" -> elapsed = number(reader, 0)
                "durationNanos" -> duration = number(reader, 0)
                "argumentCount" -> arguments = number(reader, 0, 255).toInt()
                "resultKind" -> result = enumValue<TraceValueKind>(reader)
                "outcome" -> outcome = enumValue<TraceOutcome>(reader)
                "httpStatus" -> status = number(reader, 100, 599).toInt()
                "bytesTransferred" -> bytes = number(reader, 0)
                "stackDepth" -> depth = number(reader, 0, 4096).toInt()
                "parentEventIndex" -> parent = number(reader, 0, (MAX_EVENTS - 1).toLong()).toInt()
                "symbolName" -> {
                    require(reader.peek() == JsonToken.STRING)
                    symbol = reader.nextString()
                }
                "entryStack" -> entryStack = stack(reader)
                "exceptionStack" -> exceptionStack = stack(reader)
                else -> throw IllegalArgumentException("Unsupported trace event field")
            }
        }
        val kind = requireNotNull(category)
        require(status == null || kind == TraceCategory.NETWORK)
        return DiagnosticTraceEvent(
            kind, requireNotNull(site), requireNotNull(elapsed), duration,
            arguments, result, outcome, status, bytes, depth, parent, symbol, entryStack, exceptionStack
        )
    }

    private val SYMBOL = Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*")

    private val FRAME_SYMBOL = Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*\\.(?:[A-Za-z_$][A-Za-z0-9_$]*|<init>|<clinit>)")

    /** Parse only explicit frame identifiers, optional line numbers and truncation metadata. */
    private fun stack(reader: JsonReader): DiagnosticStack {
        var frames: List<DiagnosticStackFrame>? = null
        var truncated: Boolean? = null
        fields(reader) { name ->
            when (name) {
                "frames" -> {
                    val rows = mutableListOf<DiagnosticStackFrame>()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        require(rows.size < MAX_STACK_DEPTH)
                        var symbol: String? = null
                        var line: Int? = null
                        fields(reader) { key ->
                            when (key) {
                                "symbol" -> {
                                    require(reader.peek() == JsonToken.STRING)
                                    symbol = reader.nextString()
                                }
                                "lineNumber" -> line = number(reader, 0, Int.MAX_VALUE.toLong()).toInt()
                                else -> throw IllegalArgumentException("Unsupported stack frame field")
                            }
                        }
                        rows.add(DiagnosticStackFrame(requireNotNull(symbol), line))
                    }
                    reader.endArray()
                    frames = rows.toList()
                }
                "truncated" -> {
                    require(reader.peek() == JsonToken.BOOLEAN)
                    truncated = reader.nextBoolean()
                }
                else -> throw IllegalArgumentException("Unsupported stack field")
            }
        }
        return DiagnosticStack(requireNotNull(frames), requireNotNull(truncated))
    }

    /** Validate version-specific links and identifiers. Backward references cannot form event cycles. */
    internal fun validateRelationships(report: DiagnosticTraceReport) {
        require(report.schemaVersion in 1..3 && report.events.size <= MAX_EVENTS)
        val origin = report.startedAtElapsedRealtimeMillis
        require(origin == null || (report.schemaVersion >= 2 && origin in 0..report.startedAtEpochMillis))
        val symbols = mutableMapOf<Pair<TraceCategory, Int>, String>()
        var frameCount = 0
        report.events.forEachIndexed { index, event ->
            require(event.elapsedNanos >= 0 && (index == 0 || event.elapsedNanos >= report.events[index - 1].elapsedNanos))
            val parent = event.parentEventIndex
            val symbol = event.symbolName
            require(report.schemaVersion >= 2 || (parent == null && symbol == null))
            require(report.schemaVersion >= 3 || (event.entryStack == null && event.exceptionStack == null))
            require(event.exceptionStack == null || event.outcome in listOf(TraceOutcome.FAILURE, TraceOutcome.CANCELLED))
            for (stack in listOfNotNull(event.entryStack, event.exceptionStack)) {
                require(stack.frames.size <= MAX_STACK_DEPTH)
                frameCount += stack.frames.size
                require(frameCount <= MAX_STACK_FRAMES)
                stack.frames.forEach { frame ->
                    require(frame.symbol.length <= 160 && FRAME_SYMBOL.matches(frame.symbol))
                    require(frame.lineNumber == null || frame.lineNumber >= 0)
                }
            }
            require(parent == null || parent in 0 until index)
            if (symbol != null) {
                require(symbol.length <= 160 && SYMBOL.matches(symbol))
                val previous = symbols.putIfAbsent(event.category to event.siteId, symbol)
                require(previous == null || previous == symbol) { "Conflicting symbol identifiers" }
            }
        }
    }

    /** A field can be present at most once within its object. */
    private fun fields(reader: JsonReader, consume: (String) -> Unit) {
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(seen.add(name)) { "Duplicate trace field" }
            consume(name)
        }
        reader.endObject()
    }

    private fun number(reader: JsonReader, minimum: Long, maximum: Long = Long.MAX_VALUE): Long {
        require(reader.peek() == JsonToken.NUMBER)
        val value = requireNotNull(reader.nextString().toLongOrNull())
        require(value in minimum..maximum)
        return value
    }

    private inline fun <reified T : Enum<T>> enumValue(reader: JsonReader): T {
        require(reader.peek() == JsonToken.STRING)
        return enumValueOf<T>(reader.nextString())
    }
}
