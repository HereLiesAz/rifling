package com.azzahid.jezail.core.data.models

import kotlin.math.abs
import kotlin.math.max

/** How much a metric may move before it is reported as outside tolerance: the larger of the two allowances. */
data class Tolerance(val relative: Double = 0.10, val absolute: Long = 0L) {
    init {
        require(relative >= 0.0 && absolute >= 0L)
    }

    fun allows(baseline: Long, delta: Long): Boolean = abs(delta) <= max(absolute.toDouble(), relative * abs(baseline).toDouble())
}

/** A scalar compared across two sessions. Null means a side could not supply it, never zero. */
data class MetricDelta(
    val name: String,
    val baseline: Long?,
    val candidate: Long?,
    val delta: Long?,
    val withinTolerance: Boolean?,
)

data class CoverageDifference(val source: EvidenceSource, val baseline: EvidenceStatus, val candidate: EvidenceStatus)

/** Occurrence and failure counts for one trace site in both sessions; a missing side is null. */
data class SiteDelta(
    val site: DiagnosticSiteKey,
    val baselineOccurrences: Int?,
    val candidateOccurrences: Int?,
    val baselineFailures: Int?,
    val candidateFailures: Int?,
)

/** Share of the profile's total weight, so profiles of different length can be compared. Same source units only. */
data class HotspotShareDelta(val label: String, val baselineShare: Double?, val candidateShare: Double?)

data class SessionComparison(
    val baselineSessionId: String?,
    val candidateSessionId: String?,
    val samePackage: Boolean,
    val coverageDifferences: List<CoverageDifference>,
    val metrics: List<MetricDelta>,
    val siteDeltas: List<SiteDelta>,
    val hotspotShareDeltas: List<HotspotShareDelta>,
    val notes: List<String>,
)

/**
 * Compares two completed sessions of the same package. It reports differences and whether scalar metrics stay within
 * an explicit [Tolerance]; it does not say which session is right, and differing coverage is reported first because a
 * metric from a source one side never collected is not comparable. Pure and deterministic.
 */
object DiagnosticSessionComparison {

    fun compare(baseline: DiagnosticSession, candidate: DiagnosticSession, tolerance: Tolerance = Tolerance()): SessionComparison {
        val notes = mutableListOf<String>()
        val samePackage = baseline.packageName == candidate.packageName
        if (!samePackage) notes += "Different packages: ${baseline.packageName} and ${candidate.packageName}; metrics are not comparable."
        if (baseline.targetBuildKind != candidate.targetBuildKind) notes += "Target build kinds differ."

        val baseCoverage = DiagnosticCoverage.of(baseline).associateBy { it.source }
        val candCoverage = DiagnosticCoverage.of(candidate).associateBy { it.source }
        val coverage = EvidenceSource.values().mapNotNull { source ->
            val a = baseCoverage.getValue(source).status
            val b = candCoverage.getValue(source).status
            if (a != b) CoverageDifference(source, a, b) else null
        }
        if (coverage.isNotEmpty()) notes += "Evidence coverage differs; metrics from a source missing on one side show no delta."

        fun metric(name: String, a: Long?, b: Long?): MetricDelta {
            val delta = if (samePackage && a != null && b != null) b - a else null
            return MetricDelta(name, a, b, delta, if (samePackage && a != null && b != null && delta != null) tolerance.allows(a, delta) else null)
        }

        val baseTrace = baseline.traceReport?.events
        val candTrace = candidate.traceReport?.events
        val baseMemory = if (baseline.samples.any { it.processSnapshot != null }) DiagnosticTrends.memory(baseline) else null
        val candMemory = if (candidate.samples.any { it.processSnapshot != null }) DiagnosticTrends.memory(candidate) else null
        val metrics = listOf(
            metric("process samples", baseline.samples.size.toLong(), candidate.samples.size.toLong()),
            metric("duration (ms, last sample)", baseline.samples.lastOrNull()?.elapsedMillis, candidate.samples.lastOrNull()?.elapsedMillis),
            metric("ui events", baseline.uiEvents?.size?.toLong(), candidate.uiEvents?.size?.toLong()),
            metric("trace events", baseTrace?.size?.toLong(), candTrace?.size?.toLong()),
            metric(
                "trace failures",
                baseTrace?.count { it.outcome == TraceOutcome.FAILURE }?.toLong(),
                candTrace?.count { it.outcome == TraceOutcome.FAILURE }?.toLong()
            ),
            metric("virtual size, last (KiB)", baseMemory?.lastKiB, candMemory?.lastKiB),
            metric("virtual size, max (KiB)", baseMemory?.maxKiB, candMemory?.maxKiB),
        )

        val baseSites = DiagnosticSymbolAnalysis.analyze(baseline)?.sites.orEmpty().associateBy { it.site }
        val candSites = DiagnosticSymbolAnalysis.analyze(candidate)?.sites.orEmpty().associateBy { it.site }
        val siteDeltas = if (!samePackage) emptyList() else (baseSites.keys + candSites.keys).sortedWith(compareBy({ it.category.ordinal }, { it.siteId }))
            .map { key ->
                SiteDelta(key, baseSites[key]?.occurrences, candSites[key]?.occurrences, baseSites[key]?.failures, candSites[key]?.failures)
            }.filter { it.baselineOccurrences != it.candidateOccurrences || it.baselineFailures != it.candidateFailures }

        val hotspots = if (samePackage) hotspotShares(baseline, candidate, notes) else emptyList()
        return SessionComparison(
            baseline.sessionId, candidate.sessionId, samePackage, coverage, metrics, siteDeltas, hotspots, notes
        )
    }

    private fun hotspotShares(a: DiagnosticSession, b: DiagnosticSession, notes: MutableList<String>): List<HotspotShareDelta> {
        val pa = a.foldedProfile
        val pb = b.foldedProfile
        if (pa == null && pb == null) return emptyList()
        if (pa != null && pb != null && pa.source != pb.source) {
            notes += "Profiles use different sources (${pa.source} and ${pb.source}); weights are not comparable and hotspot shares are omitted."
            return emptyList()
        }
        fun shares(p: DiagnosticFoldedProfile?): Map<String, Double>? {
            if (p == null) return null
            return p.hotspots().associate { it.label to it.inclusiveWeight.toDouble() / p.totalWeight }
        }
        val sa = shares(pa)
        val sb = shares(pb)
        val labels = (sa?.keys.orEmpty() + sb?.keys.orEmpty()).sorted()
        return labels.map { HotspotShareDelta(it, sa?.get(it), sb?.get(it)) }
            .filter { it.baselineShare != it.candidateShare }
            .sortedByDescending { abs((it.candidateShare ?: 0.0) - (it.baselineShare ?: 0.0)) }
    }
}
