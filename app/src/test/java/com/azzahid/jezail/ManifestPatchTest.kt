package com.azzahid.jezail

import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.AxmlEditor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.4-P3.6: a manifest attribute change through the patch engine, bound to the exact manifest it was written for. */
class ManifestPatchTest {
    private lateinit var dir: File
    private val manifest = AxmlFixtures.manifest()

    @Before fun setup() { dir = Files.createTempDirectory("manifest-patch").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    private fun apk(): File {
        val file = File(dir, "app.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(PatchFixtures.dex()); zip.closeEntry()
        }
        return file
    }

    private fun op(sha: String = PatchFixtures.sha(manifest), attribute: String = "debuggable", value: Boolean = true) =
        PatchOp.SetManifestBoolean(sha, "application", attribute, value)

    private fun set(vararg ops: PatchOp) = PatchSet("manifest-test", "sets a manifest flag", ops.toList())

    private fun booleanAttribute(bytes: ByteArray, name: String): Boolean? {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
        var event = parser.eventType
        while (event != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (event == AndroidBinXmlParser.EVENT_START_ELEMENT && parser.name == "application") {
                for (i in 0 until parser.attributeCount) if (parser.getAttributeName(i) == name) return parser.getAttributeBooleanValue(i)
            }
            event = parser.next()
        }
        return null
    }

    @Test fun `a manifest flag is added, the rest of the apk is carried over and the input is untouched`() {
        val input = apk()
        val inputBefore = ApkPatcher.sha256(input)
        val out = File(dir, "out.apk")
        val provenance = ApkPatcher.apply(input, set(op()), emptyMap(), out, signing = null)
        val patched = PatchFixtures.readEntry(out, "AndroidManifest.xml")!!
        assertEquals(true, booleanAttribute(patched, "debuggable"))
        assertEquals(false, booleanAttribute(patched, "allowBackup"))
        assertArrayEquals(PatchFixtures.dex(), PatchFixtures.readEntry(out, "classes.dex"))
        assertEquals(inputBefore, ApkPatcher.sha256(input))
        val applied = provenance.applied.single()
        assertEquals("manifest", applied.type)
        assertEquals(PatchFixtures.sha(manifest), applied.beforeSha256)
        assertEquals(PatchFixtures.sha(patched), applied.afterSha256)
        assertTrue(applied.detail!!, applied.detail!!.contains("android:debuggable = true (added)"))
    }

    @Test fun `an existing flag is changed and the record says what it was`() {
        val out = File(dir, "out.apk")
        val provenance = ApkPatcher.apply(apk(), set(op(attribute = "allowBackup", value = true)), emptyMap(), out, signing = null)
        assertEquals(true, booleanAttribute(PatchFixtures.readEntry(out, "AndroidManifest.xml")!!, "allowBackup"))
        assertTrue(provenance.applied.single().detail!!.contains("(was false)"))
    }

    @Test fun `activity alias operations pass through the apk patcher and preserve unrelated entries`() {
        val sourceManifest = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".Main"), emptyList())
        val input = File(dir, "activity-alias.apk")
        ZipOutputStream(input.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(sourceManifest); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(PatchFixtures.dex()); zip.closeEntry()
        }
        val add = PatchOp.SetManifestActivityAlias(
            PatchFixtures.sha(sourceManifest), "add", ".Shortcut", ".Main", true, false, "Shortcut", null,
        )
        val addedApk = File(dir, "activity-alias-added.apk")
        ApkPatcher.apply(input, set(add), emptyMap(), addedApk, signing = null)
        val addedManifest = PatchFixtures.readEntry(addedApk, "AndroidManifest.xml")!!
        assertTrue(AxmlEditor.patchableComponentDeclarations(addedManifest).any {
            it.type == "activity-alias" && it.name == "example.app.Shortcut" && it.enabled
        })
        assertArrayEquals(PatchFixtures.dex(), PatchFixtures.readEntry(addedApk, "classes.dex"))
        val remove = PatchOp.SetManifestActivityAlias(
            PatchFixtures.sha(addedManifest), "remove", "example.app.Shortcut", null, null, null, null, null,
        )
        val removedApk = File(dir, "activity-alias-removed.apk")
        ApkPatcher.apply(addedApk, set(remove), emptyMap(), removedApk, signing = null)
        val removedManifest = PatchFixtures.readEntry(removedApk, "AndroidManifest.xml")!!
        assertTrue(AxmlEditor.patchableComponentDeclarations(removedManifest).none { it.type == "activity-alias" })
        assertArrayEquals(sourceManifest, PatchFixtures.readEntry(input, "AndroidManifest.xml"))
    }

    @Test fun `intent filter operations pass through the apk patcher and preserve unrelated entries`() {
        val sourceManifest = AxmlFixtures.manifestWithIntentFilter()
        val input = File(dir, "intent-filter.apk")
        ZipOutputStream(input.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(sourceManifest); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(PatchFixtures.dex()); zip.closeEntry()
        }
        val op = PatchOp.SetManifestIntentFilter(
            PatchFixtures.sha(sourceManifest), "activity", "example.app.HomeActivity", 1, "add",
            listOf("example.intent.VIEW"), listOf("android.intent.category.DEFAULT"),
            listOf(mapOf("scheme" to "https", "host" to "example.org")),
        )
        val out = File(dir, "intent-filter-out.apk")
        val provenance = ApkPatcher.apply(input, set(op), emptyMap(), out, signing = null)
        val patchedManifest = PatchFixtures.readEntry(out, "AndroidManifest.xml")!!
        assertEquals(2, AxmlEditor.intentFilterCount(patchedManifest, "activity", "example.app.HomeActivity"))
        assertArrayEquals(PatchFixtures.dex(), PatchFixtures.readEntry(out, "classes.dex"))
        assertTrue(provenance.applied.single().detail!!.contains("intent-filter[1] add"))
        assertArrayEquals(sourceManifest, PatchFixtures.readEntry(input, "AndroidManifest.xml"))
    }

    @Test fun `a manifest that is not the expected one aborts without output`() {
        val out = File(dir, "out.apk")
        assertThrows(IllegalArgumentException::class.java) {
            ApkPatcher.apply(apk(), set(op(sha = "0".repeat(64))), emptyMap(), out, signing = null)
        }
        assertFalse(out.exists())
    }

    @Test fun `only allowlisted attributes and elements pass validation`() {
        assertThrows(IllegalArgumentException::class.java) { set(op(attribute = "name")).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SetManifestBoolean("a".repeat(64), "activity", "debuggable", true)).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(op(sha = "short")).validate() }
        // One operation per entry: a byte patch on the same manifest cannot be combined with it.
        assertThrows(IllegalArgumentException::class.java) {
            set(op(), PatchOp.BytePatch("AndroidManifest.xml", 0, "03", "04")).validate()
        }
        set(op()).validate()
    }

    private fun document(vararg opJson: String) =
        """{"format":"rifling-patch-set-1","id":"m","description":"d","ops":[${opJson.joinToString(",")}]}""".toByteArray()

    @Test fun `the patch document can carry the operation and refuses malformed ones`() {
        val sha = PatchFixtures.sha(manifest)
        val good = """{"type":"manifestBoolean","path":"AndroidManifest.xml","expectedSha256":"$sha","element":"application","attribute":"debuggable","value":true}"""
        val read = PatchBundleReader.read(document(good)).patchSet.ops.single() as PatchOp.SetManifestBoolean
        assertEquals(listOf("application", "debuggable", true), listOf(read.element, read.attribute, read.value))
        for (bad in listOf(
            good.replace("AndroidManifest.xml", "classes.dex"),
            good.replace("true}", "\"true\"}"),
            good.replace("true}", "1}"),
            good.replace("\"debuggable\"", "\"name\""),
            good.replace("\"element\":\"application\",", ""),
            good.dropLast(1) + ""","extra":1}""",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { PatchBundleReader.read(document(bad)) }
        }
    }
}
