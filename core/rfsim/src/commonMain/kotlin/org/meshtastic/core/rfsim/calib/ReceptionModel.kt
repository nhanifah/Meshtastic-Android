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
import kotlin.math.sqrt

/**
 * Baseline reception curve P(received) = sigmoid((SINR − [thresholdDb]) / [widthDb]). [thresholdDb] is the 50 % point,
 * [widthDb] the logistic scale (10 %→90 % spans 4.39 × width).
 */
@Serializable
data class SigmoidReception(
    val scope: SampleScope,
    val thresholdDb: Double,
    val widthDb: Double,
    /** Delta-method standard error of the threshold (dB). */
    val thresholdSdDb: Double,
    val n: Int,
    val positives: Int,
) {
    fun probability(sinrDb: Double): Double = RobustStats.sigmoid((sinrDb - thresholdDb) / widthDb)

    fun predict(sample: CalibrationSample): Double? = sample.physicsSinrDb?.takeIf { it.isFinite() }?.let(::probability)
}

/** L2-regularized logistic regression on standardized features. Missing feature values are imputed with the mean. */
@Serializable
data class LogisticReception(
    val scope: SampleScope,
    val featureNames: List<String>,
    val means: List<Double>,
    val sds: List<Double>,
    val intercept: Double,
    val coefficients: List<Double>,
    val lambda: Double,
    val n: Int,
    val positives: Int,
) {
    fun predict(sample: CalibrationSample): Double {
        var eta = intercept
        for (k in featureNames.indices) {
            val v = FeatureKeys.value(sample, featureNames[k]) ?: means[k]
            eta += coefficients[k] * (v - means[k]) / sds[k]
        }
        return RobustStats.sigmoid(eta)
    }
}

/**
 * Packet-reception models fitted from RECEIVED (true) / MISSED (false) labels. TRACK rows (received == null) are never
 * labels. Direct-link and network-level models are always fitted separately: a relayed delivery depends on the mesh,
 * not on the physics of the receiver's last hop alone.
 *
 * Selection bias: MISSED rows are inferred by the range-test recorder (a sequence gap or an overdue beacon), so a
 * packet lost to a collision or to the transmitter being off is labelled the same as one lost to path loss.
 */
object ReceptionModel {
    val DEFAULT_FEATURES: List<String> =
        listOf(
            FeatureKeys.PHYSICS_RSSI_DBM,
            FeatureKeys.PHYSICS_SINR_DB,
            FeatureKeys.MARGIN_DB,
            FeatureKeys.LOG10_DISTANCE_KM,
            FeatureKeys.FRESNEL_CLEARANCE,
            FeatureKeys.OBSTRUCTION_COUNT,
            FeatureKeys.DIFFRACTION_LOSS_DB,
            FeatureKeys.REFLECTION_AVAILABLE,
            FeatureKeys.GPS_UNCERTAINTY_M,
            FeatureKeys.SPEED_MPS,
            FeatureKeys.CHANNEL_UTILIZATION_PCT,
        )

    private const val SLOPE_RIDGE = 1e-6

    /** Labelled samples of [scope] with positive weight. */
    fun labelled(samples: List<CalibrationSample>, scope: SampleScope): List<CalibrationSample> = samples.filter {
        it.scope == scope && it.received != null && it.weight > 0
    }

    /**
     * Fits the baseline sigmoid by maximum likelihood (logit = a + b·SINR, threshold = −a/b, width = 1/b). Returns null
     * when there are no SINR-bearing labels of both classes, or when the fitted slope is not positive (reception would
     * fall with SINR — non-physical; the data do not support a curve).
     */
    fun fitSigmoid(samples: List<CalibrationSample>, scope: SampleScope): SigmoidReception? {
        val data = labelled(samples, scope).filter { it.physicsSinrDb?.isFinite() == true }
        val pos = data.count { it.received == true }
        if (pos == 0 || pos == data.size) return null
        val x = Array(data.size) { doubleArrayOf(1.0, data[it].sinr) }
        val y = DoubleArray(data.size) { if (data[it].received == true) 1.0 else 0.0 }
        val w = DoubleArray(data.size) { data[it].weight }
        val fit = LogisticSolver.fit(x, y, w, doubleArrayOf(0.0, SLOPE_RIDGE))
        val (a, b) = fit.beta[0] to fit.beta[1]
        val g = doubleArrayOf(-1 / b, a / (b * b))
        val c = fit.covariance
        val varThr = g[0] * g[0] * c[0][0] + 2 * g[0] * g[1] * c[0][1] + g[1] * g[1] * c[1][1]
        return if (b > 0) {
            SigmoidReception(scope, -a / b, 1 / b, sqrt(varThr.coerceAtLeast(0.0)), data.size, pos)
        } else {
            null
        }
    }

    /**
     * Fits an L2 logistic regression (intercept unpenalized, penalty [lambda]·Σβ²/2 on standardized coefficients).
     * Features constant in the training data are dropped. One-hot preset indicators ([FeatureKeys.PRESET_PREFIX]) seen
     * in the data are added when [includePresets].
     */
    fun fitLogistic(
        samples: List<CalibrationSample>,
        scope: SampleScope,
        features: List<String> = DEFAULT_FEATURES,
        lambda: Double = 1.0,
        includePresets: Boolean = true,
    ): LogisticReception? {
        val data = labelled(samples, scope)
        val pos = data.count { it.received == true }
        if (pos == 0 || pos == data.size) return null
        val presets =
            if (includePresets) {
                data
                    .flatMap { it.features.keys }
                    .filter { it.startsWith(FeatureKeys.PRESET_PREFIX) }
                    .distinct()
                    .sorted()
            } else {
                emptyList()
            }
        val candidates = (features + presets).distinct()
        FeatureKeys.requireAllowed(candidates)
        val stats = candidates.mapNotNull { name ->
            val v = data.mapNotNull { FeatureKeys.value(it, name) }
            if (v.size < 2) return@mapNotNull null
            val m = v.average()
            val sd = sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
            if (sd > 0) Triple(name, m, sd) else null
        }
        val x =
            Array(data.size) { i ->
                DoubleArray(stats.size + 1) { k ->
                    if (k == 0) {
                        1.0
                    } else {
                        stats[k - 1].let { (n, m, sd) -> ((FeatureKeys.value(data[i], n) ?: m) - m) / sd }
                    }
                }
            }
        val y = DoubleArray(data.size) { if (data[it].received == true) 1.0 else 0.0 }
        val w = DoubleArray(data.size) { data[it].weight }
        val fit = LogisticSolver.fit(x, y, w, DoubleArray(stats.size + 1) { if (it == 0) 0.0 else lambda })
        return LogisticReception(
            scope = scope,
            featureNames = stats.map { it.first },
            means = stats.map { it.second },
            sds = stats.map { it.third },
            intercept = fit.beta[0],
            coefficients = fit.beta.drop(1),
            lambda = lambda,
            n = data.size,
            positives = pos,
        )
    }
}
