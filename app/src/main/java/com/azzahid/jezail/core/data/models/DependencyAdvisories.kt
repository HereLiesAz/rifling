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
 * [entries] starts empty on purpose. A dependency's exact affected-version list is a factual claim this project will
 * not assert from an unsourced guess or a model's training memory, which can be subtly wrong on the one detail that
 * matters (the precise boundary version). Populate it only from an authoritative, checkable feed (for example a dated
 * snapshot of OSV.dev or the NVD for the coordinates Rifling actually bundles or commonly recommends), cite the
 * source and its retrieval date next to [DATASET_VERSION], and keep [DependencyAdvisoryTest] covering every entry
 * added. An empty list is an honest "not populated yet", not a claim that nothing bundled has a known issue.
 */
object DependencyAdvisories {
    /** Bumped whenever [entries] changes, so an export can say which snapshot of the (still unpopulated) data it checked against. */
    const val DATASET_VERSION = "0-unpopulated"

    val entries: List<DependencyAdvisory> = emptyList()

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
