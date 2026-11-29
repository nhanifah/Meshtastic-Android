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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.model.LocalBuilding

/** A radio terminal: WGS84 position and antenna height above the local ground, meters. */
data class Endpoint(val position: LatLon, val heightAglM: Double)

/** The fixed geometry of a profile: antenna heights above the datum, planar endpoints, k, λ. */
data class ProfileGeometry(
    val txAntennaM: Double,
    val rxAntennaM: Double,
    val txXY: Vec2,
    val rxXY: Vec2,
    val kFactor: Double,
    val wavelengthM: Double,
    /** Profile samples where the DEM had no data and the height was interpolated from neighbours. */
    val terrainGapCount: Int,
)

/**
 * The terrain + building surface between two terminals, ordered from the transmitter. [distanceM] is along the path
 * (d[0] = 0, last = path length), [terrainM] the ground and [surfaceM] the obstacle surface (ground, or a building roof
 * = building ground + building height), both orthometric meters in the terrain datum. Building edges are exact points
 * (a wall is two samples at the same distance: foot and top), so a 5 m building appears even on a 30 m DEM.
 * [buildingIndex] is the index into [buildings] of the roof a sample lies on, or −1. Earth curvature is not baked into
 * the heights: it is the k-factor bulge, see [bulgeM].
 *
 * For path inspection: terrain, surface, [losHeightM] (the straight ray, bulge removed), and [fresnelRadiusM].
 */
class SurfaceProfile(
    val distanceM: DoubleArray,
    val terrainM: DoubleArray,
    val surfaceM: DoubleArray,
    val buildingIndex: IntArray,
    val buildings: List<LocalBuilding>,
    val geometry: ProfileGeometry,
) {
    val size: Int
        get() = distanceM.size

    val lengthM: Double
        get() = distanceM[distanceM.size - 1]

    /** Earth bulge at sample [i], meters ([SceneRay.bulgeM]). */
    fun bulgeM(i: Int): Double = SceneRay.bulgeM(distanceM[i], lengthM - distanceM[i], geometry.kFactor)

    /** Height of the straight TX→RX ray above the datum at sample [i] (the bulge is subtracted), meters. */
    fun losHeightM(i: Int): Double {
        val t = distanceM[i] / lengthM
        return geometry.txAntennaM + t * (geometry.rxAntennaM - geometry.txAntennaM) - bulgeM(i)
    }

    /** First Fresnel-zone radius at sample [i], meters. */
    fun fresnelRadiusM(i: Int): Double = P526.fresnelRadiusM(geometry.wavelengthM, distanceM[i], lengthM - distanceM[i])

    /** Planar scene position of sample [i]. */
    fun positionXY(i: Int): Vec2 = geometry.txXY + (geometry.rxXY - geometry.txXY) * (distanceM[i] / lengthM)
}
