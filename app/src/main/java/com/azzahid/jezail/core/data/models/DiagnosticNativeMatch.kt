package com.azzahid.jezail.core.data.models

/** A single retained ELF range is a candidate, not recovered source or verified runtime identity. */
enum class DiagnosticNativeMatchStatus {
    NO_ARTIFACT, FINGERPRINT_MISMATCH, LIBRARY_NOT_RETAINED, NO_RETAINED_RANGE,
    SINGLE_RETAINED_CANDIDATE, AMBIGUOUS
}

/** A bounded reference to the original static symbol inventory, rather than a duplicated symbol. */
data class DiagnosticNativeCandidate(val symbolIndex: Int, val offset: Long)

/** Read-only derived symbolication of a supplied normalized location. */
data class DiagnosticNativeMatch(
    val location: DiagnosticNativeLocation,
    val status: DiagnosticNativeMatchStatus,
    val candidateCount: Int = 0,
    val candidates: List<DiagnosticNativeCandidate> = emptyList(),
    val inventoryIncomplete: Boolean? = null
) {
    companion object {
        private const val MAX_CANDIDATES = 8

        /** Resolve only a matching APK fingerprint and exact retained executable ELF range. */
        internal fun resolve(report: DiagnosticTraceReport, artifact: StaticArtifactInventory?): List<DiagnosticNativeMatch> {
            val locations = linkedSetOf<DiagnosticNativeLocation>()
            for (event in report.events) {
                for (stack in listOfNotNull(event.entryStack, event.exceptionStack, event.sampleStack)) {
                    stack.frames.mapNotNullTo(locations) { it.nativeLocation }
                }
            }
            return locations.map { location ->
                when {
                    artifact == null -> DiagnosticNativeMatch(location, DiagnosticNativeMatchStatus.NO_ARTIFACT)
                    report.artifactSha256 != artifact.sha256 ->
                        DiagnosticNativeMatch(location, DiagnosticNativeMatchStatus.FINGERPRINT_MISMATCH)
                    location.library !in artifact.nativeLibraries ->
                        DiagnosticNativeMatch(location, DiagnosticNativeMatchStatus.LIBRARY_NOT_RETAINED,
                            inventoryIncomplete = artifact.truncated)
                    else -> {
                        val matches = artifact.resolveNative(location.library, location.elfVirtualAddress)
                        val status = when (matches.size) {
                            0 -> DiagnosticNativeMatchStatus.NO_RETAINED_RANGE
                            1 -> DiagnosticNativeMatchStatus.SINGLE_RETAINED_CANDIDATE
                            else -> DiagnosticNativeMatchStatus.AMBIGUOUS
                        }
                        val candidates = matches.take(MAX_CANDIDATES).map { symbol ->
                            DiagnosticNativeCandidate(artifact.symbols.indexOf(symbol),
                                location.elfVirtualAddress - requireNotNull(symbol.virtualAddress))
                        }
                        DiagnosticNativeMatch(location, status, matches.size, candidates,
                            artifact.truncated || location.library in artifact.skippedEntries)
                    }
                }
            }
        }
    }
}
