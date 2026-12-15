package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.ProfileBuildClaim
import com.azzahid.jezail.core.data.models.ProfileBuildClaimStatus
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.5: an operator-claimed build digest is compared with the baseline artifact; it is never presented as verified. */
class ProfileBuildClaimTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val profile = DiagnosticFoldedProfileReader.read("t;root;work 5\n".byteInputStream())
    private val stopped = DiagnosticSession("example.app", 1L, stopped = true, foldedProfile = profile)
    private fun baseline(sha: String) = StaticArtifactInventory(sha, emptyList(), emptyList(), emptyList(), emptyList(), false)

    @Test fun `no profile means nothing to check`() {
        assertNull(ProfileBuildClaim.check(DiagnosticSession("example.app", 1L, stopped = true)))
    }

    @Test fun `an unclaimed profile reports not claimed`() {
        assertEquals(ProfileBuildClaimStatus.NOT_CLAIMED, ProfileBuildClaim.check(stopped)!!.status)
    }

    @Test fun `a claim without a baseline cannot be compared`() {
        val check = ProfileBuildClaim.check(stopped.withProfileBuildClaim(a))!!
        assertEquals(ProfileBuildClaimStatus.NO_BASELINE, check.status)
        assertEquals(a, check.claimedSha256)
        assertNull(check.baselineSha256)
    }

    @Test fun `a claim equal to the baseline agrees but is not called verified`() {
        val check = ProfileBuildClaim.check(stopped.copy(staticArtifact = baseline(a)).withProfileBuildClaim(a))!!
        assertEquals(ProfileBuildClaimStatus.AGREES_WITH_BASELINE, check.status)
        assertTrue(check.note.contains("operator-supplied"))
        assertTrue(!check.note.lowercase().contains("verified"))
    }

    @Test fun `a claim that differs from the baseline is flagged`() {
        val check = ProfileBuildClaim.check(stopped.copy(staticArtifact = baseline(b)).withProfileBuildClaim(a))!!
        assertEquals(ProfileBuildClaimStatus.DIFFERS_FROM_BASELINE, check.status)
        assertEquals(b, check.baselineSha256)
    }

    @Test fun `claims are normalised and invalid text is refused`() {
        assertEquals(a, ProfileBuildClaim.normalize("  " + a.uppercase() + "\n"))
        for (bad in listOf("", "abc", "g".repeat(64), a + "a", "a".repeat(63))) assertNull(bad, ProfileBuildClaim.normalize(bad))
        assertSame(stopped, stopped.withProfileBuildClaim("not a digest"))
        assertEquals(a, stopped.withProfileBuildClaim(" " + a.uppercase()).foldedProfile!!.claimedBuildSha256)
    }

    @Test fun `blank clears the claim and an unchanged claim returns the same session`() {
        val claimed = stopped.withProfileBuildClaim(a)
        assertSame(claimed, claimed.withProfileBuildClaim(a))
        assertNull(claimed.withProfileBuildClaim("  ").foldedProfile!!.claimedBuildSha256)
        assertSame(stopped, stopped.withProfileBuildClaim(""))
    }

    @Test fun `only a stopped session with a profile takes a claim`() {
        val active = stopped.copy(stopped = false)
        assertSame(active, active.withProfileBuildClaim(a))
        val none = DiagnosticSession("example.app", 1L, stopped = true)
        assertSame(none, none.withProfileBuildClaim(a))
    }

    @Test fun `a stored claim must be a digest`() {
        stopped.withProfileBuildClaim(a).foldedProfile!!.validate()
        assertThrows(IllegalArgumentException::class.java) { profile.copy(claimedBuildSha256 = "zz").validate() }
    }

    @Test fun `the export carries the check only when a profile exists`() {
        val withProfile: JsonObject = DiagnosticExport.toJson(stopped.copy(staticArtifact = baseline(b)).withProfileBuildClaim(a))
        val check = withProfile.getAsJsonObject("profileBuildCheck")
        assertNotNull(check)
        assertEquals("DIFFERS_FROM_BASELINE", check.get("status").asString)
        assertTrue(DiagnosticExport.toJson(DiagnosticSession("example.app", 1L, stopped = true)).get("profileBuildCheck") == null)
    }
}
