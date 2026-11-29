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

package org.meshtastic.core.rfsim.multipath

import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.Polygons
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.LocalBuilding
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One vertical building wall: the footprint edge [a]→[b] of [building] extruded from its base to its roof. [normal] is
 * the horizontal unit normal pointing out of the building (right of the edge for a counter-clockwise ring).
 */
data class Facade(val building: LocalBuilding, val a: Vec2, val b: Vec2, val normal: Vec2, val edgeIndex: Int) {
    val lengthM: Double
        get() = (b - a).length

    /** The normal as a 3D vector (z = 0): walls are vertical. */
    val normal3: Vec3
        get() = Vec3(normal.x, normal.y, 0.0)

    /** Signed distance of [p] from the wall plane, positive on the outward side, meters. */
    fun signedDistance(p: Vec2): Double = (p - a) dot normal

    /** Image of [p] mirrored in the wall plane (image-source construction). */
    fun mirror(p: Vec2): Vec2 = p - normal * (2.0 * signedDistance(p))

    /**
     * Where the line p→q crosses the wall's infinite line: (u along a→b, t along p→q), or null when parallel. The
     * reflection point is on the facade only for u ∈ [0, 1].
     */
    fun intersect(p: Vec2, q: Vec2): Pair<Double, Double>? {
        val d = q - p
        val e = b - a
        val denom = d cross e
        if (denom == 0.0) return null
        val ap = a - p
        return ((ap cross d) / denom) to ((ap cross e) / denom)
    }

    /** Point on the facade at fraction [u] along a→b. */
    fun at(u: Double): Vec2 = a + (b - a) * u
}

/** Facade extraction and the excess-path-length ellipse query. */
object Facades {
    /** Outer-ring walls of a building. Courtyard (hole) walls are not used as reflectors. */
    fun of(building: LocalBuilding): List<Facade> {
        val ring = building.ring
        val ccw = Polygons.signedArea(ring) > 0
        return ring.indices.mapNotNull { i ->
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val e = b - a
            val len = e.length
            if (len <= 0.0) {
                null
            } else {
                val n = if (ccw) Vec2(e.y / len, -e.x / len) else Vec2(-e.y / len, e.x / len)
                Facade(building, a, b, n, i)
            }
        }
    }

    /**
     * Facades that can host a reflection point P with |TX−P| + |P−RX| ≤ |TX−RX| + [maxExcessM] (planar). Buildings come
     * from the scene R-tree over the ellipse's bounding box; each wall is then tested exactly by minimising the
     * (convex) focal-distance sum along the segment. Sorted by that minimum, shortest first, capped at [limit].
     */
    fun inEllipse(scene: Scene, tx: Vec2, rx: Vec2, maxExcessM: Double, limit: Int): List<Pair<Facade, Double>> {
        val c = (rx - tx).length / 2
        val semiMajor = c + maxExcessM / 2
        val semiMinor = sqrt(max(0.0, semiMajor * semiMajor - c * c))
        val theta = atan2(rx.y - tx.y, rx.x - tx.x)
        val ex = sqrt(semiMajor * semiMajor * cos(theta) * cos(theta) + semiMinor * semiMinor * sin(theta) * sin(theta))
        val ey = sqrt(semiMajor * semiMajor * sin(theta) * sin(theta) + semiMinor * semiMinor * cos(theta) * cos(theta))
        val mid = (tx + rx) * 0.5
        val box = Bounds2(mid.x - ex, mid.y - ey, mid.x + ex, mid.y + ey)
        return scene.buildingIndex
            .query(box)
            .flatMap { of(it) }
            .map { it to minFocalSum(it, tx, rx) }
            .filter { it.second <= 2 * semiMajor }
            .sortedBy { it.second }
            .take(limit)
    }

    /** Ternary search of |tx−Q| + |Q−rx| over Q on the facade segment (the function is convex in u). */
    private fun minFocalSum(f: Facade, tx: Vec2, rx: Vec2): Double {
        var lo = 0.0
        var hi = 1.0
        repeat(TERNARY_STEPS) {
            val m1 = lo + (hi - lo) / 3
            val m2 = hi - (hi - lo) / 3
            if (focal(f.at(m1), tx, rx) < focal(f.at(m2), tx, rx)) hi = m2 else lo = m1
        }
        return focal(f.at((lo + hi) / 2), tx, rx)
    }

    private fun focal(q: Vec2, tx: Vec2, rx: Vec2) = (q - tx).length + (rx - q).length

    private const val TERNARY_STEPS = 40
}
