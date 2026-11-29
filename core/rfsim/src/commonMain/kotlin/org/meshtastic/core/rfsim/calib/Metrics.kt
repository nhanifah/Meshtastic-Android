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
import kotlin.math.ln
import kotlin.math.sqrt

/** RSSI error statistics; error = predicted − observed (dB). */
@Serializable
data class RssiMetrics(
    val n: Int,
    val maeDb: Double,
    val rmseDb: Double,
    val meanBiasDb: Double,
    val medianAeDb: Double,
    val p90AeDb: Double,
)

/** One reliability-diagram bin. */
@Serializable
data class ReliabilityBin(
    val lower: Double,
    val upper: Double,
    val n: Int,
    val meanPredicted: Double,
    val observedRate: Double,
)

/** Packet-reception (probabilistic classification) metrics. */
@Serializable
data class PdrMetrics(
    val n: Int,
    val positives: Int,
    val brier: Double,
    val logLoss: Double,
    /** At the decision threshold used; null when nothing was predicted positive. */
    val precision: Double?,
    val recall: Double?,
    /** Average precision (step-wise PR-AUC); null without positives. */
    val prAuc: Double?,
    /** Null unless both classes are present. */
    val rocAuc: Double?,
    val reliability: List<ReliabilityBin>,
)

/** Prediction-interval calibration. */
@Serializable data class IntervalMetrics(val n: Int, val coverage: Double, val meanWidthDb: Double)

/** Metric computation. All functions skip non-finite pairs. */
object Metrics {
    private const val LOG_EPS = 1e-15
    private const val P90 = 0.9

    fun rssi(predicted: DoubleArray, observed: DoubleArray): RssiMetrics {
        require(predicted.size == observed.size) { "size mismatch" }
        val e =
            predicted.indices
                .filter { predicted[it].isFinite() && observed[it].isFinite() }
                .map { predicted[it] - observed[it] }
                .toDoubleArray()
        if (e.isEmpty()) return RssiMetrics(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN)
        val ae = DoubleArray(e.size) { abs(e[it]) }
        return RssiMetrics(
            n = e.size,
            maeDb = ae.average(),
            rmseDb = sqrt(e.sumOf { it * it } / e.size),
            meanBiasDb = e.average(),
            medianAeDb = RobustStats.median(ae),
            p90AeDb = RobustStats.quantile(ae, P90),
        )
    }

    fun pdr(probability: DoubleArray, label: BooleanArray, threshold: Double = 0.5, bins: Int = 10): PdrMetrics {
        require(probability.size == label.size) { "size mismatch" }
        val idx = probability.indices.filter { probability[it].isFinite() }
        val p = DoubleArray(idx.size) { probability[idx[it]].coerceIn(0.0, 1.0) }
        val y = BooleanArray(idx.size) { label[idx[it]] }
        val n = p.size
        val pos = y.count { it }
        val brier = if (n == 0) Double.NaN else p.indices.sumOf { (p[it] - y[it].toDouble()).let { d -> d * d } } / n
        val logLoss =
            if (n == 0) {
                Double.NaN
            } else {
                -p.indices.sumOf { i ->
                    val q = p[i].coerceIn(LOG_EPS, 1 - LOG_EPS)
                    if (y[i]) ln(q) else ln(1 - q)
                } / n
            }
        val predictedPos = p.indices.filter { p[it] >= threshold }
        val tp = predictedPos.count { y[it] }
        return PdrMetrics(
            n = n,
            positives = pos,
            brier = brier,
            logLoss = logLoss,
            precision = if (predictedPos.isEmpty()) null else tp.toDouble() / predictedPos.size,
            recall = if (pos == 0) null else tp.toDouble() / pos,
            prAuc = if (pos == 0) null else averagePrecision(p, y),
            rocAuc = if (pos == 0 || pos == n) null else rocAuc(p, y),
            reliability = reliability(p, y, bins),
        )
    }

    fun interval(lower: DoubleArray, upper: DoubleArray, observed: DoubleArray): IntervalMetrics {
        val idx = observed.indices.filter { lower[it].isFinite() && upper[it].isFinite() && observed[it].isFinite() }
        if (idx.isEmpty()) return IntervalMetrics(0, Double.NaN, Double.NaN)
        val inside = idx.count { observed[it] >= lower[it] && observed[it] <= upper[it] }
        return IntervalMetrics(idx.size, inside.toDouble() / idx.size, idx.map { upper[it] - lower[it] }.average())
    }

    /**
     * ROC-AUC as the Mann–Whitney U statistic with mid-ranks for ties: AUC = (R₊ − n₊(n₊+1)/2) / (n₊ n₋) (Hanley &
     * McNeil 1982, Radiology 143:29).
     */
    fun rocAuc(p: DoubleArray, y: BooleanArray): Double {
        val order = p.indices.sortedBy { p[it] }
        val rank = DoubleArray(p.size)
        var i = 0
        while (i < order.size) {
            var j = i
            while (j + 1 < order.size && p[order[j + 1]] == p[order[i]]) j++
            val mid = (i + j) / 2.0 + 1
            for (k in i..j) rank[order[k]] = mid
            i = j + 1
        }
        val nPos = y.count { it }.toDouble()
        val nNeg = y.size - nPos
        val rPos = y.indices.filter { y[it] }.sumOf { rank[it] }
        return (rPos - nPos * (nPos + 1) / 2) / (nPos * nNeg)
    }

    /**
     * Average precision AP = Σ_t (R_t − R_{t−1}) · P_t over distinct score thresholds in decreasing order — the
     * step-wise PR-AUC (same definition as scikit-learn `average_precision_score`).
     */
    fun averagePrecision(p: DoubleArray, y: BooleanArray): Double {
        val nPos = y.count { it }
        val thresholds = p.distinct().sortedDescending()
        var ap = 0.0
        var prevRecall = 0.0
        for (t in thresholds) {
            val sel = p.indices.filter { p[it] >= t }
            val tp = sel.count { y[it] }
            val recall = tp.toDouble() / nPos
            ap += (recall - prevRecall) * (tp.toDouble() / sel.size)
            prevRecall = recall
        }
        return ap
    }

    /** Equal-width probability bins; empty bins are omitted. */
    fun reliability(p: DoubleArray, y: BooleanArray, bins: Int): List<ReliabilityBin> = (0 until bins).mapNotNull { b ->
        val lo = b.toDouble() / bins
        val hi = (b + 1).toDouble() / bins
        val members = p.indices.filter { p[it] >= lo && (p[it] < hi || (b == bins - 1 && p[it] <= hi)) }
        if (members.isEmpty()) {
            null
        } else {
            val rate = members.count { y[it] }.toDouble() / members.size
            ReliabilityBin(lo, hi, members.size, members.map { p[it] }.average(), rate)
        }
    }

    private fun Boolean.toDouble() = if (this) 1.0 else 0.0
}
