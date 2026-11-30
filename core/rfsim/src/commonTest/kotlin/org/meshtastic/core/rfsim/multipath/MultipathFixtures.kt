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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.LocalBuilding
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.RadiationPattern
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.WallMaterial

internal object MultipathFixtures {
    const val F_HZ = 915e6
    val ISOTROPIC = RadiationPattern { 0.0 }
    val ALWAYS_CLEAR: TerrainClear = { _, _ -> true }

    /** Axis-aligned box building, counter-clockwise ring, ground at 0 m. */
    fun box(
        id: String,
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
        heightM: Double,
        material: WallMaterial = WallMaterial.CONCRETE,
    ): LocalBuilding {
        val src =
            Building(
                id = id,
                outer = listOf(LatLon(0.0, 0.0), LatLon(0.0, 0.0), LatLon(0.0, 0.0)),
                heightM = heightM,
                heightSigmaM = 0.0,
                heightSource = HeightSource.EXPLICIT_HEIGHT,
                material = material,
                materialSource = ValueSource.USER_PROVIDED,
                dataset = "test",
            )
        return LocalBuilding(src, listOf(Vec2(x0, y0), Vec2(x1, y0), Vec2(x1, y1), Vec2(x0, y1)), emptyList(), 0.0)
    }

    fun scene(vararg b: LocalBuilding) = Scene(LocalFrame(LatLon(0.0, 0.0)), FlatTerrain(0.0), b.toList())

    fun end(x: Double, y: Double, h: Double) = LinkEndpoint(RayPoint(Vec2(x, y), h), ISOTROPIC)

    /** A synthetic path of the given type and power, for aggregation tests. */
    fun path(type: PathType, dbm: Double, distanceM: Double = 100.0, arrivalAzDeg: Double = 0.0) = PropagationPath(
        type = type,
        distanceM = distanceM,
        departureAzimuthDeg = 0.0,
        departureElevationDeg = 0.0,
        arrivalAzimuthDeg = arrivalAzDeg,
        arrivalElevationDeg = 0.0,
        txGainDbi = 0.0,
        rxGainDbi = 0.0,
        freeSpaceLossDb = 0.0,
        receivedPowerDbm = dbm,
        propagationDelayNs = 0.0,
        confidence = 1.0,
        statistical = type == PathType.DIFFUSE_SCATTER,
    )
}
