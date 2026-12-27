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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Integer and string manifest attributes, read back with apksig's independent binary-XML parser. */
class ManifestValueTest {
    private lateinit var dir: File
    private val manifest = AxmlFixtures.manifestWithSdk()

    @Before fun setup() { dir = Files.createTempDirectory("manifest-value").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    /** `element.attribute` -> int or string value, for every attribute of every element. */
    private fun attributes(bytes: ByteArray): Map<String, Any?> {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
        val out = LinkedHashMap<String, Any?>()
        var event = parser.eventType
        while (event != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (event == AndroidBinXmlParser.EVENT_START_ELEMENT) {
                for (i in 0 until parser.attributeCount) {
                    out["${parser.name}.${parser.getAttributeName(i)}"] = when (parser.getAttributeValueType(i)) {
                        AndroidBinXmlParser.VALUE_TYPE_STRING -> parser.getAttributeStringValue(i)
                        AndroidBinXmlParser.VALUE_TYPE_INT -> parser.getAttributeIntValue(i)
                        else -> "type ${parser.getAttributeValueType(i)}"
                    }
                }
            }
            event = parser.next()
        }
        return out
    }

    @Test fun `the declared Application class and package are read without rewriting the manifest`() {
        val manifest = AxmlFixtures.manifestWithApplicationClass(".runtime.CustomApp")
        val declaration = AxmlEditor.applicationDeclaration(manifest)
        assertEquals("example.app", declaration.packageName)
        assertEquals(".runtime.CustomApp", declaration.className)
    }

    @Test fun `missing android name is distinguishable from an unresolved resource value`() {
        val declaration = AxmlEditor.applicationDeclaration(AxmlFixtures.manifest())
        assertEquals("example.app", declaration.packageName)
        assertNull(declaration.className)
        assertFalse(declaration.classNamePresent)
    }

    @Test fun `the fixture reads as expected`() {
        assertEquals(mapOf<String, Any?>("manifest.versionCode" to 7, "manifest.package" to "example.app", "uses-sdk.minSdkVersion" to 24, "application.label" to "App"), attributes(manifest))
    }

    @Test fun `an existing integer is changed in place and reported`() {
        val edited = AxmlEditor.setInt(manifest, "uses-sdk", "minSdkVersion", 26)
        assertEquals("24", edited.before)
        assertFalse(edited.inserted)
        assertEquals(26, attributes(edited.bytes)["uses-sdk.minSdkVersion"])
        assertEquals(manifest.size, edited.bytes.size)
    }

    @Test fun `a missing integer is added with its name in the pool and map and the rest is intact`() {
        val edited = AxmlEditor.setInt(manifest, "uses-sdk", "targetSdkVersion", 34)
        assertTrue(edited.inserted)
        assertNull(edited.before)
        val read = attributes(edited.bytes)
        assertEquals(34, read["uses-sdk.targetSdkVersion"])
        assertEquals(24, read["uses-sdk.minSdkVersion"])
        assertEquals(7, read["manifest.versionCode"])
        assertEquals("App", read["application.label"])
        assertEquals("example.app", read["manifest.package"])
    }

    @Test fun `the version code of the manifest element changes`() {
        assertEquals(8, attributes(AxmlEditor.setInt(manifest, "manifest", "versionCode", 8).bytes)["manifest.versionCode"])
    }

    @Test fun `an existing string is changed and the new text is appended to the pool`() {
        val edited = AxmlEditor.setString(manifest, "application", "label", "Patched")
        assertEquals("App", edited.before)
        assertFalse(edited.inserted)
        val read = attributes(edited.bytes)
        assertEquals("Patched", read["application.label"])
        assertEquals("example.app", read["manifest.package"])
    }

    @Test fun `a missing string is added`() {
        val edited = AxmlEditor.setString(manifest, "manifest", "versionName", "1.2.3")
        assertTrue(edited.inserted)
        val read = attributes(edited.bytes)
        assertEquals("1.2.3", read["manifest.versionName"])
        assertEquals(7, read["manifest.versionCode"])
        assertEquals("example.app", read["manifest.package"])
        assertEquals(24, read["uses-sdk.minSdkVersion"])
    }

    @Test fun `a string already in the pool is reused`() {
        val edited = AxmlEditor.setString(manifest, "application", "label", "example.app")
        assertEquals("example.app", attributes(edited.bytes)["application.label"])
    }

    @Test fun `values that are not allowed are refused`() {
        for (call in listOf<() -> Any>(
            { AxmlEditor.setInt(manifest, "application", "minSdkVersion", 1) },        // wrong element
            { AxmlEditor.setInt(manifest, "uses-sdk", "debuggable", 1) },              // not an integer attribute
            { AxmlEditor.setInt(manifest, "uses-sdk", "minSdkVersion", -1) },
            { AxmlEditor.setString(manifest, "application", "name", "x") },
            { AxmlEditor.setString(manifest, "application", "label", "") },
            { AxmlEditor.setString(manifest, "application", "label", "café") },
            { AxmlEditor.setString(manifest, "application", "label", "x".repeat(201)) },
            { AxmlEditor.setInt(AxmlFixtures.manifestWithSdk(withSdk = false), "uses-sdk", "minSdkVersion", 24) }, // no such element
            { AxmlEditor.setInt(ByteArray(100), "uses-sdk", "minSdkVersion", 24) },
        )) {
            assertThrows(IllegalArgumentException::class.java) { call() }
        }
    }

    @Test fun `booleans still behave as before on the same document`() {
        val edited = AxmlEditor.setBoolean(manifest, "application", "debuggable", true)
        assertTrue(edited.inserted)
        assertNull(edited.before)
    }

    private fun apk(): File {
        val file = File(dir, "app.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(manifest); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(PatchFixtures.dex()); zip.closeEntry()
        }
        return file
    }

    @Test fun `the patch engine applies integer and string changes together and records them`() {
        val sha = PatchFixtures.sha(manifest)
        val out = File(dir, "out.apk")
        val set = PatchSet(
            "values", "variant",
            listOf(
                PatchOp.SetManifestInt(sha, "uses-sdk", "minSdkVersion", 26),
                PatchOp.SetManifestInt(sha, "uses-sdk", "targetSdkVersion", 34),
                PatchOp.SetManifestString(sha, "application", "label", "Variant"),
                PatchOp.SetManifestBoolean(sha, "application", "debuggable", true),
            )
        )
        val provenance = ApkPatcher.apply(apk(), set, emptyMap(), out, signing = null)
        val read = attributes(PatchFixtures.readEntry(out, "AndroidManifest.xml")!!)
        assertEquals(26, read["uses-sdk.minSdkVersion"])
        assertEquals(34, read["uses-sdk.targetSdkVersion"])
        assertEquals("Variant", read["application.label"])
        val detail = provenance.applied.single().detail!!
        assertTrue(detail, detail.contains("android:minSdkVersion = 26 (was 24)"))
        assertTrue(detail, detail.contains("android:targetSdkVersion = 34 (added)"))
        assertTrue(detail, detail.contains("android:label = \"Variant\" (was App)"))
    }

    @Test fun `validation accepts only allowlisted names and sane values`() {
        val sha = "a".repeat(64)
        fun set(vararg ops: PatchOp) = PatchSet("p", "d", ops.toList())
        set(PatchOp.SetManifestInt(sha, "uses-sdk", "minSdkVersion", 24), PatchOp.SetManifestString(sha, "application", "label", "x")).validate()
        for (bad in listOf<PatchOp>(
            PatchOp.SetManifestInt(sha, "application", "minSdkVersion", 24),
            PatchOp.SetManifestInt(sha, "uses-sdk", "minSdkVersion", -5),
            PatchOp.SetManifestInt("short", "uses-sdk", "minSdkVersion", 24),
            PatchOp.SetManifestString(sha, "application", "name", "x"),
            PatchOp.SetManifestString(sha, "application", "label", ""),
            PatchOp.SetManifestString(sha, "application", "label", "tab\there"),
        )) {
            assertThrows(bad.toString(), IllegalArgumentException::class.java) { set(bad).validate() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            set(PatchOp.SetManifestInt(sha, "uses-sdk", "minSdkVersion", 24), PatchOp.SetManifestString("b".repeat(64), "application", "label", "x")).validate()
        }
    }

    @Test fun `the patch document can carry both operations and refuses malformed ones`() {
        val sha = PatchFixtures.sha(manifest)
        fun doc(vararg ops: String) = """{"format":"rifling-patch-set-1","id":"m","description":"d","ops":[${ops.joinToString(",")}]}""".toByteArray()
        val int = """{"type":"manifestInt","path":"AndroidManifest.xml","expectedSha256":"$sha","element":"uses-sdk","attribute":"minSdkVersion","value":26}"""
        val str = """{"type":"manifestString","path":"AndroidManifest.xml","expectedSha256":"$sha","element":"application","attribute":"label","value":"Variant"}"""
        val ops = PatchBundleReader.read(doc(int, str)).patchSet.ops
        assertEquals(26, (ops[0] as PatchOp.SetManifestInt).value)
        assertEquals("Variant", (ops[1] as PatchOp.SetManifestString).value)
        for (bad in listOf(
            int.replace("\"value\":26", "\"value\":\"26\""),
            int.replace("\"value\":26", "\"value\":-1"),
            int.replace("\"value\":26", "\"value\":99999999999"),
            int.replace("AndroidManifest.xml", "classes.dex"),
            str.replace("\"value\":\"Variant\"", "\"value\":5"),
            str.dropLast(1) + ""","extra":1}""",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { PatchBundleReader.read(doc(bad)) }
        }
    }
}
