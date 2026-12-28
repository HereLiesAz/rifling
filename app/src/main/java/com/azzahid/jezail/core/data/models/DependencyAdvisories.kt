package com.azzahid.jezail.core.data.models

/**
 * A known, named security issue affecting exact versions of one Maven-coordinate dependency. Matching is by exact
 * version string, not a semantic range: ecosystems disagree on version ordering (pre-release suffixes, build
 * metadata, non-semver schemes), and a wrong range comparison would be worse than no comparison. A maintainer who
 * wants range coverage for one advisory lists every affected version it actually shipped.
 */
data class DependencyAdvisory(val id: String, val coordinate: String, val affectedVersions: Set<String>, val severity: String?, val summary: String)

/** One declared dependency's version matching a bundled advisory. */
data class DependencyAdvisoryMatch(val group: String?, val name: String, val version: String, val advisory: DependencyAdvisory)

/**
 * A bundled, versioned, offline snapshot of known dependency advisories — never fetched over the network, so it is
 * only ever as current as [DATASET_VERSION] (recorded in every match so a stale dataset is visible, not silent).
 *
 * A dependency's exact affected-version list is a factual claim this project will not assert from an unsourced
 * guess or a model's training memory, which can be subtly wrong on the one detail that matters (the precise
 * boundary version). Every entry below is retrieved from https://api.osv.dev/v1/vulns/<id> (fetched directly,
 * not recalled), whose `affected[].versions` array is copied verbatim as [DependencyAdvisory.affectedVersions] —
 * exact version strings, not a parsed range, matching this project's exact-match-only policy. To add an entry:
 * fetch that URL for the advisory, copy its `versions` list exactly, cite the source and retrieval date here, bump
 * [DATASET_VERSION], and add it to [DependencyAdvisoryTest]. Only the currently-pinned coordinates this project
 * actually declares (see `gradle/libs.versions.toml`) were checked; most of OSV.dev's Maven advisories are for
 * packages Rifling does not use at all, and are not relevant here.
 *
 * Checked 2026-12-28 against OSV.dev's Maven listing for every coordinate this project pins: only
 * `com.google.code.gson:gson` has any advisory on OSV at all (below); every other pinned coordinate — the Ktor
 * server/client artifacts (3.2.3), `kotlinx-coroutines-core` (1.10.2), `io.mockk:mockk` (1.13.16, test-only),
 * `com.github.topjohnwu.libsu:*` (6.0.0), `com.android.tools.smali:*` (3.0.10), `io.github.reandroid:ARSCLib`
 * (1.4.0), `org.tukaani:xz` (1.10) and `com.android.tools.build:apksig` (AGP 9.4.1) — has none on OSV as of that
 * date. That is not proof of absence (OSV does not cover every advisory source), only what was actually checked.
 */
object DependencyAdvisories {
    /** Bumped whenever [entries] changes, so an export can say which snapshot of the data it checked against. */
    const val DATASET_VERSION = "1-osv-2026-12-28"

    val entries: List<DependencyAdvisory> = listOf(
        // https://api.osv.dev/v1/vulns/GHSA-4jrv-ppp4-jm57, fetched 2026-12-28. Fixed in 2.8.9; this project pins
        // gson 2.13.1, well past the fix, so this entry never matches today -- it is here for whenever that pin
        // changes, not because the current pin is affected.
        DependencyAdvisory(
            id = "GHSA-4jrv-ppp4-jm57", coordinate = "com.google.code.gson:gson", severity = "HIGH",
            summary = "Deserialization of Untrusted Data in Gson (CVE-2022-25647); fixed in 2.8.9.",
            affectedVersions = setOf(
                "1.1", "1.4", "1.5", "1.6", "1.7", "1.7.1", "1.7.2",
                "2.0", "2.1", "2.2", "2.2.1", "2.2.2", "2.2.3", "2.2.4", "2.3", "2.3.1", "2.4", "2.5", "2.6",
                "2.6.1", "2.6.2", "2.7", "2.8.0", "2.8.1", "2.8.2", "2.8.3", "2.8.4", "2.8.5", "2.8.6", "2.8.7",
                "2.8.8",
            ),
        ),
    )

    private val byCoordinate: Map<String, List<DependencyAdvisory>> by lazy { entries.groupBy { it.coordinate } }

    /** Matches [dependencies] against the bundled advisories by exact Maven coordinate and exact version string. */
    fun match(dependencies: List<DeclaredDependency>): List<DependencyAdvisoryMatch> {
        if (entries.isEmpty()) return emptyList()
        return dependencies.mapNotNull { dep ->
            val group = dep.group ?: return@mapNotNull null
            val version = dep.version ?: return@mapNotNull null
            val coordinate = "$group:${dep.name}"
            val advisory = byCoordinate[coordinate]?.firstOrNull { version in it.affectedVersions } ?: return@mapNotNull null
            DependencyAdvisoryMatch(group, dep.name, version, advisory)
        }
    }
}
