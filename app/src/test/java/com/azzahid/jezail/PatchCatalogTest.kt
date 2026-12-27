package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ManifestPatchDraft
import com.azzahid.jezail.core.data.models.ManifestPatchSetGenerator
import com.azzahid.jezail.core.data.models.PatchAvailability
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchCatalog
import com.azzahid.jezail.core.data.models.PatchOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PatchCatalogTest {
    private val sha = "a".repeat(64)

    @Test fun `catalog availability separates native editors from imported patch support`() {
        assertEquals(PatchAvailability.NATIVE_EDITOR, PatchCatalog.capabilities.single { it.id == "manifest.flags" }.availability)
        assertEquals(PatchAvailability.PATCH_SET_ONLY, PatchCatalog.capabilities.single { it.id == "dex.smali" }.availability)
        assertEquals(PatchAvailability.RESTRICTED, PatchCatalog.capabilities.single { it.id == "restricted.evasion" }.availability)
        assertTrue(PatchCatalog.search("frida").any { it.id == "native.frida-gadget" })
        assertFalse(PatchCatalog.search("no such capability").isNotEmpty())
    }

    @Test fun `manifest editor renders supported changes through the existing strict bundle reader`() {
        val text = ManifestPatchSetGenerator.render(
            sha,
            ManifestPatchDraft(
                applicationLabel = "Test app", versionName = "2.0", versionCode = "42",
                applicationFlags = mapOf("debuggable" to true, "allowBackup" to false),
                permissionsToAdd = listOf("android.permission.INTERNET"),
                permissionsToRemove = listOf("android.permission.CAMERA"),
            ),
        )
        val bundle = PatchBundleReader.read(text.toByteArray())
        assertEquals("native-manifest", bundle.patchSet.id)
        assertEquals(7, bundle.patchSet.ops.size)
        assertTrue(bundle.patchSet.ops.all { op ->
            when (op) {
                is PatchOp.SetManifestString -> op.expectedOriginalSha256 == sha
                is PatchOp.SetManifestInt -> op.expectedOriginalSha256 == sha
                is PatchOp.SetManifestBoolean -> op.expectedOriginalSha256 == sha
                is PatchOp.SetManifestPermission -> op.expectedOriginalSha256 == sha
                else -> false
            }
        })
    }


    @Test fun `manifest fingerprint hashes the exact bounded zip entry bytes`() {
        val apk = Files.createTempFile("manifest-fingerprint", ".apk").toFile()
        val manifest = byteArrayOf(1, 2, 3, 4, 5)
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(manifest)
                zip.closeEntry()
            }
            assertEquals(PatchFixtures.sha(manifest), ManifestPatchSetGenerator.manifestSha256(apk))
        } finally {
            apk.delete()
        }
    }

    @Test fun `manifest editor refuses stale fingerprints invalid values and conflicting permissions`() {
        assertThrows(IllegalArgumentException::class.java) { ManifestPatchSetGenerator.render("bad", ManifestPatchDraft(applicationLabel = "x")) }
        assertThrows(IllegalArgumentException::class.java) { ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(versionCode = "nope")) }
        assertThrows(IllegalArgumentException::class.java) { ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(applicationFlags = mapOf("name" to true))) }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(permissionsToAdd = listOf("android.permission.CAMERA"), permissionsToRemove = listOf("android.permission.CAMERA")))
        }
        assertThrows(IllegalArgumentException::class.java) { ManifestPatchSetGenerator.render(sha, ManifestPatchDraft()) }
    }
}
