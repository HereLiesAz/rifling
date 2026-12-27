package com.azzahid.jezail.core.data.models

/** One frame in a flame graph: [totalWeight] counts every stack through it, [selfWeight] only stacks ending here. */
data class FlameNode(
    val label: String,
    val totalWeight: Long,
    val selfWeight: Long,
    val children: List<FlameNode>,
)

/**
 * Builds a flame-graph tree from an imported folded profile. Frames merge by label along the path from the root,
 * so recursion produces a deeper chain rather than inflated counts. Weights keep the import's units (samples,
 * not method calls or time); this describes the imported data and proves nothing about the target's code.
 */
object DiagnosticFlameGraph {

    const val ROOT_LABEL = "all"

    private class Builder(val label: String) {
        var total = 0L
        var self = 0L
        val children = LinkedHashMap<String, Builder>()
    }

    fun build(profile: DiagnosticFoldedProfile): FlameNode {
        profile.validate()
        val root = Builder(ROOT_LABEL)
        for (stack in profile.stacks) {
            var node = root
            node.total += stack.weight
            for (frame in stack.frames) {
                node = node.children.getOrPut(frame) { Builder(frame) }
                node.total += stack.weight
            }
            node.self += stack.weight
        }
        return freeze(root)
    }

    private fun freeze(b: Builder): FlameNode = FlameNode(
        b.label, b.total, b.self,
        b.children.values.map(::freeze).sortedWith(compareByDescending<FlameNode> { it.totalWeight }.thenBy { it.label })
    )
}

/** Total virtual size across the target's observed processes at one sample; null when any process lacked the value. */
data class MemoryPoint(val elapsedMillis: Long, val virtualKiB: Long?, val processCount: Int)

data class MemoryTrend(
    val metric: String,
    val points: List<MemoryPoint>,
    val firstKiB: Long?,
    val lastKiB: Long?,
    val minKiB: Long?,
    val maxKiB: Long?,
    val deltaKiB: Long?,
)

object DiagnosticTrends {

    const val VIRTUAL_SIZE_METRIC = "virtual size (VSZ) summed over the target's observed processes; not resident or heap memory"

    /** Samples without a process snapshot, or with a truncated one, yield a point with no value, never an estimate. */
    fun memory(session: DiagnosticSession): MemoryTrend {
        val points = session.samples.mapNotNull { sample ->
            val snapshot = sample.processSnapshot ?: return@mapNotNull null
            val sizes = snapshot.processes.map { it.virtualMemoryKiB }
            val complete = !snapshot.truncated && sizes.isNotEmpty() && sizes.all { it != null }
            MemoryPoint(sample.elapsedMillis, if (complete) sizes.sumOf { it!! } else null, snapshot.processes.size)
        }
        val values = points.mapNotNull { it.virtualKiB }
        return MemoryTrend(
            VIRTUAL_SIZE_METRIC, points,
            firstKiB = values.firstOrNull(), lastKiB = values.lastOrNull(),
            minKiB = values.minOrNull(), maxKiB = values.maxOrNull(),
            deltaKiB = if (values.size >= 2) values.last() - values.first() else null
        )
    }
}

/**
 * A profile hotspot with the original names an operator-supplied mapping offers for its obfuscated label.
 * [originals] is empty when the mapping has no exact match and holds several names when the match is ambiguous;
 * Rifling never picks one. The mapping is not verified to belong to the profiled build.
 */
data class ResolvedHotspot(
    val label: String,
    val inclusiveWeight: Long,
    val selfWeight: Long,
    val originals: List<String>,
    val ambiguous: Boolean,
)

object DiagnosticProfileLabels {

    /** Derived at analysis time; the stored profile keeps its raw labels. */
    fun resolve(profile: DiagnosticFoldedProfile, mapping: StaticNameMapping): List<ResolvedHotspot> =
        profile.hotspots().map { h ->
            val originals = mapping.originals(h.label)
            ResolvedHotspot(h.label, h.inclusiveWeight, h.selfWeight, originals, originals.size > 1)
        }
}

/**
 * A plain-text rendering of a [FlameNode] tree for the screen: one line per frame, indented by depth, heaviest children
 * first, with each frame's share of the root. Depth, children per frame and the smallest share shown are bounded so a
 * large profile stays readable; a line says how many lighter frames were left out. Weights are the import's units.
 */
/**
 * Bounds a flame tree to what a drawn flame graph can show in a reasonable space, so the UI never lays out an unbounded tree:
 * the heaviest [maxChildren] children of every node (ties broken by label, same order as [FlameGraphText]), nothing below
 * [minPercent] of the root's total weight, and nothing past [maxDepth]. Children removed either way are folded into one
 * synthetic "remainder" child carrying their summed weight, so a row's visible width still adds up to its parent's: the bar
 * never silently loses width. The returned tree has no more nodes than [maxDepth] x [maxChildren] bars wide at any row.
 */
object FlameGraphBounds {
    const val REMAINDER_LABEL = "…"

    fun prune(root: FlameNode, maxDepth: Int = 4, maxChildren: Int = 8, minPercent: Double = 1.0): FlameNode {
        require(maxDepth in 1..16 && maxChildren in 1..50 && minPercent in 0.0..100.0)
        val total = root.totalWeight.coerceAtLeast(1)
        fun walk(node: FlameNode, depth: Int): FlameNode {
            if (depth >= maxDepth || node.children.isEmpty()) return node.copy(children = emptyList())
            val ordered = node.children.sortedWith(compareByDescending<FlameNode> { it.totalWeight }.thenBy { it.label })
            val eligible = ordered.filter { it.totalWeight * 100.0 / total >= minPercent }
            val shown = eligible.take(maxChildren)
            val hiddenWeight = node.children.sumOf { it.totalWeight } - shown.sumOf { it.totalWeight }
            val children = shown.map { walk(it, depth + 1) } +
                if (hiddenWeight > 0) listOf(FlameNode(REMAINDER_LABEL, hiddenWeight, hiddenWeight, emptyList())) else emptyList()
            return node.copy(children = children)
        }
        return walk(root, 0)
    }
}

object FlameGraphText {
    const val MAX_LINES = 200

    fun lines(root: FlameNode, maxDepth: Int = 4, maxChildren: Int = 5, minPercent: Double = 1.0): List<String> {
        require(maxDepth in 1..16 && maxChildren in 1..50 && minPercent in 0.0..100.0)
        val total = root.totalWeight.coerceAtLeast(1)
        val out = ArrayList<String>()
        fun percent(weight: Long) = String.format(java.util.Locale.US, "%.1f%%", weight * 100.0 / total)
        fun walk(node: FlameNode, depth: Int) {
            if (out.size >= MAX_LINES) return
            out += "  ".repeat(depth) + node.label + " · " + node.totalWeight + " (" + percent(node.totalWeight) + ")" +
                if (node.selfWeight > 0) " · self " + node.selfWeight else ""
            if (depth >= maxDepth) return
            val shown = node.children.sortedWith(compareByDescending<FlameNode> { it.totalWeight }.thenBy { it.label })
                .filter { it.totalWeight * 100.0 / total >= minPercent }.take(maxChildren)
            shown.forEach { walk(it, depth + 1) }
            val hidden = node.children.size - shown.size
            if (hidden > 0 && out.size < MAX_LINES) out += "  ".repeat(depth + 1) + "… $hidden lighter frames not shown"
        }
        walk(root, 0)
        return out
    }
}
