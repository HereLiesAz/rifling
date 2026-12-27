package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.ResourceTablePatchSetGenerator
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.graphics.AndroidColor
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceTablePatchTest {
    private fun apk(): java.io.File {
        val table = TableBlock.createEmpty()
        val pkg = table.getOrCreatePackage(0x7f, "example.app")
        pkg.getOrCreate("", "string", "welcome").setDataAsString("Hello")
        pkg.getOrCreate("", "color", "accent").setDataAsColor(AndroidColor.parseHex("#123456"))
        val file = Files.createTempFile("resource-table", ".apk").toFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("resources.arsc"))
            zip.write(table.bytes)
            zip.closeEntry()
        }
        return file
    }

    @Test fun `literal strings and colors are discovered with their exact resource qualifiers`() {
        val apk = apk()
        try {
            val values = ResourceTablePatchSetGenerator.discover(apk)
            assertTrue(values.any { it.packageName == "example.app" && it.type == "string" && it.name == "welcome" && it.value == "Hello" })
            assertTrue(values.any { it.packageName == "example.app" && it.type == "color" && it.name == "accent" && it.value.equals("#123456", true) })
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
            val value = patched.getPackages("example.app").next().getResource("string", "welcome").get().dataAsString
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
            assertEquals("#AABBCC", entry.dataAsColor.toString())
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
