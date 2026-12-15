package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.DiagnosticFlameGraph
import com.azzahid.jezail.core.data.models.DiagnosticFoldedProfileReader
import com.azzahid.jezail.core.data.models.FlameGraphText
import com.azzahid.jezail.core.data.models.FlameNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2.6: the text outline of a flame graph shown on the session screen. */
class FlameGraphTextTest {
    private fun node(label: String, total: Long, self: Long = 0, vararg children: FlameNode) = FlameNode(label, total, self, children.toList())

    private val tree = node("all", 100, 0,
        node("main", 90, 10, node("work", 60, 60), node("idle", 20, 20)),
        node("gc", 10, 10))

    @Test fun `frames are indented by depth, heaviest first, with their share of the root`() {
        assertEquals(listOf(
            "all · 100 (100.0%)",
            "  main · 90 (90.0%) · self 10",
            "    work · 60 (60.0%) · self 60",
            "    idle · 20 (20.0%) · self 20",
            "  gc · 10 (10.0%) · self 10",
        ), FlameGraphText.lines(tree))
    }

    @Test fun `depth, children and the smallest share are bounded and the omission is stated`() {
        val shallow = FlameGraphText.lines(tree, maxDepth = 1)
        assertEquals(3, shallow.size)
        assertTrue(shallow.none { it.contains("work") })
        val narrow = FlameGraphText.lines(tree, maxChildren = 1)
        assertTrue(narrow.contains("  … 1 lighter frames not shown"))
        val floor = FlameGraphText.lines(tree, minPercent = 15.0)
        assertTrue(floor.none { it.contains("gc") })
        assertTrue(floor.any { it.contains("1 lighter frames not shown") })
    }

    @Test fun `an empty tree and bad arguments are handled`() {
        assertEquals(listOf("all · 0 (0.0%)"), FlameGraphText.lines(node("all", 0)))
        assertThrows(IllegalArgumentException::class.java) { FlameGraphText.lines(tree, maxDepth = 0) }
        assertThrows(IllegalArgumentException::class.java) { FlameGraphText.lines(tree, maxChildren = 0) }
        assertThrows(IllegalArgumentException::class.java) { FlameGraphText.lines(tree, minPercent = 101.0) }
    }

    @Test fun `the number of lines is capped`() {
        val wide = node("all", 1000, 0, *Array(500) { node("f$it", 2, 2) })
        assertTrue(FlameGraphText.lines(wide, maxChildren = 50, minPercent = 0.0).size <= FlameGraphText.MAX_LINES)
    }

    @Test fun `it renders a real imported profile`() {
        val profile = DiagnosticFoldedProfileReader.read("t;root;work 6\nt;root;idle 2\nt;root 2\n".byteInputStream())
        val lines = FlameGraphText.lines(DiagnosticFlameGraph.build(profile))
        assertEquals("all · 10 (100.0%)", lines.first())
        assertTrue(lines.any { it.trim().startsWith("work · 6 (60.0%)") })
    }
}
