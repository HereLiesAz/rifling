package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildFingerprint
import com.azzahid.jezail.core.data.models.BuildSecurityChange
import com.azzahid.jezail.core.data.models.BuildSecurityChanges
import com.azzahid.jezail.core.data.models.BuildSecurityMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class BuildSecurityMetadataTest {
    private val baseline = BuildSecurityMetadata(
        targetSdk = 35, debuggable = false, profileableByShell = false,
        allowBackup = false, usesCleartextTraffic = false,
        requestedPermissions = listOf("android.permission.INTERNET"),
        exportedActivities = 1, exportedServices = 0, exportedReceivers = 0, exportedProviders = 0,
        currentSignerSha256 = listOf("a".repeat(64))
    )

    @Test fun comparesManifestAndCurrentSignerIndependentlyOfArchiveHash() {
        val candidate = baseline.copy(targetSdk = 36, debuggable = true, exportedServices = 1,
            requestedPermissions = listOf("android.permission.POST_NOTIFICATIONS"),
            currentSignerSha256 = listOf("b".repeat(64)))
        val comparison = BuildComparison.compare(
            BuildFingerprint("c".repeat(64), emptyList(), true, baseline),
            BuildFingerprint("d".repeat(64), emptyList(), true, candidate)
        ).securityChanges!!
        assertEquals(listOf(
            BuildSecurityChange("Target SDK", "35", "36"),
            BuildSecurityChange("Debuggable", "false", "true"),
            BuildSecurityChange("Exported services", "0", "1")
        ), comparison.properties)
        assertEquals(listOf("android.permission.POST_NOTIFICATIONS"), comparison.permissionsAdded)
        assertEquals(listOf("android.permission.INTERNET"), comparison.permissionsRemoved)
        assertEquals(false, comparison.signerFingerprintsMatch)
    }

    @Test fun unavailableMetadataDoesNotClaimEqualityOrAbsence() {
        val result = BuildSecurityChanges.compare(baseline, baseline.copy(
            profileableByShell = null, requestedPermissions = null, currentSignerSha256 = null))!!
        assertTrue(result.properties.isEmpty())
        assertNull(result.permissionsAdded)
        assertNull(result.permissionsRemoved)
        assertNull(result.signerFingerprintsMatch)
        assertNull(BuildSecurityChanges.compare(null, baseline))
    }

    @Test fun signerAndPermissionOrderingDoNotCreateChanges() {
        val before = baseline.copy(
            currentSignerSha256 = listOf("a".repeat(64), "b".repeat(64)),
            requestedPermissions = listOf("android.permission.INTERNET", "android.permission.CAMERA"))
        val after = before.copy(
            currentSignerSha256 = listOf("b".repeat(64), "a".repeat(64)),
            requestedPermissions = listOf("android.permission.CAMERA", "android.permission.INTERNET"))
        val result = BuildSecurityChanges.compare(before, after)!!
        assertEquals(true, result.signerFingerprintsMatch)
        assertEquals(emptyList<String>(), result.permissionsAdded)
        assertEquals(emptyList<String>(), result.permissionsRemoved)
    }

    @Test fun rejectsMalformedOrOversizedCheckpointEvidence() {
        assertThrows(IllegalArgumentException::class.java) {
            baseline.copy(currentSignerSha256 = listOf("not a fingerprint")).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            baseline.copy(requestedPermissions = List(513) { "example.permission.P$it" }).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            baseline.copy(exportedServices = -1).validate()
        }
    }
}
