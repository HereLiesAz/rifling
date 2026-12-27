package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ManifestPatchDraft
import com.azzahid.jezail.core.data.models.ManifestComponentEnabledDraft
import com.azzahid.jezail.core.data.models.ManifestComponentPatchSetGenerator
import com.azzahid.jezail.core.data.models.ManifestIntentFilterPatchSetGenerator
import com.azzahid.jezail.core.data.models.ManifestIntentFilterDraft
import com.azzahid.jezail.core.data.models.ManifestActivityAliasPatchSetGenerator
import com.azzahid.jezail.core.data.models.ManifestActivityAliasDraft
import com.azzahid.jezail.core.data.models.ManifestPatchSetGenerator
import com.azzahid.jezail.core.data.models.PatchAvailability
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchCatalog
import com.azzahid.jezail.core.data.models.ResourcePatchSetGenerator
import com.azzahid.jezail.core.data.models.PatchOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PatchCatalogTest {
    private val sha = "a".repeat(64)

    @Test fun `catalog availability separates native editors from imported patch support`() {
        assertEquals(PatchAvailability.NATIVE_EDITOR, PatchCatalog.capabilities.single { it.id == "manifest.flags" }.availability)
        assertEquals(PatchAvailability.NATIVE_EDITOR, PatchCatalog.capabilities.single { it.id == "manifest.components" }.availability)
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


    @Test fun `native component editor discovers literal components and renders strict hash-bound operations`() {
        val apk = Files.createTempFile("manifest-components", ".apk").toFile()
        val manifest = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".HomeActivity"), listOf("example.app.StoreProvider"))
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            }
            val discovered = ManifestComponentPatchSetGenerator.discover(apk)
            assertEquals(2, discovered.size)
            assertTrue(discovered.all { it.enabled })
            val text = ManifestComponentPatchSetGenerator.render(
                apk,
                listOf(ManifestComponentEnabledDraft("activity", "example.app.HomeActivity", false)),
            )
            val bundle = PatchBundleReader.read(text.toByteArray())
            val op = bundle.patchSet.ops.single() as PatchOp.SetManifestComponentEnabled
            assertEquals("activity", op.componentType)
            assertEquals("example.app.HomeActivity", op.componentName)
            assertFalse(op.enabled)
            assertEquals(PatchFixtures.sha(manifest), op.expectedOriginalSha256)
        } finally {
            apk.delete()
        }
    }

    @Test fun `native component editor rejects unknown unchanged duplicate and ambiguous components`() {
        val apk = Files.createTempFile("manifest-components-invalid", ".apk").toFile()
        fun writeManifest(manifest: ByteArray) {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            }
        }
        try {
            writeManifest(AxmlFixtures.manifestWithComponents("example.app.App", listOf(".HomeActivity"), emptyList()))
            assertThrows(IllegalArgumentException::class.java) {
                ManifestComponentPatchSetGenerator.render(apk, listOf(ManifestComponentEnabledDraft("activity", "example.app.Missing", false)))
            }
            assertThrows(IllegalArgumentException::class.java) {
                ManifestComponentPatchSetGenerator.render(apk, listOf(ManifestComponentEnabledDraft("activity", "example.app.HomeActivity", true)))
            }
            assertThrows(IllegalArgumentException::class.java) {
                ManifestComponentPatchSetGenerator.render(apk, listOf(
                    ManifestComponentEnabledDraft("activity", "example.app.HomeActivity", false),
                    ManifestComponentEnabledDraft("activity", "example.app.HomeActivity", false),
                ))
            }
            writeManifest(AxmlFixtures.manifestWithComponents("example.app.App", listOf(".HomeActivity", "example.app.HomeActivity"), emptyList()))
            assertThrows(IllegalArgumentException::class.java) {
                ManifestComponentPatchSetGenerator.render(apk, listOf(ManifestComponentEnabledDraft("activity", "example.app.HomeActivity", false)))
            }
        } finally {
            apk.delete()
        }
    }

    @Test fun `component editor supports activity aliases and valid Unicode class names`() {
        val apk = Files.createTempFile("manifest-aliases", ".apk").toFile()
        val manifest = AxmlFixtures.manifestWithComponents(
            "example.app.App", emptyList(), emptyList(), activityAliases = listOf(".Alias", "example.app.ÜnicodeActivity"),
        )
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            }
            val discovered = ManifestComponentPatchSetGenerator.discover(apk)
            assertEquals(2, discovered.size)
            assertTrue(discovered.all { it.type == "activity-alias" })
            val text = ManifestComponentPatchSetGenerator.render(
                apk, listOf(ManifestComponentEnabledDraft("activity-alias", "example.app.ÜnicodeActivity", false)),
            )
            val op = PatchBundleReader.read(text.toByteArray()).patchSet.ops.single() as PatchOp.SetManifestComponentEnabled
            assertEquals("activity-alias", op.componentType)
            assertEquals("example.app.ÜnicodeActivity", op.componentName)
        } finally {
            apk.delete()
        }
    }

    @Test fun `unrelated duplicate component declarations do not block a unique selected component`() {
        val apk = Files.createTempFile("manifest-duplicate-components", ".apk").toFile()
        val manifest = AxmlFixtures.manifestWithComponents(
            "example.app.App", listOf(".Duplicate", "example.app.Duplicate", ".Unique"), emptyList(),
        )
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            }
            val text = ManifestComponentPatchSetGenerator.render(
                apk, listOf(ManifestComponentEnabledDraft("activity", "example.app.Unique", false)),
            )
            assertEquals(1, PatchBundleReader.read(text.toByteArray()).patchSet.ops.size)
            assertThrows(IllegalArgumentException::class.java) {
                ManifestComponentPatchSetGenerator.render(
                    apk, listOf(ManifestComponentEnabledDraft("activity", "example.app.Duplicate", false)),
                )
            }
        } finally {
            apk.delete()
        }
    }

    @Test fun `density variants are grouped and replaced as one strict multi-entry patch`() {
        val apk = Files.createTempFile("density-family", ".apk").toFile()
        val originals = mapOf(
            "res/mipmap-mdpi/ic_launcher.png" to byteArrayOf(1, 2, 3),
            "res/mipmap-xhdpi/ic_launcher.png" to byteArrayOf(4, 5, 6),
            "res/mipmap-xxhdpi/ic_launcher.png" to byteArrayOf(7, 8, 9),
        )
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                originals.forEach { (path, bytes) ->
                    zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                }
            }
            val family = ResourcePatchSetGenerator.discoverDensityFamilies(apk).single()
            assertEquals(3, family.paths.size)
            val replacements = family.paths.associateWith { path -> "replacement:$path".toByteArray() }
            val bundle = PatchBundleReader.read(ResourcePatchSetGenerator.renderDensityFamily(apk, replacements).toByteArray())
            assertEquals(3, bundle.patchSet.ops.size)
            assertEquals(replacements.keys, bundle.patchSet.ops.map { it.path }.toSet())
            replacements.forEach { (path, bytes) -> assertTrue(bundle.contents.values.any { it.contentEquals(bytes) }) }
            assertThrows(IllegalArgumentException::class.java) {
                ResourcePatchSetGenerator.renderDensityFamily(apk, replacements - family.paths.first())
            }
        } finally {
            apk.delete()
        }
    }

    @Test fun `native activity alias editor discovers targets and renders strict hash-bound operations`() {
        val apk = Files.createTempFile("manifest-activity-alias", ".apk").toFile()
        val manifest = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".Main"), emptyList())
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            }
            val targets = ManifestActivityAliasPatchSetGenerator.discover(apk)
            assertEquals(listOf("example.app.Main"), targets.activities)
            assertTrue(targets.aliases.isEmpty())
            val text = ManifestActivityAliasPatchSetGenerator.render(
                apk, ManifestActivityAliasDraft(
                    "add", ".Shortcut", ".Main", enabled = true, exported = false,
                    label = "Shortcut", permission = "example.permission.LAUNCH",
                ),
            )
            val bundle = PatchBundleReader.read(text.toByteArray())
            val op = bundle.patchSet.ops.single() as PatchOp.SetManifestActivityAlias
            assertEquals("add", op.mode)
            assertEquals(".Shortcut", op.name)
            assertEquals(".Main", op.targetActivity)
            assertEquals(true, op.enabled)
            assertEquals(false, op.exported)
            assertThrows(IllegalArgumentException::class.java) {
                ManifestActivityAliasPatchSetGenerator.render(
                    apk, ManifestActivityAliasDraft("add", ".Shortcut", ".Missing"),
                )
            }
        } finally {
            apk.delete()
        }
    }

    @Test fun `native intent filter editor discovers components and renders strict hash-bound operations`() {
        val apk = Files.createTempFile("manifest-intent-filter", ".apk").toFile()
        val manifest = AxmlFixtures.manifestWithIntentFilter()
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            }
            val component = ManifestIntentFilterPatchSetGenerator.discover(apk).single()
            assertEquals("activity", component.type)
            assertEquals("example.app.HomeActivity", component.name)
            assertEquals(1, component.filterCount)
            val text = ManifestIntentFilterPatchSetGenerator.render(
                apk,
                ManifestIntentFilterDraft(
                    "activity", "example.app.HomeActivity", 1, "add",
                    listOf("android.intent.action.VIEW"),
                    listOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
                    listOf(mapOf("scheme" to "https", "host" to "example.org")),
                ),
            )
            val bundle = PatchBundleReader.read(text.toByteArray())
            val op = bundle.patchSet.ops.single() as PatchOp.SetManifestIntentFilter
            assertEquals(PatchFixtures.sha(manifest), op.expectedOriginalSha256)
            assertEquals(1, op.filterIndex)
            assertEquals("add", op.mode)
            assertEquals(listOf("android.intent.action.VIEW"), op.actions)
            assertEquals("example.org", op.dataRules.single()["host"])
            assertThrows(IllegalArgumentException::class.java) {
                ManifestIntentFilterPatchSetGenerator.render(
                    apk, ManifestIntentFilterDraft("activity", "example.app.HomeActivity", 3, "add",
                        listOf("example.action.TEST"), emptyList(), emptyList()),
                )
            }
        } finally {
            apk.delete()
        }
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


    @Test fun `resource replacement is a strict hash-bound replace operation with inline content`() {
        val original = byteArrayOf(1, 2, 3, 4)
        val replacement = byteArrayOf(9, 8, 7, 6, 5)
        val path = "res/mipmap-hdpi/ic_launcher.png"
        val text = ResourcePatchSetGenerator.render(path, PatchFixtures.sha(original), replacement)
        val bundle = PatchBundleReader.read(text.toByteArray())
        val op = bundle.patchSet.ops.single() as PatchOp.ReplaceEntry
        assertEquals(path, op.path)
        assertTrue(bundle.patchSet.description.contains(path))
        assertEquals(PatchFixtures.sha(original), op.expectedOriginalSha256)
        assertTrue(bundle.contents.getValue(op.contentId).contentEquals(replacement))
    }

    @Test fun `resource replacement refuses paths outside existing raster resource directories`() {
        assertThrows(IllegalArgumentException::class.java) {
            ResourcePatchSetGenerator.render("assets/ic_launcher.png", sha, byteArrayOf(1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ResourcePatchSetGenerator.render("res/mipmap-hdpi/ic_launcher.xml", sha, byteArrayOf(1))
        }
    }

    @Test fun `resource discovery accepts locale-qualified directory names`() {
        val apk = Files.createTempFile("locale-resource-candidates", ".apk").toFile()
        val expected = listOf(
            "res/drawable-b+en+US/logo.webp",
            "res/drawable-en-rUS/logo.png",
        )
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                expected.forEach { path ->
                    zip.putNextEntry(ZipEntry(path)); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry()
                }
            }
            assertEquals(expected, ResourcePatchSetGenerator.discover(apk))
            expected.forEach { path ->
                assertTrue(ResourcePatchSetGenerator.render(path, sha, byteArrayOf(9)).contains(path))
            }
        } finally {
            apk.delete()
        }
    }


    @Test fun `resource discovery filters non-image resources`() {
        val apk = Files.createTempFile("resource-candidates", ".apk").toFile()
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                listOf(
                    "res/mipmap-hdpi/ic_launcher.png",
                    "res/drawable/logo.webp",
                    "res/drawable/icon.xml",
                    "assets/logo.png",
                ).forEach { path ->
                    zip.putNextEntry(ZipEntry(path)); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry()
                }
            }
            assertEquals(listOf("res/drawable/logo.webp", "res/mipmap-hdpi/ic_launcher.png"), ResourcePatchSetGenerator.discover(apk))
        } finally {
            apk.delete()
        }
    }


    @Test fun `resource discovery and original read bind to the exact archive entry bytes`() {
        val apk = Files.createTempFile("resource-original", ".apk").toFile()
        val original = byteArrayOf(11, 22, 33, 44)
        val path = "res/mipmap-hdpi/ic_launcher.png"
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(path)); zip.write(original); zip.closeEntry()
            }
            assertEquals(listOf(path), ResourcePatchSetGenerator.discover(apk))
            assertTrue(ResourcePatchSetGenerator.readOriginal(apk, path).contentEquals(original))
            assertEquals(PatchFixtures.sha(original), ResourcePatchSetGenerator.sha256(ResourcePatchSetGenerator.readOriginal(apk, path)))
        } finally {
            apk.delete()
        }
    }


    @Test fun `manifest editor generates SDK and application metadata operations`() {
        val text = ManifestPatchSetGenerator.render(
            sha,
            ManifestPatchDraft(
                minSdkVersion = "24", targetSdkVersion = "35", maxSdkVersion = "40",
                metadataToSet = mapOf("com.example.feature" to "enabled"),
                metadataToRemove = listOf("com.example.legacy"),
            ),
        )
        val ops = PatchBundleReader.read(text.toByteArray()).patchSet.ops
        assertEquals(5, ops.size)
        assertTrue(ops.filterIsInstance<PatchOp.SetManifestInt>().all { it.expectedOriginalSha256 == sha })
        assertEquals(setOf("minSdkVersion", "targetSdkVersion", "maxSdkVersion"), ops.filterIsInstance<PatchOp.SetManifestInt>().map { it.attribute }.toSet())
        assertEquals("enabled", ops.filterIsInstance<PatchOp.SetManifestMetaData>().single { it.name == "com.example.feature" }.value)
        assertEquals(null, ops.filterIsInstance<PatchOp.SetManifestMetaData>().single { it.name == "com.example.legacy" }.value)
    }

    @Test fun `manifest editor rejects conflicting SDK and metadata edits`() {
        assertThrows(IllegalArgumentException::class.java) {
            ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(minSdkVersion = "35", targetSdkVersion = "24"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(minSdkVersion = "35", maxSdkVersion = "24"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(metadataToRemove = listOf("x", " x ")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(metadataToSet = mapOf("x" to "a"), metadataToRemove = listOf("x")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ManifestPatchSetGenerator.render(sha, ManifestPatchDraft(metadataToSet = mapOf("x" to "")))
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
