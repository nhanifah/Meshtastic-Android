/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
@file:Suppress("MagicNumber")

package org.meshtastic.core.rfsim.geo

import kotlin.math.max
import kotlin.math.min

/** Axis-aligned bounds in a [LocalFrame], meters. */
data class Bounds2(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    fun intersects(o: Bounds2) = minX <= o.maxX && maxX >= o.minX && minY <= o.maxY && maxY >= o.minY

    fun union(o: Bounds2) = Bounds2(min(minX, o.minX), min(minY, o.minY), max(maxX, o.maxX), max(maxY, o.maxY))

    fun expand(by: Double) = Bounds2(minX - by, minY - by, maxX + by, maxY + by)

    val centerX: Double
        get() = (minX + maxX) / 2

    val centerY: Double
        get() = (minY + maxY) / 2

    companion object {
        fun of(points: List<Vec2>): Bounds2 = Bounds2(
            points.minOf { it.x },
            points.minOf { it.y },
            points.maxOf { it.x },
            points.maxOf { it.y },
        )

        fun ofSegment(a: Vec2, b: Vec2) = Bounds2(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }
}

/** Planar polygon helpers on closed rings given without the repeated closing vertex. */
object Polygons {
    /** Even-odd point-in-polygon. */
    fun contains(ring: List<Vec2>, p: Vec2): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    /** Signed area; positive for counter-clockwise rings. */
    fun signedArea(ring: List<Vec2>): Double {
        var s = 0.0
        for (i in ring.indices) s += ring[i] cross ring[(i + 1) % ring.size]
        return s / 2
    }

    /**
     * Parameters t in [0,1] along segment p→q where it crosses the ring's edges, sorted. Exact, so a 6 m wide building
     * is found no matter how coarse the terrain grid is.
     */
    fun segmentCrossings(ring: List<Vec2>, p: Vec2, q: Vec2): List<Double> {
        val d = q - p
        val out = ArrayList<Double>(4)
        for (i in ring.indices) {
            val a = ring[i]
            val e = ring[(i + 1) % ring.size] - a
            val denom = d cross e
            if (denom == 0.0) continue
            val ap = a - p
            val t = (ap cross e) / denom
            val u = (ap cross d) / denom
            if (t in 0.0..1.0 && u >= 0.0 && u < 1.0) out += t
        }
        out.sort()
        return out
    }
}

/**
 * Sort-Tile-Recursive packed R-tree (Leutenegger et al. 1997) over immutable items. Built once per scene; queries are
 * O(log n + k). Used for building, facade and vegetation lookups so no ray tests every building.
 */
class StrTree<T>(items: List<Pair<Bounds2, T>>, private val nodeCapacity: Int = 10) {
    private class Node<T>(val bounds: Bounds2, val children: List<Node<T>>, val item: T?)

    private val root: Node<T>? = build(items.map { Node(it.first, emptyList(), it.second) })

    val size: Int = items.size

    fun query(area: Bounds2): List<T> {
        val out = ArrayList<T>()
        val stack = ArrayDeque<Node<T>>()
        root?.let { stack.addLast(it) }
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            if (!n.bounds.intersects(area)) continue
            if (n.children.isEmpty()) n.item?.let { out += it } else n.children.forEach { stack.addLast(it) }
        }
        return out
    }

    /** Items whose bounds touch the segment's bounding box (callers refine with exact geometry). */
    fun querySegment(a: Vec2, b: Vec2, pad: Double = 0.0): List<T> = query(Bounds2.ofSegment(a, b).expand(pad))

    @Suppress("ReturnCount")
    private fun build(level: List<Node<T>>): Node<T>? {
        if (level.isEmpty()) return null
        if (level.size == 1) return level[0]
        val leaves = level.size
        val slices = kotlin.math.ceil(kotlin.math.sqrt(leaves.toDouble() / nodeCapacity)).toInt().coerceAtLeast(1)
        val perSlice = kotlin.math.ceil(leaves.toDouble() / slices).toInt()
        val parents = ArrayList<Node<T>>()
        level
            .sortedBy { it.bounds.centerX }
            .chunked(perSlice)
            .forEach { slice ->
                slice
                    .sortedBy { it.bounds.centerY }
                    .chunked(nodeCapacity)
                    .forEach { group ->
                        val b = group.drop(1).fold(group[0].bounds) { acc, n -> acc.union(n.bounds) }
                        parents += Node(b, group, null)
                    }
            }
        return build(parents)
    }
}
