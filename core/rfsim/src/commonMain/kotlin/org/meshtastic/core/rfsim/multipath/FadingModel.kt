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

import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.Sourced
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Monte Carlo fading statistics at one receiver point. Levels are dBm.
 *
 * @property fadeMargin90Db median − P10: the margin above the median needed for 90 % of locations/time.
 * @property predictionSigmaDb root-sum-square of the sampled spread (std dev of the dB samples) and the caller's model
 *   uncertainty.
 */
data class FadingStatistics(
    val meanPowerDbm: Double,
    val medianDbm: Double,
    val p10Dbm: Double,
    val p90Dbm: Double,
    val fadeMargin90Db: Double,
    val riceanKDb: Double,
    val shadowingSigmaDb: Sourced<Double>,
    val dominantMechanism: PathType?,
    val predictionSigmaDb: Double,
    val samples: Int,
)

/**
 * Rician small-scale fading on top of log-normal shadowing around the incoherent mean of [MultipathAggregator].
 *
 * K factor: K = P_dominant / (P_total − P_dominant) — the strongest deterministic (specular) path is the steady
 * component and everything else (other specular paths with uncorrelated phase, plus diffuse scattering) is the
 * scattered part. When nothing else arrives the steady component is alone and K is capped at [kMaxDb] (assumption).
 *
 * Per sample: h = |√(K/(K+1)) + √(1/(K+1))·(x + jy)/√2|², x, y ~ N(0, 1) (unit mean, Rice 1944; Rappaport §5.6.2), X ~
 * N(0, σ) dB, P = P̄ + X + 10·log10 h. A seeded [Random] makes the result reproducible on every platform.
 *
 * Shadowing σ: pass a measured or calibrated value when available; [defaultShadowingSigma] gives typical literature
 * values (literature values span roughly 4–12 dB, e.g. Rappaport, Wireless Communications 2nd ed. §4.9) and is flagged
 * [org.meshtastic.core.rfsim.model.ValueSource.DEFAULT_ASSUMPTION].
 */
class FadingModel(private val samples: Int = 10_000, private val seed: Long = 1L, private val kMaxDb: Double = 30.0) {
    fun evaluate(
        aggregate: AggregateResult,
        shadowingSigmaDb: Sourced<Double>,
        modelSigmaDb: Double = 0.0,
    ): FadingStatistics {
        val totalMw = dbmToMw(aggregate.totalPowerDbm)
        val steadyMw = aggregate.dominant?.takeIf { !it.statistical }?.let { dbmToMw(it.receivedPowerDbm) } ?: 0.0
        val restMw = (totalMw - steadyMw).coerceAtLeast(0.0)
        val kLin = if (restMw <= 0.0) 10.0.pow(kMaxDb / 10) else (steadyMw / restMw).coerceAtMost(10.0.pow(kMaxDb / 10))
        val sigma = shadowingSigmaDb.value ?: 0.0
        val rng = Random(seed)
        val db =
            DoubleArray(samples) {
                val (x, y) = gaussianPair(rng)
                val los = sqrt(kLin / (kLin + 1))
                val sc = sqrt(1 / (kLin + 1) / 2)
                val re = los + sc * x
                val im = sc * y
                val h = re * re + im * im
                aggregate.totalPowerDbm + sigma * gaussianPair(rng).first + 10 * log10(h)
            }
        db.sort()
        val mean = db.average()
        val sd = sqrt(db.sumOf { (it - mean) * (it - mean) } / db.size)
        val median = percentile(db, 0.5)
        val p10 = percentile(db, 0.1)
        return FadingStatistics(
            meanPowerDbm = mwToDbm(db.sumOf { dbmToMw(it) } / db.size),
            medianDbm = median,
            p10Dbm = p10,
            p90Dbm = percentile(db, 0.9),
            fadeMargin90Db = median - p10,
            riceanKDb = 10 * log10(kLin),
            shadowingSigmaDb = shadowingSigmaDb,
            dominantMechanism = aggregate.dominantMechanism,
            predictionSigmaDb = sqrt(sd * sd + modelSigmaDb * modelSigmaDb),
            samples = samples,
        )
    }

    companion object {
        /** Typical log-normal shadowing σ by environment (default assumptions, see class KDoc). */
        fun defaultShadowingSigma(env: EnvironmentType): Sourced<Double> = Sourced.assumed(
            when (env) {
                EnvironmentType.DENSE_URBAN -> 10.0
                EnvironmentType.URBAN -> 8.0
                EnvironmentType.SUBURBAN -> 8.0
                EnvironmentType.FOREST -> 8.0
                EnvironmentType.MOUNTAINOUS -> 8.0
                EnvironmentType.RURAL -> 6.0
                EnvironmentType.COASTAL -> 6.0
                EnvironmentType.UNKNOWN -> 8.0
            },
            confidence = 0.2,
        )

        /** Linear-interpolated percentile of sorted [v], q in [0, 1]. */
        fun percentile(v: DoubleArray, q: Double): Double {
            val pos = q * (v.size - 1)
            val i = pos.toInt().coerceIn(0, v.size - 1)
            val j = (i + 1).coerceAtMost(v.size - 1)
            return v[i] + (v[j] - v[i]) * (pos - i)
        }

        /** Box–Muller: two independent N(0, 1). */
        private fun gaussianPair(rng: Random): Pair<Double, Double> {
            val u1 = rng.nextDouble().coerceAtLeast(Double.MIN_VALUE)
            val u2 = rng.nextDouble()
            val r = sqrt(-2 * ln(u1))
            return r * cos(2 * PI * u2) to r * sin(2 * PI * u2)
        }
    }
}
