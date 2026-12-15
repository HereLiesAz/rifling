package com.azzahid.jezail

import com.azzahid.jezail.features.managers.ApkArchive
import com.azzahid.jezail.features.managers.SplitApkMerger
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Merging split APKs and normalising the result, on small hand-built archives. */
class SplitApkMergerTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("split-merge").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // ---- fixtures ---------------------------------------------------------------------------------------------------------

    private fun apk(name: String, pkg: String = "com.example.app", version: Int = 7, split: String? = null, launcher: Boolean = true, files: Map<String, ByteArray> = emptyMap()): File {
        val module = ApkModule()
        module.setModuleName(name.removeSuffix(".apk"))
        val manifest = AndroidManifestBlock()
        val root = manifest.getOrCreateElement("manifest")
        manifest.packageName = pkg
        manifest.versionCode = version
        if (split != null) manifest.setSplit(split, true)
        if (split == null && launcher) {
            // A base is recognised by its launcher activity.
            val activity = root.newElement("application").newElement("activity")
            activity.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("com.example.app.Main")
            val filter = activity.newElement("intent-filter")
            filter.newElement("action").getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("android.intent.action.MAIN")
            filter.newElement("category").getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("android.intent.category.LAUNCHER")
        }
        module.setManifest(manifest)
        for ((entry, bytes) in files) module.add(ByteInputSource(bytes, entry))
        val file = File(dir, name)
        module.writeApk(file)
        module.close()
        return file
    }

    private fun zip(name: String, entries: Map<String, ByteArray>): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { z ->
            for ((entry, bytes) in entries) {
                z.putNextEntry(ZipEntry(entry)); z.write(bytes); z.closeEntry()
            }
        }
        return file
    }

    private fun merge(vararg inputs: File, out: String = "out.apk"): SplitApkMerger.Merged =
        SplitApkMerger.merge(inputs.toList(), File(dir, out), File(dir, "scratch"))

    private fun names(file: File): Set<String> = ZipFile(file).use { z -> z.entries().asSequence().map { it.name }.toSet() }

    private fun refused(vararg inputs: File): String =
        assertThrows(IllegalArgumentException::class.java) { merge(*inputs) }.message.orEmpty()

    // ---- merging ----------------------------------------------------------------------------------------------------------

    @Test
    fun baseAndSplitsAreCombinedIntoOneApk() {
        val so = ByteArray(300) { it.toByte() }
        val base = apk("base.apk", files = mapOf("classes.dex" to ByteArray(64) { 1 }))
        val arm = apk("split_config.arm64_v8a.apk", split = "config.arm64_v8a", files = mapOf("lib/arm64-v8a/libx.so" to so))
        val x86 = apk("split_config.x86_64.apk", split = "config.x86_64", files = mapOf("lib/x86_64/libx.so" to so))
        val merged = merge(base, arm, x86)
        assertTrue(merged.merged)
        assertEquals("com.example.app", merged.packageName)
        assertEquals(7, merged.versionCode)
        assertEquals(listOf("config.arm64_v8a", "config.x86_64"), merged.splits.sorted())
        val entries = names(merged.output)
        assertTrue("classes.dex" in entries)
        assertTrue("lib/arm64-v8a/libx.so" in entries)
        assertTrue("lib/x86_64/libx.so" in entries)
        val manifest = ApkModule.loadApkFile(merged.output).also { it.setLoadDefaultFramework(false) }.androidManifest
        assertFalse("the merged APK must no longer be a split", manifest.isSplit)
        assertEquals("com.example.app", manifest.packageName)
    }

    @Test
    fun theMergeReportsItsStepsForwardOnly() {
        val steps = ArrayList<Pair<String, Float>>()
        SplitApkMerger.merge(
            listOf(apk("base.apk"), apk("s.apk", split = "config.s")), File(dir, "out.apk"), File(dir, "scratch"),
            onStep = { label, fraction -> steps += label to fraction },
        )
        assertTrue(steps.isNotEmpty())
        assertTrue("fractions only go forward: $steps", steps.zipWithNext().all { (a, b) -> b.second >= a.second })
        assertTrue(steps.all { it.second in 0f..1f })
        assertEquals(listOf("Reading", "Merging", "Writing", "Aligning"), steps.map { it.first }.distinct())
    }

    @Test
    fun theOrderOfTheInputsDoesNotMatter() {
        val base = apk("base.apk")
        val a = apk("a.apk", split = "config.a", files = mapOf("assets/a" to ByteArray(3)))
        val b = apk("b.apk", split = "config.b", files = mapOf("assets/b" to ByteArray(3)))
        assertEquals(names(merge(base, a, b, out = "one.apk").output), names(merge(b, a, base, out = "two.apk").output))
    }

    @Test
    fun aBundleArchiveIsExpandedAndMerged() {
        val base = apk("base.apk", files = mapOf("classes.dex" to ByteArray(8)))
        val split = apk("config.xxhdpi.apk", split = "config.xxhdpi", files = mapOf("res/raw/pic" to ByteArray(8)))
        val bundle = zip("app.apks", mapOf("base.apk" to base.readBytes(), "splits/config.xxhdpi.apk" to split.readBytes(), "toc.pb" to ByteArray(4)))
        assertTrue(SplitApkMerger.looksLikeBundle(bundle))
        assertFalse(SplitApkMerger.looksLikeBundle(base))
        val merged = merge(bundle)
        assertTrue(merged.merged)
        assertEquals(2, merged.inputs.size)
        assertTrue("res/raw/pic" in names(merged.output))
        assertTrue("the non-APK file is reported", merged.notes.any { "not APKs" in it })
    }

    @Test
    fun aSinglePlainApkIsOnlyNormalised() {
        val base = apk("base.apk", files = mapOf("lib/arm64-v8a/libx.so" to ByteArray(100) { 5 }))
        val merged = merge(base)
        assertFalse(merged.merged)
        assertTrue(merged.splits.isEmpty())
        assertEquals("com.example.app, versionCode 7", merged.summary())
    }

    @Test
    fun theSummaryCountsMergedApks() {
        val merged = merge(apk("base.apk"), apk("s.apk", split = "config.s"))
        assertEquals("2 APKs merged into one (com.example.app, versionCode 7)", merged.summary())
    }

    // ---- refusals ---------------------------------------------------------------------------------------------------------

    @Test
    fun nothingChosenIsRefused() {
        assertTrue(assertThrows(IllegalArgumentException::class.java) { merge() }.message!!.startsWith("Choose an APK"))
    }

    @Test
    fun aMissingFileIsRefused() {
        assertEquals("A chosen file is missing.", refused(File(dir, "nope.apk")))
    }

    @Test
    fun aFileThatIsNotAZipIsRefusedByName() {
        val junk = File(dir, "junk.apk").apply { writeText("not a zip") }
        assertEquals("junk.apk is not an APK or a bundle of APKs.", refused(junk))
    }

    @Test
    fun aZipWithoutApksIsRefused() {
        val z = zip("notes.zip", mapOf("readme.txt" to "hi".toByteArray()))
        assertEquals("notes.zip is not an APK and holds no APK files.", refused(z))
    }

    @Test
    fun differentPackagesAreRefused() {
        assertTrue("different apps" in refused(apk("a.apk"), apk("b.apk", pkg = "com.other", split = "config.b")))
    }

    @Test
    fun differentVersionsAreRefused() {
        assertTrue("different versions" in refused(apk("a.apk"), apk("b.apk", version = 8, split = "config.b")))
    }

    @Test
    fun twoBasesAreRefused() {
        assertTrue("More than one base" in refused(apk("a.apk"), apk("b.apk")))
    }

    @Test
    fun splitsWithoutABaseAreRefused() {
        assertTrue("No base APK" in refused(apk("a.apk", split = "config.a"), apk("b.apk", split = "config.b")))
    }

    @Test
    fun aBaseWithoutALauncherActivityGetsAClearMessage() {
        assertTrue("no launcher activity" in refused(apk("base.apk", launcher = false), apk("a.apk", split = "config.a")))
    }

    @Test
    fun aSplitGivenTwiceIsRefused() {
        assertTrue("appears more than once" in refused(apk("base.apk"), apk("a.apk", split = "config.a"), apk("a2.apk", split = "config.a")))
    }

    @Test
    fun aBundleEntryCannotEscapeTheScratchDirectory() {
        val base = apk("base.apk")
        val hostile = zip("evil.apks", mapOf("../../evil.apk" to base.readBytes()))
        // The leaf name is sanitised, so the extracted file stays inside scratch and the bundle merges as a plain single APK.
        val merged = merge(hostile)
        assertFalse(File(dir.parentFile, "evil.apk").exists())
        assertEquals(listOf("evil.apk"), merged.inputs)
    }

    @Test
    fun theLimitsAreSane() {
        assertTrue(SplitApkMerger.MAX_FILES in 8..256)
        assertTrue(SplitApkMerger.MAX_FILE_BYTES > SplitApkMerger.MAX_TOTAL_BYTES / 4)
    }

    @Test
    fun scratchSpaceIsRemoved() {
        merge(apk("base.apk"), apk("s.apk", split = "config.s"))
        assertFalse(File(dir, "scratch").exists())
    }

    // ---- normalising ------------------------------------------------------------------------------------------------------

    private fun stored(entry: ZipEntry, bytes: ByteArray) = entry.apply {
        method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = bytes.size.toLong(); crc = CRC32().apply { update(bytes) }.value
    }

    /** Where each entry's data starts, read from the central directory and the local headers. */
    private fun dataOffsets(file: File): Map<String, Long> {
        val bytes = file.readBytes()
        fun u16(at: Int) = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)
        fun u32(at: Int) = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
        var eocd = bytes.size - 22
        while (u32(eocd) != 0x06054b50L) eocd--
        var cd = u32(eocd + 16).toInt()
        val result = LinkedHashMap<String, Long>()
        repeat(u16(eocd + 10)) {
            val nameLen = u16(cd + 28); val extraLen = u16(cd + 30); val commentLen = u16(cd + 32)
            val name = String(bytes, cd + 46, nameLen, Charsets.UTF_8)
            val local = u32(cd + 42).toInt()
            result[name] = local + 30L + u16(local + 26) + u16(local + 28)
            cd += 46 + nameLen + extraLen + commentLen
        }
        return result
    }

    @Test
    fun normalisingStoresResourcesAndLibrariesAlignedAndDropsSignatures() {
        val input = File(dir, "in.apk")
        ZipOutputStream(input.outputStream()).use { z ->
            val arsc = ByteArray(1000) { (it % 7).toByte() }
            val so = ByteArray(5000) { (it % 13).toByte() }
            z.putNextEntry(ZipEntry("AndroidManifest.xml")); z.write(ByteArray(40)); z.closeEntry()
            z.putNextEntry(ZipEntry("resources.arsc")); z.write(arsc); z.closeEntry() // compressed on purpose
            z.putNextEntry(ZipEntry("lib/arm64-v8a/libx.so")); z.write(so); z.closeEntry() // compressed on purpose
            z.putNextEntry(ZipEntry("META-INF/MANIFEST.MF")); z.write("Manifest-Version: 1.0".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("META-INF/CERT.RSA")); z.write(ByteArray(10)); z.closeEntry()
            z.putNextEntry(ZipEntry("META-INF/services/keep.me")); z.write(ByteArray(3)); z.closeEntry()
        }
        val out = File(dir, "out.apk")
        ApkArchive.normalize(input, out)
        ZipFile(out).use { z ->
            assertEquals(ZipEntry.STORED, z.getEntry("resources.arsc").method)
            assertEquals(ZipEntry.STORED, z.getEntry("lib/arm64-v8a/libx.so").method)
            assertNull(z.getEntry("META-INF/MANIFEST.MF"))
            assertNull(z.getEntry("META-INF/CERT.RSA"))
            assertNotNull("service files are not signatures", z.getEntry("META-INF/services/keep.me"))
            assertEquals(1000, z.getInputStream(z.getEntry("resources.arsc")).readBytes().size)
        }
        val offsets = dataOffsets(out)
        assertEquals(0L, offsets.getValue("lib/arm64-v8a/libx.so") % 16384)
        assertEquals(0L, offsets.getValue("resources.arsc") % 4)
    }

    @Test
    fun normalisingIsDeterministic() {
        val input = apk("base.apk", files = mapOf("lib/arm64-v8a/libx.so" to ByteArray(500) { 9 }, "assets/a" to ByteArray(20)))
        val one = File(dir, "one.apk"); val two = File(dir, "two.apk")
        ApkArchive.normalize(input, one)
        ApkArchive.normalize(input, two)
        assertTrue(one.readBytes().contentEquals(two.readBytes()))
    }

    @Test
    fun normalisingRefusesToOverwriteItsInput() {
        val input = apk("base.apk")
        assertThrows(IllegalArgumentException::class.java) { ApkArchive.normalize(input, input) }
    }

    @Test
    fun signatureEntriesAreRecognised() {
        assertTrue(ApkArchive.isSignatureEntry("META-INF/MANIFEST.MF"))
        assertTrue(ApkArchive.isSignatureEntry("META-INF/CERT.SF"))
        assertTrue(ApkArchive.isSignatureEntry("META-INF/CERT.RSA"))
        assertFalse(ApkArchive.isSignatureEntry("META-INF/services/x"))
        assertFalse(ApkArchive.isSignatureEntry("classes.dex"))
    }
}
