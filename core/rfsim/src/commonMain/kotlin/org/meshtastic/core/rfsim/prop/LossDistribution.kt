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

package org.meshtastic.core.rfsim.prop

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.sqrt

/** Summary of an uncertain loss, dB: exact mean and standard deviation, quantiles from the binned distribution. */
@Serializable
data class LossStatistics(
    val meanDb: Double,
    val sigmaDb: Double,
    val p10Db: Double,
    val medianDb: Double,
    val p90Db: Double,
)

/**
 * A discrete probability distribution of a loss in dB, kept on a uniform grid of [binDb] for convolution (sum of
 * independent losses). Mean and variance are tracked exactly alongside the bins, so binning only affects quantiles (by
 * at most half a bin).
 */
class LossDistribution
private constructor(
    private val binDb: Double,
    private val probs: DoubleArray,
    val meanDb: Double,
    val varianceDb2: Double,
) {
    /** Sum of two independent losses. */
    fun plus(other: LossDistribution): LossDistribution {
        require(other.binDb == binDb) { "bin width mismatch" }
        val out = DoubleArray(probs.size + other.probs.size - 1)
        for (i in probs.indices) {
            val pi = probs[i]
            if (pi == 0.0) continue
            for (j in other.probs.indices) out[i + j] += pi * other.probs[j]
        }
        return LossDistribution(binDb, out, meanDb + other.meanDb, varianceDb2 + other.varianceDb2)
    }

    /** Loss not exceeded with probability [p], linear within bins. */
    fun quantileDb(p: Double): Double {
        var acc = 0.0
        var i = 0
        while (i < probs.size - 1 && acc + probs[i] < p) {
            acc += probs[i]
            i++
        }
        val frac = if (probs[i] > 0.0) ((p - acc) / probs[i]).coerceIn(0.0, 1.0) else 0.5
        return (i - 0.5 + frac) * binDb
    }

    fun statistics() =
        LossStatistics(meanDb, sqrt(varianceDb2.coerceAtLeast(0.0)), quantileDb(0.1), quantileDb(0.5), quantileDb(0.9))

    companion object {
        const val DEFAULT_BIN_DB = 0.5

        /** A loss known exactly. */
        fun certain(lossDb: Double, binDb: Double = DEFAULT_BIN_DB) = of(listOf(lossDb to 1.0), binDb)

        /** From (loss dB, weight) scenarios; weights are normalized. Losses must be ≥ 0. */
        fun of(scenarios: List<Pair<Double, Double>>, binDb: Double = DEFAULT_BIN_DB): LossDistribution {
            val total = scenarios.sumOf { it.second }
            require(total > 0.0) { "no scenario weight" }
            val maxBin = scenarios.maxOf { binOf(it.first, binDb) }
            val probs = DoubleArray(maxBin + 1)
            var mean = 0.0
            var m2 = 0.0
            for ((loss, w) in scenarios) {
                val p = w / total
                probs[binOf(loss, binDb)] += p
                mean += p * loss
                m2 += p * loss * loss
            }
            return LossDistribution(binDb, probs, mean, m2 - mean * mean)
        }

        private fun binOf(lossDb: Double, binDb: Double): Int = floor(lossDb.coerceAtLeast(0.0) / binDb + 0.5).toInt()
    }
}
