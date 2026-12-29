package com.azzahid.jezail.core.data

import android.content.Context
import android.content.SharedPreferences
import com.azzahid.jezail.JezailApp

object Preferences {

    private const val PREFS_NAME = "jezail_prefs"
    private const val KEY_SERVER_PORT = "server_port"
    private const val KEY_ADB_PORT = "adb_port"
    private const val KEY_AUTH_TOKEN = "auth_token"
    private const val KEY_AUTH_PIN = "auth_pin"
    private const val KEY_EXPOSE_LAN = "expose_lan"
    private const val KEY_START_ON_BOOT = "start_on_boot"
    private const val KEY_REDACTION_PATTERNS = "redaction_patterns"
    private const val KEY_REDACT_TRACE_SYMBOLS = "redact_trace_symbols"
    private const val KEY_REDACT_STATIC_MAPPING_SYMBOLS = "redact_static_mapping_symbols"
    private const val KEY_ARCHIVE_RETENTION = "archive_retention_count"
    private const val KEY_ARCHIVE_MAX_AGE_DAYS = "archive_max_age_days"
    private const val KEY_ARCHIVE_MAX_TOTAL_MIB = "archive_max_total_mib"
    private const val KEY_COMPARISON_TOLERANCE = "comparison_tolerance_percent"
    private const val KEY_COMPARISON_BASELINE = "comparison_baseline_session_id"
    private const val KEY_AUDIT_RETENTION = "audit_retention_count"
    const val DEFAULT_ARCHIVE_RETENTION = 20
    const val DEFAULT_AUDIT_RETENTION = 1000
    const val MIN_AUDIT_RETENTION = 100
    const val MAX_AUDIT_RETENTION = 10000
    private const val KEY_DEBUG_MODE = "debug_mode_requested"
    private const val KEY_DEBUG_MODE_PENDING_OFF = "debug_mode_pending_disable"
    private const val KEY_UPDATE_CHECKS = "update_checks_enabled"
    private const val KEY_UPDATE_LAST = "update_last_check"
    private const val KEY_UPDATE_SKIPPED = "update_skipped_version"
    private const val KEY_TLS_PASSWORD = "bridge_tls_password"
    private const val KEY_TLS_SHA256 = "bridge_tls_sha256"
    private const val KEY_FRIDA_EXT = "frida_extension"
    private const val KEY_FRIDA_EXT_ON = "frida_extension_on"
    private const val KEY_FRIDA_PORT = "frida_port"
    private const val KEY_FRIDA_BINARY_NAME = "frida_binary_name"
    private const val DEFAULT_PORT = 8080
    private const val DEFAULT_ADB_PORT = 5555
    private const val DEFAULT_FRIDA_PORT = 27042
    private const val DEFAULT_FRIDA_BINARY_NAME = "frida-server"

    private val prefs: SharedPreferences
        get() = JezailApp.appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverPort: Int
        get() = prefs.getInt(KEY_SERVER_PORT, DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_SERVER_PORT, value).apply()

    var adbPort: Int
        get() = prefs.getInt(KEY_ADB_PORT, DEFAULT_ADB_PORT)
        set(value) = prefs.edit().putInt(KEY_ADB_PORT, value).apply()

    /** Bind the HTTP server to all interfaces. Off by default: the server listens on loopback only. */
    var exposeLan: Boolean
        get() = prefs.getBoolean(KEY_EXPOSE_LAN, false)
        set(value) = prefs.edit().putBoolean(KEY_EXPOSE_LAN, value).apply()

    /** Redact trace symbol and stack-frame names. Off by default to preserve symbol-based analysis. */
    var redactTraceSymbols: Boolean
        get() = prefs.getBoolean(KEY_REDACT_TRACE_SYMBOLS, false)
        set(value) = prefs.edit().putBoolean(KEY_REDACT_TRACE_SYMBOLS, value).apply()

    /** Redact supplied static mapping names. Off by default; enabling it disables mapping association/retracing. */
    var redactStaticMappingSymbols: Boolean
        get() = prefs.getBoolean(KEY_REDACT_STATIC_MAPPING_SYMBOLS, false)
        set(value) = prefs.edit().putBoolean(KEY_REDACT_STATIC_MAPPING_SYMBOLS, value).apply()

    /** Operator regular expressions applied on top of the built-in redaction; one per line. Empty by default. */
    var redactionPatterns: List<String>
        get() = (prefs.getString(KEY_REDACTION_PATTERNS, "") ?: "").lines().filter { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_REDACTION_PATTERNS, value.joinToString("\n")).apply()

    /** How many completed, exported sessions are kept in the archive; the oldest beyond this are deleted. */
    var archiveRetentionCount: Int
        get() = prefs.getInt(KEY_ARCHIVE_RETENTION, DEFAULT_ARCHIVE_RETENTION).coerceAtLeast(0)
        set(value) = prefs.edit().putInt(KEY_ARCHIVE_RETENTION, value.coerceAtLeast(0)).apply()

    /** Aggregate archive storage quota in MiB. Oldest sessions are removed after count and age limits. */
    var archiveMaxTotalMiB: Int
        get() = prefs.getInt(KEY_ARCHIVE_MAX_TOTAL_MIB, ArchiveRetentionInput.DEFAULT_TOTAL_MIB)
            .coerceIn(ArchiveRetentionInput.MIN_TOTAL_MIB, ArchiveRetentionInput.MAX_TOTAL_MIB)
        set(value) = prefs.edit().putInt(
            KEY_ARCHIVE_MAX_TOTAL_MIB,
            value.coerceIn(ArchiveRetentionInput.MIN_TOTAL_MIB, ArchiveRetentionInput.MAX_TOTAL_MIB),
        ).apply()

    /** Archived sessions older than this many days are deleted when retention is applied; 0 means no age limit. */
    var archiveMaxAgeDays: Int
        get() = prefs.getInt(KEY_ARCHIVE_MAX_AGE_DAYS, 0).coerceIn(0, ArchiveRetentionInput.MAX_DAYS)
        set(value) = prefs.edit().putInt(KEY_ARCHIVE_MAX_AGE_DAYS, value.coerceIn(0, ArchiveRetentionInput.MAX_DAYS)).apply()

    /** Maximum number of newest audit events retained on device. */
    var auditRetentionCount: Int
        get() = prefs.getInt(KEY_AUDIT_RETENTION, DEFAULT_AUDIT_RETENTION).coerceIn(MIN_AUDIT_RETENTION, MAX_AUDIT_RETENTION)
        set(value) = prefs.edit().putInt(KEY_AUDIT_RETENTION, value.coerceIn(MIN_AUDIT_RETENTION, MAX_AUDIT_RETENTION)).apply()

    /** The archived session selected as the comparison baseline; empty means use the newest archived session. */
    var comparisonBaselineSessionId: String
        get() = prefs.getString(KEY_COMPARISON_BASELINE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_COMPARISON_BASELINE, value).apply()

    /** Session-comparison relative tolerance, as a whole percentage; read at export time, not retroactive. */
    var comparisonTolerancePercent: Int
        get() = prefs.getInt(KEY_COMPARISON_TOLERANCE, ComparisonToleranceInput.DEFAULT_PERCENT).coerceIn(0, ComparisonToleranceInput.MAX_PERCENT)
        set(value) = prefs.edit().putInt(KEY_COMPARISON_TOLERANCE, value.coerceIn(0, ComparisonToleranceInput.MAX_PERCENT)).apply()

    /** Start the HTTP server at boot. Off by default: the server starts only on explicit request. */
    var serverStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_START_ON_BOOT, false)
        set(value) = prefs.edit().putBoolean(KEY_START_ON_BOOT, value).apply()

    var authToken: String
        get() = prefs.getString(KEY_AUTH_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AUTH_TOKEN, value).apply()

    var authPin: String
        get() = prefs.getString(KEY_AUTH_PIN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AUTH_PIN, value).apply()

    var fridaPort: Int
        get() = prefs.getInt(KEY_FRIDA_PORT, DEFAULT_FRIDA_PORT)
        set(value) = prefs.edit().putInt(KEY_FRIDA_PORT, value).apply()

    var fridaBinaryName: String
        get() = prefs.getString(KEY_FRIDA_BINARY_NAME, DEFAULT_FRIDA_BINARY_NAME) ?: DEFAULT_FRIDA_BINARY_NAME
        set(value) = prefs.edit().putString(KEY_FRIDA_BINARY_NAME, value).apply()

    /** The user turned debuggable device mode on and has not turned it off. See [com.azzahid.jezail.features.managers.DebugMode]. */
    var debugModeRequested: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_DEBUG_MODE, value).apply()

    /** Debuggable mode was turned off while the property was still on, so a restart is still owed. */
    var debugModePendingDisable: Boolean
        get() = prefs.getBoolean(KEY_DEBUG_MODE_PENDING_OFF, false)
        set(value) = prefs.edit().putBoolean(KEY_DEBUG_MODE_PENDING_OFF, value).apply()

    /** Look for a newer release when the app opens (at most every 12 hours) and offer it. On by default; it is one request to GitHub. */
    var updateChecksEnabled: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_CHECKS, true)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_CHECKS, value).apply()

    /** When a check last completed, epoch milliseconds; 0 when never. */
    var updateLastCheck: Long
        get() = prefs.getLong(KEY_UPDATE_LAST, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_LAST, value).apply()

    /** The version the user chose to skip; a newer one is offered again. Empty when none. */
    var updateSkippedVersion: String
        get() = prefs.getString(KEY_UPDATE_SKIPPED, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_SKIPPED, value).apply()

    /** Protects the bridge's TLS key store file; random, made on first use, kept in the app's private data. */
    var bridgeTlsPassword: String
        get() = prefs.getString(KEY_TLS_PASSWORD, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TLS_PASSWORD, value).apply()

    /** SHA-256 fingerprint of the bridge's certificate, for showing to the person who must check it. Empty before one exists. */
    var bridgeTlsSha256: String
        get() = prefs.getString(KEY_TLS_SHA256, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TLS_SHA256, value).apply()

    /** The operator's own Frida hook script, appended to the call-capture bundle while [fridaExtensionOn]. Empty when none is saved. */
    var fridaExtension: String
        get() = prefs.getString(KEY_FRIDA_EXT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FRIDA_EXT, value).apply()

    var fridaExtensionOn: Boolean
        get() = prefs.getBoolean(KEY_FRIDA_EXT_ON, false)
        set(value) = prefs.edit().putBoolean(KEY_FRIDA_EXT_ON, value).apply()
}
