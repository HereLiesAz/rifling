package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.BuildEntryChangeKind
import com.azzahid.jezail.core.data.models.BuildEntryFingerprint
import com.azzahid.jezail.core.data.models.BuildFingerprint
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class BuildComparisonTest {
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    @Test fun distinguishesChangedMissingUnknownAndUnchanged() {
        val baseline = BuildFingerprint(hashA, listOf(
            BuildEntryFingerprint("AndroidManifest.xml", hashA),
            BuildEntryFingerprint("classes.dex", hashA),
            BuildEntryFingerprint("classes2.dex", null),
            BuildEntryFingerprint("lib/arm64-v8a/libold.so", hashA)
        ), true)
        val candidate = BuildFingerprint(hashB, listOf(
            BuildEntryFingerprint("AndroidManifest.xml", hashB),
            BuildEntryFingerprint("classes.dex", hashA),
            BuildEntryFingerprint("classes2.dex", hashB),
            BuildEntryFingerprint("lib/arm64-v8a/libnew.so", hashB)
        ), true)
        val result = BuildComparison.compare(baseline, candidate)
        assertFalse(result.identicalArchives)
        assertEquals(mapOf(
            "AndroidManifest.xml" to BuildEntryChangeKind.MODIFIED,
            "classes.dex" to BuildEntryChangeKind.UNCHANGED,
            "classes2.dex" to BuildEntryChangeKind.UNKNOWN,
            "lib/arm64-v8a/libold.so" to BuildEntryChangeKind.REMOVED,
            "lib/arm64-v8a/libnew.so" to BuildEntryChangeKind.ADDED
        ), result.entries.associate { it.path to it.kind })
        assertEquals(hashA, baseline.entries.first().sha256)
    }

    @Test fun incompleteListsCannotEstablishAbsence() {
        val baseline = BuildFingerprint(hashA, emptyList(), false)
        val candidate = BuildFingerprint(hashB, listOf(BuildEntryFingerprint("classes.dex", hashA)), true)
        assertEquals(BuildEntryChangeKind.UNKNOWN, BuildComparison.compare(baseline, candidate).entries.single().kind)
        assertEquals(BuildEntryChangeKind.UNKNOWN, BuildComparison.compare(candidate, baseline).entries.single().kind)
    }

    @Test fun rejectsDuplicatePathsAndNonCodeEntries() {
        val item = BuildEntryFingerprint("classes.dex", hashA)
        assertThrows(IllegalArgumentException::class.java) {
            BuildFingerprint(hashA, listOf(item, item), true).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            BuildFingerprint(hashA, listOf(BuildEntryFingerprint("assets/private", hashB)), true).validate()
        }
    }

    @Test fun hashesActualContentAndNeverChangesTheInput() {
        val file = File.createTempFile("comparison", ".apk")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                listOf("AndroidManifest.xml", "classes.dex", "assets/ignored").forEach { name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write("abc".toByteArray())
                    zip.closeEntry()
                }
            }
            val bytes = file.readBytes()
            val fingerprint = StaticArtifactReader.fingerprint(file)
            assertEquals(listOf("AndroidManifest.xml", "classes.dex"), fingerprint.entries.map { it.path })
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                fingerprint.entries.first().sha256)
            assertTrue(bytes.contentEquals(file.readBytes()))
            assertTrue(BuildComparison.compare(fingerprint, fingerprint).identicalArchives)
        } finally { file.delete() }
    }
}
