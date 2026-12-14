package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.BuildSecurityMetadata
import com.azzahid.jezail.core.data.models.PermissionAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3.3 (partial): declared permissions are split into documented runtime permissions and everything else. */
class PermissionAnalysisTest {

    private fun meta(perms: List<String>?) = BuildSecurityMetadata(
        targetSdk = 34, debuggable = false, profileableByShell = null, allowBackup = false, usesCleartextTraffic = false,
        requestedPermissions = perms, exportedActivities = 0, exportedServices = 0, exportedReceivers = 0,
        exportedProviders = 0, currentSignerSha256 = null
    )

    @Test
    fun `runtime permissions are grouped and sorted, others stay unclassified`() {
        val a = PermissionAnalyzer.analyze(
            meta(
                listOf(
                    "android.permission.INTERNET", "android.permission.CAMERA", "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION", "com.example.CUSTOM", "android.permission.READ_SMS"
                )
            )
        )!!
        assertEquals(6, a.declared)
        assertEquals(
            listOf("camera" to "android.permission.CAMERA", "location" to "android.permission.ACCESS_COARSE_LOCATION",
                "location" to "android.permission.ACCESS_FINE_LOCATION", "sms" to "android.permission.READ_SMS"),
            a.runtime.map { it.group to it.name }
        )
        assertEquals(listOf("android.permission.INTERNET", "com.example.CUSTOM"), a.unclassified)
    }

    @Test
    fun `an unknown permission list is unknown, and an empty one is empty`() {
        assertNull(PermissionAnalyzer.analyze(meta(null)))
        assertNull(PermissionAnalyzer.analyze(null))
        val empty = PermissionAnalyzer.analyze(meta(emptyList()))!!
        assertEquals(0, empty.declared)
        assertTrue(empty.runtime.isEmpty() && empty.unclassified.isEmpty())
    }

    @Test
    fun `the voicemail permission is recognised by its full name`() {
        val a = PermissionAnalyzer.analyze(meta(listOf("com.android.voicemail.permission.ADD_VOICEMAIL")))!!
        assertEquals("phone", a.runtime.single().group)
    }

    @Test
    fun `the basis says declared is not granted and unlisted is not assumed normal`() {
        val basis = PermissionAnalyzer.analyze(meta(emptyList()))!!.basis
        assertTrue(basis.contains("not granted"))
        assertTrue(basis.contains("not assumed normal"))
    }
}
