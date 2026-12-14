package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticFoldedStack
import com.azzahid.jezail.core.data.models.DiagnosticProfileHotspot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticFoldedProfileTest {
    private fun read(text: String) = DiagnosticFoldedProfileReader.read(text.byteInputStream())

    @Test fun aggregatesWeightsAcrossThreadsAndCountsRecursiveLabelsOnce() {
        val profile = read("threadA;root;work;work 5\nthreadB;root;work;work 7\nthreadC;root;other 3\n")
        assertEquals(15L, profile.totalWeight)
        assertEquals(listOf(
            DiagnosticFoldedStack(listOf("root", "work", "work"), 12),
            DiagnosticFoldedStack(listOf("root", "other"), 3)
        ), profile.stacks)
        assertEquals(listOf(
            DiagnosticProfileHotspot("root", 15, 0),
            DiagnosticProfileHotspot("work", 12, 12),
            DiagnosticProfileHotspot("other", 3, 3)
        ), profile.hotspots())
        assertTrue(profile.stacks.none { stack -> stack.frames.any { it.startsWith("thread") } })
    }

    @Test fun preservesNativeDemangledLabelsAndUnknownUnits() {
        val profile = read("worker;__start_thread;__pthread_start(void*);java.lang.Thread.run 17889729\n")
        assertEquals(17889729L, profile.totalWeight)
        assertEquals(listOf("__start_thread", "__pthread_start(void*)", "java.lang.Thread.run"),
            profile.stacks.single().frames)
    }

    @Test fun rejectsInvalidWeightsPathsEmptyFramesAndOverflow() {
        for (invalid in listOf(
            "thread;foo -1", "thread;foo 0", "thread;foo 1.2", "thread;foo 1e3",
            "thread;foo 9223372036854775808", "thread;foo 9223372036854775807\nthread;bar 1",
            "thread;foo; 1", "thread;foo;/private/path 1", "thread;foo;bad\tname 1",
            "thread 1", ""
        )) assertThrows(IllegalArgumentException::class.java) { read(invalid) }
    }

    @Test fun boundsInputRowsDepthAndRetainedFrames() {
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticFoldedProfileReader.read(ByteArray(524289).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(List(2049) { "thread;foo 1" }.joinToString("\n"))
        }
        val deep = "thread;" + List(65) { "foo" }.joinToString(";") + " 1"
        assertThrows(IllegalArgumentException::class.java) { read(deep) }
        val full = "thread;" + List(64) { "foo" }.joinToString(";") + " 1"
        assertThrows(IllegalArgumentException::class.java) {
            read(List(257) { full }.joinToString("\n"))
        }
    }

    @Test fun rejectsInconsistentCheckpointWeightAndDuplicateRows() {
        val profile = read("thread;root 7\n")
        assertThrows(IllegalArgumentException::class.java) { profile.copy(totalWeight = 8).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            profile.copy(stacks = profile.stacks + profile.stacks, totalWeight = 14).validate()
        }
    }
}
