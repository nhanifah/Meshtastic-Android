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
package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.Vec2
import kotlin.math.hypot

/** Geometry of a valid specular chain: reflection points in order and the unfolded 3D length (m). */
data class ChainGeometry(val facades: List<Facade>, val points: List<RayPoint>, val lengthM: Double)

/**
 * Image-source solver for an ordered list of vertical facades (order n = facades.size, 1 or 2 in practice).
 *
 * Images I₀ = TX, Iₖ = mirror(Iₖ₋₁, facadeₖ). Back-tracing from RX: Pₙ = (Iₙ→RX) ∩ facadeₙ, Pₖ = (Iₖ→Pₖ₊₁) ∩ facadeₖ.
 * The unfolded path is the straight line Iₙ→RX, so its 3D length is √(L₂D² + Δh²) and the height at every Pₖ follows
 * linearly from the cumulative planar length (walls are vertical, so mirroring preserves height).
 *
 * A chain is rejected unless every Pₖ lies inside its facade segment (u ∈ [0, 1]) and between the building's base and
 * roof, and the point before and after each Pₖ are on that facade's outward side (both strictly, by [SIDE_EPS_M]).
 * Visibility is not checked here; see [ImageSourceReflector].
 */
object ReflectionChain {
    /** Points closer than this to a wall plane are treated as on it (rejected): meters. */
    const val SIDE_EPS_M = 1e-3

    @Suppress("ReturnCount")
    fun solve(tx: RayPoint, rx: RayPoint, facades: List<Facade>): ChainGeometry? {
        if (facades.isEmpty()) return null
        val images = ArrayList<Vec2>(facades.size + 1).apply { add(tx.xy) }
        for (f in facades) images += f.mirror(images.last())
        val planarReversed = ArrayList<Vec2>(facades.size)
        var target = rx.xy
        for (k in facades.indices.reversed()) {
            val f = facades[k]
            val (u, t) = f.intersect(images[k + 1], target) ?: return null
            if (u !in 0.0..1.0 || t !in 0.0..1.0) return null
            val p = images[k + 1] + (target - images[k + 1]) * t
            planarReversed += p
            target = p
        }
        val seq = buildList {
            add(tx.xy)
            addAll(planarReversed.asReversed())
            add(rx.xy)
        }
        return if (sidesValid(facades, seq)) withHeights(tx, rx, facades, seq) else null
    }

    private fun sidesValid(facades: List<Facade>, seq: List<Vec2>): Boolean = facades.indices.all { k ->
        facades[k].signedDistance(seq[k]) > SIDE_EPS_M && facades[k].signedDistance(seq[k + 2]) > SIDE_EPS_M
    }

    @Suppress("ReturnCount")
    private fun withHeights(tx: RayPoint, rx: RayPoint, facades: List<Facade>, seq: List<Vec2>): ChainGeometry? {
        val legs = seq.zipWithNext { a, b -> (b - a).length }
        val planarLength = legs.sum()
        if (planarLength <= 0.0) return null
        var s = 0.0
        val points = ArrayList<RayPoint>(facades.size)
        for (k in facades.indices) {
            s += legs[k]
            val h = tx.heightM + (rx.heightM - tx.heightM) * s / planarLength
            val b = facades[k].building
            if (h < b.baseM || h > b.roofM) return null
            points += RayPoint(seq[k + 1], h)
        }
        return ChainGeometry(facades, points, hypot(planarLength, rx.heightM - tx.heightM))
    }
}
