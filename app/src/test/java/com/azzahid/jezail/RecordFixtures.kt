package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ApkSignatureScheme
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.core.data.models.BuildEntryFingerprint
import com.azzahid.jezail.core.data.models.BuildFingerprint
import com.azzahid.jezail.core.data.models.BuildSecurityMetadata
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfile
import com.azzahid.jezail.core.data.models.DiagnosticFoldedStack
import com.azzahid.jezail.core.data.models.DiagnosticProcess
import com.azzahid.jezail.core.data.models.DiagnosticProcessChanges
import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticProfileSource
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTarget
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticTraceReport
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.LogcatEntry
import com.azzahid.jezail.core.data.models.ProcessObservation
import com.azzahid.jezail.core.data.models.ScenarioAssertion
import com.azzahid.jezail.core.data.models.ScenarioSpec
import com.azzahid.jezail.core.data.models.SimplePackageInfo
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.azzahid.jezail.core.data.models.StaticNameCandidate
import com.azzahid.jezail.core.data.models.StaticNameMapping
import com.azzahid.jezail.core.data.models.StaticSymbol
import com.azzahid.jezail.core.data.models.TraceCategory

/** Builders for the Record screen tests: small, valid sessions and the pieces that go in them. */
object RecordFixtures {
    const val PACKAGE = "example.app"
    val hashA = "a".repeat(64)
    val hashB = "b".repeat(64)
    val hashC = "c".repeat(64)

    fun app(
        packageName: String,
        name: String = packageName,
        kind: DiagnosticBuildKind? = DiagnosticBuildKind.ORDINARY_RELEASE,
        running: Boolean = false,
    ) = DiagnosticTarget(SimplePackageInfo(packageName, name, null, running, true, false, false), kind)

    fun process(pid: Int, name: String = PACKAGE) = DiagnosticProcess(pid, name, 100_000L + pid, 12, "0:01.50")

    fun sample(ms: Long, vararg pids: Int, observation: ProcessObservation = ProcessObservation.RUNNING) =
        DiagnosticSample(
            ms, observation, queryDurationMillis = 7,
            processSnapshot = DiagnosticProcessSnapshot(pids.map { process(it) }, pids.size),
        )

    /** A recording that is still going: [samples] one-second samples of one process. */
    fun active(samples: Int = 3, bookmarks: List<DiagnosticBookmark>? = null) = DiagnosticSession(
        PACKAGE, 1_000L, stopped = false, startedAtElapsedRealtimeMillis = 500L,
        samples = (1..samples).map { sample(it * 1000L, 100) }, bookmarks = bookmarks,
        targetBuildKind = DiagnosticBuildKind.DEBUGGABLE, sessionId = "11111111-1111-1111-1111-111111111111",
    )

    fun stopped(samples: Int = 3) = active(samples).copy(stopped = true)

    fun security(
        permissions: List<String>? = listOf("android.permission.INTERNET", "android.permission.CAMERA"),
        signers: List<String>? = listOf(hashC),
        verification: ApkSignatureVerification? = ApkSignatureVerification(
            34, ApkSignatureStatus.VERIFIED, listOf(ApkSignatureScheme.V2, ApkSignatureScheme.V3), 0, listOf(hashC),
        ),
        targetSdk: Int = 34,
        debuggable: Boolean = false,
    ) = BuildSecurityMetadata(
        targetSdk, debuggable, false, true, false, permissions, 2, 1, 0, 1, signers, verification,
    )

    fun fingerprint(
        sha: String = hashA,
        security: BuildSecurityMetadata? = security(),
        entries: List<BuildEntryFingerprint> = listOf(
            BuildEntryFingerprint("AndroidManifest.xml", hashA),
            BuildEntryFingerprint("classes.dex", hashA),
        ),
    ) = BuildFingerprint(sha, entries, true, security)

    val libArm = "lib/arm64-v8a/libsample.so"

    fun artifact(
        sha: String = hashA,
        fingerprint: BuildFingerprint? = fingerprint(sha),
        symbols: List<StaticSymbol> = listOf(
            StaticSymbol("classes.dex", "a.b.c", "DEX_METHOD_REFERENCE"),
            StaticSymbol(libArm, "native_fn", "ELF_DEFINED_FUNCTION", 0x1000, 16),
        ),
        nativeLibraries: List<String> = listOf(libArm),
        truncated: Boolean = false,
    ) = StaticArtifactInventory(sha, listOf("classes.dex"), nativeLibraries, symbols, emptyList(), truncated, fingerprint)

    fun mapping(vararg pairs: Pair<String, String>) =
        StaticNameMapping(hashB, pairs.map { StaticNameCandidate(it.first, it.second) }, false)

    fun profile(source: DiagnosticProfileSource = DiagnosticProfileSource.SIMPLEPERF_FOLDED, claimed: String? = null) =
        DiagnosticFoldedProfile(
            hashB,
            listOf(
                DiagnosticFoldedStack(listOf("main", "work", "leafA"), 70),
                DiagnosticFoldedStack(listOf("main", "idle"), 30),
            ),
            100, source, claimed,
        )

    /** Started at epoch 10000 / elapsed 1000, the same boot as [session]; a trace with a failing site and two parent links. */
    fun traceReport(artifactSha: String? = null) = DiagnosticTraceReport(
        4, PACKAGE, 10_100L,
        listOf(
            DiagnosticTraceEvent(TraceCategory.JAVA_KOTLIN, 1, 0, durationNanos = 20_000, symbolName = "a.b.c"),
            DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 50_000_000, parentEventIndex = 0),
            DiagnosticTraceEvent(
                TraceCategory.JAVA_KOTLIN, 1, 100_000_000, durationNanos = 40_000,
                outcome = com.azzahid.jezail.core.data.models.TraceOutcome.FAILURE,
            ),
            DiagnosticTraceEvent(TraceCategory.FILE, 9, 300_000_000),
        ),
        startedAtElapsedRealtimeMillis = 1_100L, artifactSha256 = artifactSha,
    )

    /** A stopped session aligned with [traceReport]. */
    fun withTrace(artifactSha: String? = null) = DiagnosticSession(
        PACKAGE, 10_000L, stopped = true, startedAtElapsedRealtimeMillis = 1_000L, sessionId = "22222222-2222-2222-2222-222222222222",
        targetBuildKind = DiagnosticBuildKind.DEBUGGABLE,
        samples = listOf(
            sample(1000, 100),
            sample(2000, 100, 101).copy(processChanges = DiagnosticProcessChanges(listOf(101), emptyList())),
            sample(3000, 101).copy(processChanges = DiagnosticProcessChanges(emptyList(), listOf(100))),
        ),
        uiEvents = listOf(DiagnosticUiEvent(150, DiagnosticUiKind.CLICK), DiagnosticUiEvent(900, DiagnosticUiKind.SCROLL)),
        traceReport = traceReport(artifactSha),
        bookmarks = listOf(DiagnosticBookmark(1500, "tapped login")),
    )

    fun log(ms: Long, priority: String, tag: String, message: String) = LogcatEntry(ms, priority, 100, tag, message)

    fun scenario(vararg assertions: ScenarioAssertion) = ScenarioSpec("login-smoke", "checks login", assertions.toList())
}
