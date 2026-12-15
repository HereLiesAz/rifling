package com.azzahid.jezail

import com.azzahid.jezail.RecordFixtures.hashA
import com.azzahid.jezail.RecordFixtures.hashB
import com.azzahid.jezail.core.data.models.BuildEntryFingerprint
import com.azzahid.jezail.core.data.models.DiagnosticBookmark
import com.azzahid.jezail.core.data.models.DiagnosticProcessChanges
import com.azzahid.jezail.core.data.models.DiagnosticUiEvent
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import com.azzahid.jezail.ui.app.RecordInputs
import com.azzahid.jezail.ui.app.RecordUiMapper
import com.azzahid.jezail.ui.app.record.EditPlan
import com.azzahid.jezail.ui.app.record.RecordEdits
import com.azzahid.jezail.ui.app.record.RecordEvidence
import com.azzahid.jezail.ui.model.CheckpointUi
import com.azzahid.jezail.ui.model.NativeLookup
import com.azzahid.jezail.ui.model.NativeLookupResult
import com.azzahid.jezail.ui.model.NativeLookupUi
import com.azzahid.jezail.ui.model.NativeRangeUi
import com.azzahid.jezail.ui.model.UiMessage
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The controls the redesign must not lose: build claim, clear comparison, the interactive filters and native lookup, the flame toggle. */
class RecordToolsTest {
    private val lib = "lib/arm64-v8a/libsample.so"
    private val other = "lib/x86_64/libsample.so"
    private val lookup = NativeLookupUi(
        listOf(lib, other),
        listOf(
            NativeRangeUi(lib, "zeta", 0x1000, 16),
            NativeRangeUi(lib, "alpha", 0x1000, 16),
            NativeRangeUi(lib, "marker", 0x2000, 0),
            NativeRangeUi(other, "elsewhere", 0x1000, 16),
        ),
        inventoryIncomplete = false,
    )

    // ---- Native lookup --------------------------------------------------------------------------------------------------------

    @Test fun `addresses parse as hex with or without a prefix, and nothing else`() {
        assertEquals(0x1f4L, NativeLookup.parseAddress("1f4"))
        assertEquals(0x1f4L, NativeLookup.parseAddress("  0x1F4 "))
        assertEquals(0x1f4L, NativeLookup.parseAddress("0X1f4"))
        assertNull(NativeLookup.parseAddress("0x"))
        assertNull(NativeLookup.parseAddress("12g"))
        assertNull(NativeLookup.parseAddress("-1"))
        assertNull(NativeLookup.parseAddress("ffffffffffffffffff"))
    }

    @Test fun `the lookup asks first for a library, then an address, and rejects a bad one`() {
        assertEquals(NativeLookupResult.ChooseLibrary, NativeLookup.resolve(lookup, "", "1000"))
        assertEquals(NativeLookupResult.ChooseLibrary, NativeLookup.resolve(lookup, "lib/other.so", "1000"))
        assertEquals(NativeLookupResult.EnterAddress, NativeLookup.resolve(lookup, lib, " "))
        assertEquals(NativeLookupResult.InvalidAddress, NativeLookup.resolve(lookup, lib, "zz"))
        assertEquals(listOf("Choose the exact ABI/library entry"), NativeLookup.describe(NativeLookupResult.ChooseLibrary))
        assertEquals(listOf("Invalid hexadecimal address"), NativeLookup.describe(NativeLookupResult.InvalidAddress))
    }

    @Test fun `ambiguous ranges are all listed with their offsets, sorted, never the nearest symbol`() {
        val found = NativeLookup.resolve(lookup, lib, "0x1004") as NativeLookupResult.Found
        assertEquals(2, found.total)
        assertEquals(listOf("alpha" to 4L, "zeta" to 4L), found.candidates.map { it.name to it.offset })
        assertEquals(
            listOf("2 retained candidate ranges · Ambiguous", "alpha + 0x4", "zeta + 0x4"),
            NativeLookup.describe(found),
        )
    }

    @Test fun `an address outside every range finds nothing, and the range ends are exclusive`() {
        assertEquals(listOf("No retained symbol covers this address"), NativeLookup.describe(NativeLookup.resolve(lookup, lib, "1010")))
        assertEquals(listOf("No retained symbol covers this address"), NativeLookup.describe(NativeLookup.resolve(lookup, lib, "0fff")))
        assertEquals(2, (NativeLookup.resolve(lookup, lib, "100f") as NativeLookupResult.Found).total)
    }

    @Test fun `a zero-size symbol matches only its exact start, and another library's ranges are not searched`() {
        assertEquals(1, (NativeLookup.resolve(lookup, lib, "2000") as NativeLookupResult.Found).total)
        assertEquals(0, (NativeLookup.resolve(lookup, lib, "2001") as NativeLookupResult.Found).total)
        val x86 = NativeLookup.resolve(lookup, other, "1000") as NativeLookupResult.Found
        assertEquals(listOf("elsewhere"), x86.candidates.map { it.name })
    }

    @Test fun `at most eight candidates are shown and the rest are counted, with a note when the inventory was cut`() {
        val many = NativeLookupUi(listOf(lib), (1..11).map { NativeRangeUi(lib, "f%02d".format(it), 0x1000, 16) }, inventoryIncomplete = true)
        val found = NativeLookup.resolve(many, lib, "1000") as NativeLookupResult.Found
        assertEquals(8, found.candidates.size)
        assertEquals(11, found.total)
        val lines = NativeLookup.describe(found)
        assertEquals("11 retained candidate ranges · Ambiguous", lines.first())
        assertTrue(lines.contains("3 more candidates in the export"))
        assertEquals("Inventory incomplete; additional candidates may exist", lines.last())
    }

    @Test fun `the lookup agrees with the recorder's own resolution of the same build`() {
        // Same inventory, two routes to the answer: StaticArtifactInventory.resolveNative and the ranges the screen is given.
        val symbols = listOf(
            com.azzahid.jezail.core.data.models.StaticSymbol(RecordFixtures.libArm, "beta", "ELF_DEFINED_FUNCTION", 0x1000, 16),
            com.azzahid.jezail.core.data.models.StaticSymbol(RecordFixtures.libArm, "alpha", "ELF_DEFINED_FUNCTION", 0x1000, 16),
            com.azzahid.jezail.core.data.models.StaticSymbol(RecordFixtures.libArm, "tiny", "ELF_DEFINED_FUNCTION", 0x3000, 0),
            com.azzahid.jezail.core.data.models.StaticSymbol("classes.dex", "a.b", "DEX_METHOD_REFERENCE"),
        )
        val artifact = RecordFixtures.artifact(symbols = symbols)
        val ui = requireNotNull(RecordFixtures.stopped().copy(staticArtifact = artifact).sectionOrNull("native")).lookup!!
        for (address in listOf(0x0fffL, 0x1000L, 0x1008L, 0x100fL, 0x1010L, 0x3000L, 0x3001L)) {
            val expected = artifact.resolveNative(RecordFixtures.libArm, address).map { it.name to address - requireNotNull(it.virtualAddress) }
            val found = NativeLookup.resolve(ui, RecordFixtures.libArm, address.toString(16)) as NativeLookupResult.Found
            assertEquals(address.toString(16), expected, found.candidates.map { it.name to it.offset })
        }
    }

    private fun com.azzahid.jezail.core.data.models.DiagnosticSession.sectionOrNull(id: String) =
        RecordEvidence.sections(this).firstOrNull { it.id == id }

    // ---- Claim, clear, flame --------------------------------------------------------------------------------------------------

    private val withProfile = RecordFixtures.stopped().copy(foldedProfile = RecordFixtures.profile())
    private val withComparison = RecordFixtures.stopped().copy(
        staticArtifact = RecordFixtures.artifact(),
        comparisonCandidate = RecordFixtures.fingerprint(sha = hashB, entries = listOf(BuildEntryFingerprint("classes.dex", hashB))),
    )

    @Test fun `the profile block carries the claim form with the claim held now`() {
        assertEquals("", withProfile.sectionOrNull("profile")!!.claim!!.current)
        val claimed = withProfile.copy(foldedProfile = RecordFixtures.profile(claimed = hashA))
        assertEquals(hashA, claimed.sectionOrNull("profile")!!.claim!!.current)
    }

    @Test fun `only the comparison block offers to clear, and only profile blocks take a claim`() {
        assertEquals("Clear comparison", withComparison.sectionOrNull("comparison")!!.clearLabel)
        for (s in RecordEvidence.sections(withComparison)) if (s.id != "comparison") assertNull(s.id, s.clearLabel)
        for (s in RecordEvidence.sections(withProfile)) if (s.id != "profile") assertNull(s.id, s.claim)
    }

    @Test fun `the flame outline is hidden behind a toggle and keeps the library's own larger cap`() {
        val flame = withProfile.sectionOrNull("profile-flame")!!
        assertEquals("Show flame-graph outline", flame.reveal!!.showLabel)
        assertEquals("Hide flame-graph outline", flame.reveal!!.hideLabel)
        assertEquals("all · 100 (100.0%)", flame.lines.first())
        val wide = withProfile.copy(foldedProfile = com.azzahid.jezail.core.data.models.DiagnosticFoldedProfile(
            hashB, (0 until 60).map { com.azzahid.jezail.core.data.models.DiagnosticFoldedStack(listOf("root", "f$it"), 10) }, 600,
            com.azzahid.jezail.core.data.models.DiagnosticProfileSource.SIMPLEPERF_FOLDED,
        ))
        // FlameGraphText limits children per frame to five, so the outline is short, but it is not cut by the twelve-line cap.
        assertTrue(wide.sectionOrNull("profile-flame")!!.lines.none { it.contains("more in the export") })
    }

    private fun plan(p: EditPlan) = p

    @Test fun `a build claim is refused with a reason unless it is a digest, blank, and the recording can still change`() {
        fun claim(text: String, session: com.azzahid.jezail.core.data.models.DiagnosticSession? = withProfile, exported: Boolean = false, exporting: Boolean = false, importing: Boolean = false) =
            RecordEdits.planClaim(text, session, exported, exporting, importing)
        assertEquals("Build claim saved. It is your claim; nothing verifies it.", (claim(hashA) as EditPlan.Apply).done)
        assertEquals("Build claim saved. It is your claim; nothing verifies it.", (claim("  " + hashA.uppercase() + " ") as EditPlan.Apply).done)
        assertEquals("Build claim cleared.", (claim("") as EditPlan.Apply).done)
        assertEquals("That is not a SHA-256 digest. It is 64 hexadecimal characters.", (claim("abc") as EditPlan.Refuse).notice.text)
        assertEquals("Add a CPU profile first.", (claim(hashA, RecordFixtures.stopped()) as EditPlan.Refuse).notice.text)
        assertEquals("Stop the recording first.", (claim(hashA, RecordFixtures.active()) as EditPlan.Refuse).notice.text)
        assertEquals("Stop the recording first.", (claim(hashA, null) as EditPlan.Refuse).notice.text)
        assertTrue((claim(hashA, exported = true) as EditPlan.Refuse).notice.text.startsWith("This recording was exported"))
        assertEquals("Wait for the export to finish.", (claim(hashA, exporting = true) as EditPlan.Refuse).notice.text)
        assertEquals("Wait for the current import to finish.", (claim(hashA, importing = true) as EditPlan.Refuse).notice.text)
        assertEquals(UiMessage.Kind.Attention, (claim("abc") as EditPlan.Refuse).notice.kind)
    }

    @Test fun `a claim the plan accepts is one the recording takes`() {
        // The plan and DiagnosticSession.withProfileBuildClaim agree, so an accepted claim is never silently dropped.
        for (text in listOf(hashA, hashA.uppercase(), "  $hashA  ")) {
            assertTrue(text, RecordEdits.planClaim(text, withProfile, false, false, false) is EditPlan.Apply)
            assertEquals(hashA, withProfile.withProfileBuildClaim(text).foldedProfile!!.claimedBuildSha256)
        }
        assertNull(withProfile.copy(foldedProfile = RecordFixtures.profile(claimed = hashA)).withProfileBuildClaim("").foldedProfile!!.claimedBuildSha256)
    }

    @Test fun `clearing the comparison needs one, and the same gate as an import`() {
        assertEquals("Comparison cleared. The build APK is kept.", (RecordEdits.planClearComparison(withComparison, false, false, false) as EditPlan.Apply).done)
        assertEquals("There is no comparison APK to clear.", (RecordEdits.planClearComparison(RecordFixtures.stopped(), false, false, false) as EditPlan.Refuse).notice.text)
        assertTrue((RecordEdits.planClearComparison(withComparison, true, false, false) as EditPlan.Refuse).notice.text.startsWith("This recording was exported"))
        assertEquals("Wait for the export to finish.", (RecordEdits.planClearComparison(withComparison, false, true, false) as EditPlan.Refuse).notice.text)
        assertEquals("Wait for the current import to finish.", (RecordEdits.planClearComparison(withComparison, false, false, true) as EditPlan.Refuse).notice.text)
    }

    // ---- What the live card and the review tab gained -------------------------------------------------------------------------

    private val quiet = RecordInputs(restoring = false)

    @Test fun `a running recording shows its UI events and its latest samples with the process changes`() {
        val session = RecordFixtures.active(3).copy(
            uiEvents = listOf(DiagnosticUiEvent(150, DiagnosticUiKind.CLICK), DiagnosticUiEvent(900, DiagnosticUiKind.WINDOW_TRANSITION)),
            samples = listOf(
                RecordFixtures.sample(1000, 100),
                RecordFixtures.sample(2000, 100, 101).copy(processChanges = DiagnosticProcessChanges(listOf(101), emptyList())),
                RecordFixtures.sample(3000, 101).copy(processChanges = DiagnosticProcessChanges(emptyList(), listOf(100))),
            ),
        )
        val rec = requireNotNull(RecordUiMapper.map(quiet.copy(session = session), emptyList(), TimeZone.getTimeZone("UTC")).recording)
        assertEquals(listOf("2 UI events", "900 ms · window transition", "150 ms · click"), rec.uiEvents)
        assertEquals(
            listOf(
                "3.0 s · process seen · query 7 ms · PIDs gone 100",
                "2.0 s · process seen · query 7 ms · new PIDs 101",
                "1.0 s · process seen · query 7 ms",
            ),
            rec.recent,
        )
    }

    @Test fun `no UI event card without the opt-in, and the sample list is bounded to ten and the events to eight`() {
        val plain = requireNotNull(RecordUiMapper.map(quiet.copy(session = RecordFixtures.active(25)), emptyList()).recording)
        assertTrue(plain.uiEvents.isEmpty())
        assertEquals(10, plain.recent.size)
        assertTrue(plain.recent.first().startsWith("25.0 s"))
        val chatty = RecordFixtures.active(1).copy(uiEvents = (1..30).map { DiagnosticUiEvent(it * 10L, DiagnosticUiKind.CLICK) }, uiEventsTruncated = true)
        val rec = requireNotNull(RecordUiMapper.map(quiet.copy(session = chatty), emptyList()).recording)
        assertEquals(9, rec.uiEvents.size)
        assertEquals("30 UI events · stopped at the limit of 2048", rec.uiEvents.first())
    }

    @Test fun `bookmarks are still listed with their times`() {
        val session = RecordFixtures.active(1, bookmarks = listOf(DiagnosticBookmark(2500, "login")))
        assertEquals(listOf("2.5 s · login"), RecordUiMapper.map(quiet.copy(session = session), emptyList()).recording!!.bookmarks)
    }

    @Test fun `the save status follows the recorder`() {
        val stopped = quiet.copy(session = RecordFixtures.stopped())
        assertEquals(CheckpointUi.None, RecordUiMapper.map(quiet, emptyList()).checkpoint)
        assertEquals(CheckpointUi.Saved, RecordUiMapper.map(stopped, emptyList()).checkpoint)
        assertEquals(CheckpointUi.Saving, RecordUiMapper.map(stopped.copy(saving = true), emptyList()).checkpoint)
        assertEquals(CheckpointUi.Failed, RecordUiMapper.map(stopped.copy(checkpointFailed = true), emptyList()).checkpoint)
        assertEquals(CheckpointUi.Failed, RecordUiMapper.map(stopped.copy(checkpointFailed = true, saving = true), emptyList()).checkpoint)
        assertNotNull(RecordUiMapper.map(stopped, emptyList()))
    }
}
