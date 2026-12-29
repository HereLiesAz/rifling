package com.azzahid.jezail.core.data.models

import com.google.gson.Gson
import com.google.gson.JsonObject

/** Where an observation in a session came from. */
enum class EvidenceSource { PROCESS_SAMPLES, UI_EVENTS, TRACE, PROFILE, STATIC_ARTIFACT, BUILD_COMPARISON, LOGCAT, CALLS, ALLOCATIONS, CONTENTION, ANR }

/**
 * How Rifling holds a source: [COLLECTED] by Rifling itself during the session, [IMPORTED] from a document
 * the operator supplied (not independently verified), or [UNAVAILABLE] (absent, not enabled, or not implemented).
 */
enum class EvidenceStatus { COLLECTED, IMPORTED, UNAVAILABLE }

data class EvidenceCoverage(
    val source: EvidenceSource,
    val status: EvidenceStatus,
    val count: Int? = null,
    val note: String? = null,
)

/** Derives, never stores, which evidence a session actually contains. Absence is reported, not implied. */
object DiagnosticCoverage {

    fun of(session: DiagnosticSession): List<EvidenceCoverage> = listOf(
        if (session.samples.isNotEmpty()) {
            EvidenceCoverage(EvidenceSource.PROCESS_SAMPLES, EvidenceStatus.COLLECTED, session.samples.size)
        } else {
            EvidenceCoverage(EvidenceSource.PROCESS_SAMPLES, EvidenceStatus.UNAVAILABLE, note = "no samples recorded")
        },
        session.uiEvents?.let {
            EvidenceCoverage(
                EvidenceSource.UI_EVENTS, EvidenceStatus.COLLECTED, it.size,
                if (session.uiEventsTruncated) "truncated at ${DiagnosticSession.MAX_UI_EVENTS} events" else null
            )
        } ?: EvidenceCoverage(EvidenceSource.UI_EVENTS, EvidenceStatus.UNAVAILABLE, note = "accessibility capture not enabled"),
        session.traceReport?.let {
            EvidenceCoverage(EvidenceSource.TRACE, EvidenceStatus.IMPORTED, it.events.size, "supplied by a cooperating app")
        } ?: EvidenceCoverage(EvidenceSource.TRACE, EvidenceStatus.UNAVAILABLE, note = "no trace imported"),
        session.foldedProfile?.let {
            EvidenceCoverage(EvidenceSource.PROFILE, EvidenceStatus.IMPORTED, it.stacks.size, "operator-supplied; no timestamps")
        } ?: EvidenceCoverage(EvidenceSource.PROFILE, EvidenceStatus.UNAVAILABLE, note = "no profile imported"),
        session.staticArtifact?.let {
            EvidenceCoverage(EvidenceSource.STATIC_ARTIFACT, EvidenceStatus.IMPORTED, note = "operator-supplied artifact")
        } ?: session.staticArtifactSet?.let {
            EvidenceCoverage(
                EvidenceSource.STATIC_ARTIFACT, EvidenceStatus.IMPORTED, it.entries.size,
                "installed base and split APKs, copied read-only; identity unverified"
            )
        } ?: EvidenceCoverage(EvidenceSource.STATIC_ARTIFACT, EvidenceStatus.UNAVAILABLE, note = "no artifact imported"),
        if (session.staticArtifact?.buildFingerprint != null && session.comparisonCandidate != null) {
            EvidenceCoverage(EvidenceSource.BUILD_COMPARISON, EvidenceStatus.IMPORTED)
        } else {
            EvidenceCoverage(EvidenceSource.BUILD_COMPARISON, EvidenceStatus.UNAVAILABLE, note = "needs a baseline and a candidate")
        },
        session.logcat?.let {
            EvidenceCoverage(
                EvidenceSource.LOGCAT, EvidenceStatus.COLLECTED, it.size,
                "target processes only; message text redacted before saving" +
                    if (session.logcatTruncated) "; truncated at ${LogcatCollector.MAX_ENTRIES} lines" else ""
            )
        } ?: EvidenceCoverage(EvidenceSource.LOGCAT, EvidenceStatus.UNAVAILABLE, note = "logcat capture not enabled"),
        session.calls?.let {
            val failure = session.callNotes.orEmpty().firstOrNull { n -> n.startsWith("Capture failed") }
            if (it.isEmpty() && failure != null) return@let EvidenceCoverage(EvidenceSource.CALLS, EvidenceStatus.UNAVAILABLE, note = failure)
            EvidenceCoverage(
                EvidenceSource.CALLS, EvidenceStatus.COLLECTED, it.size,
                "attached to the target's main process; Java methods you chose and network metadata only (no bodies); text redacted before saving" +
                    (if (session.callsTruncated) "; truncated at ${CallCollector.MAX_ENTRIES} calls" else "") +
                    (if (session.callsDropped > 0) "; ${session.callsDropped} dropped by the rate limit" else "")
            )
        } ?: EvidenceCoverage(EvidenceSource.CALLS, EvidenceStatus.UNAVAILABLE, note = "call capture not enabled"),
        session.allocationEvidence?.let {
            EvidenceCoverage(EvidenceSource.ALLOCATIONS, EvidenceStatus.IMPORTED, it.entries.size, "normalized external allocation evidence from ${it.source}")
        } ?: EvidenceCoverage(EvidenceSource.ALLOCATIONS, EvidenceStatus.UNAVAILABLE, note = "no allocation evidence imported"),
        session.contentionEvidence?.let {
            EvidenceCoverage(EvidenceSource.CONTENTION, EvidenceStatus.IMPORTED, it.entries.size, "normalized external lock-contention evidence from ${it.source}")
        } ?: EvidenceCoverage(EvidenceSource.CONTENTION, EvidenceStatus.UNAVAILABLE, note = "no contention evidence imported"),
        session.anrEvidence?.let {
            EvidenceCoverage(EvidenceSource.ANR, EvidenceStatus.IMPORTED, it.stack.size, "normalized external ANR evidence from ${it.source}")
        } ?: EvidenceCoverage(EvidenceSource.ANR, EvidenceStatus.UNAVAILABLE, note = "no ANR evidence imported"),
    )
}

/** Builds the combined JSON report for a stopped session. Pure, so it can be tested without a device. */
object DiagnosticExport {

    fun toJson(
        snapshot: DiagnosticSession,
        gson: Gson = Gson(),
        redaction: RedactionReport? = null,
        previous: DiagnosticSession? = null,
        nowMillis: Long = System.currentTimeMillis(),
        serialNumber: String = java.util.UUID.randomUUID().toString(),
    ): JsonObject {
        val document = gson.toJsonTree(snapshot).asJsonObject
        DiagnosticSymbolAnalysis.analyze(snapshot)?.let { document.add("symbolAnalysis", gson.toJsonTree(it)) }
        snapshot.foldedProfile?.let {
            document.add("foldedProfileHotspots", gson.toJsonTree(it.hotspots()))
            document.add("flameGraph", gson.toJsonTree(DiagnosticFlameGraph.build(it)))
            ProfileBuildClaim.check(snapshot)?.let { check -> document.add("profileBuildCheck", gson.toJsonTree(check)) }
            snapshot.staticMapping?.takeUnless { it.symbolsRedacted }?.let { mapping ->
                document.add("foldedProfileResolvedHotspots", gson.toJsonTree(DiagnosticProfileLabels.resolve(it, mapping)))
            }
        }
        snapshot.staticMapping?.takeUnless { it.symbolsRedacted }?.let { mapping ->
            snapshot.traceReport?.takeUnless { it.symbolsRedacted }?.let { report ->
                val rows = DiagnosticRetrace.of(report, mapping)
                if (rows.isNotEmpty()) document.add("retracedFrames", gson.toJsonTree(rows))
            }
        }
        MappingAssociation.check(snapshot.staticMapping, snapshot.staticArtifact)?.let {
            document.add("mappingAssociation", gson.toJsonTree(it))
        }
        if (snapshot.samples.any { it.processSnapshot != null }) {
            document.add("memoryTrend", gson.toJsonTree(DiagnosticTrends.memory(snapshot)))
        }
        val baseline = snapshot.staticArtifact?.buildFingerprint
        val candidate = snapshot.comparisonCandidate
        if (baseline != null && candidate != null) {
            document.add("buildComparison", gson.toJsonTree(BuildComparison.compare(baseline, candidate)))
        }
        snapshot.staticArtifact?.let { artifact ->
            artifact.dependencies?.let { deps ->
                document.add(
                    "sbom",
                    SbomExporter.cycloneDx(
                        snapshot.packageName, artifact.sha256, deps, artifact.nativeLibraries,
                        SbomExporter.timestamp(nowMillis), serialNumber
                    )
                )
            }
        }
        // An APK set gets its own merged bill of materials unless a single supplied artifact already produced one.
        if (!document.has("sbom")) snapshot.staticArtifactSet?.let { set ->
            set.mergedDependencies()?.let { deps ->
                document.add(
                    "sbom",
                    SbomExporter.cycloneDx(
                        snapshot.packageName, set.combinedSha256, deps, set.mergedNativeLibraries(),
                        SbomExporter.timestamp(nowMillis), serialNumber,
                        scope = "the installed base and split APKs (${set.entries.size} files; hash is the combined set digest)"
                    )
                )
            }
        }
        run {
            val deps = snapshot.staticArtifact?.dependencies ?: snapshot.staticArtifactSet?.mergedDependencies()
            val matches = deps?.let(DependencyAdvisories::match)
            if (!matches.isNullOrEmpty()) {
                document.add(
                    "dependencyAdvisories",
                    gson.toJsonTree(mapOf("datasetVersion" to DependencyAdvisories.DATASET_VERSION, "matches" to matches)),
                )
            }
        }
        val basePermissions = PermissionAnalyzer.analyze(baseline?.security)
        val candidatePermissions = PermissionAnalyzer.analyze(candidate?.security)
        if (basePermissions != null || candidatePermissions != null) {
            document.add("permissionAnalysis", gson.toJsonTree(mapOf("baseline" to basePermissions, "candidate" to candidatePermissions)))
        }
        snapshot.scenario?.let { document.add("scenarioResult", gson.toJsonTree(ScenarioEvaluator.evaluate(it, snapshot))) }
        document.add("coverage", gson.toJsonTree(DiagnosticCoverage.of(snapshot)))
        document.add("timeline", gson.toJsonTree(DiagnosticTimeline.build(snapshot)))
        redaction?.let { document.add("redaction", gson.toJsonTree(it)) }
        previous?.let {
            document.add("sessionComparison", gson.toJsonTree(DiagnosticSessionComparison.compare(it, snapshot)))
            document.remove("previousComparison") // the same comparison, already carried under its documented key
        }
        return document
    }
}
