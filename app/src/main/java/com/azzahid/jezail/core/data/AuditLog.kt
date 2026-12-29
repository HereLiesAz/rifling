package com.azzahid.jezail.core.data

import android.util.Log
import com.azzahid.jezail.JezailApp
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Append-only, bounded, redacted record of privileged operations and authorization decisions.
 *
 * One JSON object per line. Sensitive values never enter it: values under sensitive keys are dropped,
 * token-, PIN- and bearer-shaped text is replaced, control characters (log injection) are removed and
 * every value is length-capped. When the file exceeds [maxBytes] the oldest half is discarded.
 */
class AuditLog(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxBytes > 0 && maxEntries > 0)
    }
    @Synchronized
    /** Rebuild the sink after a retention change so the new bound applies immediately. */
    fun configureRetention(maxEntries: Int) {
        require(maxEntries in Preferences.MIN_AUDIT_RETENTION..Preferences.MAX_AUDIT_RETENTION)
        cached = runCatching {
            AuditLog(File(JezailApp.appContext.filesDir, "audit.log"), maxEntries = maxEntries)
        }.getOrNull()
    }

    /** Newest redacted audit rows for the native Settings viewer. */
    fun entries(limit: Int = 200): List<String> = try {
        sink()?.entries(limit).orEmpty()
    } catch (_: Throwable) { emptyList() }

    /** Bounded JSONL export; never includes unredacted values. */
    fun export(limit: Int = AuditLog.MAX_READ_ENTRIES): String = try {
        sink()?.export(limit).orEmpty()
    } catch (_: Throwable) { "" }

    fun record(event: String, outcome: String, detail: Map<String, String?> = emptyMap()) {
        val line = buildJsonObject {
            put("t", JsonPrimitive(clock()))
            put("event", redact(event))
            put("outcome", redact(outcome))
            detail.forEach { (key, value) ->
                val k = redact(key).take(MAX_KEY)
                put(k, if (isSensitiveKey(key) || value == null) REDACTED else redact(value))
            }
        }.toString()
        file.parentFile?.mkdirs()
        file.appendText(line + "\n")
        if (file.length() > maxBytes || file.readLines().size > maxEntries) trim()
    }

    /** The most recent [limit] lines, oldest first. */
    @Synchronized
    fun entries(limit: Int = 200): List<String> {
        val bounded = limit.coerceIn(0, MAX_READ_ENTRIES)
        return if (bounded == 0 || !file.exists()) emptyList() else file.readLines().takeLast(bounded)
    }

    /** Export at most [MAX_READ_ENTRIES] newest redacted JSONL entries. */
    @Synchronized
    fun export(limit: Int = MAX_READ_ENTRIES): String {
        val rows = entries(limit)
        return rows.joinToString("\n", postfix = if (rows.isEmpty()) "" else "\n")
    }

    private fun trim() {
        val lines = file.readLines()
        val retained = lines.takeLast(maxEntries)
        val bounded = if (file.length() > maxBytes) retained.takeLast(maxOf(1, retained.size / 2)) else retained
        file.writeText(bounded.joinToString("\n", postfix = "\n"))
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 256L * 1024
        const val DEFAULT_MAX_ENTRIES = 1000
        const val MAX_READ_ENTRIES = 500
        const val REDACTED = "[REDACTED]"
        private const val MAX_VALUE = 200
        private const val MAX_KEY = 40

        private val sensitiveKeys = setOf("token", "pin", "authorization", "cookie", "password", "secret", "bearer")
        private val control = Regex("[\\u0000-\\u001f\\u007f]")
        private val bearer = Regex("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+")
        private val keyed =
            Regex("(?i)(jezail_token|token|pin|password|authorization|cookie|secret)\"?\\s*[=:]\\s*\"?[^\\s\",;}]+")
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

        fun isSensitiveKey(key: String): Boolean = key.lowercase() in sensitiveKeys

        /** Strip control characters, then sensitive text, then cap the length. */
        fun redact(value: String): String = value
            .replace(control, " ")
            .replace(bearer, "Bearer $REDACTED")
            .replace(keyed) { "${it.groupValues[1]}=$REDACTED" }
            .replace(uuid, REDACTED)
            .take(MAX_VALUE)
    }
}

/** Process-wide audit sink. Auditing never breaks the audited operation. */
object Audit {
    @Volatile
    internal var override: AuditLog? = null

    @Volatile
    private var cached: AuditLog? = null

    private fun sink(): AuditLog? = override ?: cached ?: synchronized(this) {
        cached ?: runCatching {
            AuditLog(File(JezailApp.appContext.filesDir, "audit.log"), maxEntries = Preferences.auditRetentionCount)
        }.getOrNull()
            ?.also { cached = it }
    }

    fun record(event: String, outcome: String, detail: Map<String, String?> = emptyMap()) {
        try {
            sink()?.record(event, outcome, detail)
        } catch (t: Throwable) {
            try {
                Log.w("Audit", "Audit write failed: ${t::class.simpleName}")
            } catch (_: Throwable) {
            }
        }
    }
}
