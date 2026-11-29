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
package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.LocalBuilding
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.sqrt

/**
 * A lateral (horizontal-plane) diffraction path around the vertical edges of the obstructing buildings: TX → [corner] →
 * RX, where [corner] is the equivalent edge of Bullington's construction applied in the horizontal plane to the
 * building vertices on one side of the ray (lateral offset playing the role of height; P.526-15 §4.5.1, flat geometry).
 * [v] is that construction's vb and [lossDb] its Lb (J(vb) plus the same edge correction the over-rooftop path gets),
 * so several corners are never summed and the two alternatives share one footing. [lengthM] is the 3D length of the
 * bent path; [building] the one owning the vertex that sets the TX-side slope.
 */
data class CornerPath(
    val corner: Vec2,
    val cornerHeightM: Double,
    val building: LocalBuilding,
    val v: Double,
    val lossDb: Double,
    val lengthM: Double,
    /** +1 when the corner is left of the TX→RX direction, −1 right. */
    val side: Int,
)

/**
 * Corner diffraction as an ALTERNATIVE to over-rooftop diffraction (never added to it). For each side of the ray the
 * obstructing buildings' vertices between the terminals form a lateral profile; its Bullington point is the corner. The
 * horizon rays touch those vertices, so the bent path clears them by construction; both legs are then checked against
 * every other building with the exact [SceneRay.crossings] and a blocked side is dropped. The cheaper side wins. Street
 * canyons that need more than one bend are out of scope.
 */
internal class CornerDiffraction(private val scene: Scene, private val kFactor: Double) {
    fun best(
        a: RayPoint,
        b: RayPoint,
        obstructing: List<LocalBuilding>,
        excluded: Set<LocalBuilding>,
        wavelengthM: Double,
    ): CornerPath? {
        val l = side(a, b, obstructing, wavelengthM, 1)?.let { clearPath(a, b, it, excluded) }
        val r = side(a, b, obstructing, wavelengthM, -1)?.let { clearPath(a, b, it, excluded) }
        return listOfNotNull(l, r).minByOrNull { it.lossDb }
    }

    /** Bullington over the lateral profile of the vertices on [side], or null when there are none. */
    private fun side(a: RayPoint, b: RayPoint, blds: List<LocalBuilding>, lambda: Double, side: Int): CornerPath? {
        val dir = b.xy - a.xy
        val len = dir.length
        val d = Doubles()
        val h = Doubles()
        val owner = ArrayList<LocalBuilding>()
        d.add(0.0)
        h.add(0.0)
        for (bld in blds) {
            for (c in bld.ring) {
                val rel = c - a.xy
                val s = (rel dot dir) / (len * len)
                val lateral = (dir cross rel) / len * side // > 0 on the requested side
                if (s > 0.0 && s < 1.0 && lateral > 0.0) {
                    d.add(s * len)
                    h.add(lateral)
                    owner += bld
                }
            }
        }
        if (owner.isEmpty()) return null
        d.add(len)
        h.add(0.0)
        val bull = Bullington.compute(d.toArray(), h.toArray(), d.size, 0.0, 0.0, lambda, Double.POSITIVE_INFINITY)
        val s = bull.breakpointM / len
        val normal = Vec2(-dir.y, dir.x) * (side / len)
        val corner = a.xy + dir * s + normal * (bull.breakpointHeightM + NUDGE_M)
        val bld = owner[(bull.txEdgeIndex - 1).coerceIn(0, owner.size - 1)]
        return CornerPath(corner, SceneRay.heightAt(a, b, s, kFactor), bld, bull.v, bull.lossDb, 0.0, side)
    }

    /** The candidate with its leg length when TX→corner and corner→RX are both free of buildings, else null. */
    private fun clearPath(a: RayPoint, b: RayPoint, c: CornerPath, excluded: Set<LocalBuilding>): CornerPath? {
        val p = RayPoint(c.corner, c.cornerHeightM)
        val clear = !blocked(a, p, excluded) && !blocked(p, b, excluded)
        return if (clear) c.copy(lengthM = len3(a, p) + len3(p, b)) else null
    }

    private fun blocked(a: RayPoint, b: RayPoint, excluded: Set<LocalBuilding>): Boolean =
        SceneRay.crossings(scene, a, b, kFactor).any { it.building !in excluded }

    private fun len3(a: RayPoint, b: RayPoint): Double {
        val dxy = (b.xy - a.xy).length
        val dz = b.heightM - a.heightM
        return sqrt(dxy * dxy + dz * dz)
    }

    private companion object {
        /** Step a few centimeters outside the horizon rays so the legs do not graze the vertices themselves. */
        const val NUDGE_M = 0.05
    }
}
