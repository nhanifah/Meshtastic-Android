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

import org.meshtastic.core.rfsim.model.LocalBuilding
import org.meshtastic.core.rfsim.model.Scene

/**
 * A point for ray tests: planar scene position plus orthometric height (meters above the terrain datum, i.e. the same
 * vertical reference as [LocalBuilding.roofM]). Using orthometric height rather than ENU z keeps Earth curvature an
 * explicit, k-factor-controlled term ([SceneRay.bulgeM]) instead of a hidden tangent-plane effect.
 */
data class RayPoint(val xy: Vec2, val heightM: Double)

/** One building crossed by a straight ray: entry/exit fractions along the ray and the walls passed. */
data class BuildingCrossing(
    val building: LocalBuilding,
    /** Fractions t in [0,1] where the ray is inside the building's volume (pairs of enter/exit). */
    val insideIntervals: List<ClosedFloatingPointRange<Double>>,
    /** Number of wall (facade) intersections, roof/floor excluded. */
    val wallCount: Int,
    /** Length of the ray inside the building, meters (3D). */
    val indoorLengthM: Double,
)

object SceneRay {
    /** Default effective Earth-radius factor (standard atmosphere). */
    const val K_STANDARD = 4.0 / 3.0

    /** Earth bulge at d1/d2 meters from the ends: d1·d2 / (2·k·R). */
    fun bulgeM(d1: Double, d2: Double, k: Double = K_STANDARD): Double = d1 * d2 / (2 * k * Wgs84.MEAN_RADIUS_M)

    /** Ray height at fraction t, relative to the straight chord, with the Earth bulge subtracted. */
    fun heightAt(a: RayPoint, b: RayPoint, t: Double, k: Double = K_STANDARD): Double {
        val d = (b.xy - a.xy).length
        return a.heightM + t * (b.heightM - a.heightM) - bulgeM(t * d, (1 - t) * d, k)
    }

    /**
     * Every building whose prism (footprint × [baseM, roofM]) the ray a→b passes through. Exact footprint intersection
     * on the R-tree candidates; vertical extent checked at each crossing and in between.
     */
    fun crossings(scene: Scene, a: RayPoint, b: RayPoint, k: Double = K_STANDARD): List<BuildingCrossing> {
        val len2d = (b.xy - a.xy).length
        if (len2d == 0.0) return emptyList()
        val out = ArrayList<BuildingCrossing>()
        for (bld in scene.buildingIndex.querySegment(a.xy, b.xy)) {
            val ts = Polygons.segmentCrossings(bld.ring, a.xy, b.xy).toMutableList()
            val startsInside = Polygons.contains(bld.ring, a.xy)
            if (ts.isEmpty() && !startsInside) continue
            // Planar intervals inside the footprint.
            val edges = buildList {
                if (startsInside) add(0.0)
                addAll(ts)
                if (size % 2 == 1) add(1.0)
            }
            val intervals = ArrayList<ClosedFloatingPointRange<Double>>()
            var walls = 0
            var indoor = 0.0
            for (i in edges.indices step 2) {
                val clipped = clipVertical(a, b, edges[i], edges[i + 1], bld, k) ?: continue
                intervals += clipped
                // A wall is crossed where the planar edge is crossed while the ray is between base and roof.
                if (edges[i] > 0.0 && clipped.start == edges[i]) walls++
                if (edges[i + 1] < 1.0 && clipped.endInclusive == edges[i + 1]) walls++
                val dt = clipped.endInclusive - clipped.start
                val dz = (b.heightM - a.heightM) * dt
                indoor += kotlin.math.sqrt((len2d * dt) * (len2d * dt) + dz * dz)
            }
            if (intervals.isNotEmpty()) out += BuildingCrossing(bld, intervals, walls, indoor)
        }
        return out
    }

    /** True when no building blocks the straight ray (terrain is checked separately by the profile code). */
    fun clearOfBuildings(scene: Scene, a: RayPoint, b: RayPoint, k: Double = K_STANDARD): Boolean =
        crossings(scene, a, b, k).isEmpty()

    /** Sub-interval of [t0, t1] where the ray height is within the building's vertical extent. */
    private fun clipVertical(
        a: RayPoint,
        b: RayPoint,
        t0: Double,
        t1: Double,
        bld: LocalBuilding,
        k: Double,
    ): ClosedFloatingPointRange<Double>? {
        // Height along the ray is a concave parabola in t; sample finely to find the inside part.
        val steps = 16
        var first = Double.NaN
        var last = Double.NaN
        for (i in 0..steps) {
            val t = t0 + (t1 - t0) * i / steps
            val h = heightAt(a, b, t, k)
            if (h <= bld.roofM && h >= bld.baseM) {
                if (first.isNaN()) first = t
                last = t
            }
        }
        return if (first.isNaN()) null else first..last
    }
}
