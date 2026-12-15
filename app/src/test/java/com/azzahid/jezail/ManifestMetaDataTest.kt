package com.azzahid.jezail

import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.AxmlEditor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** `<meta-data>` inside `<application>`, read back with apksig's independent binary-XML parser. */
class ManifestMetaDataTest {
    private lateinit var dir: File
    private val one = AxmlFixtures.manifestWithMetaData(listOf("k.one" to "v1"))

    @Before fun setup() { dir = Files.createTempDirectory("manifest-meta").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    /** meta-data (name to value) in document order, and the element sequence. */
    private fun read(bytes: ByteArray): Pair<List<Pair<String, String>>, List<String>> {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
        val meta = ArrayList<Pair<String, String>>()
        val elements = ArrayList<String>()
        var event = parser.eventType
        while (event != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (event == AndroidBinXmlParser.EVENT_START_ELEMENT) {
                elements += parser.name
                if (parser.name == "meta-data") {
                    var name = ""; var value = ""
                    for (i in 0 until parser.attributeCount) when (parser.getAttributeName(i)) {
                        "name" -> name = parser.getAttributeStringValue(i)
                        "value" -> value = parser.getAttributeStringValue(i)
                    }
                    meta += name to value
                }
            }
            event = parser.next()
        }
        return meta to elements
    }

    @Test fun `an element is added after the existing ones inside application`() {
        val (meta, elements) = read(AxmlEditor.setMetaData(one, "k.two", "v2"))
        assertEquals(listOf("k.one" to "v1", "k.two" to "v2"), meta)
        assertEquals(listOf("manifest", "application", "meta-data", "meta-data"), elements)
    }

    @Test fun `an element is added to a manifest that has no name or value attribute yet`() {
        val (meta, elements) = read(AxmlEditor.setMetaData(AxmlFixtures.manifest(), "k.new", "hello"))
        assertEquals(listOf("k.new" to "hello"), meta)
        assertEquals(listOf("manifest", "application", "meta-data"), elements)
    }

    @Test fun `an existing string value is changed and the rest stays`() {
        val two = AxmlFixtures.manifestWithMetaData(listOf("k.one" to "v1", "k.two" to "v2"))
        val (meta, _) = read(AxmlEditor.setMetaData(two, "k.two", "changed"))
        assertEquals(listOf("k.one" to "v1", "k.two" to "changed"), meta)
    }

    @Test fun `an element is dropped`() {
        val two = AxmlFixtures.manifestWithMetaData(listOf("k.one" to "v1", "k.two" to "v2"))
        val (meta, elements) = read(AxmlEditor.setMetaData(two, "k.one", null))
        assertEquals(listOf("k.two" to "v2"), meta)
        assertEquals(listOf("manifest", "application", "meta-data"), elements)
    }

    @Test fun `no change and impossible changes are refused`() {
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setMetaData(one, "k.one", "v1") }        // same value
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setMetaData(one, "k.absent", null) }     // nothing to drop
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setMetaData(AxmlFixtures.manifest(), "k.absent", null) }
        for (bad in listOf("", "has space", "a/b", "x".repeat(128), "café")) {
            assertThrows(bad, IllegalArgumentException::class.java) { AxmlEditor.setMetaData(one, bad, "v") }
        }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setMetaData(one, "k.x", "") }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setMetaData(one, "k.x", "tab\there") }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setMetaData(ByteArray(100), "k.x", "v") }
    }

    private fun apk(bytes: ByteArray): File {
        val file = File(dir, "app.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(bytes); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(PatchFixtures.dex()); zip.closeEntry()
        }
        return file
    }

    @Test fun `the patch engine applies meta-data changes in order and records them`() {
        val sha = PatchFixtures.sha(one)
        val out = File(dir, "out.apk")
        val set = PatchSet(
            "meta", "d",
            listOf(
                PatchOp.SetManifestMetaData(sha, "k.two", "v2"),
                PatchOp.SetManifestMetaData(sha, "k.one", "v1b"),
                PatchOp.SetManifestString(sha, "application", "label", "Meta"),
            )
        )
        val provenance = ApkPatcher.apply(apk(one), set, emptyMap(), out, signing = null)
        val (meta, _) = read(PatchFixtures.readEntry(out, "AndroidManifest.xml")!!)
        assertEquals(listOf("k.one" to "v1b", "k.two" to "v2"), meta)
        val detail = provenance.applied.single().detail!!
        assertTrue(detail, detail.contains("<meta-data k.two> = \"v2\""))
    }

    @Test fun `validation and the document reader`() {
        val sha = PatchFixtures.sha(one)
        fun set(vararg ops: PatchOp) = PatchSet("p", "d", ops.toList())
        set(PatchOp.SetManifestMetaData(sha, "k.one", "v"), PatchOp.SetManifestMetaData(sha, "k.two", null)).validate()
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SetManifestMetaData(sha, "bad name", "v")).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SetManifestMetaData(sha, "k", "")).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SetManifestMetaData("short", "k", "v")).validate() }

        fun doc(op: String) = """{"format":"rifling-patch-set-1","id":"m","description":"d","ops":[$op]}""".toByteArray()
        val add = """{"type":"manifestMetaData","path":"AndroidManifest.xml","expectedSha256":"$sha","name":"k.one","value":"v"}"""
        val drop = add.replace("\"value\":\"v\"", "\"value\":null")
        assertEquals("v", (PatchBundleReader.read(doc(add)).patchSet.ops.single() as PatchOp.SetManifestMetaData).value)
        assertEquals(null, (PatchBundleReader.read(doc(drop)).patchSet.ops.single() as PatchOp.SetManifestMetaData).value)
        for (bad in listOf(
            add.replace("\"value\":\"v\"", "\"value\":5"),
            add.replace(",\"value\":\"v\"", ""),
            add.replace("AndroidManifest.xml", "classes.dex"),
            add.dropLast(1) + ""","extra":1}""",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { PatchBundleReader.read(doc(bad)) }
        }
    }
}
