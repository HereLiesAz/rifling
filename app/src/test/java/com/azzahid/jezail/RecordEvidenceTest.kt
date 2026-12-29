package com.azzahid.jezail

import com.azzahid.jezail.RecordFixtures.hashA
import com.azzahid.jezail.RecordFixtures.hashB
import com.azzahid.jezail.RecordFixtures.hashC
import com.azzahid.jezail.core.data.models.Availability
import com.azzahid.jezail.core.data.models.CapabilityInputs
import com.azzahid.jezail.core.data.models.DiagnosticBackend
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticCapabilities
import com.azzahid.jezail.core.data.models.ApkSignatureStatus
import com.azzahid.jezail.core.data.models.ApkSignatureVerification
import com.azzahid.jezail.core.data.models.BuildEntryFingerprint
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfile
import com.azzahid.jezail.core.data.models.DiagnosticFoldedStack
import com.azzahid.jezail.core.data.models.DiagnosticFrameKind
import com.azzahid.jezail.core.data.models.DiagnosticNativeLocation
import com.azzahid.jezail.core.data.models.DiagnosticProfileSource
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticStack
import com.azzahid.jezail.core.data.models.DiagnosticStackFrame
import com.azzahid.jezail.core.data.models.DiagnosticTraceEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.core.data.models.ScenarioAssertion
import com.azzahid.jezail.core.data.models.StaticSymbol
import com.azzahid.jezail.core.data.models.TraceCategory
import com.azzahid.jezail.ui.app.record.RecordEvidence
import com.azzahid.jezail.ui.model.EvidenceSectionUi
import com.azzahid.jezail.ui.model.NativeRangeUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Review tab's evidence blocks: what each says, that each is bounded, and that a bad stored value does not take the rest down. */
class RecordEvidenceTest {

    private fun sections(session: DiagnosticSession) = RecordEvidence.sections(session)
    private fun DiagnosticSession.section(id: String): EvidenceSectionUi? = sections(this).firstOrNull { it.id == id }
    private fun DiagnosticSession.lines(id: String): List<String> = requireNotNull(section(id)) { "no section $id" }.lines

    /** Everything at once: baseline with a signature, mapping, comparison, profile, trace with stacks, logcat, scenario. */
    private val full: DiagnosticSession by lazy {
        val location = DiagnosticNativeLocation(RecordFixtures.libArm, 0x1004)
        val stackEvent = DiagnosticTraceEvent(
            TraceCategory.CALL_STACK, 3, 400_000_000,
            sampleStack = DiagnosticStack(
                listOf(
                    DiagnosticStackFrame(kind = DiagnosticFrameKind.NATIVE, nativeLocation = location),
                    DiagnosticStackFrame(symbol = "a.b.c", lineNumber = 12),
                ),
                truncated = true,
            ),
        )
        val base = RecordFixtures.withTrace(artifactSha = hashA)
        base.copy(
            staticArtifact = RecordFixtures.artifact(),
            staticMapping = RecordFixtures.mapping("a.b.c" to "com.example.Real.method"),
            comparisonCandidate = RecordFixtures.fingerprint(
                sha = hashB,
                security = RecordFixtures.security(targetSdk = 35, permissions = listOf("android.permission.INTERNET", "android.permission.RECORD_AUDIO")),
                entries = listOf(
                    BuildEntryFingerprint("AndroidManifest.xml", hashA),
                    BuildEntryFingerprint("classes.dex", hashB),
                    BuildEntryFingerprint("classes2.dex", hashB),
                ),
            ),
            foldedProfile = RecordFixtures.profile(claimed = hashA),
            traceReport = base.traceReport!!.copy(events = base.traceReport!!.events + stackEvent),
            logcat = listOf(
                RecordFixtures.log(10, "E", "Net", "secret-token-123"),
                RecordFixtures.log(20, "W", "Net", "slow"),
                RecordFixtures.log(30, "I", "UI", "hello"),
            ),
            scenario = RecordFixtures.scenario(
                ScenarioAssertion("samples", min = 2),
                ScenarioAssertion("trace_failures", max = 0),
                ScenarioAssertion("coverage", source = "TRACE", status = "IMPORTED"),
            ),
        )
    }

    // ---- Bounding -------------------------------------------------------------------------------------------------------------

    @Test fun `a long list is cut to twelve lines that say how many more the export has`() {
        val capped = RecordEvidence.capped(List(20) { "line $it" })
        assertEquals(RecordEvidence.MAX_LINES, capped.size)
        assertEquals("line 0", capped.first())
        assertEquals("line 10", capped[10])
        assertEquals("… and 9 more in the export", capped.last())
    }

    @Test fun `twelve lines are kept whole and thirteen lose exactly two to the closing line`() {
        assertEquals(List(12) { "l$it" }, RecordEvidence.capped(List(12) { "l$it" }))
        val thirteen = RecordEvidence.capped(List(13) { "l$it" })
        assertEquals(12, thirteen.size)
        assertEquals("… and 2 more in the export", thirteen.last())
    }

    @Test fun `no section of a rich session has more than twelve lines, and lists ship every row`() {
        val many = full.copy(
            staticArtifact = RecordFixtures.artifact(
                symbols = (0 until 60).map { StaticSymbol("classes.dex", "m$it", "DEX_METHOD_REFERENCE") },
            ),
            foldedProfile = DiagnosticFoldedProfile(
                hashB,
                (0 until 40).map { DiagnosticFoldedStack(listOf("root", "f$it"), (it + 1).toLong()) },
                (1L..40L).sum(), DiagnosticProfileSource.SIMPLEPERF_FOLDED,
            ),
            uiEvents = (0 until 50).map { DiagnosticUiEvent(it * 10L, DiagnosticUiKind.CLICK) },
        )
        // The flame outline is the one block that keeps its own, larger cap (FlameGraphText.MAX_LINES) behind a toggle.
        for (s in sections(many).filter { it.id != "profile-flame" }) {
            assertTrue("${s.id} has ${s.lines.size} lines", s.lines.size <= RecordEvidence.MAX_LINES)
        }
        // Filterable lists carry every row (the filter searches them all), and only show a dozen at a time.
        val symbols = requireNotNull(sections(many).firstOrNull { it.id == "symbols" }).list!!
        assertEquals(60, symbols.rows.size)
        assertEquals(12, symbols.shown)
        assertEquals(0, symbols.moreInExport)
        assertEquals(41, requireNotNull(sections(many).firstOrNull { it.id == "profile-hotspots" }).list!!.rows.size)
    }

    @Test fun `a list longer than the shipping cap says how many rows stayed in the export`() {
        val symbols = (0 until RecordEvidence.MAX_ROWS + 5).map { StaticSymbol("classes.dex", "m$it", "DEX_METHOD_REFERENCE") }
        val list = requireNotNull(RecordFixtures.stopped().copy(staticArtifact = RecordFixtures.artifact(symbols = symbols)).section("symbols")).list!!
        assertEquals(RecordEvidence.MAX_ROWS, list.rows.size)
        assertEquals(5, list.moreInExport)
    }

    // ---- What is there when little is ----------------------------------------------------------------------------------------

    @Test fun `a bare stopped recording has an overview, the recording itself and its processes`() {
        val ids = sections(RecordFixtures.stopped()).map { it.id }
        assertEquals(listOf("coverage", "session", "processes", "timeline"), ids)
    }

    @Test fun `the overview says which sources were recorded, added or are not available`() {
        val coverage = requireNotNull(sections(full).first { it.id == "coverage" })
        assertTrue(coverage.summary, coverage.summary.contains("recorded") && coverage.summary.contains("added") && coverage.summary.contains("not available"))
        val lines = coverage.lines
        assertTrue(lines.contains("Process samples · recorded · 3"))
        assertTrue(lines.any { it.startsWith("App trace · added · 5") })
        assertTrue(lines.any { it.startsWith("Build comparison · added") })
        val bare = RecordFixtures.stopped().lines("coverage")
        assertTrue(bare.contains("App trace · not available · no trace imported"))
        assertTrue(bare.contains("Logcat · not available · logcat capture not enabled"))
    }

    @Test fun `review shows the capability snapshot and why unavailable backends were excluded`() {
        val report = DiagnosticCapabilities.resolve(
            CapabilityInputs(
                sdkInt = 34,
                supportedAbis = listOf("arm64-v8a"),
                targetBuildKind = DiagnosticBuildKind.ORDINARY_RELEASE,
                accessibilityConnected = false,
                notificationsAvailable = true,
                rootAvailable = false,
            )
        )
        val section = requireNotNull(
            RecordFixtures.stopped().copy(capabilities = report).section("capabilities")
        )
        assertTrue(section.summary.contains("available"))
        assertTrue(section.lines.contains("Android API 34"))
        assertTrue(section.lines.contains("ABIs: arm64-v8a"))
        assertTrue(section.lines.any { it == "UI metadata · unsupported · target is not a debuggable build" })
        assertTrue(section.lines.any { it == "Live Simpleperf · unsupported · root is not available" })
        assertTrue(section.lines.any { it.startsWith("Profile import · available ·") })
        assertEquals(null, RecordFixtures.stopped().section("capabilities"))
    }

    @Test fun `the recording block counts what was seen and recovered sessions say so`() {
        val lines = RecordFixtures.stopped().copy(interrupted = true).lines("session")
        assertEquals("Build: Debuggable", lines[0])
        assertTrue(lines[1].startsWith("Recovered after an interruption"))
        assertTrue(lines.contains("Process seen in 3 samples · not seen in 0 · query unavailable in 0"))
        assertTrue(lines.contains("Slowest process query: 7 ms"))
        assertTrue(lines.any { it == "3.0 s · process seen · query 7 ms" })
        assertEquals("example.app · 3 samples · 3.0 s", RecordFixtures.stopped().section("session")!!.summary)
    }

    @Test fun `processes show the last snapshot and the change in virtual size`() {
        val section = requireNotNull(full.section("processes"))
        assertEquals("1 process seen in the last sample", section.summary)
        assertTrue(section.lines.first().startsWith("Virtual size across the recording: "))
        assertTrue(section.lines.first().endsWith("Virtual size, not memory in use."))
        assertTrue(section.lines.contains("PID 101 · example.app · 100101 KiB virtual · 12 threads · CPU 0:01.50"))
    }

    // ---- UI events and logcat -------------------------------------------------------------------------------------------------

    @Test fun `UI events are counted by kind and the latest are listed`() {
        val section = requireNotNull(full.section("ui"))
        assertEquals("2 events", section.summary)
        assertEquals(listOf("click · 1", "scroll · 1", "900 ms · scroll", "150 ms · click"), section.lines)
        assertNull("not opted in", RecordFixtures.stopped().section("ui"))
    }

    @Test fun `a UI event list that hit its limit says so`() {
        val section = requireNotNull(full.copy(uiEventsTruncated = true).section("ui"))
        assertTrue(section.summary.endsWith("stopped at the limit of 2048"))
    }

    @Test fun `logcat shows counts and busy tags but never the log text`() {
        val section = requireNotNull(full.section("logcat"))
        assertEquals("3 lines", section.summary)
        assertTrue(section.lines.contains("errors · 1"))
        assertTrue(section.lines.contains("warnings · 1"))
        assertTrue(section.lines.contains("Busiest tags: Net 2 · UI 1"))
        assertTrue(section.lines.none { it.contains("secret-token-123") || it.contains("slow") || it.contains("hello") })
        assertNull(RecordFixtures.stopped().section("logcat"))
    }

    // ---- Timeline -------------------------------------------------------------------------------------------------------------

    @Test fun `timeline highlights are in time order and name bookmarks, process changes and trace failures`() {
        val section = requireNotNull(full.section("timeline"))
        assertTrue(section.lines.contains("1.5 s · Bookmark: tapped login"))
        assertTrue(section.lines.contains("2.0 s · New process IDs: 101"))
        assertTrue(section.lines.contains("3.0 s · Process IDs no longer seen: 100"))
        // The failing trace event is placed on the session clock: 100 ms into the report plus its 100 ms start offset.
        assertTrue(section.lines.contains("200 ms · Trace failure: java kotlin, site 1"))
        assertEquals(listOf("200 ms", "1.5 s", "2.0 s", "3.0 s"), section.lines.map { it.substringBefore(" · ") })
        assertTrue(section.summary.contains("timed entries"))
    }

    @Test fun `with nothing to highlight the block says so rather than staying empty`() {
        val quiet = RecordFixtures.stopped().copy(samples = listOf(RecordFixtures.sample(1000, 100)))
        assertEquals(
            listOf("Nothing stands out: no bookmarks, process changes or reported failures."),
            quiet.lines("timeline"),
        )
    }

    @Test fun `trace events without a usable clock are counted, not placed`() {
        val unaligned = full.copy(traceReport = full.traceReport!!.copy(startedAtElapsedRealtimeMillis = null))
        assertTrue(requireNotNull(unaligned.section("timeline")).summary.contains("5 trace events could not be placed on this clock"))
    }

    // ---- Build ----------------------------------------------------------------------------------------------------------------

    @Test fun `the build block gives the digest, counts and the mapping's association`() {
        val section = requireNotNull(full.section("build"))
        assertEquals("1 DEX file · 1 native library · 2 names", section.summary)
        assertEquals("SHA-256 $hashA", section.lines[0])
        assertTrue(section.lines.contains("Mapping: 1 name candidate"))
        assertTrue(section.lines.any { it.startsWith("The package matches the recording") })
    }

    @Test fun `a baseline without a fingerprint says how to enable comparison and the manifest checks`() {
        val old = RecordFixtures.stopped().copy(staticArtifact = RecordFixtures.artifact(fingerprint = null))
        assertTrue(old.lines("build").any { it.startsWith("Add the build APK again to enable comparison") })
        assertEquals("Not read for this build.", old.section("manifest")!!.summary)
    }

    @Test fun `an incomplete inventory says how many entries were skipped`() {
        val truncated = RecordFixtures.stopped().copy(
            staticArtifact = RecordFixtures.artifact(truncated = true).copy(skippedEntries = listOf("a", "b")),
        )
        assertTrue(truncated.lines("build").contains("Inventory incomplete: 2 entries skipped."))
    }

    @Test fun `manifest lines are plain and include the signature check`() {
        val lines = full.lines("manifest")
        assertEquals("Targets SDK 34 · debuggable: no · shell-profileable: no", lines[0])
        assertEquals("Backup allowed: yes · cleartext traffic flag: no", lines[1])
        assertEquals("Exported: 2 activities · 1 services · 0 receivers · 1 providers", lines[2])
        assertEquals("Requested permissions: 2", lines[3])
        assertTrue(lines.contains("  android.permission.CAMERA"))
        assertTrue(lines.contains("Signer SHA-256 $hashC"))
        // The verified signer is the same one: it is not listed twice.
        assertTrue(lines.none { it.startsWith("Verified signer") })
        assertTrue(lines.contains("Build APK signature check (Android API 34): verified · schemes V2, V3 · 0 verifier errors"))
        assertTrue(lines.contains("A check is not a trust or install decision."))
    }

    @Test fun `unknown manifest values are shown as unknown, not as empty`() {
        val unknown = RecordFixtures.stopped().copy(
            staticArtifact = RecordFixtures.artifact(fingerprint = RecordFixtures.fingerprint(
                security = RecordFixtures.security(permissions = null, signers = null, verification = null),
            )),
        )
        val lines = unknown.lines("manifest")
        assertTrue(lines.contains("Requested permissions: unknown"))
        assertTrue(lines.contains("Signer fingerprints unavailable."))
        assertTrue(lines.contains("Build APK signature check not recorded. Add the APK again."))
    }

    @Test fun `a failed signature check is reported as not verified`() {
        val failed = RecordFixtures.stopped().copy(
            staticArtifact = RecordFixtures.artifact(fingerprint = RecordFixtures.fingerprint(
                security = RecordFixtures.security(verification = ApkSignatureVerification(30, ApkSignatureStatus.NOT_VERIFIED, errorCount = 2)),
            )),
        )
        assertTrue(failed.lines("manifest").contains("Build APK signature check (Android API 30): not verified · 2 verifier errors"))
    }

    @Test fun `the comparison lists manifest differences, permission changes and entry counts`() {
        val section = requireNotNull(full.section("comparison"))
        assertEquals("The archives differ: 2 of 3 tracked entries changed.", section.summary)
        assertTrue(section.lines.contains("Comparison APK SHA-256 $hashB"))
        assertTrue(section.lines.contains("Target SDK: 34 → 35"))
        assertTrue(section.lines.contains("Signer fingerprints match."))
        assertTrue(section.lines.contains("Requested permissions: 1 added · 1 removed"))
        assertTrue(section.lines.contains("  added android.permission.RECORD_AUDIO"))
        assertTrue(section.lines.contains("  removed android.permission.CAMERA"))
        assertTrue(section.lines.contains("Entries: 1 added · 0 removed · 1 changed · 0 unknown"))
    }

    @Test fun `first differences name each changed file`() {
        val section = requireNotNull(full.section("comparison-entries"))
        assertEquals("2 entries differ or could not be compared", section.summary)
        assertEquals("1 entry differs or could not be compared", requireNotNull(full.copy(comparisonCandidate = RecordFixtures.fingerprint(sha = hashB, entries = listOf(BuildEntryFingerprint("AndroidManifest.xml", hashA), BuildEntryFingerprint("classes.dex", hashB)))).section("comparison-entries")).summary)
        assertEquals(listOf("Changed · classes.dex", "Added · classes2.dex"), section.lines)
    }

    @Test fun `identical builds say so and have no differences block`() {
        val same = full.copy(comparisonCandidate = RecordFixtures.fingerprint())
        assertEquals("The two archives are identical.", same.section("comparison")!!.summary)
        assertNull(same.section("comparison-entries"))
    }

    @Test fun `names in the build are a filterable list with the mapping's original names`() {
        val section = requireNotNull(full.section("symbols"))
        assertEquals("2 names found. A name in the build is not proof that it is called.", section.summary)
        val list = section.list!!
        assertEquals("Filter static symbols", list.label)
        assertEquals("Java method · a.b.c · classes.dex · mapping: com.example.Real.method", list.rows[0].text)
        assertEquals("Native function · native_fn · ${RecordFixtures.libArm}", list.rows[1].text)
        // The old filter matched the name or its container.
        assertEquals("a.b.c classes.dex", list.rows[0].haystack)
    }

    @Test fun `an ambiguous mapping lists the first and counts the rest`() {
        val ambiguous = full.copy(staticMapping = RecordFixtures.mapping("a.b.c" to "x.One", "a.b.c" to "y.Two", "a.b.c" to "z.Three"))
        assertEquals("Java method · a.b.c · classes.dex · mapping: x.One and 2 more candidates", ambiguous.section("symbols")!!.list!!.rows[0].text)
    }

    @Test fun `native lookup lists libraries and resolves the supplied locations, and carries the ranges for the interactive lookup`() {
        val section = requireNotNull(full.section("native"))
        val lines = section.lines
        assertEquals("Addresses are ELF virtual addresses in the build, not live process addresses.", lines[0])
        assertEquals("${RecordFixtures.libArm} · 1 function with an address", lines[1])
        assertTrue(lines.contains("${RecordFixtures.libArm} + 0x1004 · single retained candidate · native_fn + 0x4"))
        val lookup = section.lookup!!
        assertEquals(listOf(RecordFixtures.libArm), lookup.libraries)
        assertEquals(listOf(NativeRangeUi(RecordFixtures.libArm, "native_fn", 0x1000, 16)), lookup.ranges)
        assertFalse(lookup.inventoryIncomplete)
        assertNull(RecordFixtures.stopped().section("native"))
    }

    @Test fun `the installed APK set lists each APK with its role`() {
        val set = com.azzahid.jezail.core.data.models.StaticArtifactSet(
            listOf(com.azzahid.jezail.core.data.models.StaticArtifactEntry("base.apk", com.azzahid.jezail.core.data.models.ArtifactRole.BASE, RecordFixtures.artifact())),
            hashC,
        )
        val section = requireNotNull(RecordFixtures.stopped().copy(staticArtifactSet = set).section("apkset"))
        assertEquals("1 APK · identity not verified", section.summary)
        assertEquals("Set SHA-256 $hashC", section.lines[0])
        assertEquals("base base.apk · 1 DEX file · 1 native library · 2 names", section.lines[1])
    }

    // ---- CPU profile ----------------------------------------------------------------------------------------------------------

    @Test fun `the profile block says what its numbers are and checks the claimed build`() {
        val section = requireNotNull(full.section("profile"))
        assertEquals("2 distinct stacks · total event weight 100", section.summary)
        assertTrue(section.lines[0].startsWith("Simpleperf folded profile."))
        assertTrue(section.lines.contains("SHA-256 $hashB"))
        assertTrue(section.lines.contains("Claimed build: $hashA · agrees with baseline"))
        assertTrue(section.lines.last().startsWith("Weights are in the profiler's own units"))
        val perfetto = full.copy(foldedProfile = RecordFixtures.profile(DiagnosticProfileSource.PERFETTO_SAMPLE_COUNTS))
        assertEquals("2 distinct stacks · supplied sample count 100", perfetto.section("profile")!!.summary)
        assertTrue(perfetto.lines("profile").last().startsWith("Sample counts, not call counts"))
    }

    @Test fun `hot spots are a filterable list of inclusive and self weights with the mapping's names`() {
        val hot = requireNotNull(full.copy(staticMapping = RecordFixtures.mapping("leafA" to "com.x.Leaf")).section("profile-hotspots")).list!!
        assertEquals("Filter profile labels", hot.label)
        val rows = hot.rows.map { it.text }
        assertEquals("main · inclusive 100 · self 0", rows[0])
        // Equal inclusive weight: the one with more self weight first.
        assertEquals("leafA · inclusive 70 · self 70 · mapping: com.x.Leaf", rows[1])
        assertEquals("work · inclusive 70 · self 0", rows[2])
        assertTrue(rows.contains("idle · inclusive 30 · self 30"))
        assertEquals(12, hot.shown)
    }

    @Test fun `the heaviest stacks are a filterable list, root to last frame, heaviest first, four at a time`() {
        val list = requireNotNull(full.section("profile-stacks")).list!!
        assertEquals(listOf("70 · main → work → leafA", "30 · main → idle"), list.rows.map { it.text })
        assertEquals("main work leafA", list.rows[0].haystack)
        assertEquals(4, list.shown)
        // The old screen showed the whole chain; so does this one.
        val deep = full.copy(foldedProfile = DiagnosticFoldedProfile(
            hashB, listOf(DiagnosticFoldedStack((1..9).map { "f$it" }, 5)), 5, DiagnosticProfileSource.SIMPLEPERF_FOLDED,
        ))
        assertEquals("5 · f1 → f2 → f3 → f4 → f5 → f6 → f7 → f8 → f9", deep.section("profile-stacks")!!.list!!.rows.single().text)
    }

    @Test fun `the flame outline gives each frame's share of the total`() {
        val lines = full.lines("profile-flame")
        assertEquals("all · 100 (100.0%)", lines[0])
        assertTrue(lines.contains("  main · 100 (100.0%)"))
    }

    // ---- App trace ------------------------------------------------------------------------------------------------------------

    @Test fun `the trace block counts events by kind and reports the analysis and the fingerprint claim`() {
        val section = requireNotNull(full.section("trace"))
        assertEquals("5 events, supplied by the app and not verified", section.summary)
        assertTrue(section.lines.contains("java kotlin · 2 events"))
        assertTrue(section.lines.contains("network · 1 event"))
        assertTrue(section.lines.any { it.startsWith("Analysis: 4 sites · 1 reported call link") })
        assertTrue(section.lines.any { it.contains("the app's clock claim is consistent with this recording") })
        assertTrue(section.lines.contains("APK fingerprint the app reported: $hashA · matches the build APK"))
        val other = full.copy(traceReport = full.traceReport!!.copy(artifactSha256 = hashB))
        assertTrue(other.lines("trace").any { it.endsWith("differs from the build APK, so native names are not resolved") })
    }

    @Test fun `without a clock claim the trace block says UI correlation is unavailable`() {
        val noClock = full.copy(traceReport = full.traceReport!!.copy(startedAtElapsedRealtimeMillis = null))
        assertTrue(noClock.lines("trace").any { it.startsWith("UI correlation unavailable") })
    }

    @Test fun `trace sites are a filterable list with role, failures, timing and what the build and mapping know of the name`() {
        val list = requireNotNull(full.section("trace-sites")).list!!
        assertEquals("Filter sites, symbols or candidate roles", list.label)
        val row = list.rows.first { it.text.startsWith("java kotlin · site 1") }
        val first = row.text
        assertTrue(first, first.contains("· a.b.c —"))
        assertTrue(first, first.contains("network caller candidate"))
        assertTrue(first, first.contains("2 events"))
        assertTrue(first, first.contains("1 failed"))
        assertTrue(first, first.contains("median 20 µs over 2"))
        assertTrue(first, first.contains("name found in the build 1x"))
        assertTrue(first, first.contains("mapping: com.example.Real.method"))
        // The filter matches the category, the site, the supplied symbol and the role, as before.
        for (word in listOf("JAVA_KOTLIN", "a.b.c", "network caller candidate", "1")) assertTrue(word, row.haystack.contains(word))
        assertEquals(12, list.shown)
    }

    @Test fun `related events are listed one group per row, with their categories, count and span`() {
        val events = full.traceReport!!.events.toMutableList()
        events[0] = events[0].copy(correlationId = 7)
        events[2] = events[2].copy(correlationId = 7)
        // correlationId needs schema v5 (DiagnosticTraceReader.validateRelationships), the fixture's trace report is v4.
        val withGroup = full.copy(traceReport = full.traceReport!!.copy(schemaVersion = 5, events = events))
        val section = requireNotNull(withGroup.section("trace-correlations"))
        assertEquals("1 group the app marked as related. Asserted by the app, not verified.", section.summary)
        val row = section.list!!.rows.single()
        assertTrue(row.text, row.text.startsWith("group 7 — 2 events · java kotlin"))
        assertTrue(row.text, row.text.contains("span"))
        assertTrue(row.haystack.contains("JAVA_KOTLIN") && row.haystack.contains("7"))
    }

    @Test fun `no correlation groups means no related-events section`() {
        assertEquals(null, full.section("trace-correlations"))
    }

    @Test fun `the stack finder lists events and carries each one's raw frames, resolved against the build`() {
        val section = requireNotNull(full.section("trace-stacks"))
        assertEquals("1 event carries stack traces. Choose one to see its frames.", section.summary)
        val list = section.list!!
        assertEquals("Find stack by event, site or frame", list.label)
        val row = list.rows.single()
        assertEquals("#4 · call stack · site 3 · 400 ms · outcome unknown", row.text)
        assertEquals(
            listOf(
                "Profiler sample · 2 retained frames · innermost first",
                "#0 native · ${RecordFixtures.libArm} + ELF VA 0x1004",
                "  single retained candidate · 1 retained candidate",
                "  native_fn + 0x4",
                "#1 a.b.c:12",
                "Stack truncated · remaining frames unknown",
            ),
            row.detail,
        )
        // Found by event number, site, category, frame symbol, library, address and resolved name, like the old finder.
        for (word in listOf("#4", "site 3", "CALL_STACK", "a.b.c", "libsample.so", "0x1004", "native_fn")) assertTrue(word, row.haystack.contains(word))
        assertTrue(section.lines.any { it.startsWith("Native and Flutter AOT locations") })
        assertNull(RecordFixtures.withTrace().section("trace-stacks"))
    }

    @Test fun `latest trace events are newest first`() {
        val lines = full.lines("trace-recent")
        assertEquals("400 ms · call stack · site 3", lines[0])
        assertEquals("300 ms · file · site 9", lines[1])
        assertEquals("0 ms · java kotlin · site 1 · took 20 µs", lines.last())
        assertEquals(5, lines.size)
    }

    // ---- Scenario -------------------------------------------------------------------------------------------------------------

    @Test fun `a scenario is evaluated and each expectation shows its actual value`() {
        val section = requireNotNull(full.section("scenario"))
        assertEquals("login-smoke: 2 of 3 expectations passed", section.summary)
        assertEquals(
            listOf(
                "Passed · samples at least 2 · actual 3",
                "Failed · trace failures at most 0 · actual 1",
                "Passed · App trace is imported · actual IMPORTED",
            ),
            section.lines,
        )
        val passing = full.copy(scenario = RecordFixtures.scenario(ScenarioAssertion("samples", min = 1)))
        assertEquals("login-smoke: 1 of 1 expectation passed", passing.section("scenario")!!.summary)
        assertNull(RecordFixtures.stopped().section("scenario"))
    }

    // ---- Robustness -----------------------------------------------------------------------------------------------------------

    @Test fun `a stored value that no longer validates costs only its own block`() {
        // A profile whose digest is not a digest: hot spots and the flame outline cannot be built, nothing else is affected.
        val broken = full.copy(foldedProfile = RecordFixtures.profile().copy(sha256 = "not a digest"))
        val all = sections(broken)
        val hot = all.first { it.id == "profile-hotspots" }
        assertEquals("This part could not be summarised.", hot.summary)
        assertFalse(hot.lines.isEmpty())
        assertEquals("This part could not be summarised.", all.first { it.id == "profile-flame" }.summary)
        assertTrue(all.any { it.id == "coverage" })
        assertTrue(all.any { it.id == "build" })
        assertTrue(all.any { it.id == "trace" })
    }

    @Test fun `a trace whose links do not validate still gets its counts and no analysis`() {
        val broken = full.copy(traceReport = full.traceReport!!.copy(
            events = listOf(DiagnosticTraceEvent(TraceCategory.NETWORK, 1, 0, parentEventIndex = 7)),
        ))
        val lines = broken.lines("trace")
        assertTrue(lines.contains("Analysis unavailable: the trace's links between events did not validate."))
        assertTrue(lines.contains("network · 1 event"))
    }

    private fun assertNull(message: String, value: Any?) = org.junit.Assert.assertNull(message, value)
    private fun assertNull(value: Any?) = org.junit.Assert.assertNull(value)
}
