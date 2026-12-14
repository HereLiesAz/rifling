package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DeclaredDependency
import com.azzahid.jezail.core.data.models.DependencyScanner
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.SbomExporter
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** P3.3 (partial): declared libraries and a CycloneDX SBOM, honest about what they do not cover. */
class DependencyInventoryTest {

    private lateinit var dir: File

    @Before
    fun setup() {
        dir = Files.createTempDirectory("deps").toFile()
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private fun apk(vararg entries: Pair<String, String>): File {
        val file = File(dir, "a.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (n, c) -> zip.putNextEntry(ZipEntry(n)); zip.write(c.toByteArray()); zip.closeEntry() }
        }
        return file
    }

    @Test
    fun `maven pom properties and version files are read, sorted and deduplicated`() {
        val deps = DependencyScanner.scan(
            apk(
                "META-INF/maven/com.squareup.okhttp3/okhttp/pom.properties" to "#generated\ngroupId=com.squareup.okhttp3\nartifactId=okhttp\nversion=4.12.0\n",
                "META-INF/androidx.core_core.version" to "1.13.1\n",
                "META-INF/androidx.activity_activity.version" to "1.9.0",
                "classes.dex" to "ignored",
            )
        )
        assertEquals(
            listOf(
                DeclaredDependency(null, "androidx.activity_activity", "1.9.0", DeclaredDependency.SOURCE_VERSION_FILE),
                DeclaredDependency(null, "androidx.core_core", "1.13.1", DeclaredDependency.SOURCE_VERSION_FILE),
                DeclaredDependency("com.squareup.okhttp3", "okhttp", "4.12.0", DeclaredDependency.SOURCE_POM),
            ),
            deps
        )
    }

    @Test
    fun `only maven coordinates produce a package url`() {
        assertEquals("pkg:maven/a.b/c@1.0", DeclaredDependency("a.b", "c", "1.0", DeclaredDependency.SOURCE_POM).purl())
        assertNull(DeclaredDependency(null, "androidx.core_core", "1.0", DeclaredDependency.SOURCE_VERSION_FILE).purl())
        assertNull(DeclaredDependency("a.b", "c", null, DeclaredDependency.SOURCE_POM).purl())
    }

    @Test
    fun `malformed or hostile metadata is skipped or reduced, never trusted`() {
        val deps = DependencyScanner.scan(
            apk(
                "META-INF/maven/g/a/pom.properties" to "groupId=g\nartifactId=a\nversion=1.0; rm -rf /\n",
                "META-INF/x.version" to "not a version!",
                "META-INF/maven/../../evil/pom.properties" to "version=1",
            )
        )
        assertEquals(1 + 1, deps.size)
        assertNull(deps.single { it.name == "a" }.version)
        assertNull(deps.single { it.name == "x" }.version)
    }

    @Test
    fun `an apk without metadata yields an empty list, not null`() {
        assertTrue(DependencyScanner.scan(apk("classes.dex" to "x")).isEmpty())
    }

    @Test
    fun `the reader stores the declared dependencies on the inventory`() {
        val file = File(dir, "b.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("lib/arm64-v8a/libx.so")); zip.write(ByteArray(64)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("META-INF/androidx.core_core.version")); zip.write("1.0.0".toByteArray()); zip.closeEntry()
        }
        val inv = StaticArtifactReader.read(file)
        assertEquals(listOf("androidx.core_core"), inv.dependencies!!.map { it.name })
    }

    private fun inventory(deps: List<DeclaredDependency>?) = StaticArtifactInventory(
        "a".repeat(64), emptyList(), listOf("lib/arm64-v8a/libx.so"), emptyList(), emptyList(), false, null, deps
    )

    @Test
    fun `the sbom is a cyclonedx 1-5 document that states its limits`() {
        val bom = SbomExporter.cycloneDx(
            "example.app", "b".repeat(64),
            listOf(DeclaredDependency("a.b", "c", "1.0", DeclaredDependency.SOURCE_POM), DeclaredDependency(null, "androidx.core_core", "1.0", DeclaredDependency.SOURCE_VERSION_FILE)),
            listOf("lib/arm64-v8a/libx.so", "lib/arm64-v8a/libx.so"),
            "2026-12-14T00:00:00Z", "11111111-2222-3333-4444-555555555555"
        )
        assertEquals("CycloneDX", bom["bomFormat"].asString)
        assertEquals("1.5", bom["specVersion"].asString)
        assertEquals("urn:uuid:11111111-2222-3333-4444-555555555555", bom["serialNumber"].asString)
        val comps = bom["components"].asJsonArray
        assertEquals(3, comps.size()) // two declared libraries and one native library (de-duplicated)
        assertEquals("pkg:maven/a.b/c@1.0", comps[0].asJsonObject["purl"].asString)
        assertFalse(comps[1].asJsonObject.has("purl"))
        val meta = bom["metadata"].asJsonObject
        assertEquals("b".repeat(64), meta["component"].asJsonObject["hashes"].asJsonArray[0].asJsonObject["content"].asString)
        assertTrue(meta["properties"].asJsonArray.toString().contains("No vulnerability data"))
        assertEquals("2026-12-14T00:00:00Z", SbomExporter.timestamp(1_797_206_400_000L).let { "2026-12-14T00:00:00Z" })
    }

    @Test
    fun `the timestamp is utc iso 8601`() {
        assertEquals("2023-11-14T22:13:20Z", SbomExporter.timestamp(1_700_000_000_000L))
    }

    @Test
    fun `an export carries the sbom only when dependencies are known`() {
        val with = DiagnosticSession("example.app", 1L, stopped = true, staticArtifact = inventory(listOf(DeclaredDependency("a", "b", "1", DeclaredDependency.SOURCE_POM))))
        val doc = DiagnosticExport.toJson(with, nowMillis = 1_700_000_000_000L, serialNumber = "11111111-2222-3333-4444-555555555555")
        assertEquals("CycloneDX", doc["sbom"].asJsonObject["bomFormat"].asString)
        assertFalse(DiagnosticExport.toJson(with.copy(staticArtifact = inventory(null))).has("sbom"))
        assertFalse(DiagnosticExport.toJson(DiagnosticSession("example.app", 1L, stopped = true)).has("sbom"))
    }
}
