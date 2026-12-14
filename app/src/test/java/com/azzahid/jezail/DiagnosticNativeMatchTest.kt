package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticNativeMatchTest {
    private val hash = "a".repeat(64)
    private val library = "lib/arm64-v8a/libsample.so"
    private val other = "lib/x86_64/libsample.so"
    private val location = DiagnosticNativeLocation(library, 0x1007)
    private val one = StaticSymbol(library, "first", "ELF_DEFINED_FUNCTION", 0x1000, 8)
    private val alias = one.copy(name = "alias")
    private val inventory = StaticArtifactInventory(hash, emptyList(), listOf(library, other),
        listOf(one, alias, one.copy(container = other)), emptyList(), false)
    private val report = DiagnosticTraceReport(4, "example.app", 123,
        listOf(DiagnosticTraceEvent(TraceCategory.CALL_STACK, 0, 0,
            sampleStack = DiagnosticStack(listOf(
                DiagnosticStackFrame(kind = DiagnosticFrameKind.NATIVE, nativeLocation = location),
                DiagnosticStackFrame(kind = DiagnosticFrameKind.FLUTTER_AOT, nativeLocation = location)
            ), false))), artifactSha256 = hash)
    private val session = DiagnosticSession("example.app", 123, stopped = true,
        traceReport = report, staticArtifact = inventory)

    @Test fun resolvesAliasesAndDeduplicatesLocationsWithoutInventingEdges() {
        val analysis = DiagnosticSymbolAnalysis.analyze(session)!!
        val match = analysis.nativeStackMatches.single()
        assertEquals(DiagnosticNativeMatchStatus.AMBIGUOUS, match.status)
        assertEquals(2, match.candidateCount)
        assertEquals(listOf(DiagnosticNativeCandidate(1, 7), DiagnosticNativeCandidate(0, 7)), match.candidates)
        assertEquals(1, analysis.sites.single().sampleStackCount)
        assertTrue(analysis.suppliedEdges.isEmpty())
    }

    @Test fun refusesOtherBuildsAndMissingInventories() {
        assertEquals(DiagnosticNativeMatchStatus.NO_ARTIFACT,
            DiagnosticSymbolAnalysis.analyze(session.copy(staticArtifact = null))!!.nativeStackMatches.single().status)
        val mismatch = DiagnosticSymbolAnalysis.analyze(session.copy(
            staticArtifact = inventory.copy(sha256 = "b".repeat(64))))!!.nativeStackMatches.single()
        assertEquals(DiagnosticNativeMatchStatus.FINGERPRINT_MISMATCH, mismatch.status)
        assertTrue(mismatch.candidates.isEmpty())
    }

    @Test fun excludesAdjacentRangeAndDoesNotGuessMissingLibrary() {
        fun resolveAt(loc: DiagnosticNativeLocation): DiagnosticNativeMatch {
            val event = report.events.single().copy(sampleStack = DiagnosticStack(
                listOf(DiagnosticStackFrame(kind = DiagnosticFrameKind.NATIVE, nativeLocation = loc)), false))
            return DiagnosticSymbolAnalysis.analyze(session.copy(traceReport = report.copy(events = listOf(event))))!!
                .nativeStackMatches.single()
        }
        assertEquals(DiagnosticNativeMatchStatus.NO_RETAINED_RANGE,
            resolveAt(location.copy(elfVirtualAddress = 0x1008)).status)
        assertEquals(DiagnosticNativeMatchStatus.LIBRARY_NOT_RETAINED,
            resolveAt(location.copy(library = "lib/arm64-v8a/libmissing.so")).status)
        val incomplete = DiagnosticSymbolAnalysis.analyze(session.copy(staticArtifact = inventory.copy(
            symbols = listOf(one), truncated = true)))!!.nativeStackMatches.single()
        assertEquals(DiagnosticNativeMatchStatus.SINGLE_RETAINED_CANDIDATE, incomplete.status)
        assertEquals(true, incomplete.inventoryIncomplete)
    }
}
