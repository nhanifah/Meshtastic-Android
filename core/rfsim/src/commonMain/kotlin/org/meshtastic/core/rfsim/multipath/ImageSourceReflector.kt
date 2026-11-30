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
import org.meshtastic.core.rfsim.model.P2040
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.WallMaterial
import org.meshtastic.core.rfsim.model.toDto

/**
 * Deterministic specular reflection on building facades by the image-source method (first order always, selected second
 * order with [ReflectorConfig.highAccuracy]).
 *
 * Candidates come from [Facades.inEllipse] over the scene R-tree (never all buildings). Each candidate chain is solved
 * geometrically by [ReflectionChain] (facade bounds, base/roof heights, outward sides), then every leg TX→P₁…Pₙ→RX is
 * checked against buildings ([SceneRay.crossings], with P nudged out of its wall) and terrain ([terrainClear]). Invalid
 * rays are dropped, never returned.
 *
 * Received power per path (linear-domain inputs, dB output): Pr = Pt + Gt(dep) + Gr(arr) − FSPL(L) − Σ Lrefl, where
 * FSPL is ITU-R P.525 over the unfolded length L and Lrefl = −10·log10(|Γ|²·ρ²·(1 − S²)) per bounce
 * ([FresnelReflection]). Gains are read from the full patterns at the actual departure/arrival directions, side and
 * back lobes included.
 *
 * Angles: departure = direction TX→P₁; arrival = direction from RX toward Pₙ (angle of arrival), both as azimuth from
 * north / elevation. Interaction points are (x, y, orthometric height).
 */
class ImageSourceReflector(
    private val scene: Scene,
    private val terrainClear: TerrainClear,
    private val config: ReflectorConfig = ReflectorConfig(),
) {
    /** All valid first-order (and, in high accuracy, selected second-order) reflections, strongest first. */
    fun trace(tx: LinkEndpoint, rx: LinkEndpoint, frequencyHz: Double, txPowerDbm: Double): List<TracedPath> {
        val inEllipse = Facades.inEllipse(scene, tx.position.xy, rx.position.xy, config.maxExcessPathM, Int.MAX_VALUE)
        val first =
            firstOrderGeometries(inEllipse.map { it.first }, tx.position, rx.position)
                .take(config.maxFacades)
                .mapNotNull { validated(it, tx, rx, frequencyHz, txPowerDbm) }
        val second =
            if (config.highAccuracy) {
                val facing = inEllipse.map { it.first }.filter { faces(it, tx.position) || faces(it, rx.position) }
                secondOrder(facing, tx, rx, frequencyHz, txPowerDbm)
            } else {
                emptyList()
            }
        return (first + second).sortedByDescending { it.path.receivedPowerDbm }
    }

    /**
     * Facades that can host a specular point at all — both terminals on the outward side, the image-source point on the
     * wall segment and between base and roof ([ReflectionChain.solve], cheap planar geometry) — shortest unfolded path
     * first. The [ReflectorConfig.maxFacades] cap applies to THIS list, before the expensive visibility tests: a cap on
     * the raw ellipse list (nearest to the direct line first) keeps mostly walls that straddle the direct ray, where no
     * specular point exists, and drops the street-canyon walls beside the receiver.
     */
    internal fun firstOrderGeometries(facades: List<Facade>, tx: RayPoint, rx: RayPoint): List<ChainGeometry> = facades
        .asSequence()
        .filter { faces(it, tx) && faces(it, rx) }
        .mapNotNull { ReflectionChain.solve(tx, rx, listOf(it)) }
        .sortedBy { it.lengthM }
        .toList()

    private fun faces(f: Facade, p: RayPoint) = f.signedDistance(p.xy) > ReflectionChain.SIDE_EPS_M

    private fun secondOrder(
        candidates: List<Facade>,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        frequencyHz: Double,
        txPowerDbm: Double,
    ): List<TracedPath> {
        val top = candidates.take(config.secondOrderFacades)
        return top.flatMap { f1 -> top.filter { it != f1 }.map { f2 -> listOf(f1, f2) } }
            .mapNotNull { traceChain(it, tx, rx, frequencyHz, txPowerDbm) }
            .sortedByDescending { it.path.receivedPowerDbm }
            .take(config.maxSecondOrderPaths)
    }

    /** Solve, validate and evaluate one chain; null when geometrically invalid or blocked. */
    fun traceChain(
        chain: List<Facade>,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        frequencyHz: Double,
        txPowerDbm: Double,
    ): TracedPath? = ReflectionChain.solve(tx.position, rx.position, chain)?.let {
        validated(it, tx, rx, frequencyHz, txPowerDbm)
    }

    /** Excess-length and visibility checks of a solved chain, then its power; null when too long or blocked. */
    private fun validated(
        geo: ChainGeometry,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        frequencyHz: Double,
        txPowerDbm: Double,
    ): TracedPath? {
        val direct = tx.position.vectorTo(rx.position).length
        val ok =
            geo.lengthM - direct <= config.maxExcessPathM + EXCESS_3D_SLACK_M &&
                legsVisible(tx.position, rx.position, geo)
        return if (ok) evaluate(geo, tx, rx, frequencyHz, txPowerDbm) else null
    }

    private fun legsVisible(tx: RayPoint, rx: RayPoint, geo: ChainGeometry): Boolean {
        val nudged =
            geo.points.mapIndexed { i, p ->
                RayPoint(p.xy + geo.facades[i].normal * config.visibilityNudgeM, p.heightM)
            }
        val seq = listOf(tx) + nudged + rx
        return seq.zipWithNext().all { (a, b) ->
            SceneRay.crossings(scene, a, b, config.kFactor).isEmpty() && terrainClear(a, b)
        }
    }

    private fun evaluate(
        geo: ChainGeometry,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        frequencyHz: Double,
        txPowerDbm: Double,
    ): TracedPath {
        val lambda = wavelengthM(frequencyHz)
        val fGHz = frequencyHz / 1e9
        val seq = listOf(tx.position) + geo.points + rx.position
        var lossDb = 0.0
        var phase = 0.0
        geo.facades.forEachIndexed { i, f ->
            val incident = seq[i].vectorTo(seq[i + 1])
            val eta = P2040.of(f.building.source.material).complexPermittivity(fGHz)
            val r =
                FresnelReflection.interact(
                    incident,
                    f.normal3,
                    eta,
                    tx.polarization,
                    config.facadeRoughnessM,
                    lambda,
                    config.scatteringS,
                )
            lossDb += r.lossDb
            phase += r.phaseRad
        }
        val dep = tx.position.vectorTo(geo.points.first())
        val arr = rx.position.vectorTo(geo.points.last())
        val gt = tx.pattern.gainDbi(dep)
        val gr = rx.pattern.gainDbi(arr)
        val fspl = freeSpaceLossDb(geo.lengthM, frequencyHz)
        val path =
            PropagationPath(
                type = if (geo.facades.size == 1) PathType.REFLECTED_1 else PathType.REFLECTED_2,
                distanceM = geo.lengthM,
                departureAzimuthDeg = dep.azimuthDeg,
                departureElevationDeg = dep.elevationDeg,
                arrivalAzimuthDeg = arr.azimuthDeg,
                arrivalElevationDeg = arr.elevationDeg,
                txGainDbi = gt,
                rxGainDbi = gr,
                freeSpaceLossDb = fspl,
                reflectionLossDb = lossDb,
                receivedPowerDbm = txPowerDbm + gt + gr - fspl - lossDb,
                propagationDelayNs = delayNs(geo.lengthM),
                confidence = confidence(geo),
                interactionPoints = geo.points.map { Vec3(it.xy.x, it.xy.y, it.heightM).toDto() },
            )
        return TracedPath(path, phase, geo.facades.map { it.building.source.id })
    }

    /**
     * Heuristic confidence: 0.7 for one bounce, 0.5 for two (geometry from footprints is approximate), ×0.6 per facade
     * whose material is unknown or defaulted (the P.2040 concrete stand-in may be wrong).
     */
    private fun confidence(geo: ChainGeometry): Double {
        val base = if (geo.facades.size == 1) 0.7 else 0.5
        return geo.facades.fold(base) { c, f ->
            val src = f.building.source
            val uncertain =
                src.material == WallMaterial.UNKNOWN ||
                    src.materialSource == ValueSource.UNKNOWN ||
                    src.materialSource == ValueSource.DEFAULT_ASSUMPTION
            if (uncertain) c * 0.6 else c
        }
    }

    private companion object {
        /** The ellipse is planar; allow the vertical component a little slack before rejecting on length. */
        const val EXCESS_3D_SLACK_M = 1.0
    }
}
