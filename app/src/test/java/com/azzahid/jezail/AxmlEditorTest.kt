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

    private fun manifest(styleCount: Int = 0, withMap: Boolean = true, applicationName: String = "application") =
        AxmlFixtures.manifest(styleCount, withMap, applicationName)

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

    private fun readIntentFilters(bytes: ByteArray): List<List<Pair<String, Map<String, String>>>> {
        val parser = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
        val result = mutableListOf<List<Pair<String, Map<String, String>>>>()
        var current: MutableList<Pair<String, Map<String, String>>>? = null
        var event = parser.eventType
        while (event != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (event == AndroidBinXmlParser.EVENT_START_ELEMENT) {
                when (parser.name) {
                    "intent-filter" -> current = mutableListOf()
                    "action", "category", "data" -> current?.add(
                        parser.name to (0 until parser.attributeCount).associate { i ->
                            parser.getAttributeName(i) to parser.getAttributeStringValue(i)
                        }
                    )
                }
            } else if (event == AndroidBinXmlParser.EVENT_END_ELEMENT && parser.name == "intent-filter") {
                current?.let { result += it.toList() }
                current = null
            }
            event = parser.next()
        }
        return result
    }

    @Test fun `activity aliases can be added updated and removed without losing target components`() {
        val original = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".Main"), emptyList())
        val added = AxmlEditor.setActivityAlias(
            original, "add", ".Shortcut", ".Main", enabled = true, exported = true,
            label = "Shortcut", permission = "example.permission.LAUNCH",
        )
        val alias = AxmlEditor.patchableComponentDeclarations(added.bytes).single { it.type == "activity-alias" }
        assertEquals("example.app.Shortcut", alias.name)
        assertTrue(alias.enabled)
        val updated = AxmlEditor.setActivityAlias(
            added.bytes, "update", "example.app.Shortcut", "example.app.Main", enabled = false, exported = false,
            label = "Updated shortcut", permission = "example.permission.UPDATED",
        )
        val changed = AxmlEditor.patchableComponentDeclarations(updated.bytes)
        assertTrue(changed.any { it.type == "activity" && it.name == "example.app.Main" })
        assertFalse(changed.single { it.type == "activity-alias" }.enabled)
        val removed = AxmlEditor.setActivityAlias(
            updated.bytes, "remove", "example.app.Shortcut", null, null, null, null, null,
        )
        assertTrue(AxmlEditor.patchableComponentDeclarations(removed.bytes).none { it.type == "activity-alias" })
        assertTrue(AxmlEditor.patchableComponentDeclarations(removed.bytes).any { it.type == "activity" })
    }

    @Test fun `activity alias creation rejects missing and ambiguous targets`() {
        val original = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".Main", "example.app.Main"), emptyList())
        assertThrows(IllegalArgumentException::class.java) {
            AxmlEditor.setActivityAlias(original, "add", ".Shortcut", ".Missing", null, null, null, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AxmlEditor.setActivityAlias(original, "add", ".Shortcut", ".Main", null, null, null, null)
        }
    }

    @Test fun `intent filters can be appended replaced and removed on an exact component`() {
        val original = AxmlFixtures.manifestWithIntentFilter()
        val added = AxmlEditor.setIntentFilter(
            original, "activity", "example.app.HomeActivity", 1, "add",
            actions = listOf("android.intent.action.VIEW"),
            categories = listOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
            dataRules = listOf(mapOf("scheme" to "https", "host" to "example.org", "pathPrefix" to "/open", "schemeSpecificPart" to "user@host", "pathAdvancedPattern" to "/v[0-9]+", "pathSuffix" to ".json", "sspSuffix" to "tail")),
        )
        val afterAdd = readIntentFilters(added.bytes)
        assertEquals(2, afterAdd.size)
        assertEquals("android.intent.action.VIEW", afterAdd[1].single { it.first == "action" }.second["name"])
        assertEquals("example.org", afterAdd[1].single { it.first == "data" }.second["host"])
        assertEquals("/v[0-9]+", afterAdd[1].single { it.first == "data" }.second["pathAdvancedPattern"])
        assertEquals("user@host", afterAdd[1].single { it.first == "data" }.second["schemeSpecificPart"])
        val replaced = AxmlEditor.setIntentFilter(
            added.bytes, "activity", "example.app.HomeActivity", 0, "replace",
            actions = listOf("example.action.REPLACED"), categories = listOf("example.category.TEST"),
            dataRules = emptyList(),
        )
        assertEquals("example.action.REPLACED", readIntentFilters(replaced.bytes)[0].single { it.first == "action" }.second["name"])
        val removed = AxmlEditor.setIntentFilter(
            replaced.bytes, "activity", "example.app.HomeActivity", 0, "remove",
            actions = emptyList(), categories = emptyList(), dataRules = emptyList(),
        )
        assertEquals(1, readIntentFilters(removed.bytes).size)
        assertEquals("android.intent.action.VIEW", readIntentFilters(removed.bytes).single().single { it.first == "action" }.second["name"])
    }

    @Test fun `adaptive icon layers resolve only resource-backed drawable references`() {
        val bytes = AxmlFixtures.adaptiveIconWithLayers(0x7f010001, 0x7f010002)
        val layers = AxmlEditor.adaptiveIconLayers(bytes)
        assertEquals(listOf("background", "foreground"), layers.map { it.element })
        assertEquals(listOf(0x7f010001, 0x7f010002), layers.map { it.resourceId })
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

    @Test fun `component declarations expose literal activities and providers with default enabled state`() {
        val bytes = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".HomeActivity"), listOf("example.app.StoreProvider"))
        val components = AxmlEditor.patchableComponentDeclarations(bytes)
        assertEquals(
            listOf(
                AxmlEditor.PatchableManifestComponent("activity", "example.app.HomeActivity", true),
                AxmlEditor.PatchableManifestComponent("provider", "example.app.StoreProvider", true),
            ),
            components,
        )
    }

    @Test fun `all four component kinds are discoverable`() {
        val bytes = AxmlFixtures.manifestWithComponents(
            "example.app.App", listOf(".HomeActivity"), listOf(".StoreProvider"),
            services = listOf(".SyncService"), receivers = listOf(".BootReceiver"),
        )
        assertEquals(
            setOf("activity", "service", "receiver", "provider"),
            AxmlEditor.patchableComponentDeclarations(bytes).map { it.type }.toSet(),
        )
    }

    @Test fun `component enabled state is changed on the exact named declaration`() {
        val bytes = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".HomeActivity"), listOf("example.app.StoreProvider"))
        val edited = AxmlEditor.setComponentEnabled(bytes, "activity", "example.app.HomeActivity", false)
        assertTrue(edited.inserted)
        assertNull(edited.before)
        val component = AxmlEditor.patchableComponentDeclarations(edited.bytes)
            .single { it.type == "activity" }
        assertFalse(component.enabled)
        assertTrue(AxmlEditor.patchableComponentDeclarations(edited.bytes).single { it.type == "provider" }.enabled)
        val again = AxmlEditor.setComponentEnabled(edited.bytes, "activity", "example.app.HomeActivity", true)
        assertEquals(false, again.before)
        assertFalse(again.inserted)
        assertTrue(AxmlEditor.patchableComponentDeclarations(again.bytes).single { it.type == "activity" }.enabled)
    }

    @Test fun `component editor refuses missing ambiguous and unsupported targets`() {
        val bytes = AxmlFixtures.manifestWithComponents("example.app.App", listOf(".HomeActivity", "example.app.HomeActivity"), emptyList())
        assertThrows(IllegalArgumentException::class.java) {
            AxmlEditor.setComponentEnabled(bytes, "activity", "example.app.MissingActivity", false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AxmlEditor.setComponentEnabled(bytes, "activity", "example.app.HomeActivity", false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AxmlEditor.setComponentEnabled(bytes, "application", "example.app.App", false)
        }
    }

    @Test fun `the input array is never modified`() {
        val before = manifest()
        val copy = before.copyOf()
        AxmlEditor.setBoolean(before, "application", "debuggable", true)
        AxmlEditor.setBoolean(before, "application", "allowBackup", true)
        assertArrayEquals(copy, before)
    }
}
