package com.azzahid.jezail.core.data.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What kind of thing a captured call is. Names are the script's `k` field. */
enum class CallKind(val wire: String) {
    JAVA("java"), HTTP("http"), NET("net"), DNS("dns"), WARNING("warn"), DROPPED("dropped"), STATUS("status");

    companion object {
        fun of(wire: String?): CallKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * One call the recorded app made, as the capture script saw it. [summary] is one readable line (`java.net.URL.openConnection(https://…)`,
 * `connect 203.0.113.5:443`); [detail] holds the parts. Arguments, URLs and host names are the app's own data and may be sensitive, so
 * capture is opt-in, root-only, and every string is redacted before it is saved or exported. Bodies, headers and payloads are never read.
 */
data class CallEntry(
    val elapsedMillis: Long,
    val kind: CallKind,
    val summary: String,
    val detail: Map<String, String> = emptyMap(),
)

/** What the capture script is asked to watch. Validated: nothing here reaches a shell or the script unescaped. */
data class CaptureConfig(
    /** Java methods to trace: `pkg.Class` (every method) or `pkg.Class!method`. */
    val javaMethods: List<String> = emptyList(),
    /** Watch connections, DNS lookups and HTTP requests (no content). */
    val network: Boolean = true,
    /** Also record what traced Java methods return. Off by default: return values are the likeliest place for secrets. */
    val returns: Boolean = false,
) {
    /** `null` when valid, otherwise why not. */
    fun problem(): String? {
        if (javaMethods.size > MAX_SPECS) return "At most $MAX_SPECS methods or classes can be traced."
        javaMethods.firstOrNull { !SPEC.matches(it) }?.let {
            return "\"${it.take(60)}\" is not a class or a class!method name (letters, digits, dots, underscores and dollar signs)."
        }
        if (!network && javaMethods.isEmpty()) return "Choose something to capture: network activity or at least one Java class."
        return null
    }

    /**
     * The script to run: the configuration, then the compiled trace script. The configuration is built as JSON, so a name can never end the
     * assignment early. Throws [IllegalArgumentException] when [problem] says the configuration is not valid.
     */
    fun scriptText(traceScript: String): String {
        problem()?.let { throw IllegalArgumentException(it) }
        val json = buildJsonObject {
            putJsonArray("javaMethods") { javaMethods.forEach { add(JsonPrimitive(it)) } }
            put("network", network)
            put("returns", returns)
        }
        return "globalThis.RIFLING_CONFIG = $json;\n$traceScript"
    }

    companion object {
        const val MAX_SPECS = 50
        private val SPEC = Regex("^[A-Za-z_$][A-Za-z0-9_$.]{0,150}(![A-Za-z_$*][A-Za-z0-9_$]{0,80})?$")
    }
}

/** One output line of the capture process, understood or not. */
sealed interface CaptureLine {
    data class Call(val epochMillis: Long, val kind: CallKind, val fields: Map<String, String>) : CaptureLine

    /** Script or injector chatter that is not an event: shown as diagnostics, never stored as a call. */
    data class Other(val text: String) : CaptureLine

    /** The script reported an error (`{"type":"error",...}` from frida-inject). */
    data class Failure(val text: String) : CaptureLine
}

/**
 * Reads the capture process's stdout. The script prints `RIFLING:{json}` per event; frida-inject prints `send()` messages as
 * `{"type":"send","payload":...}` and script errors as `{"type":"error","description":...}`. A line that is none of these is
 * [CaptureLine.Other]. Nothing is guessed: a malformed event is [CaptureLine.Other], not a half-filled call.
 */
object CaptureLineParser {
    const val PREFIX = "RIFLING:"
    const val MAX_LINE = 4000
    const val MAX_FIELD = 300
    const val MAX_FIELDS = 12
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String): CaptureLine? {
        val line = raw.trim()
        if (line.isEmpty()) return null
        if (line.length > MAX_LINE) return CaptureLine.Other(line.take(120) + "…")
        if (line.startsWith(PREFIX)) return event(line.removePrefix(PREFIX)) ?: CaptureLine.Other(line.take(200))
        if (line.startsWith("{") && line.contains("\"type\"")) {
            val obj = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return CaptureLine.Other(line.take(200))
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "error") {
                val text = obj["description"]?.jsonPrimitive?.contentOrNull ?: obj["stack"]?.jsonPrimitive?.contentOrNull ?: "script error"
                return CaptureLine.Failure(text.take(300))
            }
        }
        return CaptureLine.Other(line.take(200))
    }

    private fun event(body: String): CaptureLine.Call? {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val kind = CallKind.of(obj["k"]?.jsonPrimitive?.contentOrNull) ?: return null
        val epoch = obj["t"]?.jsonPrimitive?.longOrNull ?: return null
        val fields = LinkedHashMap<String, String>()
        for ((key, value) in obj) {
            if (key == "k" || key == "t") continue
            if (fields.size >= MAX_FIELDS) break
            val text = when (value) {
                is JsonPrimitive -> value.contentOrNull ?: "null"
                is JsonArray -> value.joinToString(", ") { (it as? JsonPrimitive)?.contentOrNull ?: "?" }
                else -> continue
            }
            fields[key.take(24)] = text.take(MAX_FIELD)
        }
        return CaptureLine.Call(epoch, kind, fields)
    }

    /** One readable line for a call, from its kind and fields. */
    fun summary(kind: CallKind, f: Map<String, String>): String = when (kind) {
        CallKind.JAVA -> "${f["cls"].orEmpty()}.${f["m"].orEmpty()}(${f["args"].orEmpty()})" + (f["ret"]?.let { " -> $it" } ?: "")
        CallKind.HTTP -> listOfNotNull(f["method"], f["url"], f["via"]?.let { "($it)" }).joinToString(" ").ifEmpty { "http request" }
        CallKind.NET -> "connect ${f["addr"].orEmpty()}" + (f["via"]?.let { " ($it)" } ?: "")
        CallKind.DNS -> "lookup ${f["host"].orEmpty()}" + (f["via"]?.let { " ($it)" } ?: "")
        CallKind.WARNING -> f["msg"].orEmpty()
        CallKind.DROPPED -> "${f["n"].orEmpty()} events dropped (rate limit)"
        CallKind.STATUS -> "capture ${f["msg"].orEmpty()}, ${f["hooks"].orEmpty()} hooks"
    }
}

/**
 * Collects a capture's calls for one session: ordered, bounded, de-noised. Only real calls are kept as [CallEntry]; script status and
 * warnings are kept apart so they cannot crowd the timeline. Never invents or reorders events.
 */
class CallCollector(private val sessionStartEpochMillis: Long, private val maxEntries: Int = MAX_ENTRIES) {
    private val kept = ArrayList<CallEntry>()
    private val notes = ArrayList<String>()
    private var droppedByScript = 0L

    /** True once [maxEntries] was reached and later calls were discarded. */
    var truncated: Boolean = false
        private set

    /** Calls the script itself dropped to stay under its rate limit. */
    val scriptDropped: Long get() = droppedByScript

    /** Status and warning lines from the script (at most [MAX_NOTES]). */
    fun notes(): List<String> = notes.toList()

    fun entries(): List<CallEntry> = kept.toList()

    /** Returns the entry kept for [line], or null when it was a note, a drop count, before the session, or over the cap. */
    fun accept(line: CaptureLine.Call): CallEntry? {
        when (line.kind) {
            CallKind.DROPPED -> {
                droppedByScript += line.fields["n"]?.toLongOrNull() ?: 0L
                return null
            }
            CallKind.STATUS, CallKind.WARNING -> {
                if (notes.size < MAX_NOTES) notes += CaptureLineParser.summary(line.kind, line.fields)
                return null
            }
            else -> Unit
        }
        if (line.epochMillis < sessionStartEpochMillis) return null
        if (kept.size >= maxEntries) {
            truncated = true
            return null
        }
        // Times never go backwards (a clock step would otherwise make the saved session invalid): hold at the last one.
        val elapsed = maxOf(line.epochMillis - sessionStartEpochMillis, kept.lastOrNull()?.elapsedMillis ?: 0L)
        val entry = CallEntry(
            elapsed, line.kind, CaptureLineParser.summary(line.kind, line.fields), line.fields,
        )
        kept += entry
        return entry
    }

    companion object {
        const val MAX_ENTRIES = 5000
        const val MAX_NOTES = 20
    }
}
