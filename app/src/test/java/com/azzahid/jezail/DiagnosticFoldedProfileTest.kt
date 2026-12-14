package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticFoldedStack
import com.azzahid.jezail.core.data.models.DiagnosticProfileHotspot
import com.azzahid.jezail.core.data.models.DiagnosticProfileSource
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

    @Test fun readsPerfettoCsvWithoutDiscardingRootFrame() {
        val profile = read("\"rifling_stack_hex\",\"sample_count\"\n\"726F6F74;776F726B\",7\n\"726F6F74;776F726B\",3\n\"726F6F74\",2\n")
        assertEquals(DiagnosticProfileSource.PERFETTO_SAMPLE_COUNTS, profile.source)
        assertEquals(12L, profile.totalWeight)
        assertEquals(listOf(DiagnosticFoldedStack(listOf("root", "work"), 10),
            DiagnosticFoldedStack(listOf("root"), 2)), profile.stacks)
        assertEquals(listOf(DiagnosticProfileHotspot("root", 12, 2),
            DiagnosticProfileHotspot("work", 10, 10)), profile.hotspots())
    }

    @Test fun rejectsInvalidPerfettoRowsAndDecodedLabels() {
        val header = "rifling_stack_hex,sample_count\n"
        for (row in listOf("\"\",1", "\"7\",1", "\"2F\",1", "\"00\",1",
            "\"726F6F74;\",1", "\"726F6F74\",0", "\"726F6F74\",1,2",
            "\"726F6F74\",9223372036854775808")) {
            assertThrows(IllegalArgumentException::class.java) { read(header + row) }
        }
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
