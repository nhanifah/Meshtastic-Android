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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.Scene
import kotlin.math.ceil

/**
 * The terrain line-of-sight test the multipath tracers need ([org.meshtastic.core.rfsim.multipath.TerrainClear]): the
 * straight ray a→b (k-factor bulge subtracted, [SceneRay.heightAt]) must stay above the DEM at every sample, sampled at
 * the DEM resolution ([org.meshtastic.core.rfsim.model.DatasetInfo.resolutionM], else 30 m). Samples where the DEM has
 * no data are skipped (counted as clear); the direct-path profile reports those gaps. Sample positions interpolate
 * lat/lon linearly between the ends, as the prop profile builder does (sub-meter from the geodesic at scene scale).
 */
internal class TerrainVisibility(private val scene: Scene, private val kFactor: Double) {
    private val stepM = scene.terrain.info.resolutionM?.takeIf { it > 0 } ?: DEFAULT_STEP_M

    fun clear(a: RayPoint, b: RayPoint): Boolean {
        val len = (b.xy - a.xy).length
        val n = ceil(len / stepM).toInt().coerceAtLeast(2)
        val pa = scene.frame.toGeo(Vec3(a.xy.x, a.xy.y, 0.0)).first
        val pb = scene.frame.toGeo(Vec3(b.xy.x, b.xy.y, 0.0)).first
        return (1 until n).none { i ->
            val t = i.toDouble() / n
            val lat = pa.latitude + t * (pb.latitude - pa.latitude)
            val ground = scene.groundM(LatLon(lat, pa.longitude + t * (pb.longitude - pa.longitude)))
            ground != null && ground > SceneRay.heightAt(a, b, t, kFactor)
        }
    }

    private companion object {
        const val DEFAULT_STEP_M = 30.0
    }
}
