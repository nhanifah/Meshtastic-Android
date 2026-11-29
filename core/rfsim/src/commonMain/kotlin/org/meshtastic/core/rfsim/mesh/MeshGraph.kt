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
package org.meshtastic.core.rfsim.mesh

import kotlinx.serialization.Serializable

/** A candidate relay path with the product of its link probabilities (an upper bound: ignores contention). */
@Serializable data class RelayPath(val nodeIds: List<String>, val linkProbabilityProduct: Double)

/**
 * Connectivity structure derived from the link matrix with a direct-link threshold. This describes RF reachability
 * (which links exist), not delivery: use [FloodSimulator] for end-to-end delivery probabilities.
 */
class MeshGraph(private val nodes: List<MeshNode>, private val links: LinkMatrix, val threshold: Double = 0.5) {
    init {
        require(nodes.map { it.id } == links.nodeIds) { "nodes and link matrix must share node order" }
    }

    private val n = nodes.size

    /** Directed edge tx → rx when P(tx→rx) ≥ [threshold]. */
    fun hasDirectLink(tx: Int, rx: Int): Boolean = tx != rx && links.p(tx, rx) >= threshold

    fun directLinks(): List<Pair<String, String>> = (0 until n).flatMap { i ->
        (0 until n).filter { hasDirectLink(i, it) }.map { links.nodeIds[i] to links.nodeIds[it] }
    }

    /**
     * Nodes reachable from [src] over direct links where every intermediate node rebroadcasts and the path uses at most
     * hopLimit + 1 links (the source's hop limit counts relays).
     */
    fun relayAssistedReachable(src: Int, hopLimit: Int = nodes[src].hopLimit): Set<Int> {
        val depth = IntArray(n) { -1 }
        depth[src] = 0
        val frontier = ArrayDeque(listOf(src))
        while (frontier.isNotEmpty()) {
            val u = frontier.removeFirst()
            if (u != src && (!nodes[u].isRebroadcaster || depth[u] > hopLimit)) continue
            for (v in 0 until n) {
                if (depth[v] < 0 && hasDirectLink(u, v)) {
                    depth[v] = depth[u] + 1
                    if (depth[v] <= hopLimit + 1) frontier.addLast(v) else depth[v] = -1
                }
            }
        }
        return (0 until n).filter { it != src && depth[it] > 0 }.toSet()
    }

    /** Up to [maxPaths] simple relay paths src → dst through rebroadcasters, best link-probability product first. */
    fun relayPaths(src: Int, dst: Int, hopLimit: Int = nodes[src].hopLimit, maxPaths: Int = 10): List<RelayPath> {
        val found = mutableListOf<RelayPath>()
        fun dfs(path: List<Int>, prob: Double) {
            val u = path.last()
            if (u == dst) {
                found += RelayPath(path.map { links.nodeIds[it] }, prob)
                return
            }
            if (path.size > hopLimit + 1 || (u != src && !nodes[u].isRebroadcaster)) return
            for (v in 0 until n) if (v !in path && hasDirectLink(u, v)) dfs(path + v, prob * links.p(u, v))
        }
        dfs(listOf(src), 1.0)
        return found.sortedByDescending { it.linkProbabilityProduct }.take(maxPaths)
    }

    /** Number of rebroadcasting nodes (other than [exclude]) with a direct link into [node]. */
    fun redundancy(node: Int, exclude: Int? = null): Int =
        (0 until n).count { it != exclude && nodes[it].isRebroadcaster && hasDirectLink(it, node) }

    /** Nodes with no direct link in either direction. */
    fun isolatedNodes(): List<String> = (0 until n)
        .filter { i -> (0 until n).none { hasDirectLink(i, it) || hasDirectLink(it, i) } }
        .map { links.nodeIds[it] }
}
