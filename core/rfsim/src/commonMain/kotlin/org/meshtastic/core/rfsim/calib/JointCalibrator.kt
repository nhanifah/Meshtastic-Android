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
import kotlin.math.sqrt

/**
 * Weights and switches of the joint objective.
 *
 * [censoringDefensible] (default false) adds a Tobit-style term treating each MISSED packet as "RSSI fell below
 * sensitivity". It is off by default because in a mesh a packet is also lost to collisions, interference, a busy
 * receiver, duty-cycle limits or the transmitter simply not sending; reading every miss as a path-loss censoring event
 * biases the loss parameters upward. Turn it on only for controlled single-transmitter tests on a quiet channel.
 * Samples without a [FeatureKeys.SENSITIVITY_DBM] feature are never censored.
 */
@Serializable
data class JointConfig(
    val wRssi: Double = 1.0,
    val wPdr: Double = 1.0,
    val wPrior: Double = 1.0,
    val censoringDefensible: Boolean = false,
    val scope: SampleScope = SampleScope.DIRECT_LINK,
    /** Residual scale σ (dB); null = robust MAD estimate from an [RssiCalibrator] pre-fit. */
    val sigmaDb: Double? = null,
    val maxIterations: Int = 200,
    val tolerance: Double = 1e-8,
    val rssiConfig: RssiCalibrationConfig = RssiCalibrationConfig(),
)

/** Output of [JointCalibrator.fit]. */
@Serializable
data class JointCalibration(
    val parameters: List<CalibratedParameter>,
    /** Reception curve on the calibrated SINR; null without labels of both classes. */
    val reception: SigmoidReception?,
    val sigmaDb: Double,
    val objective: Double,
    val iterations: Int,
    val rssiCount: Int,
    val labelCount: Int,
    val censoredCount: Int,
) {
    fun correctionDb(sample: CalibrationSample): Double = parameters.sumOf { it.correctionDb(sample) }

    fun predictRssiDbm(sample: CalibrationSample): Double = sample.physicsRssiDbm + correctionDb(sample)

    fun receptionProbability(sample: CalibrationSample): Double? =
        sample.physicsSinrDb?.let { s -> reception?.probability(s + correctionDb(sample)) }
}

/**
 * Joint RSSI + packet-reception calibration with shared physics parameters (see [JointObjective]). Minimized by a
 * projected, Levenberg-damped Newton method (Nocedal & Wright, Numerical Optimization, 2nd ed., §3.4 and §16.7).
 * Free-parameter capping and identifiability follow [RssiCalibrator], counting RSSI and label samples together.
 */
object JointCalibrator {
    private const val SLOPE_MIN = 1e-4
    private const val SLOPE_MAX = 100.0
    private const val INTERCEPT_MAX = 1e3
    private const val DAMP_START = 1e-6
    private const val DAMP_GROW = 10.0
    private const val DAMP_MAX = 1e12
    private const val FLAT_EPS = 1e-12

    fun fit(
        samples: List<CalibrationSample>,
        terms: List<CalibrationTerm> = CalibrationTerms.DEFAULT,
        config: JointConfig = JointConfig(),
    ): JointCalibration {
        val rssi = RssiCalibrator.rssiSamples(samples)
        val labels = ReceptionModel.labelled(samples, config.scope).filter { it.physicsSinrDb?.isFinite() == true }
        val pre = RssiCalibrator.fit(samples, terms, config.rssiConfig)
        val sigma =
            (config.sigmaDb ?: pre.shadowSigmaDb).takeIf { it.isFinite() && it > 0 } ?: config.rssiConfig.sigmaFloorDb
        val censored =
            if (config.censoringDefensible) {
                labels.filter { it.received == false && it.features[FeatureKeys.SENSITIVITY_DBM]?.isFinite() == true }
            } else {
                emptyList()
            }
        val ordered = terms.sortedBy { it.priority }
        val ess = RssiCalibrator.effectiveSampleSize((rssi + labels).map { it.weight }.toDoubleArray())
        val bins = SpatialBlocks.keys((rssi + labels).map { it.position }, config.rssiConfig.spatialBinM).toSet().size
        val rc = config.rssiConfig
        val maxFree = minOf(ess / rc.minSamplesPerParameter, bins / rc.minBinsPerParameter).toInt().coerceAtLeast(0)
        val status = mutableMapOf<String, Identifiability>()
        val withData = ordered.filter { t -> (rssi + labels).any { s -> (t.regressor(s) ?: 0.0) != 0.0 } }
        ordered.filter { it !in withData }.forEach { status[it.name] = Identifiability.NO_DATA }
        withData.drop(maxFree).forEach { status[it.name] = Identifiability.CAPPED_BY_SAMPLE_SIZE }
        var free = withData.take(maxFree)
        val start = ReceptionModel.fitSigmoid(labels, config.scope)
        var solved = optimize(JointObjective(rssi, labels, censored, ordered, free, sigma, config), free, start, config)
        repeat(free.size) {
            val bad = free.filterIndexed { k, t -> solved.sd(k) / t.priorSd > config.rssiConfig.identifiabilityRatio }
            if (bad.isEmpty()) return@repeat
            bad.forEach { term -> status[term.name] = Identifiability.NOT_IDENTIFIABLE }
            free = free - bad.toSet()
            solved = optimize(JointObjective(rssi, labels, censored, ordered, free, sigma, config), free, start, config)
        }
        val params = ordered.map { t ->
            val k = free.indexOf(t)
            if (k >= 0) {
                val atBound = solved.z[k] <= t.lower || solved.z[k] >= t.upper
                CalibratedParameter(t, solved.z[k], solved.sd(k), Identifiability.IDENTIFIED, atBound)
            } else {
                CalibratedParameter(t, t.priorMean, t.priorSd, status.getValue(t.name))
            }
        }
        val pos = labels.count { it.received == true }
        val a = solved.z[free.size]
        val b = solved.z[free.size + 1]
        val reception =
            if (pos in 1 until labels.size) {
                SigmoidReception(config.scope, -a / b, 1 / b, thresholdSd(solved, free.size, a, b), labels.size, pos)
            } else {
                null
            }
        return JointCalibration(
            params,
            reception,
            sigma,
            solved.objective,
            solved.iterations,
            rssi.size,
            labels.size,
            censored.size,
        )
    }

    private class Solved(val z: DoubleArray, val cov: Array<DoubleArray>, val objective: Double, val iterations: Int) {
        fun sd(k: Int): Double = sqrt(cov[k][k].coerceAtLeast(0.0)).takeIf { it.isFinite() } ?: Double.POSITIVE_INFINITY
    }

    private fun thresholdSd(s: Solved, nf: Int, a: Double, b: Double): Double {
        val g0 = -1 / b
        val g1 = a / (b * b)
        val v = g0 * g0 * s.cov[nf][nf] + 2 * g0 * g1 * s.cov[nf][nf + 1] + g1 * g1 * s.cov[nf + 1][nf + 1]
        return sqrt(v.coerceAtLeast(0.0))
    }

    private fun optimize(
        f: JointObjective,
        free: List<CalibrationTerm>,
        start: SigmoidReception?,
        config: JointConfig,
    ): Solved {
        val lo =
            DoubleArray(f.size) {
                when {
                    it < free.size -> free[it].lower
                    it == free.size -> -INTERCEPT_MAX
                    else -> SLOPE_MIN
                }
            }
        val hi =
            DoubleArray(f.size) {
                when {
                    it < free.size -> free[it].upper
                    it == free.size -> INTERCEPT_MAX
                    else -> SLOPE_MAX
                }
            }
        val z =
            DoubleArray(f.size) { k ->
                when {
                    k < free.size -> free[k].priorMean
                    k == free.size -> start?.let { -it.thresholdDb / it.widthDb } ?: 0.0
                    else -> start?.let { 1 / it.widthDb } ?: 1.0
                }.coerceIn(lo[k], hi[k])
            }
        var obj = f.value(z)
        var damp = DAMP_START
        var iter = 0
        while (iter < config.maxIterations && damp < DAMP_MAX) {
            iter++
            val g = f.gradient(z)
            val h = f.hessian(z)
            for (i in h.indices) h[i][i] += damp * (1 + abs(h[i][i]))
            val step = Linalg.solve(h, g)
            val next = DoubleArray(f.size) { (z[it] - (step?.get(it) ?: 0.0)).coerceIn(lo[it], hi[it]) }
            val nextObj = f.value(next)
            if (step != null && nextObj <= obj) {
                val delta = next.indices.maxOf { abs(next[it] - z[it]) }
                next.copyInto(z)
                val improvement = obj - nextObj
                obj = nextObj
                damp = (damp / DAMP_GROW).coerceAtLeast(DAMP_START)
                if (delta < config.tolerance || improvement < config.tolerance * (1 + abs(obj))) break
            } else {
                damp *= DAMP_GROW
            }
        }
        // Without labels (a, b) have a zero Hessian row; give them unit curvature so θ's covariance stays defined.
        val hz = f.hessian(z).also { m -> for (i in m.indices) if (abs(m[i][i]) < FLAT_EPS) m[i][i] = 1.0 }
        val cov = Linalg.inverse(hz) ?: Array(f.size) { DoubleArray(f.size) { Double.NaN } }
        return Solved(z, cov, obj, iter)
    }
}
