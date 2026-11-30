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
package org.meshtastic.core.rfsim.calib

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/** Tuning of [RssiCalibrator]. */
@Serializable
data class RssiCalibrationConfig(
    val loss: RobustLoss = RobustLoss.HUBER,
    val maxIterations: Int = 100,
    val toleranceDb: Double = 1e-6,
    /** Effective samples required per free parameter. */
    val minSamplesPerParameter: Double = 20.0,
    /** Distinct spatial bins required per free parameter, so one dense cluster cannot fit everything. */
    val minBinsPerParameter: Double = 3.0,
    val spatialBinM: Double = 100.0,
    /** posterior sd / prior sd above this → NOT_IDENTIFIABLE. */
    val identifiabilityRatio: Double = 0.7,
    /** Lower bound on the residual scale σ, dB (RSSI is reported in 1 dB steps). */
    val sigmaFloorDb: Double = 0.5,
)

/** Result of [RssiCalibrator.fit]. */
@Serializable
data class RssiCalibration(
    val parameters: List<CalibratedParameter>,
    /** Shadow-fading σ: 1.4826 · MAD of the calibrated residuals (dB). NaN when no data. */
    val shadowSigmaDb: Double,
    val sampleCount: Int,
    val effectiveSampleSize: Double,
    val spatialBinCount: Int,
    val maxFreeParameters: Int,
    val loss: RobustLoss,
    val iterations: Int,
) {
    fun correctionDb(sample: CalibrationSample): Double = parameters.sumOf { it.correctionDb(sample) }

    fun predictRssiDbm(sample: CalibrationSample): Double = sample.physicsRssiDbm + correctionDb(sample)
}

/**
 * Robust MAP calibration of the RSSI residual (measured − physics) on DIRECT_LINK samples with a measured RSSI.
 *
 * M-estimation by iteratively reweighted least squares (Holland & Welsch 1977) with the scale re-estimated each
 * iteration by the normalized MAD, a Gaussian prior per parameter (ridge towards the prior mean, the MAP estimate under
 * a Gaussian working likelihood) and hard box constraints handled by an active-set projection. The posterior covariance
 * is the inverse of the final weighted normal matrix (Laplace approximation at the IRLS weights).
 *
 * Identifiability: a free parameter whose posterior sd is not below [RssiCalibrationConfig.identifiabilityRatio] × its
 * prior sd is reported NOT_IDENTIFIABLE and reset to its prior mean, then the rest are refitted.
 */
object RssiCalibrator {
    fun fit(
        samples: List<CalibrationSample>,
        terms: List<CalibrationTerm> = CalibrationTerms.DEFAULT,
        config: RssiCalibrationConfig = RssiCalibrationConfig(),
    ): RssiCalibration {
        val data = rssiSamples(samples)
        val w = DoubleArray(data.size) { data[it].weight }
        val ess = effectiveSampleSize(w)
        val bins = SpatialBlocks.keys(data.map { it.position }, config.spatialBinM).toSet().size
        val maxFree =
            minOf(floor(ess / config.minSamplesPerParameter), floor(bins / config.minBinsPerParameter))
                .toInt()
                .coerceAtLeast(0)
        val ordered = terms.sortedBy { it.priority }
        val status = mutableMapOf<String, Identifiability>()
        val withData = ordered.filter { hasVariation(it, data) }
        ordered.filter { it !in withData }.forEach { status[it.name] = Identifiability.NO_DATA }
        withData.drop(maxFree).forEach { status[it.name] = Identifiability.CAPPED_BY_SAMPLE_SIZE }
        var free = withData.take(maxFree)
        var fit = solveFree(data, ordered, free, config)
        repeat(free.size) {
            val bad = free.filter { t -> fit.sd(t) / t.priorSd > config.identifiabilityRatio }
            if (bad.isEmpty()) return@repeat
            bad.forEach { term -> status[term.name] = Identifiability.NOT_IDENTIFIABLE }
            free = free - bad.toSet()
            fit = solveFree(data, ordered, free, config)
        }
        val params = ordered.map { t ->
            val isFree = t in free
            CalibratedParameter(
                term = t,
                value = if (isFree) fit.value(t) else t.priorMean,
                posteriorSd = if (isFree) fit.sd(t) else t.priorSd,
                status = if (isFree) Identifiability.IDENTIFIED else status.getValue(t.name),
                atBound = isFree && fit.atBound(t),
            )
        }
        val residuals =
            DoubleArray(data.size) {
                data[it].measured - data[it].physicsRssiDbm - params.sumOf { p -> p.correctionDb(data[it]) }
            }
        val sigma = if (residuals.isEmpty()) Double.NaN else RobustStats.madSigma(residuals)
        return RssiCalibration(params, sigma, data.size, ess, bins, maxFree, config.loss, fit.iterations)
    }

    /** DIRECT_LINK samples with a finite measured RSSI and positive weight. Network samples never enter. */
    fun rssiSamples(samples: List<CalibrationSample>): List<CalibrationSample> = samples.filter {
        it.scope == SampleScope.DIRECT_LINK &&
            it.measuredRssiDbm?.isFinite() == true &&
            it.weight > 0 &&
            it.physicsRssiDbm.isFinite()
    }

    /** Kish effective sample size (Σw)² / Σw². */
    fun effectiveSampleSize(w: DoubleArray): Double {
        val s = w.sum()
        val s2 = w.sumOf { it * it }
        return if (s2 > 0) s * s / s2 else 0.0
    }

    private fun hasVariation(t: CalibrationTerm, data: List<CalibrationSample>): Boolean {
        if (t.featureKey == null) return data.isNotEmpty()
        val xs = data.mapNotNull { t.regressor(it) }
        return xs.isNotEmpty() && xs.any { abs(it) > VARIATION_EPS }
    }

    private fun solveFree(
        data: List<CalibrationSample>,
        all: List<CalibrationTerm>,
        free: List<CalibrationTerm>,
        config: RssiCalibrationConfig,
    ): FreeFit {
        // Fixed terms sit at their prior mean; move their contribution and every baseline into the response.
        val y =
            DoubleArray(data.size) { i ->
                val s = data[i]
                var v = s.measured - s.physicsRssiDbm
                for (t in all) {
                    val x = t.regressor(s) ?: 0.0
                    v += x * t.baseline
                    if (t !in free) v -= x * t.priorMean
                }
                v
            }
        val x = Array(data.size) { i -> DoubleArray(free.size) { k -> free[k].regressor(data[i]) ?: 0.0 } }
        val problem =
            RobustProblem(
                x = x,
                y = y,
                w = DoubleArray(data.size) { data[it].weight },
                priorMean = DoubleArray(free.size) { free[it].priorMean },
                priorSd = DoubleArray(free.size) { free[it].priorSd },
                lower = DoubleArray(free.size) { free[it].lower },
                upper = DoubleArray(free.size) { free[it].upper },
            )
        val sol = RobustRegression.solve(problem, config)
        return FreeFit(free, sol)
    }

    private class FreeFit(private val free: List<CalibrationTerm>, private val sol: RobustSolution) {
        val iterations: Int
            get() = sol.iterations

        fun value(t: CalibrationTerm) = sol.theta[free.indexOf(t)]

        fun sd(t: CalibrationTerm) = sqrt(sol.covariance[free.indexOf(t)][free.indexOf(t)].coerceAtLeast(0.0))

        fun atBound(t: CalibrationTerm) = sol.atBound[free.indexOf(t)]
    }

    private const val VARIATION_EPS = 1e-9
}
