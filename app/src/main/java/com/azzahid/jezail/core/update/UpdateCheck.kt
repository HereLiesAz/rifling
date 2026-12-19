package com.azzahid.jezail.core.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A dotted numeric version such as 2.2.0.17. Compared part by part, a missing part counting as 0. */
data class AppVersion(val parts: List<Int>, val preRelease: Boolean = false) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val c = (parts.getOrElse(i) { 0 }).compareTo(other.parts.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        // 2.3.0-beta comes before 2.3.0.
        return other.preRelease.compareTo(preRelease)
    }

    override fun toString() = parts.joinToString(".")

    companion object {
        private val leading = Regex("^(\\d{1,6}(?:\\.\\d{1,6}){0,5})")

        /** The leading dotted number of [text] (so `2.2.0.17-debug` reads as 2.2.0.17), or null when there is none. */
        fun parse(text: String?): AppVersion? =
            text?.trim()?.let { t -> leading.find(t)?.let { m -> m.value.split('.').map { it.toInt() }.let { p -> AppVersion(p, t.length > m.value.length && t[m.value.length] == '-') } } }
    }
}

/** A published build of the app, as the release list describes it. */
data class ReleaseInfo(
    val version: AppVersion,
    /** The release page to open; always on this project's own GitHub repository. */
    val pageUrl: String,
    val apkName: String,
    val notes: String,
    val sizeBytes: Long?,
)

/** What a check came to. */
sealed interface UpdateOutcome {
    data class Available(val release: ReleaseInfo, val installed: String) : UpdateOutcome
    data class UpToDate(val installed: String) : UpdateOutcome

    /** The installed version is not one this check can compare (a custom build), or the list held no usable release. */
    data class Unknown(val reason: String) : UpdateOutcome
}

/**
 * Update check against this project's GitHub releases. Pure: parsing and deciding only, so it is tested without a network. Builds are
 * published as `Rifling-<version>-release.apk` assets, several per release page, so the newest version is the highest one among the
 * assets of all published (not draft, not pre-release) releases. Only pages on this project's own repository are ever offered.
 */
object UpdateCheck {
    const val RELEASES_URL = "https://api.github.com/repos/HereLiesAz/rifling/releases?per_page=10"
    const val TRUSTED_PREFIX = "https://github.com/HereLiesAz/rifling/"
    const val MAX_RESPONSE_BYTES = 1024 * 1024
    const val INTERVAL_MILLIS = 12L * 60 * 60 * 1000
    const val MAX_NOTES = 1200

    private val asset = Regex("^Rifling-(\\d{1,6}(?:\\.\\d{1,6}){1,5})-release\\.apk$")
    private val json = Json { ignoreUnknownKeys = true }

    /** Every usable published build in [body], an array of GitHub release objects. A malformed body gives an empty list, never a guess. */
    fun parse(body: String): List<ReleaseInfo> {
        val releases: JsonArray = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull() ?: return emptyList()
        val found = ArrayList<ReleaseInfo>()
        for (element in releases) {
            val release = runCatching { element.jsonObject }.getOrNull() ?: continue
            if (release["draft"]?.jsonPrimitive?.booleanOrNull == true || release["prerelease"]?.jsonPrimitive?.booleanOrNull == true) continue
            val page = release["html_url"]?.jsonPrimitive?.contentOrNull ?: continue
            if (!page.startsWith(TRUSTED_PREFIX)) continue
            val notes = release["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val assets = runCatching { release["assets"]?.jsonArray }.getOrNull() ?: continue
            for (a in assets) {
                val obj = runCatching { a.jsonObject }.getOrNull() ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val version = asset.matchEntire(name)?.groupValues?.get(1)?.let { AppVersion.parse(it) } ?: continue
                found += ReleaseInfo(version, page, name, clip(notes), obj["size"]?.jsonPrimitive?.longOrNull)
            }
        }
        return found
    }

    fun newest(releases: List<ReleaseInfo>): ReleaseInfo? = releases.maxByOrNull { it.version }

    /** Whether [installed] is behind the newest build in [releases]. [installed] is the app's versionName. */
    fun decide(installed: String?, releases: List<ReleaseInfo>): UpdateOutcome {
        val current = AppVersion.parse(installed) ?: return UpdateOutcome.Unknown("This build's version (${installed ?: "unknown"}) cannot be compared.")
        val latest = newest(releases) ?: return UpdateOutcome.Unknown("No published build was found.")
        return if (latest.version > current) UpdateOutcome.Available(latest, current.toString()) else UpdateOutcome.UpToDate(current.toString())
    }

    /** True when a scheduled check is due: never checked, or [interval] has passed. A clock that went backwards counts as due. */
    fun due(lastCheckMillis: Long, nowMillis: Long, interval: Long = INTERVAL_MILLIS): Boolean =
        lastCheckMillis <= 0 || nowMillis < lastCheckMillis || nowMillis - lastCheckMillis >= interval

    /** The notes as plain text for a dialog: heading and bold markers dropped, trimmed, blank-line runs collapsed, clipped. */
    fun clip(notes: String): String {
        val text = notes.replace("\r", "").lines()
            .joinToString("\n") { it.trimEnd().replaceFirst(Regex("^#{1,6}\\s+"), "").replace("**", "") }
            .replace(Regex("\n{3,}"), "\n\n").trim()
        return if (text.length <= MAX_NOTES) text else text.take(MAX_NOTES - 1) + "…"
    }
}
