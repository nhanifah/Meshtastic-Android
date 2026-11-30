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
package org.meshtastic.core.rfsim.model

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.Vec3

/** A 3D radiation pattern in the world (ENU) frame: gain toward a direction, dBi. Orientation is baked in. */
fun interface RadiationPattern {
    fun gainDbi(directionEnu: Vec3): Double
}

@Serializable
enum class PathType {
    DIRECT_LOS,
    DIRECT_OBSTRUCTED_TERRAIN,
    DIFFRACTED,
    PENETRATION,
    REFLECTED_1,
    REFLECTED_2,
    DIFFUSE_SCATTER,
}

/**
 * One propagation path between a transmitter and a receiver. Losses are positive dB. [receivedPowerDbm] is the path's
 * own mean power; paths are combined in the linear domain by the multipath aggregator. Fields follow the product spec;
 * angles are degrees (azimuth from north, elevation above horizontal).
 */
@Serializable
data class PropagationPath(
    val type: PathType,
    val distanceM: Double,
    val departureAzimuthDeg: Double,
    val departureElevationDeg: Double,
    val arrivalAzimuthDeg: Double,
    val arrivalElevationDeg: Double,
    val txGainDbi: Double,
    val rxGainDbi: Double,
    val freeSpaceLossDb: Double,
    val diffractionLossDb: Double = 0.0,
    val reflectionLossDb: Double = 0.0,
    val penetrationLossDb: Double = 0.0,
    val vegetationLossDb: Double = 0.0,
    val receivedPowerDbm: Double,
    val propagationDelayNs: Double,
    /** 0–1; statistical paths (diffuse scattering) carry less than deterministic ones. */
    val confidence: Double,
    /** Interaction points in the scene frame (reflection/diffraction points), for path inspection. */
    val interactionPoints: List<Vec3Dto> = emptyList(),
    /** True when the path is a statistical estimate rather than a traced geometric ray. */
    val statistical: Boolean = false,
)

@Serializable
data class Vec3Dto(val x: Double, val y: Double, val z: Double) {
    fun toVec3() = Vec3(x, y, z)
}

fun Vec3.toDto() = Vec3Dto(x, y, z)

/** Speed of light, m/s. */
const val SPEED_OF_LIGHT = 299_792_458.0
