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
package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.abs

/** A block to evaluate: level and block indices (fine index = block index shl level). */
internal data class BlockRef(val level: Int, val bi: Int, val bj: Int)

/**
 * Mutable bookkeeping of one coverage run (single-threaded: only the collecting coroutine touches it). Samples are
 * appended, never removed; each fine cell points at the finest sample covering it.
 */
internal class CoverageState(private val grid: CoverageGrid, private val txXY: Vec2, private val radiusM: Double) {
    val samples = ArrayList<CellSample>()
    private val byKey = HashMap<Long, Int>()
    val owners = IntArray(grid.size) { -1 }
    private val ownerLevel = IntArray(grid.size) { Int.MAX_VALUE }

    fun contains(b: BlockRef): Boolean = CellSample.key(b.level, b.bi, b.bj) in byKey

    fun add(s: CellSample) {
        val index = samples.size
        samples += s
        byKey[s.key] = index
        val n = 1 shl s.level
        val i0 = s.bi * n
        val j0 = s.bj * n
        for (j in j0 until minOf(j0 + n, grid.rows)) {
            for (i in i0 until minOf(i0 + n, grid.cols)) {
                val idx = grid.index(i, j)
                if (s.level <= ownerLevel[idx]) {
                    owners[idx] = index
                    ownerLevel[idx] = s.level
                }
            }
        }
    }

    /** Blocks of [level] whose area reaches into the radius disc. */
    fun blocksInRadius(level: Int): List<BlockRef> {
        val n = 1 shl level
        val out = ArrayList<BlockRef>()
        for (bj in 0 until grid.rows / n) {
            for (bi in 0 until grid.cols / n) {
                if (reaches(level, bi, bj)) out += BlockRef(level, bi, bj)
            }
        }
        return out
    }

    fun reaches(level: Int, bi: Int, bj: Int): Boolean {
        val n = 1 shl level
        return grid.blockMinDistanceM(bi * n, bj * n, (bi + 1) * n, (bj + 1) * n, txXY) <= radiusM
    }

    /** Children of the block that reach into the radius and are not yet evaluated. */
    fun children(b: BlockRef): List<BlockRef> {
        val l = b.level - 1
        return listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)
            .map { (di, dj) -> BlockRef(l, 2 * b.bi + di, 2 * b.bj + dj) }
            .filter { reaches(it.level, it.bi, it.bj) && !contains(it) }
    }

    /** Samples at [level] the [policy] wants refined, most urgent (smallest |margin|) first. */
    fun refinable(level: Int, policy: RefinementPolicy, scene: Scene, tracesBuildings: Boolean): List<CellSample> =
        samples
            .filter { it.level == level && it.physics != null && it.layers != null }
            .filter { needsRefinement(it, policy, scene, tracesBuildings) }
            .sortedWith(compareBy({ abs(it.layers?.marginDb ?: 0.0) }, { it.bj }, { it.bi }))

    @Suppress("ReturnCount")
    private fun needsRefinement(s: CellSample, policy: RefinementPolicy, scene: Scene, buildings: Boolean): Boolean {
        val p = s.physics ?: return false
        val l = s.layers ?: return false
        val neighbours = neighbourSamples(s)
        val edge = abs(l.marginDb) <= policy.edgeBandDb
        val gradient = neighbours.any { n ->
            val m = n.layers?.medianRssiDbm
            m == null || abs(m - l.medianRssiDbm) >= policy.gradientDb
        }
        val flags = neighbours.any { n ->
            n.physics?.let { it.lineOfSight != p.lineOfSight || it.buildingShadow != p.buildingShadow } ?: true
        }
        val built = buildings && policy.refineBlocksWithBuildings && hasBuildings(s, scene)
        return edge || gradient || flags || built
    }

    /** The samples currently covering the centres of the 4 same-size neighbour blocks. */
    private fun neighbourSamples(s: CellSample): List<CellSample> {
        val n = 1 shl s.level
        val half = n / 2
        return listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1).mapNotNull { (di, dj) ->
            val i = (s.bi + di) * n + half
            val j = (s.bj + dj) * n + half
            if (i !in 0 until grid.cols || j !in 0 until grid.rows) {
                null
            } else {
                owners[grid.index(i, j)].takeIf { it >= 0 }?.let { samples[it] }
            }
        }
    }

    private fun hasBuildings(s: CellSample, scene: Scene): Boolean {
        val n = 1 shl s.level
        val c = grid.blockCenterXY(s.bi * n, s.bj * n, (s.bi + 1) * n, (s.bj + 1) * n)
        val h = n * grid.cellSizeM / 2
        val corners =
            listOf(Vec2(c.x - h, c.y - h), Vec2(c.x + h, c.y + h)).map { scene.frame.toLocal(grid.toGeo(it)).xy }
        val (a, b) = corners
        val box = Bounds2(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
        return scene.buildingIndex.query(box).isNotEmpty()
    }
}
