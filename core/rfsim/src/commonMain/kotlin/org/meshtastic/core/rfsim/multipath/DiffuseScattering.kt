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
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.model.toDto
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Diffuse-scattering settings.
 *
 * @property scatteringS Degli-Esposti scattering coefficient S. Measured values for building walls are of the order of
 *   0.2–0.5 (Degli-Esposti et al. 2007); 0.4 is a default assumption, not a measurement of this scene.
 * @property tileSizeM facade tiles are at most this wide and tall.
 */
data class DiffuseConfig(
    val scatteringS: Sourced<Double> = Sourced.assumed(0.4),
    val tileSizeM: Double = 5.0,
    val maxExcessPathM: Double = 1_000.0,
    val maxFacades: Int = 100,
    val maxTiles: Int = 2_000,
    val visibilityNudgeM: Double = 0.05,
    val kFactor: Double = SceneRay.K_STANDARD,
)

/**
 * Statistical diffuse scattering from visible facades (urban clutter, street canyons) with the effective-roughness (ER)
 * model of Degli-Esposti et al., "Measurement and modelling of scattering from buildings", IEEE Trans. Antennas Propag.
 * 55(1), 2007, Lambertian pattern.
 *
 * Each facade tile of area dS seen by both TX and RX re-radiates S²·|Γ|² of the power it intercepts with a Lambertian
 * (cos θs / π) intensity, so (powers in W, angles from the wall normal):
 *
 * Pr = Pt·Gt·Gr·λ²·S²·|Γ|²·dS·cosθi·cosθs / (16·π³·ri²·rs²)
 *
 * (incident density Pt·Gt/(4π·ri²), intercepted area dS·cosθi, intensity /π, aperture Gr·λ²/(4π)). Tiles are summed in
 * linear power and reported as one path per facade, flagged [PropagationPath.statistical] with low confidence: the
 * phase is random, the S value is not calibrated for the scene, and footprint geometry ignores balconies and windows.
 * The specular tracer must remove the same energy ([ReflectorConfig.scatteringS]).
 */
class DiffuseScattering(
    private val scene: Scene,
    private val terrainClear: TerrainClear,
    private val config: DiffuseConfig = DiffuseConfig(),
) {
    fun trace(tx: LinkEndpoint, rx: LinkEndpoint, frequencyHz: Double, txPowerDbm: Double): List<TracedPath> {
        var budget = config.maxTiles
        return Facades.inEllipse(scene, tx.position.xy, rx.position.xy, config.maxExcessPathM, config.maxFacades)
            .map { it.first }
            .filter { it.signedDistance(tx.position.xy) > 0 && it.signedDistance(rx.position.xy) > 0 }
            .mapNotNull { f ->
                if (budget <= 0) {
                    null
                } else {
                    val tiles = tiles(f).take(budget)
                    budget -= tiles.size
                    facadePath(f, tiles, tx, rx, frequencyHz, txPowerDbm)
                }
            }
    }

    private class Tile(val center: RayPoint, val areaM2: Double)

    private fun tiles(f: Facade): List<Tile> {
        val b = f.building
        val height = b.roofM - b.baseM
        if (height <= 0.0) return emptyList()
        val nu = max(1, ceil(f.lengthM / config.tileSizeM).toInt())
        val nh = max(1, ceil(height / config.tileSizeM).toInt())
        val area = f.lengthM / nu * (height / nh)
        return (0 until nu).flatMap { i ->
            (0 until nh).map { j ->
                Tile(RayPoint(f.at((i + 0.5) / nu), b.baseM + height * (j + 0.5) / nh), area)
            }
        }
    }

    @Suppress("LongParameterList")
    private fun facadePath(
        f: Facade,
        tiles: List<Tile>,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        frequencyHz: Double,
        txPowerDbm: Double,
    ): TracedPath? {
        val lambda = wavelengthM(frequencyHz)
        val eta = P2040.of(f.building.source.material).complexPermittivity(frequencyHz / 1e9)
        val s = config.scatteringS.value ?: 0.0
        var totalMw = 0.0
        var best: Pair<Tile, Double>? = null
        for (tile in tiles) {
            val p = RayPoint(tile.center.xy + f.normal * config.visibilityNudgeM, tile.center.heightM)
            if (!visible(tx.position, p) || !visible(p, rx.position)) continue
            val inc = tx.position.vectorTo(tile.center)
            val out = rx.position.vectorTo(tile.center)
            val cosI = abs(inc.normalized() dot f.normal3)
            val cosS = abs(out.normalized() dot f.normal3)
            // |Γ|² without roughness or energy split: the ER model scales the full reflectivity by S².
            val gamma2 = FresnelReflection.interact(inc, f.normal3, eta, tx.polarization, 0.0, lambda).powerFactor
            val gainLin = dbmToMw(tx.pattern.gainDbi(inc) + rx.pattern.gainDbi(out))
            val ri = inc.length
            val rs = out.length
            val mw =
                dbmToMw(txPowerDbm) * gainLin * lambda * lambda * s * s * gamma2 * tile.areaM2 * cosI * cosS /
                    (16 * PI * PI * PI * ri * ri * rs * rs)
            totalMw += mw
            if (best == null || mw > best.second) best = tile to mw
        }
        return best?.let { (tile, _) -> toPath(f, tile, totalMw, tx, rx, frequencyHz, txPowerDbm) }
    }

    private fun visible(a: RayPoint, b: RayPoint) =
        SceneRay.crossings(scene, a, b, config.kFactor).isEmpty() && terrainClear(a, b)

    @Suppress("LongParameterList")
    private fun toPath(
        f: Facade,
        tile: Tile,
        totalMw: Double,
        tx: LinkEndpoint,
        rx: LinkEndpoint,
        frequencyHz: Double,
        txPowerDbm: Double,
    ): TracedPath {
        val dep = tx.position.vectorTo(tile.center)
        val arr = rx.position.vectorTo(tile.center)
        val length = dep.length + arr.length
        val gt = tx.pattern.gainDbi(dep)
        val gr = rx.pattern.gainDbi(arr)
        val fspl = freeSpaceLossDb(length, frequencyHz)
        val pr = mwToDbm(totalMw)
        val path =
            PropagationPath(
                type = PathType.DIFFUSE_SCATTER,
                distanceM = length,
                departureAzimuthDeg = dep.azimuthDeg,
                departureElevationDeg = dep.elevationDeg,
                arrivalAzimuthDeg = arr.azimuthDeg,
                arrivalElevationDeg = arr.elevationDeg,
                txGainDbi = gt,
                rxGainDbi = gr,
                freeSpaceLossDb = fspl,
                // Everything beyond unfolded free space at the strongest tile is booked as scattering loss.
                reflectionLossDb = min(MAX_REPORTED_LOSS_DB, txPowerDbm + gt + gr - fspl - pr),
                receivedPowerDbm = pr,
                propagationDelayNs = delayNs(length),
                confidence = DIFFUSE_CONFIDENCE,
                interactionPoints = listOf(Vec3(tile.center.xy.x, tile.center.xy.y, tile.center.heightM).toDto()),
                statistical = true,
            )
        return TracedPath(path, 0.0, listOf(f.building.source.id))
    }

    private companion object {
        const val DIFFUSE_CONFIDENCE = 0.2
        const val MAX_REPORTED_LOSS_DB = 400.0
    }
}
