package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.ArtifactRole
import com.azzahid.jezail.core.data.models.DeclaredDependency
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.StaticArtifactEntry
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.azzahid.jezail.core.data.models.StaticArtifactSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3.3: an installed base+split set gets one merged bill of materials, labelled as a set. */
class ApkSetSbomTest {
    private val okhttp = DeclaredDependency("com.squareup.okhttp3", "okhttp", "4.12.0", DeclaredDependency.SOURCE_POM)
    private val gson = DeclaredDependency("com.google.code.gson", "gson", "2.10.1", DeclaredDependency.SOURCE_POM)
    private val lib = DeclaredDependency(null, "somelib", "1.0", DeclaredDependency.SOURCE_VERSION_FILE)

    private fun inventory(sha: String, deps: List<DeclaredDependency>?, natives: List<String> = emptyList()) =
        StaticArtifactInventory(sha, emptyList(), natives, emptyList(), emptyList(), false, dependencies = deps)

    private fun set(vararg inventories: StaticArtifactInventory) = StaticArtifactSet(
        inventories.mapIndexed { i, inv ->
            StaticArtifactEntry(if (i == 0) "base.apk" else "split_$i.apk", if (i == 0) ArtifactRole.BASE else ArtifactRole.SPLIT, inv)
        }, "c".repeat(64)
    )

    @Test fun `dependencies are merged across artifacts, deduplicated and sorted`() {
        val merged = set(inventory("a".repeat(64), listOf(okhttp, lib)), inventory("b".repeat(64), listOf(gson, okhttp))).mergedDependencies()!!
        assertEquals(listOf(lib, gson, okhttp), merged) // null group sorts first, then by group
    }

    @Test fun `no dependency list in any artifact means unknown, not empty`() {
        assertNull(set(inventory("a".repeat(64), null), inventory("b".repeat(64), null)).mergedDependencies())
        assertEquals(emptyList<DeclaredDependency>(), set(inventory("a".repeat(64), emptyList()), inventory("b".repeat(64), null)).mergedDependencies())
    }

    @Test fun `native libraries are merged distinct and sorted`() {
        val merged = set(
            inventory("a".repeat(64), null, listOf("lib/arm64-v8a/libb.so", "lib/arm64-v8a/liba.so")),
            inventory("b".repeat(64), null, listOf("lib/arm64-v8a/liba.so"))
        ).mergedNativeLibraries()
        assertEquals(listOf("lib/arm64-v8a/liba.so", "lib/arm64-v8a/libb.so"), merged)
    }

    @Test fun `the export carries a set sbom that says what it covers`() {
        val session = DiagnosticSession("example.app", 1L, stopped = true,
            staticArtifactSet = set(inventory("a".repeat(64), listOf(okhttp), listOf("lib/arm64-v8a/liba.so")), inventory("b".repeat(64), listOf(gson))))
        val sbom = DiagnosticExport.toJson(session).getAsJsonObject("sbom")
        assertEquals("CycloneDX", sbom.get("bomFormat").asString)
        assertEquals(3, sbom.getAsJsonArray("components").size())
        val component = sbom.getAsJsonObject("metadata").getAsJsonObject("component")
        assertEquals("c".repeat(64), component.getAsJsonArray("hashes")[0].asJsonObject.get("content").asString)
        val basis = sbom.getAsJsonObject("metadata").getAsJsonArray("properties")
            .first { it.asJsonObject.get("name").asString == "rifling:basis" }.asJsonObject.get("value").asString
        assertTrue(basis, basis.contains("installed base and split APKs"))
    }

    @Test fun `a single supplied artifact sbom is not replaced by the set one`() {
        val session = DiagnosticSession("example.app", 1L, stopped = true,
            staticArtifact = inventory("a".repeat(64), listOf(lib)),
            staticArtifactSet = set(inventory("b".repeat(64), listOf(okhttp)), inventory("d".repeat(64), listOf(gson))))
        val sbom = DiagnosticExport.toJson(session).getAsJsonObject("sbom")
        assertEquals(1, sbom.getAsJsonArray("components").size())
        val basis = sbom.getAsJsonObject("metadata").getAsJsonArray("properties")
            .first { it.asJsonObject.get("name").asString == "rifling:basis" }.asJsonObject.get("value").asString
        assertTrue(basis, basis.contains("the supplied APK"))
    }

    @Test fun `no sbom without any known dependency list`() {
        val session = DiagnosticSession("example.app", 1L, stopped = true,
            staticArtifactSet = set(inventory("a".repeat(64), null)))
        assertNull(DiagnosticExport.toJson(session).get("sbom"))
    }
}
