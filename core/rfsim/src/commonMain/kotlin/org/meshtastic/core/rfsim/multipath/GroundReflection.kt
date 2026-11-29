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
import org.meshtastic.core.rfsim.model.P2040Material
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.toDto
import kotlin.math.hypot

/**
 * Optional specular ground reflection for a line-of-sight link: classical plane-earth two-ray geometry (Rappaport,
 * Wireless Communications, 2nd ed., §4.6) over a locally flat ground plane at [groundHeightM], with the Fresnel
 * coefficient of the P.2040 ground permittivity (a vertical dipole over ground is TM).
 *
 * Not double counted: if the direct-path model the engine uses already contains a ground-reflected ray (e.g. a two-ray
 * or P.1812/P.452 terrain model with ground reflection built into its loss), do not add this path. It is returned only
 * when the direct TX→RX ray itself is clear of buildings and terrain, both endpoints are above the plane, and both legs
 * via the (slightly raised) ground point are clear. The plane height is the caller's choice (e.g. terrain at the
 * reflection point); a ground that is not flat there invalidates the specular assumption.
 */
object GroundReflection {
    @Suppress("LongParameterList", "ReturnCount")
    fun trace(
        scene: Scene,
        terrainClear: TerrainClear,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        groundHeightM: Double,
        material: P2040Material,
        frequencyHz: Double,
        txPowerDbm: Double,
        roughnessM: Double = 0.0,
        kFactor: Double = SceneRay.K_STANDARD,
    ): TracedPath? {
        val ht = tx.position.heightM - groundHeightM
        val hr = rx.position.heightM - groundHeightM
        val d = (rx.position.xy - tx.position.xy).length
        if (ht <= 0.0 || hr <= 0.0 || d <= 0.0) return null
        if (!clear(scene, terrainClear, tx.position, rx.position, kFactor)) return null
        val pxy = tx.position.xy + (rx.position.xy - tx.position.xy) * (ht / (ht + hr))
        val p = RayPoint(pxy, groundHeightM)
        val raised = RayPoint(pxy, groundHeightM + NUDGE_M)
        val legsClear =
            clear(scene, terrainClear, tx.position, raised, kFactor) &&
                clear(scene, terrainClear, raised, rx.position, kFactor)
        return if (legsClear) evaluate(tx, rx, p, d, ht + hr, material, frequencyHz, txPowerDbm, roughnessM) else null
    }

    private fun clear(scene: Scene, terrainClear: TerrainClear, a: RayPoint, b: RayPoint, k: Double) =
        SceneRay.crossings(scene, a, b, k).isEmpty() && terrainClear(a, b)

    @Suppress("LongParameterList")
    private fun evaluate(
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        p: RayPoint,
        planarM: Double,
        heightSumM: Double,
        material: P2040Material,
        frequencyHz: Double,
        txPowerDbm: Double,
        roughnessM: Double,
    ): TracedPath {
        val length = hypot(planarM, heightSumM)
        val dep = tx.position.vectorTo(p)
        val arr = rx.position.vectorTo(p)
        val r =
            FresnelReflection.interact(
                dep,
                Vec3(0.0, 0.0, 1.0),
                material.complexPermittivity(frequencyHz / 1e9),
                tx.polarization,
                roughnessM,
                wavelengthM(frequencyHz),
            )
        val gt = tx.pattern.gainDbi(dep)
        val gr = rx.pattern.gainDbi(arr)
        val fspl = freeSpaceLossDb(length, frequencyHz)
        val path =
            PropagationPath(
                type = PathType.REFLECTED_1,
                distanceM = length,
                departureAzimuthDeg = dep.azimuthDeg,
                departureElevationDeg = dep.elevationDeg,
                arrivalAzimuthDeg = arr.azimuthDeg,
                arrivalElevationDeg = arr.elevationDeg,
                txGainDbi = gt,
                rxGainDbi = gr,
                freeSpaceLossDb = fspl,
                reflectionLossDb = r.lossDb,
                receivedPowerDbm = txPowerDbm + gt + gr - fspl - r.lossDb,
                propagationDelayNs = delayNs(length),
                confidence = GROUND_CONFIDENCE,
                interactionPoints = listOf(Vec3(p.xy.x, p.xy.y, p.heightM).toDto()),
            )
        return TracedPath(path, r.phaseRad, listOf(GROUND_ID))
    }

    /** Pseudo building id marking the ground bounce in [TracedPath.buildingIds]. */
    const val GROUND_ID = "ground"
    private const val NUDGE_M = 0.05

    /** Lower than a facade bounce: real ground is rarely flat and homogeneous over the first Fresnel zone. */
    private const val GROUND_CONFIDENCE = 0.5
}
