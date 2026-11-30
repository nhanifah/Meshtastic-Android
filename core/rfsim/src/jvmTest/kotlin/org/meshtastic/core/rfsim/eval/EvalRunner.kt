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
package org.meshtastic.core.rfsim.eval

import org.meshtastic.core.rfsim.calib.CalibratedHybridPredictor
import org.meshtastic.core.rfsim.calib.CalibrationPredictor
import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.calib.CalibrationTerm
import org.meshtastic.core.rfsim.calib.ComparisonMetric
import org.meshtastic.core.rfsim.calib.ComparisonReport
import org.meshtastic.core.rfsim.calib.FeaturePredictor
import org.meshtastic.core.rfsim.calib.FoldScheme
import org.meshtastic.core.rfsim.calib.ImprovementVerdict
import org.meshtastic.core.rfsim.calib.KrigingConfig
import org.meshtastic.core.rfsim.calib.ModelComparison
import org.meshtastic.core.rfsim.calib.ReceptionModel
import org.meshtastic.core.rfsim.calib.RssiCalibration
import org.meshtastic.core.rfsim.calib.RssiCalibrator
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.calib.SigmoidReception
import org.meshtastic.core.rfsim.engine.CalibrationBridge

/** One fold scheme's held-out comparison and the hybrid's bootstrap verdicts against every other predictor. */
internal class SchemeResult(
    val scheme: FoldScheme,
    val report: ComparisonReport,
    val verdicts: List<ImprovementVerdict>,
    val wallMs: Long,
)

/** Fit on all samples: robust RSSI terms (posterior sd, identifiability) and the reception sigmoid. */
internal class FullFit(val rssi: RssiCalibration, val reception: SigmoidReception?)

/**
 * Runs the predictors of the evaluation on the SAME folds ([ModelComparison]) for each fold scheme. Predictor names
 * match the table in `docs/real-data-evaluation.md`.
 */
internal object EvalRunner {
    const val HYBRID = CalibrationBridge.HYBRID
    const val HYBRID_NO_KRIGING = "calibrated-no-kriging"
    const val BOOTSTRAP_BLOCK_M = 500.0

    val BASELINES =
        listOf(
            CalibrationBridge.FSPL,
            AppP1812Baseline.NAME,
            CalibrationBridge.TERRAIN,
            CalibrationBridge.BUILDINGS,
            CalibrationBridge.BALANCED,
        )

    fun schemes(seed: Long): List<FoldScheme> = listOf(
        FoldScheme.SpatialBlock(250.0, 5, seed),
        FoldScheme.SpatialBlock(500.0, 5, seed),
        FoldScheme.BySession,
    )

    fun predictors(terms: List<CalibrationTerm>): List<CalibrationPredictor> =
        BASELINES.map { FeaturePredictor(it, CalibrationBridge.rssiKey(it), CalibrationBridge.sinrKey(it)) } +
            CalibratedHybridPredictor(HYBRID_NO_KRIGING, terms, kriging = null) +
            CalibratedHybridPredictor(HYBRID, terms, kriging = KrigingConfig())

    fun run(
        samples: List<CalibrationSample>,
        terms: List<CalibrationTerm>,
        scheme: FoldScheme,
        seed: Long,
    ): SchemeResult {
        val t0 = System.nanoTime()
        val report = ModelComparison.run(samples, predictors(terms), scheme)
        val verdicts =
            ComparisonMetric.entries.flatMap { metric ->
                (BASELINES + HYBRID_NO_KRIGING).map { base ->
                    ModelComparison.verdict(report, samples, base, HYBRID, metric, BOOTSTRAP_BLOCK_M, seed = seed)
                }
            }
        return SchemeResult(scheme, report, verdicts, (System.nanoTime() - t0) / NS_PER_MS)
    }

    fun fullFit(samples: List<CalibrationSample>, terms: List<CalibrationTerm>): FullFit {
        val cal = RssiCalibrator.fit(samples, terms)
        val shifted = samples.map { s -> s.copy(physicsSinrDb = s.physicsSinrDb?.plus(cal.correctionDb(s))) }
        return FullFit(cal, ReceptionModel.fitSigmoid(shifted, SampleScope.DIRECT_LINK))
    }

    private const val NS_PER_MS = 1_000_000L
}
