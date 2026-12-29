package com.azzahid.jezail

import com.azzahid.jezail.RecordFixtures.PACKAGE
import com.azzahid.jezail.RecordFixtures.app
import com.azzahid.jezail.core.data.ArchiveEntry
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.DiagnosticBuildKind
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.services.ImportFailure
import com.azzahid.jezail.core.services.ImportKind
import com.azzahid.jezail.ui.app.RecordInputs
import com.azzahid.jezail.ui.app.RecordUiMapper
import com.azzahid.jezail.ui.model.BuildKindUi
import com.azzahid.jezail.ui.model.EvidenceSectionUi
import com.azzahid.jezail.ui.model.ImportStatus
import com.azzahid.jezail.ui.model.RecordPhase
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Record screen's state from the recorder's: every phase, the app choice and the two opt-ins, the import rows, and history. */
class RecordUiMapperTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val quiet = RecordInputs(restoring = false)
    private val apps = listOf(
        app("example.app", "Example", DiagnosticBuildKind.DEBUGGABLE, running = true),
        app("release.app", "Release App", DiagnosticBuildKind.ORDINARY_RELEASE),
        app("prof.app", "Profile App", DiagnosticBuildKind.PROFILEABLE_RELEASE),
        app("old.app", "Old Android", DiagnosticBuildKind.PROFILEABILITY_UNKNOWN),
        app("broken.app", "Broken", null),
    )

    private fun map(i: RecordInputs, evidence: List<EvidenceSectionUi> = emptyList()) = RecordUiMapper.map(i, evidence, utc)

    // ---- Phases ---------------------------------------------------------------------------------------------------------------

    @Test fun `each recorder state maps to one phase`() {
        val stopped = RecordFixtures.stopped()
        val cases = listOf(
            RecordPhase.Restoring to RecordInputs(restoring = true),
            RecordPhase.RestoreFailed to quiet.copy(restoreFailed = true),
            RecordPhase.Idle to quiet,
            RecordPhase.Starting to quiet.copy(starting = true, serviceActive = true),
            RecordPhase.Recording to quiet.copy(session = RecordFixtures.active(), serviceActive = true),
            RecordPhase.Stopped to quiet.copy(session = stopped),
            RecordPhase.Exporting to quiet.copy(session = stopped, exporting = true),
            RecordPhase.Exported to quiet.copy(session = stopped, exported = true),
        )
        for ((phase, inputs) in cases) assertEquals(phase.name, phase, RecordUiMapper.phase(inputs))
    }

    @Test fun `restoring and a failed restore come before whatever session is held`() {
        val held = quiet.copy(session = RecordFixtures.stopped(), exported = true)
        assertEquals(RecordPhase.Restoring, RecordUiMapper.phase(held.copy(restoring = true)))
        assertEquals(RecordPhase.RestoreFailed, RecordUiMapper.phase(held.copy(restoreFailed = true)))
    }

    @Test fun `starting shows as starting even while the previous exported session is still held`() {
        val held = quiet.copy(session = RecordFixtures.stopped(), exported = true)
        assertEquals(RecordPhase.Starting, RecordUiMapper.phase(held.copy(starting = true)))
    }

    @Test fun `an exported recording the user cleared goes back to idle, and only that one`() {
        val stopped = RecordFixtures.stopped()
        val key = RecordUiMapper.sessionKey(stopped)
        val exported = quiet.copy(session = stopped, exported = true)
        assertEquals(RecordPhase.Idle, RecordUiMapper.phase(exported.copy(dismissedKey = key)))
        assertEquals(RecordPhase.Exported, RecordUiMapper.phase(exported.copy(dismissedKey = "someone-else")))
        // A recording that was never exported is not cleared by a stale key: it can only be discarded.
        assertEquals(RecordPhase.Stopped, RecordUiMapper.phase(quiet.copy(session = stopped, dismissedKey = key)))
        val state = map(exported.copy(dismissedKey = key))
        assertTrue(state.sources.isEmpty())
        assertNull(state.exportedName)
    }

    @Test fun `a session recorded before ids existed still has a key`() {
        val old = RecordFixtures.stopped().copy(sessionId = null, startedAtEpochMillis = 42)
        assertEquals("started-42", RecordUiMapper.sessionKey(old))
    }

    // ---- Apps and selection ---------------------------------------------------------------------------------------------------

    @Test fun `build kinds are named in plain language, and an unreadable build is unknown`() {
        val rows = map(quiet.copy(apps = apps)).apps.associateBy { it.packageName }
        assertEquals(BuildKindUi.Debuggable, rows.getValue("example.app").buildKind)
        assertEquals(BuildKindUi.Ordinary, rows.getValue("release.app").buildKind)
        assertEquals(BuildKindUi.Profileable, rows.getValue("prof.app").buildKind)
        assertEquals(BuildKindUi.Ordinary, rows.getValue("old.app").buildKind)
        assertEquals(BuildKindUi.Unknown, rows.getValue("broken.app").buildKind)
        assertTrue(rows.getValue("example.app").running)
        assertFalse(rows.getValue("release.app").running)
        assertEquals("Example", rows.getValue("example.app").label)
    }

    @Test fun `the chosen app is shown only when it is in the list`() {
        assertEquals("release.app", map(quiet.copy(apps = apps, selectedPackage = "release.app")).selectedPackage)
        assertNull(map(quiet.copy(apps = apps, selectedPackage = "gone.app")).selectedPackage)
        assertNull(map(quiet.copy(apps = apps)).selectedPackage)
        // The list is still loading: the choice is kept by the caller and applies once the app appears.
        assertNull(map(quiet.copy(apps = emptyList(), appsLoading = true, selectedPackage = "release.app")).selectedPackage)
        assertTrue(map(quiet.copy(appsLoading = true)).appsLoading)
    }

    // ---- Options --------------------------------------------------------------------------------------------------------------

    @Test fun `UI events show as on only for a debuggable app, and choosing another app does not forget the choice`() {
        val chosen = quiet.copy(apps = apps, captureUi = true, captureLogcat = true, accessibilityConnected = true, rootGranted = true)
        val debuggable = map(chosen.copy(selectedPackage = "example.app")).options
        assertTrue(debuggable.uiEvents)
        assertTrue(debuggable.selectedIsDebuggable)
        val release = map(chosen.copy(selectedPackage = "release.app")).options
        assertFalse(release.uiEvents)
        assertFalse(release.selectedIsDebuggable)
        // The same inputs with the debuggable app chosen again: the opt-in was never lost.
        assertTrue(map(chosen.copy(selectedPackage = "example.app")).options.uiEvents)
    }

    @Test fun `losing the accessibility service or root switches the option off on screen without forgetting it`() {
        val chosen = quiet.copy(apps = apps, selectedPackage = "example.app", captureUi = true, captureLogcat = true)
        val lost = map(chosen.copy(accessibilityConnected = false, rootGranted = false)).options
        assertFalse(lost.uiEvents)
        assertFalse(lost.logcat)
        val back = map(chosen.copy(accessibilityConnected = true, rootGranted = true)).options
        assertTrue(back.uiEvents)
        assertTrue(back.logcat)
    }

    @Test fun `every installed app is listed, with no cap`() {
        val many = (1..790).map { app("pkg.n$it", "App $it") }
        val state = map(quiet.copy(apps = many))
        assertEquals(790, state.apps.size)
        assertEquals("pkg.n790", state.apps.last().packageName)
    }

    @Test fun `logcat does not depend on which app is chosen`() {
        val chosen = quiet.copy(apps = apps, captureLogcat = true, rootGranted = true)
        for (pkg in listOf("example.app", "release.app", "prof.app", "broken.app", null)) {
            assertTrue(pkg.toString(), map(chosen.copy(selectedPackage = pkg)).options.logcat)
        }
        assertFalse(map(chosen.copy(captureLogcat = false, selectedPackage = "example.app")).options.logcat)
    }

    @Test fun `UI events are off when nothing is chosen, and the screen is told about accessibility and root`() {
        val none = map(quiet.copy(apps = apps, captureUi = true, accessibilityConnected = false, rootGranted = false)).options
        assertFalse(none.uiEvents)
        assertFalse(none.accessibilityConnected)
        assertFalse(none.rootGranted)
        val ready = map(quiet.copy(apps = apps, selectedPackage = "example.app", captureUi = true, accessibilityConnected = true, rootGranted = true)).options
        assertTrue(ready.accessibilityConnected)
        assertTrue(ready.rootGranted)
    }

    // ---- The live recording ---------------------------------------------------------------------------------------------------

    @Test fun `a running recording shows its counts, processes and bookmarks`() {
        val bookmarks = listOf(DiagnosticBookmark(1500, "login"), DiagnosticBookmark(65_000, "checkout"))
        val state = map(quiet.copy(apps = apps, session = RecordFixtures.active(samples = 5, bookmarks = bookmarks), serviceActive = true))
        val rec = requireNotNull(state.recording)
        assertEquals("Example", rec.label)
        assertEquals(PACKAGE, rec.packageName)
        assertEquals(5, rec.samples)
        assertEquals(DiagnosticSession.MAX_SAMPLES, rec.maxSamples)
        assertEquals(DiagnosticBookmark.MAX_BOOKMARKS, rec.bookmarkLimit)
        assertEquals(listOf("1.5 s · login", "1 min 05 s · checkout"), rec.bookmarks)
        assertEquals(1, rec.processes.size)
        assertEquals("PID 100 · example.app · 100100 KiB virtual · 12 threads · CPU 0:01.50", rec.processes.single())
        // Nothing but the live card is built while recording.
        assertTrue(state.sources.isEmpty())
        assertTrue(state.evidence.isEmpty())
    }

    @Test fun `a recording of an app that is not in the list is named by its package`() {
        val rec = requireNotNull(map(quiet.copy(session = RecordFixtures.active())).recording)
        assertEquals(PACKAGE, rec.label)
    }

    @Test fun `many processes are cut to eight lines that say how many more were seen`() {
        val session = RecordFixtures.active(1).copy(samples = listOf(RecordFixtures.sample(1000, *IntArray(20) { 100 + it })))
        val rec = requireNotNull(map(quiet.copy(session = session)).recording)
        assertEquals(8, rec.processes.size)
        assertEquals("and 13 more seen. The export keeps up to 64 per sample.", rec.processes.last())
        assertEquals("PID 100 · example.app · 100100 KiB virtual · 12 threads · CPU 0:01.50", rec.processes.first())
    }

    @Test fun `a recording with no snapshot yet has no process lines`() {
        val session = RecordFixtures.active(0)
        assertTrue(requireNotNull(map(quiet.copy(session = session)).recording).processes.isEmpty())
    }

    @Test fun `only a running recording has a live card`() {
        assertNull(map(quiet).recording)
        assertNull(map(quiet.copy(session = RecordFixtures.stopped())).recording)
    }

    // ---- Import rows ----------------------------------------------------------------------------------------------------------

    private val reviewing = quiet.copy(session = RecordFixtures.stopped(), rootGranted = true)

    private fun rows(i: RecordInputs) = map(i).sources.associateBy { it.id }

    @Test fun `ten sources in two groups appear once a recording is stopped`() {
        val sources = map(reviewing).sources
        assertEquals(
            listOf("BUILD_APK", "MAPPING", "COMPARISON_APK", "INSTALLED_APK_SET", "CPU_PROFILE", "TRACE", "SCENARIO", "ALLOCATION_EVIDENCE", "CONTENTION_EVIDENCE", "ANR_EVIDENCE"),
            sources.map { it.id },
        )
        assertEquals(listOf("Build", "Build", "Build", "Build", "Runtime", "Runtime", "Runtime", "Runtime", "Runtime", "Runtime"), sources.map { it.group })
        assertTrue(sources.all { it.title.isNotBlank() && it.hint.isNotBlank() })
        assertEquals(ImportKind.entries.map { it.name }.toSet(), sources.map { it.id }.toSet())
        // Not while recording or idle.
        assertTrue(map(quiet.copy(session = RecordFixtures.active())).sources.isEmpty())
        assertTrue(map(quiet).sources.isEmpty())
    }

    @Test fun `sources are shown in all three review phases`() {
        val stopped = RecordFixtures.stopped()
        for (i in listOf(quiet.copy(session = stopped), quiet.copy(session = stopped, exporting = true), quiet.copy(session = stopped, exported = true))) {
            assertEquals(10, map(i).sources.size)
        }
    }

    @Test fun `nothing attached means every source is empty, and only the ones with a missing prerequisite say why`() {
        val r = rows(reviewing)
        assertEquals(ImportStatus.Empty, r.getValue("BUILD_APK").status)
        assertNull(r.getValue("BUILD_APK").blockedReason)
        assertEquals("Add the build APK first. The mapping is read against it.", r.getValue("MAPPING").blockedReason)
        assertEquals("Add the build APK first. The comparison APK is compared with it.", r.getValue("COMPARISON_APK").blockedReason)
        assertNull(r.getValue("INSTALLED_APK_SET").blockedReason)
        assertNull(r.getValue("CPU_PROFILE").blockedReason)
        assertNull(r.getValue("TRACE").blockedReason)
        assertNull(r.getValue("SCENARIO").blockedReason)
        assertTrue(r.values.all { it.status == ImportStatus.Empty })
    }

    @Test fun `the installed APK set needs root`() {
        val reason = rows(reviewing.copy(rootGranted = false)).getValue("INSTALLED_APK_SET").blockedReason
        assertEquals("Needs root to copy the installed APKs. Grant root, then try again.", reason)
    }

    @Test fun `a baseline unlocks the mapping and, with a build fingerprint, the comparison`() {
        val withBaseline = reviewing.copy(session = RecordFixtures.stopped().copy(staticArtifact = RecordFixtures.artifact()))
        val r = rows(withBaseline)
        assertNull(r.getValue("MAPPING").blockedReason)
        assertNull(r.getValue("COMPARISON_APK").blockedReason)
        val loaded = r.getValue("BUILD_APK").status as ImportStatus.Loaded
        assertEquals("1 DEX file · 1 native library · 2 names · SHA-256 aaaaaaaaaaaa", loaded.summary)
        // A baseline imported before fingerprints existed cannot be compared.
        val old = reviewing.copy(session = RecordFixtures.stopped().copy(staticArtifact = RecordFixtures.artifact(fingerprint = null)))
        assertEquals(
            "Add the build APK again. The one in this recording has no build fingerprint to compare with.",
            rows(old).getValue("COMPARISON_APK").blockedReason,
        )
    }

    @Test fun `loaded sources summarise what was attached`() {
        val session = RecordFixtures.stopped().copy(
            staticArtifact = RecordFixtures.artifact(),
            staticMapping = RecordFixtures.mapping("a" to "com.x.A", "b" to "com.x.B"),
            comparisonCandidate = RecordFixtures.fingerprint(sha = RecordFixtures.hashB, entries = listOf(
                com.azzahid.jezail.core.data.models.BuildEntryFingerprint("AndroidManifest.xml", RecordFixtures.hashA),
                com.azzahid.jezail.core.data.models.BuildEntryFingerprint("classes.dex", RecordFixtures.hashB),
            )),
            foldedProfile = RecordFixtures.profile(),
            traceReport = RecordFixtures.traceReport(),
            scenario = RecordFixtures.scenario(
                com.azzahid.jezail.core.data.models.ScenarioAssertion("samples", min = 1),
            ),
        )
        val r = rows(reviewing.copy(session = session))
        assertEquals("2 name candidates", (r.getValue("MAPPING").status as ImportStatus.Loaded).summary)
        assertEquals("SHA-256 bbbbbbbbbbbb · 1 entry differs", (r.getValue("COMPARISON_APK").status as ImportStatus.Loaded).summary)
        assertEquals("2 stacks · 100 weight", (r.getValue("CPU_PROFILE").status as ImportStatus.Loaded).summary)
        assertEquals("4 events · cannot be replaced", (r.getValue("TRACE").status as ImportStatus.Loaded).summary)
        assertEquals("Scenario login-smoke · 1 expectation", (r.getValue("SCENARIO").status as ImportStatus.Loaded).summary)
        // A trace cannot be replaced: the row says so and refuses, the others stay open for replacement.
        assertEquals("A trace cannot be replaced. Discard the recording to start over.", r.getValue("TRACE").blockedReason)
        assertNull(r.getValue("CPU_PROFILE").blockedReason)
    }

    @Test fun `the source being read shows as working and every other one waits`() {
        val busy = reviewing.copy(importing = true, importKind = ImportKind.CPU_PROFILE)
        val r = rows(busy)
        assertEquals(ImportStatus.Working, r.getValue("CPU_PROFILE").status)
        assertNull(r.getValue("CPU_PROFILE").blockedReason)
        assertEquals("Wait for the current import to finish.", r.getValue("TRACE").blockedReason)
        assertEquals("Wait for the current import to finish.", r.getValue("BUILD_APK").blockedReason)
    }

    @Test fun `an export in flight blocks every source`() {
        val r = rows(reviewing.copy(exporting = true))
        assertTrue(r.values.all { it.blockedReason == "Wait for the export to finish." })
    }

    @Test fun `a failed import names the source and the reader's reason, on that source only`() {
        val failed = reviewing.copy(importFailure = ImportFailure(ImportKind.TRACE, "Trace target differs from selected app"))
        val r = rows(failed)
        val status = r.getValue("TRACE").status as ImportStatus.Failed
        assertEquals("That trace is for a different app than the one recorded.", status.reason)
        assertEquals(ImportStatus.Empty, r.getValue("CPU_PROFILE").status)
        assertEquals(ImportStatus.Empty, r.getValue("BUILD_APK").status)
    }

    @Test fun `a reader's own wording is passed through, and silence gets what the source accepts`() {
        val own = rows(reviewing.copy(importFailure = ImportFailure(ImportKind.CPU_PROFILE, "Folded profile exceeds size limit")))
        assertEquals("Folded profile exceeds size limit.", (own.getValue("CPU_PROFILE").status as ImportStatus.Failed).reason)
        val bare = rows(reviewing.copy(importFailure = ImportFailure(ImportKind.CPU_PROFILE, "Failed requirement.")))
        assertTrue((bare.getValue("CPU_PROFILE").status as ImportStatus.Failed).reason.startsWith("That is not a Simpleperf folded or Perfetto CSV profile"))
        val none = rows(reviewing.copy(importFailure = ImportFailure(ImportKind.SCENARIO, null)))
        assertEquals("That is not a rifling-scenario-1 JSON document (up to 64 KiB).", (none.getValue("SCENARIO").status as ImportStatus.Failed).reason)
    }

    @Test fun `a failed replacement says the earlier evidence is kept`() {
        val session = RecordFixtures.stopped().copy(foldedProfile = RecordFixtures.profile())
        val r = rows(reviewing.copy(session = session, importFailure = ImportFailure(ImportKind.CPU_PROFILE, "Empty profile")))
        val reason = (r.getValue("CPU_PROFILE").status as ImportStatus.Failed).reason
        assertEquals("Empty profile. The earlier one is kept: 2 stacks · 100 weight.", reason)
    }

    @Test fun `a failure is not shown while another import is running`() {
        val r = rows(reviewing.copy(importFailure = ImportFailure(ImportKind.TRACE, "x"), importing = true, importKind = ImportKind.MAPPING))
        assertEquals(ImportStatus.Empty, r.getValue("TRACE").status)
        assertEquals(ImportStatus.Working, r.getValue("MAPPING").status)
    }

    // ---- Evidence, export name, history ---------------------------------------------------------------------------------------

    @Test fun `evidence is passed through only when there is something to review`() {
        val sections = listOf(EvidenceSectionUi("a", "A", "s", listOf("l")))
        assertEquals(sections, map(reviewing, sections).evidence)
        assertTrue(map(quiet, sections).evidence.isEmpty())
        assertTrue(map(quiet.copy(session = RecordFixtures.active()), sections).evidence.isEmpty())
    }

    @Test fun `the exported name is the saved file's, or the default one`() {
        val exported = quiet.copy(session = RecordFixtures.stopped().copy(startedAtEpochMillis = 1234), exported = true)
        assertEquals("diagnostic-1234.json", map(exported).exportedName)
        assertEquals("mine.json", map(exported.copy(exportedName = "mine.json")).exportedName)
        assertNull(map(exported.copy(exported = false)).exportedName)
    }

    @Test fun `history lists every archived session with its time, size and short digest`() {
        val entries = listOf(
            ArchiveEntry("id-2", "example.app", 0, 1_765_791_660_000L, 2_048, "f".repeat(64)),
            ArchiveEntry("id-1", "other.app", 0, 0, 500, "0123456789abcdef".repeat(4)),
            ArchiveEntry("id-0", "example.app", 0, 86_400_000L, 3 * 1024 * 1024 + 512 * 1024, "e".repeat(64)),
        )
        val history = map(quiet.copy(apps = apps, archived = entries)).history
        assertEquals(listOf("id-2", "id-1", "id-0"), history.map { it.id })
        assertEquals("Example", history[0].label)
        assertEquals("other.app", history[1].label)
        assertEquals("2025-12-15 09:41", history[0].whenText)
        assertEquals("2 KiB", history[0].sizeText)
        assertEquals("500 B", history[1].sizeText)
        assertEquals("3.5 MiB", history[2].sizeText)
        assertEquals("1970-01-01 00:00", history[1].whenText)
        assertEquals("ffffffffffff", history[0].shortHash)
        assertEquals("0123456789ab", history[1].shortHash)
        assertTrue(map(quiet).history.isEmpty())
    }

    @Test fun `history does not wait for a stopped session`() {
        val entries = listOf(ArchiveEntry("id", "example.app", 0, 0, 1, "a".repeat(64)))
        assertEquals(1, map(quiet.copy(archived = entries, session = RecordFixtures.active())).history.size)
    }

    @Test fun `history carries the package name and marks the chosen comparison baseline`() {
        val entries = listOf(
            ArchiveEntry("id-2", "example.app", 0, 0, 1, "a".repeat(64)),
            ArchiveEntry("id-1", "other.app", 0, 0, 1, "b".repeat(64)),
        )
        val none = map(quiet.copy(archived = entries)).history
        assertEquals(listOf(false, false), none.map { it.isBaseline })
        assertEquals(listOf("example.app", "other.app"), none.map { it.packageName })

        val chosen = map(quiet.copy(archived = entries, comparisonBaseline = "id-1")).history
        assertEquals(listOf(false, true), chosen.map { it.isBaseline })
    }
}
