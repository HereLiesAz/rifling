package com.azzahid.jezail

import com.azzahid.jezail.core.api.McpDiagnosticProtocol
import com.azzahid.jezail.core.data.models.ArtifactRole
import com.azzahid.jezail.core.data.models.ApplicationClassAnalysis
import com.azzahid.jezail.core.data.models.DexClassInfo
import com.azzahid.jezail.core.data.models.DexClassBytes
import com.azzahid.jezail.core.data.models.DiagnosticCoverage
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.EvidenceSource
import com.azzahid.jezail.core.data.models.EvidenceStatus
import com.azzahid.jezail.core.data.models.InstalledApkPaths
import com.azzahid.jezail.core.data.models.StaticArtifactSet
import com.azzahid.jezail.core.data.models.StaticArtifactSetReader
import com.azzahid.jezail.core.data.models.StaticArtifactEntry
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.1: a base APK and its splits are analysed together, each keeping its own identity. */
class StaticArtifactSetTest {

    private lateinit var dir: File

    @Before
    fun setup() {
        dir = Files.createTempDirectory("apkset").toFile()
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    /** Small fixed-layout method reference fixture; no APK code is executed. */
    private fun dex(): ByteArray {
        val data = ByteArray(152)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        "dex\n035\u0000".toByteArray().copyInto(data)
        b.putInt(32, 152); b.putInt(36, 112); b.putInt(40, 0x12345678)
        b.putInt(56, 2); b.putInt(60, 112)
        b.putInt(64, 1); b.putInt(68, 120)
        b.putInt(88, 1); b.putInt(92, 124)
        b.putInt(112, 132); b.putInt(116, 140); b.putInt(120, 0)
        b.putShort(124, 0); b.putShort(126, 0); b.putInt(128, 1)
        byteArrayOf(5, 76, 120, 47, 121, 59, 0).copyInto(data, 132)
        byteArrayOf(4, 119, 111, 114, 107, 0).copyInto(data, 140)
        return data
    }

    /** ELF64 string table plus one defined function and one undefined import. */
    private fun elf(machine: Int = 183): ByteArray {
        val data = ByteArray(512)
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyInto(data)
        b.putShort(16, 3); b.putShort(18, machine.toShort())
        b.putLong(40, 64); b.putShort(58, 64); b.putShort(60, 4)
        b.putInt(132, 3); b.putLong(152, 320); b.putLong(160, 32)
        b.putInt(196, 11); b.putLong(216, 352); b.putLong(224, 72)
        b.putInt(232, 1); b.putLong(248, 24)
        b.putInt(260, 1); b.putLong(264, 6); b.putLong(272, 0x1000)
        b.putLong(280, 480); b.putLong(288, 16)
        "\u0000owned_fn\u0000external_fn\u0000".toByteArray().copyInto(data, 320)
        b.putInt(376, 1); data[380] = 0x12; b.putShort(382, 3)
        b.putLong(384, 0x1004); b.putLong(392, 8)
        b.putInt(400, 10); data[404] = 0x12; b.putShort(406, 0)
        return data
    }

    private fun apk(name: String, vararg entries: Pair<String, ByteArray>): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (entry, data) -> zip.putNextEntry(ZipEntry(entry)); zip.write(data); zip.closeEntry() }
        }
        return file
    }

    private fun base() = apk("base.apk", "classes.dex" to dex())
    private fun splitArm64() = apk("split_config.arm64_v8a.apk", "lib/arm64-v8a/libsample.so" to elf())
    private fun splitX86_64() = apk("split_config.x86_64.apk", "lib/x86_64/libsample.so" to elf(62))

    @Test
    fun `artifacts keep their own role and inventory, base first`() {
        val set = StaticArtifactSetReader.read(listOf(
            "split_config.x86_64.apk" to splitX86_64(),
            "split_config.arm64_v8a.apk" to splitArm64(),
            "base.apk" to base(),
        ))
        assertEquals(listOf("base.apk", "split_config.arm64_v8a.apk", "split_config.x86_64.apk"), set.entries.map { it.name })
        assertEquals(listOf(ArtifactRole.BASE, ArtifactRole.SPLIT, ArtifactRole.SPLIT), set.entries.map { it.role })
        assertEquals(1, set.entries[0].inventory.dexFiles.size)
        assertEquals(0, set.entries[0].inventory.nativeLibraries.size)
        assertEquals(1, set.entries[1].inventory.nativeLibraries.size)
        assertEquals(1, set.entries[2].inventory.nativeLibraries.size)
        assertEquals(1, set.dexFileCount)
        assertEquals(2, set.nativeLibraryCount)
        assertEquals(listOf("arm64-v8a", "x86_64"), set.mergedAbis())
        assertEquals(64, set.combinedSha256.length)
        set.validate()
    }

    @Test
    fun `merged class byte records retain their artifact identity and legacy absence stays unavailable`() {
        val record = DexClassBytes("classes.dex", "example.App", 112L, ByteArray(32), null,
            byteArrayOf(), emptyList(), "a".repeat(64))
        val inventory = StaticArtifactInventory("b".repeat(64), listOf("classes.dex"),
            listOf("lib/arm64-v8a/libsample.so"), emptyList(), emptyList(), false,
            dexClassBytes = listOf(record), abis = listOf("arm64-v8a"))
        val entry = StaticArtifactEntry("base.apk", ArtifactRole.BASE, inventory)
        val set = StaticArtifactSet(listOf(entry), StaticArtifactSetReader.combine(listOf(entry)))
        assertEquals(listOf("arm64-v8a"), set.mergedAbis())
        assertEquals(listOf("base.apk"), set.mergedClassBytes()!!.map { it.artifact })
        val legacy = inventory.copy(dexClassBytes = null, abis = null)
        val legacyEntry = StaticArtifactEntry("base.apk", ArtifactRole.BASE, legacy)
        val legacySet = StaticArtifactSet(listOf(legacyEntry), StaticArtifactSetReader.combine(listOf(legacyEntry)))
        assertEquals(null, legacySet.mergedAbis())
        assertEquals(null, legacySet.mergedClassBytes())
    }

    @Test
    fun `the combined digest does not depend on read order`() {
        // Build each file once: zip entries carry a timestamp, so rebuilding them would change their bytes.
        val baseFile = base()
        val splitFile = splitArm64()
        val a = StaticArtifactSetReader.read(listOf("base.apk" to baseFile, "split_config.arm64_v8a.apk" to splitFile))
        val b = StaticArtifactSetReader.read(listOf("split_config.arm64_v8a.apk" to splitFile, "base.apk" to baseFile))
        assertEquals(a.combinedSha256, b.combinedSha256)
    }

    @Test
    fun `the same internal path in two artifacts is allowed because identity is per artifact`() {
        val splitWithDex = apk("split_feature.apk", "classes.dex" to dex())
        val set = StaticArtifactSetReader.read(listOf("base.apk" to base(), "split_feature.apk" to splitWithDex))
        assertEquals(2, set.dexFileCount)
        assertEquals(listOf("classes.dex"), set.entries[0].inventory.dexFiles)
        assertEquals(listOf("classes.dex"), set.entries[1].inventory.dexFiles)
    }

    @Test
    fun `native symbols resolve only inside the named artifact`() {
        val set = StaticArtifactSetReader.read(listOf("base.apk" to base(), "split_config.arm64_v8a.apk" to splitArm64()))
        val lib = "lib/arm64-v8a/libsample.so"
        assertEquals(listOf("owned_fn"), set.resolveNative("split_config.arm64_v8a.apk", lib, 0x1004).map { it.name })
        assertTrue(set.resolveNative("base.apk", lib, 0x1004).isEmpty())
        assertTrue(set.resolveNative("missing.apk", lib, 0x1004).isEmpty())
    }

    @Test
    fun `a set without exactly one base, with bad or duplicate names, or empty is refused`() {
        val b = base()
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactSetReader.read(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactSetReader.read(listOf("split_a.apk" to b)) }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactSetReader.read(listOf("base.apk" to b, "base.apk" to b)) }
        listOf("../x.apk", "x.txt", ".hidden.apk", "a b.apk", "").forEach { bad ->
            assertThrows("name '$bad'", IllegalArgumentException::class.java) {
                StaticArtifactSetReader.read(listOf("base.apk" to b, bad to b))
            }
        }
    }

    @Test
    fun `too many artifacts are refused`() {
        val b = base()
        val many = listOf("base.apk" to b) + List(StaticArtifactSetReader.MAX_ARTIFACTS) { "split_$it.apk" to b }
        assertThrows(IllegalArgumentException::class.java) { StaticArtifactSetReader.read(many) }
    }

    @Test
    fun `a tampered combined digest fails validation`() {
        val set = StaticArtifactSetReader.read(listOf("base.apk" to base()))
        assertThrows(IllegalArgumentException::class.java) { set.copy(combinedSha256 = "0".repeat(64)).validate() }
    }

    @Test
    fun `install paths must be plain apk paths in one directory with a single base`() {
        val dirPath = "/data/app/~~abc123==/com.example.app-xyz789==/"
        val ok = listOf(dirPath + "base.apk", dirPath + "split_config.xxhdpi.apk")
        assertEquals(ok, InstalledApkPaths.validate(ok))
        val bad = listOf(
            emptyList(),
            listOf(dirPath + "split_only.apk"),
            listOf(dirPath + "base.apk", "/data/app/other/split.apk"),
            listOf(dirPath + "base.apk", dirPath + "../x.apk"),
            listOf(dirPath + "base.apk", dirPath + "a;reboot.apk"),
            listOf(dirPath + "base.apk", dirPath + "a b.apk"),
            listOf(dirPath + "base.apk", dirPath + "notes.txt"),
            listOf("base.apk"),
        )
        bad.forEach { paths -> assertThrows("$paths", IllegalArgumentException::class.java) { InstalledApkPaths.validate(paths) } }
    }

    @Test
    fun `a session with an apk set reports static coverage and exports per-artifact inventories`() {
        val set = StaticArtifactSetReader.read(listOf("base.apk" to base(), "split_config.arm64_v8a.apk" to splitArm64()))
        val session = DiagnosticSession("example.app", 1L, stopped = true, staticArtifactSet = set)
        val cov = DiagnosticCoverage.of(session).single { it.source == EvidenceSource.STATIC_ARTIFACT }
        assertEquals(EvidenceStatus.IMPORTED, cov.status)
        assertEquals(2, cov.count)
        val doc = DiagnosticExport.toJson(session)
        assertEquals(2, doc["staticArtifactSet"].asJsonObject["entries"].asJsonArray.size())
        assertEquals(session, Gson().fromJson(doc, DiagnosticSession::class.java))
    }

    @Test
    fun `mcp exposes the artifacts of the set`() = runBlocking {
        val set = StaticArtifactSetReader.read(listOf("base.apk" to base(), "split_config.arm64_v8a.apk" to splitArm64()))
        val session = DiagnosticSession("example.app", 10000L, stopped = true, staticArtifactSet = set)
        val page = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:10000:null","section":"apk_artifacts"}}}"""
        ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals(2, page["total"]!!.jsonPrimitive.int)
        assertEquals("BASE", page["items"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `application hierarchy resolves across splits and preserves incomplete or duplicate evidence`() {
        val declaration = ApplicationClassAnalysis(
            "READ", "example.app", ".App", "example.app.App", false, emptyList()
        )
        fun entry(name: String, role: ArtifactRole, classes: List<DexClassInfo>?) =
            StaticArtifactEntry(name, role, StaticArtifactInventory(
                "a".repeat(64), emptyList(), emptyList(), emptyList(), emptyList(), false,
                dexClasses = classes,
                applicationClass = if (role == ArtifactRole.BASE) declaration else null,
            ))
        val app = DexClassInfo("classes.dex", "example.app.App", "example.app.Parent", 1, 0, 0, 0, 0)
        val parent = DexClassInfo("classes.dex", "example.app.Parent", "android.app.Application", 1, 0, 0, 0, 0)
        fun set(baseClasses: List<DexClassInfo>?, splitClasses: List<DexClassInfo>?): StaticArtifactSet {
            val entries = listOf(
                entry("base.apk", ArtifactRole.BASE, baseClasses),
                entry("split_feature.apk", ArtifactRole.SPLIT, splitClasses),
            )
            return StaticArtifactSet(entries, StaticArtifactSetReader.combine(entries))
        }

        val resolved = set(listOf(app), listOf(parent)).mergedApplicationClass()!!
        assertEquals("CUSTOM_APPLICATION_SUBCLASS", resolved.status)
        assertTrue(resolved.classFound)
        assertEquals(listOf("example.app.App", "example.app.Parent", "android.app.Application"), resolved.superclassChain)

        val missing = set(emptyList(), emptyList()).mergedApplicationClass()!!
        assertEquals("CLASS_NOT_FOUND", missing.status)
        assertTrue(!missing.classFound)

        val duplicate = set(listOf(app), listOf(app)).mergedApplicationClass()!!
        assertEquals("DUPLICATE_CLASS_DEFINITION", duplicate.status)
        assertTrue(!duplicate.classFound)

        val incomplete = set(listOf(app), null).mergedApplicationClass()!!
        assertEquals("DEX_CLASS_INVENTORY_UNAVAILABLE", incomplete.status)
        assertTrue(!incomplete.classFound)
    }


    @Test
    fun `class byte provenance and ABI rows survive JSON export and MCP paging`() = runBlocking {
        val record = DexClassBytes(
            "classes2.dex", "example.Feature", 112L, ByteArray(32), 160L,
            byteArrayOf(1, 2, 3), emptyList(), "c".repeat(64)
        )
        fun inventory(classBytes: List<DexClassBytes>, abis: List<String>) = StaticArtifactInventory(
            "a".repeat(64), emptyList(), emptyList(), emptyList(), emptyList(), false,
            dexClassBytes = classBytes, abis = abis,
        )
        val base = StaticArtifactEntry("base.apk", ArtifactRole.BASE, inventory(emptyList(), emptyList()))
        val split = StaticArtifactEntry(
            "split_feature.apk", ArtifactRole.SPLIT, inventory(listOf(record), listOf("arm64-v8a"))
        )
        val entries = listOf(base, split)
        val set = StaticArtifactSet(entries, StaticArtifactSetReader.combine(entries))
        val session = DiagnosticSession("example.app", 20000L, stopped = true, staticArtifactSet = set)

        val exported = DiagnosticExport.toJson(session)
        val exportedEntries = exported["staticArtifactSet"].asJsonObject["entries"].asJsonArray
        val splitInventory = exportedEntries[1].asJsonObject["inventory"].asJsonObject
        assertEquals("example.Feature", splitInventory["dexClassBytes"].asJsonArray[0].asJsonObject["name"].asString)

        suspend fun page(section: String) = McpDiagnosticProtocol.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"rifling_report_page","arguments":{"report_id":"example.app:20000:null","section":"$section"}}}"""
        ) { session }!!["result"]!!.jsonObject["structuredContent"]!!.jsonObject

        val bytes = page("dex_class_bytes")
        assertEquals(1, bytes["total"]!!.jsonPrimitive.int)
        val byteRow = bytes["items"]!!.jsonArray.single().jsonObject
        assertEquals("split_feature.apk", byteRow["artifact"]!!.jsonPrimitive.content)
        assertEquals("example.Feature", byteRow["classBytes"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val abiRows = page("abis")
        assertEquals(1, abiRows["total"]!!.jsonPrimitive.int)
        assertEquals("arm64-v8a", abiRows["items"]!!.jsonArray.single().jsonPrimitive.content)
    }


}
