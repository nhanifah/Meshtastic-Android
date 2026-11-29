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

package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.sqrt

/** Length of the straight ray that runs through vegetation canopy, for [P833]. */
internal object VegetationRay {
    private const val STEPS = 16

    /**
     * 3D length (m) of a→b that is inside a vegetation footprint and between that area's ground and its canopy top
     * (ground + canopy height), using the k-factor ray height of [SceneRay.heightAt]. Overlapping areas each count.
     */
    fun depthM(scene: Scene, a: RayPoint, b: RayPoint, kFactor: Double): Double {
        val dxy = (b.xy - a.xy).length
        val dz = b.heightM - a.heightM
        val len3 = sqrt(dxy * dxy + dz * dz)
        var depth = 0.0
        for (v in scene.vegetationIndex.querySegment(a.xy, b.xy)) {
            val iv = footprintIntervals(v.ring, a.xy, b.xy)
            val top = v.groundM + v.source.canopyHeightM
            for (k in iv.indices step 2) depth += insideFraction(a, b, iv[k], iv[k + 1], v.groundM, top, kFactor) * len3
        }
        return depth
    }

    /** Fraction of t in [t0, t1] where the ray is within [bottom, top] (midpoint rule on [STEPS] cells). */
    private fun insideFraction(
        a: RayPoint,
        b: RayPoint,
        t0: Double,
        t1: Double,
        bottom: Double,
        top: Double,
        k: Double,
    ): Double {
        var inside = 0
        for (i in 0 until STEPS) {
            val h = SceneRay.heightAt(a, b, t0 + (t1 - t0) * (i + 0.5) / STEPS, k)
            if (h in bottom..top) inside++
        }
        return (t1 - t0) * inside / STEPS
    }
}
