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

/** What a predictor says about one held-out sample. Null fields = this predictor does not predict that quantity. */
@Serializable
data class SamplePrediction(
    val rssiDbm: Double? = null,
    val receiveProbability: Double? = null,
    val rssiLowerDbm: Double? = null,
    val rssiUpperDbm: Double? = null,
)

/** A predictor trained on one fold's training set. */
fun interface FittedPredictor {
    fun predict(sample: CalibrationSample): SamplePrediction
}

/** A named model that can be (re)fitted on each fold, so all models see the same splits. */
interface CalibrationPredictor {
    val name: String

    fun fit(train: List<CalibrationSample>): FittedPredictor
}

/**
 * An uncalibrated physics model whose RSSI prediction for each sample is in a feature ([rssiFeature]; use
 * [FeatureKeys.PHYSICS_RSSI_DBM] for the sample's own physics). Fitting only estimates what the model itself cannot
 * know: the residual spread (for the interval) and, when [sinrFeature] is given, a reception sigmoid on that SINR.
 */
class FeaturePredictor(
    override val name: String,
    private val rssiFeature: String,
    private val sinrFeature: String? = null,
    private val intervalZ: Double = Z90,
) : CalibrationPredictor {
    override fun fit(train: List<CalibrationSample>): FittedPredictor {
        val rssi = RssiCalibrator.rssiSamples(train)
        val res = rssi.mapNotNull { s -> FeatureKeys.value(s, rssiFeature)?.let { s.measured - it } }.toDoubleArray()
        val sigma = if (res.isEmpty()) Double.NaN else RobustStats.madSigma(res)
        val curve = sinrFeature?.let { key ->
            val relabelled = train.mapNotNull { s -> FeatureKeys.value(s, key)?.let { s.copy(physicsSinrDb = it) } }
            ReceptionModel.fitSigmoid(relabelled, SampleScope.DIRECT_LINK)
        }
        return FittedPredictor { s ->
            val r = FeatureKeys.value(s, rssiFeature)
            SamplePrediction(
                rssiDbm = r,
                receiveProbability = sinrFeature?.let { FeatureKeys.value(s, it) }?.let { curve?.probability(it) },
                rssiLowerDbm = r?.let { it - intervalZ * sigma }?.takeIf { it.isFinite() },
                rssiUpperDbm = r?.let { it + intervalZ * sigma }?.takeIf { it.isFinite() },
            )
        }
    }

    companion object {
        /** Two-sided 90 % standard-normal quantile. */
        const val Z90 = 1.6448536269514722
    }
}

/**
 * Physics + robust residual calibration ([RssiCalibrator]) + optional residual kriging ([ResidualKriging]) + a
 * reception sigmoid on the calibrated SINR. The interval uses the kriging variance where supported and the
 * shadow-fading σ elsewhere.
 */
class CalibratedHybridPredictor(
    override val name: String = "calibrated-hybrid",
    private val terms: List<CalibrationTerm> = CalibrationTerms.DEFAULT,
    private val rssiConfig: RssiCalibrationConfig = RssiCalibrationConfig(),
    private val kriging: KrigingConfig? = KrigingConfig(),
    private val intervalZ: Double = FeaturePredictor.Z90,
) : CalibrationPredictor {
    override fun fit(train: List<CalibrationSample>): FittedPredictor {
        val cal = RssiCalibrator.fit(train, terms, rssiConfig)
        val rssi = RssiCalibrator.rssiSamples(train)
        val krig = kriging?.let { cfg ->
            val res = DoubleArray(rssi.size) { rssi[it].measured - cal.predictRssiDbm(rssi[it]) }
            ResidualKriging.fit(rssi.map { it.position }, res, cfg)
        }
        val curve =
            ReceptionModel.fitSigmoid(
                train.map { s -> s.copy(physicsSinrDb = s.physicsSinrDb?.plus(cal.correctionDb(s))) },
                SampleScope.DIRECT_LINK,
            )
        return FittedPredictor { s ->
            val k = krig?.predict(s.position)
            val rssiDbm = cal.predictRssiDbm(s) + (k?.residualDb ?: 0.0)
            val sd = if (k != null && k.supported) sqrt(k.varianceDb2) else cal.shadowSigmaDb
            SamplePrediction(
                rssiDbm = rssiDbm,
                receiveProbability = s.physicsSinrDb?.let { curve?.probability(it + cal.correctionDb(s)) },
                rssiLowerDbm = (rssiDbm - intervalZ * sd).takeIf { it.isFinite() },
                rssiUpperDbm = (rssiDbm + intervalZ * sd).takeIf { it.isFinite() },
            )
        }
    }
}
