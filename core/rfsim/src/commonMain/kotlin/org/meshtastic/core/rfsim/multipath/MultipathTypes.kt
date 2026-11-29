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

import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.RadiationPattern

/** Antenna polarisation as a unit E-field direction in ENU. Meshtastic whips are normally mounted vertically. */
object Polarization {
    val VERTICAL = Vec3(0.0, 0.0, 1.0)
}

/**
 * Terrain line-of-sight test injected by the caller (terrain profiles are owned by the propagation package): true when
 * the straight ray between the two points clears the terrain.
 */
typealias TerrainClear = (RayPoint, RayPoint) -> Boolean

/** One end of a link as the multipath tracer sees it. [pattern] carries the antenna orientation (world frame). */
data class LinkEndpoint(
    val position: RayPoint,
    val pattern: RadiationPattern,
    val polarization: Vec3 = Polarization.VERTICAL,
)

/**
 * Image-source tracer settings. Defaults are engineering assumptions (shown in the docs), not measurements:
 *
 * @property maxExcessPathM planar excess-path-length bound of the candidate ellipse (|TX−P|+|P−RX| − |TX−RX|).
 * @property maxFacades cap on candidate facades taken from the ellipse, nearest-first.
 * @property highAccuracy enables selected second-order reflections.
 * @property secondOrderFacades K: the K best first-order candidates form the K·(K−1) ordered facade pairs tested.
 * @property maxSecondOrderPaths strongest second-order paths kept.
 * @property facadeRoughnessM facade surface-height standard deviation σh for the Rayleigh factor.
 * @property scatteringS Degli-Esposti scattering coefficient S; (1 − S²) of the energy stays specular. Use the same S
 *   as [DiffuseScattering] when both run, 0 otherwise.
 * @property visibilityNudgeM reflection points are moved this far out of the wall before the visibility rays are cast,
 *   so the reflecting building's own crossing at P is excluded and any other crossing of it still blocks.
 * @property kFactor effective Earth-radius factor for [SceneRay].
 */
data class ReflectorConfig(
    val maxExcessPathM: Double = 1_000.0,
    val maxFacades: Int = 400,
    val highAccuracy: Boolean = false,
    val secondOrderFacades: Int = 12,
    val maxSecondOrderPaths: Int = 20,
    val facadeRoughnessM: Double = 0.02,
    val scatteringS: Double = 0.0,
    val visibilityNudgeM: Double = 0.05,
    val kFactor: Double = SceneRay.K_STANDARD,
)

/**
 * A traced path with what the coherent sum needs beyond [PropagationPath]: the accumulated reflection phase (radians)
 * and, for specular paths, the facades it bounced on.
 */
data class TracedPath(
    val path: PropagationPath,
    val reflectionPhaseRad: Double = 0.0,
    val buildingIds: List<String> = emptyList(),
)
