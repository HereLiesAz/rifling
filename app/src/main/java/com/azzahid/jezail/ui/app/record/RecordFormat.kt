package com.azzahid.jezail.ui.app.record

import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.ui.model.BuildKindUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Small, locale-independent formatting for the Record screen. No Android types, so it is tested on the JVM. */
object RecordFormat {

    /** A duration from the start of a recording: `850 ms`, `12.3 s`, `2 min 05 s`. */
    fun elapsed(millis: Long): String = when {
        millis < 1000 -> "$millis ms"
        millis < 60_000 -> "${millis / 1000}.${(millis % 1000) / 100} s"
        else -> "${millis / 60_000} min ${(millis / 1000 % 60).toString().padStart(2, '0')} s"
    }

    /** `m:ss`, for a clock that counts samples (one a second). */
    fun clock(seconds: Long): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

    /** A size in bytes as `812 B`, `37 KiB` or `4.2 MiB`. */
    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KiB"
        else -> "${bytes / (1024 * 1024)}.${(bytes % (1024 * 1024)) * 10 / (1024 * 1024)} MiB"
    }

    /** `2026-12-15 09:41` in [zone] (the device's by default), the form the archive list always used. */
    fun dateTime(epochMillis: Long, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).also { it.timeZone = zone }.format(Date(epochMillis))

    /** The first 12 hex characters of a digest, enough to tell two apart on a phone. */
    fun shortHash(sha256: String): String = sha256.take(12)

    /** `1 file`, `2 files`. */
    fun count(n: Int, singular: String, plural: String = singular + "s"): String = "$n ${if (n == 1) singular else plural}"

    fun yesNo(value: Boolean): String = if (value) "yes" else "no"

    /** The default name a recording is exported under. */
    fun exportName(startedAtEpochMillis: Long): String = "diagnostic-$startedAtEpochMillis.json"

    /** The plain-language build kind. A kind that could not be read is [BuildKindUi.Unknown]; "profileability unknown" is a release. */
    fun buildKind(kind: DiagnosticBuildKind?): BuildKindUi = when (kind) {
        DiagnosticBuildKind.DEBUGGABLE -> BuildKindUi.Debuggable
        DiagnosticBuildKind.PROFILEABLE_RELEASE -> BuildKindUi.Profileable
        DiagnosticBuildKind.ORDINARY_RELEASE, DiagnosticBuildKind.PROFILEABILITY_UNKNOWN -> BuildKindUi.Ordinary
        null -> BuildKindUi.Unknown
    }
}
