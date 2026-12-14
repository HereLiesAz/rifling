package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticExport
import com.azzahid.jezail.core.data.models.DiagnosticFlameGraph
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.DiagnosticProcess
import com.azzahid.jezail.core.data.models.DiagnosticProcessSnapshot
import com.azzahid.jezail.core.data.models.DiagnosticSample
import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.azzahid.jezail.core.data.models.DiagnosticTrends
import com.azzahid.jezail.core.data.models.ProcessObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.6 (partial): a flame-graph tree and a virtual-size trend, both derived from imported or collected data only. */
class DiagnosticProfilingTest {

    private fun profile(text: String) = DiagnosticFoldedProfileReader.read(text.byteInputStream())

    @Test
    fun `stacks merge by path and weights add up to the profile total`() {
        // The first segment is the thread name and is dropped by the reader.
        val root = DiagnosticFlameGraph.build(
            profile("t;root;work;leaf 5\nt;root;work;other 3\nt;root;idle 2\n")
        )
        assertEquals("all", root.label)
        assertEquals(10L, root.totalWeight)
        assertEquals(0L, root.selfWeight)
        val top = root.children.single()
        assertEquals("root", top.label)
        assertEquals(10L, top.totalWeight)
        assertEquals(listOf("work", "idle"), top.children.map { it.label }) // 8 before 2
        val work = top.children.first()
        assertEquals(8L, work.totalWeight)
        assertEquals(listOf("leaf" to 5L, "other" to 3L), work.children.map { it.label to it.selfWeight })
    }

    @Test
    fun `recursion becomes a deeper chain, not a bigger count`() {
        val root = DiagnosticFlameGraph.build(profile("t;f;f;f 4\n"))
        var node = root.children.single()
        var depth = 0
        while (node.children.isNotEmpty()) {
            assertEquals(4L, node.totalWeight)
            node = node.children.single()
            depth++
        }
        assertEquals(2, depth)
        assertEquals(4L, node.selfWeight)
        assertEquals(4L, root.totalWeight)
    }

    @Test
    fun `a frame that is both a leaf and a caller keeps both weights`() {
        val root = DiagnosticFlameGraph.build(profile("t;a 2\nt;a;b 3\n"))
        val a = root.children.single()
        assertEquals(5L, a.totalWeight)
        assertEquals(2L, a.selfWeight)
        assertEquals(3L, a.children.single().selfWeight)
    }

    private fun sample(ms: Long, vararg vsz: Long?, total: Int = vsz.size) = DiagnosticSample(
        ms, ProcessObservation.RUNNING,
        processSnapshot = DiagnosticProcessSnapshot(vsz.mapIndexed { i, v -> DiagnosticProcess(100 + i, "p$i", v, 1, null) }, total)
    )

    @Test
    fun `memory trend sums process virtual size and reports first last min max and delta`() {
        val s = DiagnosticSession(
            "example.app", 1L,
            samples = listOf(sample(0, 100L, 50L), sample(1000, 300L, 50L), sample(2000, 200L, 50L))
        )
        val t = DiagnosticTrends.memory(s)
        assertTrue(t.metric.contains("virtual size"))
        assertEquals(listOf(150L, 350L, 250L), t.points.map { it.virtualKiB })
        assertEquals(150L, t.firstKiB)
        assertEquals(250L, t.lastKiB)
        assertEquals(150L, t.minKiB)
        assertEquals(350L, t.maxKiB)
        assertEquals(100L, t.deltaKiB)
    }

    @Test
    fun `a missing or truncated measurement yields a gap, never an estimate`() {
        val s = DiagnosticSession(
            "example.app", 1L,
            samples = listOf(
                sample(0, 100L),
                sample(1000, 100L, null),
                sample(2000, 100L, total = 5), // truncated: 5 processes observed, 1 retained
                DiagnosticSample(3000, ProcessObservation.UNAVAILABLE),
                sample(4000, 400L)
            )
        )
        val t = DiagnosticTrends.memory(s)
        assertEquals(listOf(100L, null, null, 400L), t.points.map { it.virtualKiB }) // sample without a snapshot is omitted
        assertEquals(300L, t.deltaKiB)
    }

    @Test
    fun `a single point has no delta and no samples have no trend values`() {
        assertNull(DiagnosticTrends.memory(DiagnosticSession("a", 1L, samples = listOf(sample(0, 10L)))).deltaKiB)
        val empty = DiagnosticTrends.memory(DiagnosticSession("a", 1L))
        assertTrue(empty.points.isEmpty())
        assertNull(empty.firstKiB)
    }

    @Test
    fun `export carries the flame graph and trend only when there is data for them`() {
        val bare = DiagnosticExport.toJson(DiagnosticSession("a", 1L, stopped = true))
        assertFalse(bare.has("flameGraph"))
        assertFalse(bare.has("memoryTrend"))
        val full = DiagnosticExport.toJson(
            DiagnosticSession(
                "a", 1L, stopped = true,
                samples = listOf(sample(0, 10L)), foldedProfile = profile("t;x 1\n")
            )
        )
        assertTrue(full.has("flameGraph"))
        assertTrue(full.has("memoryTrend"))
    }
}

/** P2.5 (partial): obfuscated profile labels are resolved through a supplied mapping, never guessed. */
class DiagnosticProfileLabelsTest {

    private fun profile(text: String) = DiagnosticFoldedProfileReader.read(text.byteInputStream())

    private val mapping = com.azzahid.jezail.core.data.models.StaticNameMapping(
        "a".repeat(64),
        listOf(
            com.azzahid.jezail.core.data.models.StaticNameCandidate("a.b", "com.example.Checkout"),
            com.azzahid.jezail.core.data.models.StaticNameCandidate("a.c", "com.example.Cart"),
            com.azzahid.jezail.core.data.models.StaticNameCandidate("a.c", "com.example.Basket"),
        ),
        false
    )

    @Test
    fun `exact matches resolve, ambiguous ones list every candidate, unknown ones stay raw`() {
        val resolved = com.azzahid.jezail.core.data.models.DiagnosticProfileLabels
            .resolve(profile("t;a.b;a.c;z.z 4\n"), mapping)
            .associateBy { it.label }
        assertEquals(listOf("com.example.Checkout"), resolved["a.b"]!!.originals)
        assertFalse(resolved["a.b"]!!.ambiguous)
        assertEquals(setOf("com.example.Cart", "com.example.Basket"), resolved["a.c"]!!.originals.toSet())
        assertTrue(resolved["a.c"]!!.ambiguous)
        assertTrue(resolved["z.z"]!!.originals.isEmpty())
        assertFalse(resolved["z.z"]!!.ambiguous)
    }

    @Test
    fun `weights are carried through unchanged and the stored profile is not modified`() {
        val p = profile("t;a.b 7\n")
        val before = p.stacks
        val r = com.azzahid.jezail.core.data.models.DiagnosticProfileLabels.resolve(p, mapping).single()
        assertEquals(7L, r.inclusiveWeight)
        assertEquals(7L, r.selfWeight)
        assertEquals(before, p.stacks)
    }
}
