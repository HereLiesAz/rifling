package com.azzahid.jezail

import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.AxmlEditor
import org.junit.After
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

/** Declaring and dropping `<uses-permission>` in the compiled manifest, checked with apksig's independent binary-XML parser. */
class ManifestPermissionTest {
    private lateinit var dir: File
    private val base = listOf("android.permission.CAMERA")
    private val manifest = AxmlFixtures.manifestWithPermissions(base)

    @Before fun setup() { dir = Files.createTempDirectory("manifest-permission").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    private fun apk(bytes: ByteArray = manifest): File {
        val file = File(dir, "app.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(bytes); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(PatchFixtures.dex()); zip.closeEntry()
        }
        return file
    }

    /** Permission names in document order, and the element names seen in order, from the independent parser. */
    private fun read(bytes: ByteArray): Pair<List<String>, List<String>> {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
        val permissions = ArrayList<String>()
        val elements = ArrayList<String>()
        var event = parser.eventType
        while (event != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (event == AndroidBinXmlParser.EVENT_START_ELEMENT) {
                elements += parser.name
                if (parser.name == "uses-permission") {
                    for (i in 0 until parser.attributeCount) if (parser.getAttributeName(i) == "name") permissions += parser.getAttributeStringValue(i)
                }
            }
            event = parser.next()
        }
        return permissions to elements
    }

    @Test fun `a permission is declared before application and the existing ones stay`() {
        val edited = AxmlEditor.setPermission(manifest, "android.permission.INTERNET", present = true)
        val (permissions, elements) = read(edited)
        assertEquals(listOf("android.permission.CAMERA", "android.permission.INTERNET"), permissions)
        assertEquals(listOf("manifest", "uses-permission", "uses-permission", "application"), elements)
    }

    @Test fun `dropping and declaring a permission again restores it`() {
        val twice = AxmlEditor.setPermission(AxmlEditor.setPermission(manifest, "android.permission.CAMERA", false), "android.permission.CAMERA", true)
        assertEquals(listOf("android.permission.CAMERA"), read(twice).first)
    }

    @Test fun `a permission is dropped and the rest of the manifest is intact`() {
        val edited = AxmlEditor.setPermission(manifest, "android.permission.CAMERA", present = false)
        val (permissions, elements) = read(edited)
        assertTrue(permissions.isEmpty())
        assertEquals(listOf("manifest", "application"), elements)
    }

    @Test fun `declaring twice and dropping an absent one are refused`() {
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setPermission(manifest, "android.permission.CAMERA", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setPermission(manifest, "android.permission.INTERNET", false) }
    }

    @Test fun `a manifest without android name is refused rather than guessed`() {
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setPermission(AxmlFixtures.manifest(), "android.permission.INTERNET", true) }
    }

    @Test fun `unsupported names are refused`() {
        for (bad in listOf("", "has space", "a/b", "x".repeat(128), "café.perm")) {
            assertThrows(bad, IllegalArgumentException::class.java) { AxmlEditor.setPermission(manifest, bad, true) }
        }
    }

    @Test fun `the patch engine applies several manifest changes to one manifest and records them`() {
        val input = apk()
        val sha = PatchFixtures.sha(manifest)
        val out = File(dir, "out.apk")
        val set = PatchSet(
            "perm", "adds a permission and a flag",
            listOf(
                PatchOp.SetManifestPermission(sha, "android.permission.INTERNET", true),
                PatchOp.SetManifestBoolean(sha, "application", "debuggable", true),
                PatchOp.SetManifestPermission(sha, "android.permission.CAMERA", false),
            )
        )
        val provenance = ApkPatcher.apply(input, set, emptyMap(), out, signing = null)
        val patched = PatchFixtures.readEntry(out, "AndroidManifest.xml")!!
        assertEquals(listOf("android.permission.INTERNET"), read(patched).first)
        val record = provenance.applied.single()
        assertEquals("manifest", record.type)
        assertEquals(PatchFixtures.sha(manifest), record.beforeSha256)
        assertEquals(PatchFixtures.sha(patched), record.afterSha256)
        assertTrue(record.detail!!.contains("android.permission.INTERNET> added"))
        assertTrue(record.detail!!.contains("android.permission.CAMERA> removed"))
    }

    @Test fun `a manifest that is not the expected one aborts without output`() {
        val input = apk()
        val out = File(dir, "out.apk")
        val set = PatchSet("perm", "d", listOf(PatchOp.SetManifestPermission("0".repeat(64), "android.permission.INTERNET", true)))
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(input, set, emptyMap(), out, signing = null) }
        assertFalse(out.exists())
    }

    @Test fun `validation binds manifest operations to one original and one kind of entry change`() {
        val sha = "a".repeat(64)
        fun set(vararg ops: PatchOp) = PatchSet("p", "d", ops.toList())
        set(PatchOp.SetManifestPermission(sha, "android.permission.INTERNET", true)).validate()
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SetManifestPermission(sha, "bad name", true)).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SetManifestPermission("short", "a.b", true)).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            set(PatchOp.SetManifestPermission(sha, "a.b", true), PatchOp.SetManifestBoolean("b".repeat(64), "application", "debuggable", true)).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            set(PatchOp.SetManifestPermission(sha, "a.b", true), PatchOp.BytePatch("AndroidManifest.xml", 0, "03", "04")).validate()
        }
    }

    @Test fun `the patch document can carry the operation and refuses malformed ones`() {
        val sha = PatchFixtures.sha(manifest)
        fun doc(op: String) = """{"format":"rifling-patch-set-1","id":"m","description":"d","ops":[$op]}""".toByteArray()
        val good = """{"type":"manifestPermission","path":"AndroidManifest.xml","expectedSha256":"$sha","name":"android.permission.INTERNET","present":true}"""
        val read = PatchBundleReader.read(doc(good)).patchSet.ops.single() as PatchOp.SetManifestPermission
        assertEquals(listOf("android.permission.INTERNET", true), listOf(read.name, read.present))
        for (bad in listOf(
            good.replace("AndroidManifest.xml", "classes.dex"),
            good.replace("true}", "\"true\"}"),
            good.replace("true}", "1}"),
            good.replace("\"name\":\"android.permission.INTERNET\",", ""),
            good.dropLast(1) + ""","extra":1}""",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { PatchBundleReader.read(doc(bad)) }
        }
    }
}
