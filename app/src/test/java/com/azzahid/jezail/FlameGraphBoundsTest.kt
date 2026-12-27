package com.azzahid.jezail

import com.azzahid.jezail.core.data.models.FlameGraphBounds
import com.azzahid.jezail.core.data.models.FlameNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlameGraphBoundsTest {
    private fun leaf(label: String, weight: Long) = FlameNode(label, weight, weight, emptyList())

    @Test fun childrenBeyondTheLimitAreFoldedIntoARemainderOfTheSameWeight() {
        val root = FlameNode("all", 100, 0, listOf(leaf("a", 50), leaf("b", 30), leaf("c", 15), leaf("d", 5)))
        val pruned = FlameGraphBounds.prune(root, maxChildren = 2, minPercent = 0.0)
        assertEquals(listOf("a", "b", FlameGraphBounds.REMAINDER_LABEL), pruned.children.map { it.label })
        assertEquals(20L, pruned.children.last().totalWeight)
        // The bar's visible width always sums to its parent's: nothing is silently lost.
        assertEquals(root.totalWeight, pruned.children.sumOf { it.totalWeight })
    }

    @Test fun childrenAreSortedHeaviestFirstTiesBrokenByLabel() {
        val root = FlameNode("all", 30, 0, listOf(leaf("b", 10), leaf("a", 10), leaf("c", 10)))
        val pruned = FlameGraphBounds.prune(root, maxChildren = 10, minPercent = 0.0)
        assertEquals(listOf("a", "b", "c"), pruned.children.map { it.label })
    }

    @Test fun belowMinPercentIsFoldedAway() {
        val root = FlameNode("all", 100, 0, listOf(leaf("big", 95), leaf("tiny", 5)))
        val pruned = FlameGraphBounds.prune(root, maxChildren = 10, minPercent = 10.0)
        assertEquals(listOf("big", FlameGraphBounds.REMAINDER_LABEL), pruned.children.map { it.label })
    }

    @Test fun depthIsBoundedAndNoRemainderWhenNothingIsHidden() {
        val deep = leaf("leaf", 1)
        val mid = FlameNode("mid", 1, 0, listOf(deep))
        val root = FlameNode("all", 1, 0, listOf(mid))
        val pruned = FlameGraphBounds.prune(root, maxDepth = 1, maxChildren = 10, minPercent = 0.0)
        assertTrue(pruned.children.single().children.isEmpty())
        assertEquals(listOf("mid"), pruned.children.map { it.label })
    }

    @Test fun nothingHiddenMeansNoRemainderNode() {
        val root = FlameNode("all", 10, 0, listOf(leaf("a", 10)))
        val pruned = FlameGraphBounds.prune(root, maxChildren = 10, minPercent = 0.0)
        assertEquals(listOf("a"), pruned.children.map { it.label })
    }

    @Test fun rejectsOutOfRangeParameters() {
        val root = leaf("all", 1)
        assertTrue(runCatching { FlameGraphBounds.prune(root, maxDepth = 0) }.isFailure)
        assertTrue(runCatching { FlameGraphBounds.prune(root, maxChildren = 0) }.isFailure)
        assertTrue(runCatching { FlameGraphBounds.prune(root, minPercent = -1.0) }.isFailure)
    }
}
