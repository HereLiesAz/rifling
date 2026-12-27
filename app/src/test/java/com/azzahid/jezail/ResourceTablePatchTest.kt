package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.AdaptiveIconPatchSetGenerator
import com.azzahid.jezail.core.data.models.ResourceTablePatchSetGenerator
import com.azzahid.jezail.features.managers.AxmlEditor
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.value.ValueType
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceTablePatchTest {
    /** ARSCLib 1.4.0 needs the table and nested package chunks refreshed before serialization. */
    private fun serializedTable(table: TableBlock): ByteArray {
        table.refreshFull()
        val bytes = table.getBytes()
        require(bytes.size >= 12) { "The ARSCLib fixture did not serialize a resource table" }
        val parsed = TableBlock.load(ByteArrayInputStream(bytes))
        require(parsed.getPackages().hasNext()) { "The serialized fixture has no resource package" }
        return bytes
    }
    private fun apk(): java.io.File {
        val table = TableBlock.createEmpty()
        val pkg = table.newPackage(0x7f, "example.app")
        pkg.getOrCreate("", "string", "welcome").setValueAsString("Hello")
        pkg.getOrCreate("", "color", "accent").setValueAsRaw(ValueType.COLOR_ARGB8, 0xff123456.toInt())
        val file = Files.createTempFile("resource-table", ".apk").toFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("resources.arsc"))
            zip.write(serializedTable(table))
            zip.closeEntry()
        }
        return file
    }

    @Test fun `vector adaptive icon layers can be replaced by a registered five-density raster family`() {
        val table = TableBlock.createEmpty()
        val pkg = table.newPackage(0x7f, "example.app")
        pkg.getOrCreate("", "drawable", "vector_layer").setValueAsString("res/drawable/vector_layer.xml")
        val vectorId = pkg.getResource("drawable", "vector_layer").resourceId
        val file = Files.createTempFile("adaptive-vector", ".apk").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun put(path: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                }
                put("resources.arsc", serializedTable(table))
                put("res/mipmap-anydpi-v26/ic_launcher.xml", AxmlFixtures.adaptiveIconWithLayers(vectorId, vectorId))
                put("res/drawable/vector_layer.xml", AxmlFixtures.vectorDrawable())
            }
            val layer = AdaptiveIconPatchSetGenerator.discover(file).single { it.layer == "foreground" }
            assertTrue(layer.isVector)
            val replacements = AdaptiveIconPatchSetGenerator.DENSITIES.associateWith { density -> "replacement-$density".toByteArray() }
            val bundle = PatchBundleReader.read(
                AdaptiveIconPatchSetGenerator.renderNewRasterLayer(file, layer, "png", replacements).toByteArray(),
            )
            assertEquals(7, bundle.patchSet.ops.size)
            val tableOp = bundle.patchSet.ops.filterIsInstance<PatchOp.ReplaceEntry>().single { it.path == "resources.arsc" }
            val iconOp = bundle.patchSet.ops.filterIsInstance<PatchOp.ReplaceEntry>().single { it.path.endsWith("ic_launcher.xml") }
            val updatedTable = TableBlock.load(ByteArrayInputStream(bundle.contents.getValue(tableOp.contentId)))
            val updatedIcon = bundle.contents.getValue(iconOp.contentId)
            val newId = AxmlEditor.adaptiveIconLayers(updatedIcon).single { it.element == "foreground" }.resourceId
            val resource = updatedTable.getResource(newId)
            assertEquals("drawable", resource.getType())
            assertTrue(resource.getName().startsWith("rifling_ic_launcher_foreground"))
            val additions = bundle.patchSet.ops.filterIsInstance<PatchOp.AddEntry>()
            assertEquals(5, additions.size)
            assertTrue(additions.all { bundle.contents.getValue(it.contentId).isNotEmpty() })
        } finally {
            file.delete()
        }
    }

    @Test fun `adaptive icon raster layers resolve resource IDs to their density families`() {
        val table = TableBlock.createEmpty()
        val pkg = table.newPackage(0x7f, "example.app")
        pkg.getOrCreate("", "mipmap", "icon_bg").setValueAsString("resource")
        pkg.getOrCreate("", "mipmap", "icon_fg").setValueAsString("resource")
        val backgroundId = pkg.getResource("mipmap", "icon_bg").resourceId
        val foregroundId = pkg.getResource("mipmap", "icon_fg").resourceId
        val file = Files.createTempFile("adaptive-icon", ".apk").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun put(path: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
                }
                put("resources.arsc", serializedTable(table))
                put("res/mipmap-anydpi-v26/ic_launcher.xml", AxmlFixtures.adaptiveIconWithLayers(backgroundId, foregroundId))
                listOf("mdpi", "xhdpi").forEach { density ->
                    put("res/mipmap-$density/icon_bg.png", byteArrayOf(1, 2, 3))
                    put("res/mipmap-$density/icon_fg.png", byteArrayOf(4, 5, 6))
                }
            }
            val layers = AdaptiveIconPatchSetGenerator.discover(file)
            assertEquals(setOf("background", "foreground"), layers.map { it.layer }.toSet())
            assertTrue(layers.all { it.paths.size == 2 })
            assertTrue(layers.all { it.iconName == "ic_launcher" })
        } finally {
            file.delete()
        }
    }

    @Test fun `literal strings and colors are discovered with their exact resource qualifiers`() {
        val apk = apk()
        try {
            val values = ResourceTablePatchSetGenerator.discover(apk)
            assertTrue(values.any { it.packageName == "example.app" && it.type == "string" && it.name == "welcome" && it.value == "Hello" })
            assertTrue(values.any { it.packageName == "example.app" && it.type == "color" && it.name == "accent" && it.value.equals("#ff123456", true) })
        } finally {
            apk.delete()
        }
    }

    @Test fun `a string edit preserves the resource identity and is encoded as a hash-bound table replacement`() {
        val apk = apk()
        try {
            val candidate = ResourceTablePatchSetGenerator.discover(apk).single { it.type == "string" }
            val bundle = PatchBundleReader.read(ResourceTablePatchSetGenerator.render(apk, candidate, "Welcome back").toByteArray())
            assertEquals("resources.arsc", bundle.patchSet.ops.single().path)
            val patched = TableBlock.load(ByteArrayInputStream(bundle.contents.values.single()))
            val value = patched.getPackages("example.app").next().getResource("string", "welcome").get().resValue.valueAsString
            assertEquals("Welcome back", value)
        } finally {
            apk.delete()
        }
    }

    @Test fun `a color edit validates color syntax and preserves the selected resource configuration`() {
        val apk = apk()
        try {
            val candidate = ResourceTablePatchSetGenerator.discover(apk).single { it.type == "color" }
            assertThrows(IllegalArgumentException::class.java) {
                ResourceTablePatchSetGenerator.render(apk, candidate, "not-a-color")
            }
            val bundle = PatchBundleReader.read(ResourceTablePatchSetGenerator.render(apk, candidate, "#AABBCC").toByteArray())
            val patched = TableBlock.load(ByteArrayInputStream(bundle.contents.values.single()))
            val entry = patched.getPackages("example.app").next().getResource("color", "accent").get()
            assertEquals(0xffaabbcc.toInt(), entry.resValue.data)
        } finally {
            apk.delete()
        }
    }

    @Test fun `a stale resource candidate is rejected`() {
        val apk = apk()
        try {
            val candidate = ResourceTablePatchSetGenerator.discover(apk).single { it.type == "string" }.copy(value = "stale")
            assertThrows(IllegalArgumentException::class.java) {
                ResourceTablePatchSetGenerator.render(apk, candidate, "Changed")
            }
        } finally {
            apk.delete()
        }
    }
}
