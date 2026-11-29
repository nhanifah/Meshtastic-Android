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

import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.geo.toRad
import org.meshtastic.core.rfsim.model.Complex
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.SPEED_OF_LIGHT
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Coherent-sum settings. [jitterRadiusM] null means one wavelength. [subBands] samples span the LoRa bandwidth. */
data class CoherentConfig(
    val bandwidthHz: Double,
    val subBands: Int = 9,
    val jitterSamples: Int = 16,
    val jitterRadiusM: Double? = null,
    val seed: Long = 1L,
)

/** Band- and position-averaged coherent power, with the sample spread. Never the sole prediction. */
data class CoherentResult(
    val meanPowerDbm: Double,
    val minSampleDbm: Double,
    val maxSampleDbm: Double,
    val samples: Int,
)

/**
 * Coherent field sum E = Σ √Pᵢ · exp(j(−2π·f·dᵢ/c + φᵢ)), φᵢ the accumulated reflection phase, averaged in power over
 * [CoherentConfig.subBands] frequencies across the LoRa bandwidth (a chirp spreads its energy over the whole band, so a
 * single-tone null is not what the demodulator sees) and over receiver positions jittered uniformly inside a sphere
 * (antenna placement is never known to a wavelength). A path's length changes by −δ·û, û its unit arrival direction.
 *
 * Only the strongest direct-family path enters (see [MultipathAggregator]); statistical (diffuse) paths have random
 * phase and are added incoherently. The result shows how sensitive the point is to small-scale fading; the incoherent
 * mean and the [FadingModel] statistics remain the prediction.
 */
object CoherentSum {
    fun average(
        directFamily: List<PropagationPath>,
        scattered: List<TracedPath>,
        frequencyHz: Double,
        config: CoherentConfig,
    ): CoherentResult {
        val direct = directFamily.maxByOrNull { it.receivedPowerDbm }?.let { TracedPath(it) }
        val unique = MultipathAggregator.dedupe(scattered)
        val coherent = listOfNotNull(direct) + unique.filter { !it.path.statistical }
        val diffuseMw = unique.filter { it.path.statistical }.sumOf { dbmToMw(it.path.receivedPowerDbm) }
        val rng = Random(config.seed)
        val radius = config.jitterRadiusM ?: wavelengthM(frequencyHz)
        val arrivals = coherent.map { arrivalUnit(it.path) }
        val samples = ArrayList<Double>(config.subBands * config.jitterSamples)
        repeat(config.jitterSamples) {
            val delta = randomInSphere(rng) * radius
            for (j in 0 until config.subBands) {
                val f = subBandHz(frequencyHz, config, j)
                var field = Complex(0.0, 0.0)
                coherent.forEachIndexed { i, p ->
                    val d = p.path.distanceM - (delta dot arrivals[i])
                    val phase = -2 * PI * f * d / SPEED_OF_LIGHT + p.reflectionPhaseRad
                    field += Complex.polar(sqrt(dbmToMw(p.path.receivedPowerDbm)), phase)
                }
                samples += field.abs * field.abs + diffuseMw
            }
        }
        return CoherentResult(
            meanPowerDbm = mwToDbm(samples.average()),
            minSampleDbm = mwToDbm(samples.min()),
            maxSampleDbm = mwToDbm(samples.max()),
            samples = samples.size,
        )
    }

    private fun subBandHz(f0: Double, c: CoherentConfig, j: Int): Double =
        if (c.subBands <= 1) f0 else f0 + c.bandwidthHz * (j.toDouble() / (c.subBands - 1) - 0.5)

    /** Unit vector from RX toward where the path arrives from (azimuth from north, elevation). */
    private fun arrivalUnit(p: PropagationPath): Vec3 {
        val az = p.arrivalAzimuthDeg.toRad()
        val el = p.arrivalElevationDeg.toRad()
        return Vec3(sin(az) * cos(el), cos(az) * cos(el), sin(el))
    }

    private fun randomInSphere(rng: Random): Vec3 {
        while (true) {
            val v = Vec3(rng.nextDouble(-1.0, 1.0), rng.nextDouble(-1.0, 1.0), rng.nextDouble(-1.0, 1.0))
            if (v.length <= 1.0) return v
        }
    }
}
