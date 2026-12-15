package com.azzahid.jezail

import com.android.apksig.internal.apk.AndroidBinXmlParser
import com.azzahid.jezail.features.managers.AxmlEditor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * P3.4-P3.6: setting a boolean attribute in a compiled manifest. Fixtures are hand-built binary XML; results are read back
 * with apksig's own `AndroidBinXmlParser`, an implementation independent of the editor.
 */
class AxmlEditorTest {
    private val ns = AxmlEditor.ANDROID_NS
    private val labelId = 0x01010001
    private val allowBackupId = 0x01010280

    private class Out { val s = ByteArrayOutputStream()
        fun u8(v: Int) = s.write(v)
        fun u16(v: Int) { s.write(v and 255); s.write(v shr 8 and 255) }
        fun u32(v: Int) { u16(v and 0xffff); u16(v ushr 16) }
        fun bytes(b: ByteArray) = s.write(b)
        fun size() = s.size()
        fun toByteArray(): ByteArray = s.toByteArray()
    }

    private fun utf8(text: String): ByteArray = Out().apply { u8(text.length); u8(text.length); bytes(text.toByteArray()); u8(0) }.toByteArray()

    private fun pool(strings: List<String>, styleCount: Int = 0): ByteArray {
        val data = Out()
        val offsets = strings.map { data.size().also { _ -> data.bytes(utf8(it)) } }
        while (data.size() % 4 != 0) data.u8(0)
        val start = 28 + 4 * strings.size
        return Out().apply {
            u16(1); u16(28); u32(start + data.size()); u32(strings.size); u32(styleCount); u32(0x100); u32(start); u32(0)
            offsets.forEach { u32(it) }; bytes(data.toByteArray())
        }.toByteArray()
    }

    private fun map(ids: List<Int>) = Out().apply { u16(0x180); u16(8); u32(8 + 4 * ids.size); ids.forEach { u32(it) } }.toByteArray()

    private fun node(type: Int, body: Out.() -> Unit): ByteArray {
        val inner = Out().apply(body)
        return Out().apply { u16(type); u16(16); u32(16 + inner.size()); u32(7); u32(-1); bytes(inner.toByteArray()) }.toByteArray()
    }

    private fun attr(ns: Int, name: Int, raw: Int, type: Int, data: Int) = Out().apply {
        u32(ns); u32(name); u32(raw); u16(8); u8(0); u8(type); u32(data)
    }.toByteArray()

    private fun startElement(name: Int, vararg attrs: ByteArray, idIndex: Int = 0) = node(0x102) {
        u32(-1); u32(name); u16(20); u16(20); u16(attrs.size); u16(idIndex); u16(0); u16(0)
        attrs.forEach { bytes(it) }
    }

    private fun endElement(name: Int) = node(0x103) { u32(-1); u32(name) }

    /**
     * `<manifest package="example.app" xmlns:android=...><application android:label="App" android:allowBackup="false"/>`.
     * Strings 0-1 carry resource ids (label, allowBackup); the rest do not.
     */
    private fun manifest(styleCount: Int = 0, withMap: Boolean = true, applicationName: String = "application"): ByteArray {
        val strings = listOf("label", "allowBackup", "android", ns, "manifest", applicationName, "package", "example.app", "App")
        val body = Out()
        body.bytes(pool(strings, styleCount))
        if (withMap) body.bytes(map(listOf(labelId, allowBackupId)))
        body.bytes(node(0x100) { u32(2); u32(3) })
        body.bytes(startElement(4, attr(-1, 6, 7, 3, 7)))
        body.bytes(startElement(5, attr(3, 0, 8, 3, 8), attr(3, 1, -1, 0x12, 0)))
        body.bytes(endElement(5)); body.bytes(endElement(4))
        body.bytes(node(0x101) { u32(2); u32(3) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /** Attribute (name, boolean-or-string value) pairs of every element, read with apksig's parser. */
    private fun read(bytes: ByteArray): Map<String, List<Triple<String, Int, String>>> {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
        val result = linkedMapOf<String, List<Triple<String, Int, String>>>()
        var event = parser.eventType
        while (event != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (event == AndroidBinXmlParser.EVENT_START_ELEMENT) {
                result[parser.name] = (0 until parser.attributeCount).map { i ->
                    val shown = when (parser.getAttributeValueType(i)) {
                        AndroidBinXmlParser.VALUE_TYPE_BOOLEAN -> parser.getAttributeBooleanValue(i).toString()
                        AndroidBinXmlParser.VALUE_TYPE_STRING -> parser.getAttributeStringValue(i)
                        else -> "?"
                    }
                    Triple(parser.getAttributeName(i), parser.getAttributeNameResourceId(i), shown)
                }
            }
            event = parser.next()
        }
        return result
    }

    @Test fun `the fixture reads back as built`() {
        val doc = read(manifest())
        assertEquals(listOf(Triple("package", 0, "example.app")), doc["manifest"])
        assertEquals(listOf(Triple("label", labelId, "App"), Triple("allowBackup", allowBackupId, "false")), doc["application"])
    }

    @Test fun `an existing attribute is changed in place and nothing else moves`() {
        val before = manifest()
        val edited = AxmlEditor.setBoolean(before, "application", "allowBackup", true)
        assertEquals(false, edited.before)
        assertFalse(edited.inserted)
        assertEquals(before.size, edited.bytes.size)
        assertEquals("true", read(edited.bytes)["application"]!!.single { it.first == "allowBackup" }.third)
        assertEquals("App", read(edited.bytes)["application"]!!.single { it.first == "label" }.third)
        val differing = before.indices.count { before[it] != edited.bytes[it] }
        assertTrue("only the attribute's value fields differ, got $differing", differing <= 8)
    }

    @Test fun `setting the value it already has leaves the document equivalent`() {
        val once = AxmlEditor.setBoolean(manifest(), "application", "allowBackup", false)
        assertEquals(false, once.before)
        assertEquals(read(manifest()), read(once.bytes))
    }

    @Test fun `an absent attribute is inserted in resource id order and the strings after it are renumbered`() {
        val before = manifest()
        val edited = AxmlEditor.setBoolean(before, "application", "debuggable", true)
        assertTrue(edited.inserted)
        assertNull(edited.before)
        val doc = read(edited.bytes)
        // label (0x01010001) < debuggable (0x0101000f) < allowBackup (0x01010280)
        assertEquals(
            listOf(Triple("label", labelId, "App"), Triple("debuggable", 0x0101000f, "true"), Triple("allowBackup", allowBackupId, "false")),
            doc["application"]
        )
        assertEquals("every later string reference still resolves", listOf(Triple("package", 0, "example.app")), doc["manifest"])
        // one 20-byte attribute, one 4-byte pool offset, one 4-byte resource id, the 13 bytes of the new string (padded to 4)
        val delta = edited.bytes.size - before.size
        assertTrue("grew by $delta", delta in 41..44)
        assertEquals(0, edited.bytes.size % 4)
    }

    @Test fun `a false value is written as false`() {
        val edited = AxmlEditor.setBoolean(manifest(), "application", "debuggable", false)
        assertEquals("false", read(edited.bytes)["application"]!!.single { it.first == "debuggable" }.third)
    }

    @Test fun `editing twice is stable`() {
        val first = AxmlEditor.setBoolean(manifest(), "application", "debuggable", true)
        val second = AxmlEditor.setBoolean(first.bytes, "application", "debuggable", true)
        assertFalse(second.inserted)
        assertEquals(true, second.before)
        assertArrayEquals(first.bytes, second.bytes)
    }

    @Test fun `several attributes can be set one after another`() {
        var bytes = manifest()
        for (name in listOf("debuggable", "usesCleartextTraffic", "testOnly", "extractNativeLibs")) {
            bytes = AxmlEditor.setBoolean(bytes, "application", name, true).bytes
        }
        val application = read(bytes)["application"]!!
        assertEquals(listOf("label", "debuggable", "testOnly", "allowBackup", "extractNativeLibs", "usesCleartextTraffic"), application.map { it.first })
        assertEquals(listOf(labelId, 0x0101000f, 0x01010272, allowBackupId, 0x010104ea, 0x010104ec), application.map { it.second })
        assertEquals(listOf("example.app"), read(bytes)["manifest"]!!.map { it.third })
        assertEquals("App", application.first().third)
    }

    @Test fun `only allowlisted attributes and elements are accepted`() {
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(), "application", "name", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(), "application", "allowBackup\u0000", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(), "manifest", "debuggable", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(), "activity", "debuggable", true) }
    }

    @Test fun `a manifest without the element, the namespace or a resource map is refused`() {
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(applicationName = "other"), "application", "debuggable", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(withMap = false), "application", "debuggable", true) }
    }

    @Test fun `styled pools, garbage and truncation are refused rather than rewritten`() {
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(manifest(styleCount = 1), "application", "debuggable", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(ByteArray(100), "application", "debuggable", true) }
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean("<manifest/>".toByteArray().copyOf(64), "application", "debuggable", true) }
        val whole = manifest()
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(whole.copyOf(whole.size - 4), "application", "debuggable", true) }
        val badChunk = whole.copyOf()
        ByteBuffer.wrap(badChunk).order(ByteOrder.LITTLE_ENDIAN).putInt(whole.size - 20, 3) // the last chunk's size field: not a multiple of four
        assertThrows(IllegalArgumentException::class.java) { AxmlEditor.setBoolean(badChunk, "application", "debuggable", true) }
    }

    @Test fun `the input array is never modified`() {
        val before = manifest()
        val copy = before.copyOf()
        AxmlEditor.setBoolean(before, "application", "debuggable", true)
        AxmlEditor.setBoolean(before, "application", "allowBackup", true)
        assertArrayEquals(copy, before)
    }
}
