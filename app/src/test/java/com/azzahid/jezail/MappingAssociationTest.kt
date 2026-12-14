package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DexClassInfo
import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.MappingAssociation
import com.azzahid.jezail.core.data.models.MappingAssociationStatus
import com.azzahid.jezail.core.data.models.StaticArtifactInventory
import com.azzahid.jezail.core.data.models.StaticNameCandidate
import com.azzahid.jezail.core.data.models.StaticNameMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P3.2: a supplied mapping is checked for plausible overlap with the APK's DEX classes, never called verified. */
class MappingAssociationTest {
    private fun dexClass(name: String) = DexClassInfo("classes.dex", name, "java.lang.Object", 1, 0, 0, 0, 0)
    private fun artifact(classes: List<String>?, truncated: Boolean = false) = StaticArtifactInventory(
        "a".repeat(64), listOf("classes.dex"), emptyList(), emptyList(), emptyList(), truncated,
        dexClasses = classes?.map(::dexClass)
    )
    private fun mapping(vararg obfuscated: String) = StaticNameMapping(
        "b".repeat(64), obfuscated.map { StaticNameCandidate(it, "com.example.Original") }, false
    )

    @Test fun `nothing to check without both a mapping and an artifact`() {
        assertNull(MappingAssociation.check(null, artifact(listOf("a.b"))))
        assertNull(MappingAssociation.check(mapping("a.b"), null))
    }

    @Test fun `an artifact without a class list cannot be compared`() {
        for (classes in listOf<List<String>?>(null, emptyList())) {
            assertEquals(MappingAssociationStatus.NO_DEX_CLASSES, MappingAssociation.check(mapping("a.b"), artifact(classes))!!.status)
        }
    }

    @Test fun `classes present in the mapping are counted and called plausible`() {
        val result = MappingAssociation.check(mapping("a.b", "a.c", "x.y"), artifact(listOf("a.b", "a.c", "z.z", "a.b")))!!
        assertEquals(MappingAssociationStatus.OVERLAPS_DEX_CLASSES, result.status)
        assertEquals(4, result.dexClassCount)
        assertEquals(2, result.dexClassesInMapping)
        assertTrue(result.note.contains("not proof"))
    }

    @Test fun `no overlap with a complete class list points to a different build`() {
        val result = MappingAssociation.check(mapping("q.r"), artifact(listOf("a.b", "a.c")))!!
        assertEquals(MappingAssociationStatus.NO_OVERLAP, result.status)
        assertEquals(0, result.dexClassesInMapping)
        assertEquals(false, result.classListTruncated)
        assertTrue(result.note.contains("different build"))
    }

    @Test fun `no overlap with a cut off class list is only weak evidence`() {
        val cut = MappingAssociation.check(mapping("q.r"), artifact(listOf("a.b"), truncated = true))!!
        assertEquals(MappingAssociationStatus.NO_OVERLAP, cut.status)
        assertTrue(cut.classListTruncated)
        assertTrue(cut.note.contains("weak"))
        val full = List(2048) { "p$it.C" }
        assertTrue(MappingAssociation.check(mapping("q.r"), artifact(full))!!.classListTruncated)
    }

    @Test fun `the export carries the check only when a mapping and an artifact exist`() {
        val session = DiagnosticSession("example.app", 1L, stopped = true,
            staticArtifact = artifact(listOf("a.b")), staticMapping = mapping("a.b"))
        val check = DiagnosticExport.toJson(session).getAsJsonObject("mappingAssociation")
        assertEquals("OVERLAPS_DEX_CLASSES", check.get("status").asString)
        assertTrue(DiagnosticExport.toJson(session.copy(staticMapping = null)).get("mappingAssociation") == null)
    }
}
