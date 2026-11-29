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
import kotlin.random.Random

/** Held-out metrics of one model on one fold. */
@Serializable
data class FoldMetrics(
    val foldIndex: Int,
    val foldLabel: String,
    val rssi: RssiMetrics,
    val pdr: PdrMetrics?,
    val interval: IntervalMetrics,
)

/** A held-out prediction, kept for paired comparisons. */
@Serializable data class HeldOutPrediction(val sampleId: String, val foldIndex: Int, val prediction: SamplePrediction)

@Serializable
data class ModelReport(
    val name: String,
    val perFold: List<FoldMetrics>,
    val pooledRssi: RssiMetrics,
    val pooledPdr: PdrMetrics?,
    val pooledInterval: IntervalMetrics,
    val predictions: List<HeldOutPrediction>,
)

@Serializable
data class ComparisonReport(val schemeLabel: String, val folds: List<Fold>, val models: List<ModelReport>) {
    fun model(name: String): ModelReport = models.first { it.name == name }
}

/** Per-sample loss used for paired comparisons. */
@Serializable
enum class ComparisonMetric {
    RSSI_ABSOLUTE_ERROR,
    PDR_BRIER,
}

@Serializable
enum class VerdictOutcome {
    /** The CI of (candidate − baseline) loss lies entirely below 0. */
    IMPROVED,

    /** The CI lies entirely above 0. */
    WORSE,

    /** The CI contains 0: no claim either way. */
    INCONCLUSIVE,
}

/** Block-bootstrap verdict on the held-out loss difference (candidate − baseline); negative = candidate better. */
@Serializable
data class ImprovementVerdict(
    val baseline: String,
    val candidate: String,
    val metric: ComparisonMetric,
    val meanDifference: Double,
    val ciLower: Double,
    val ciUpper: Double,
    val confidence: Double,
    val pairedSamples: Int,
    val blocks: Int,
    val outcome: VerdictOutcome,
)

/**
 * Runs every predictor through the SAME folds and reports per-fold and pooled held-out metrics. RSSI metrics use
 * DIRECT_LINK samples with a measured RSSI; PDR metrics use RECEIVED/MISSED labels of [pdrScope].
 */
object ModelComparison {
    fun run(
        samples: List<CalibrationSample>,
        predictors: List<CalibrationPredictor>,
        scheme: FoldScheme,
        pdrScope: SampleScope = SampleScope.DIRECT_LINK,
    ): ComparisonReport {
        require(predictors.map { it.name }.toSet().size == predictors.size) { "predictor names must be unique" }
        val byId = samples.associateBy { it.id }
        val folds = CrossValidation.folds(samples, scheme)
        val models = predictors.map { pred ->
            val held = folds.flatMap { fold ->
                val fitted = pred.fit(fold.trainIds.map(byId::getValue))
                fold.testIds.map { HeldOutPrediction(it, fold.index, fitted.predict(byId.getValue(it))) }
            }
            val perFold = folds.map { f ->
                val sub = held.filter { it.foldIndex == f.index }
                val (r, p, i) = evaluate(sub, byId, pdrScope)
                FoldMetrics(f.index, f.label, r, p, i)
            }
            val (r, p, i) = evaluate(held, byId, pdrScope)
            ModelReport(pred.name, perFold, r, p, i, held)
        }
        return ComparisonReport(scheme.label, folds, models)
    }

    private fun evaluate(
        held: List<HeldOutPrediction>,
        byId: Map<String, CalibrationSample>,
        pdrScope: SampleScope,
    ): Triple<RssiMetrics, PdrMetrics?, IntervalMetrics> {
        // Every held-out DIRECT_LINK sample with a measured RSSI is scored, whatever its weight: weights steer training
        // (a QC-flagged sample is not fitted) but never decide which predictions are graded, so the metrics and the
        // block-bootstrap verdict see the same pairs.
        val r = held.filter { h ->
            val s = byId.getValue(h.sampleId)
            s.scope == SampleScope.DIRECT_LINK && s.measuredRssiDbm?.isFinite() == true && h.prediction.rssiDbm != null
        }
        val obs = DoubleArray(r.size) { byId.getValue(r[it].sampleId).measured }
        val rssi = Metrics.rssi(DoubleArray(r.size) { r[it].prediction.rssiDbm ?: Double.NaN }, obs)
        val interval =
            Metrics.interval(
                DoubleArray(r.size) { r[it].prediction.rssiLowerDbm ?: Double.NaN },
                DoubleArray(r.size) { r[it].prediction.rssiUpperDbm ?: Double.NaN },
                obs,
            )
        val l = held.filter { h ->
            val s = byId.getValue(h.sampleId)
            s.scope == pdrScope && s.received != null && h.prediction.receiveProbability != null
        }
        val pdr =
            if (l.isEmpty()) {
                null
            } else {
                Metrics.pdr(
                    DoubleArray(l.size) { l[it].prediction.receiveProbability ?: Double.NaN },
                    BooleanArray(l.size) { byId.getValue(l[it].sampleId).received == true },
                )
            }
        return Triple(rssi, pdr, interval)
    }

    /**
     * Spatial block bootstrap (Künsch 1989, Ann. Stat. 17:1217; Lahiri 2003, Resampling Methods for Dependent Data):
     * whole [blockSizeM] cells are resampled with replacement so the CI respects spatial correlation of errors. An
     * improvement is claimed only when the whole percentile CI is below 0.
     */
    @Suppress("LongParameterList")
    fun verdict(
        report: ComparisonReport,
        samples: List<CalibrationSample>,
        baseline: String,
        candidate: String,
        metric: ComparisonMetric = ComparisonMetric.RSSI_ABSOLUTE_ERROR,
        blockSizeM: Double = 500.0,
        bootstrap: Int = 2000,
        confidence: Double = 0.95,
        seed: Long = 1L,
    ): ImprovementVerdict {
        val byId = samples.associateBy { it.id }
        val lb = losses(report.model(baseline), byId, metric)
        val lc = losses(report.model(candidate), byId, metric)
        val ids = lb.keys.intersect(lc.keys).sorted()
        val keys = SpatialBlocks.keys(ids.map { byId.getValue(it).position }, blockSizeM)
        val blocks =
            ids.indices
                .groupBy { keys[it] }
                .values
                .map { members ->
                    members.sumOf { lc.getValue(ids[it]) - lb.getValue(ids[it]) } to members.size
                }
        val mean = if (ids.isEmpty()) Double.NaN else blocks.sumOf { it.first } / ids.size
        val rnd = Random(seed)
        val boots =
            DoubleArray(if (blocks.isEmpty()) 0 else bootstrap) {
                var s = 0.0
                var n = 0
                repeat(blocks.size) {
                    val b = blocks[rnd.nextInt(blocks.size)]
                    s += b.first
                    n += b.second
                }
                s / n
            }
        val alpha = (1 - confidence) / 2
        val lo = if (boots.isEmpty()) Double.NaN else RobustStats.quantile(boots, alpha)
        val hi = if (boots.isEmpty()) Double.NaN else RobustStats.quantile(boots, 1 - alpha)
        val outcome =
            when {
                hi < 0 -> VerdictOutcome.IMPROVED
                lo > 0 -> VerdictOutcome.WORSE
                else -> VerdictOutcome.INCONCLUSIVE
            }
        return ImprovementVerdict(baseline, candidate, metric, mean, lo, hi, confidence, ids.size, blocks.size, outcome)
    }

    private fun losses(m: ModelReport, byId: Map<String, CalibrationSample>, metric: ComparisonMetric) = m.predictions
        .mapNotNull { h ->
            val s = byId.getValue(h.sampleId)
            val loss =
                when (metric) {
                    ComparisonMetric.RSSI_ABSOLUTE_ERROR ->
                        h.prediction.rssiDbm
                            ?.takeIf {
                                s.scope == SampleScope.DIRECT_LINK && s.measuredRssiDbm != null
                            }
                            ?.let { abs(it - s.measured) }

                    ComparisonMetric.PDR_BRIER ->
                        h.prediction.receiveProbability
                            ?.takeIf { s.received != null }
                            ?.let { p -> (p - if (s.received == true) 1.0 else 0.0).let { it * it } }
                }
            loss?.takeIf { it.isFinite() }?.let { h.sampleId to it }
        }
        .toMap()
}
