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

package org.meshtastic.core.rfsim.engine

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.calib.KrigingPrediction
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.lora.Sensitivity
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.multipath.AggregateResult
import org.meshtastic.core.rfsim.multipath.FadingModel
import kotlin.math.sqrt

/**
 * The uncertainty of one prediction, dB (1σ), combined as a root sum of squares of independent terms.
 *
 * @property shadowingSigmaDb location variability: kriging σ where the residual field is supported, else the
 *   calibration's shadow σ, else the config override, else the environment default (an assumption).
 * @property calibrationParameterSigmaDb √Σ(sd_k·x_k)² over the calibration parameters' posterior sd (0 uncalibrated).
 * @property smallScaleSigmaDb spread of the Monte Carlo fading samples beyond shadowing (HIGH_ACCURACY only).
 */
@Serializable
data class UncertaintyBreakdown(
    val shadowingSigmaDb: Sourced<Double>,
    val calibrationParameterSigmaDb: Double,
    val buildingHeightSigmaDb: Double,
    val penetrationSigmaDb: Double,
    val bodyLossSigmaDb: Double,
    val smallScaleSigmaDb: Double,
    val totalDb: Double,
)

/**
 * Link-budget layers of one receiver point. RSSI levels are dBm at the receiver input (after both cable losses).
 * [calibrationCorrectionDb] and [residualDb] are already included in the levels; [trainingSupported] is null without a
 * kriging field.
 */
@Serializable
data class LinkLayers(
    val meanRssiDbm: Double,
    val medianRssiDbm: Double,
    val p10RssiDbm: Double,
    val p90RssiDbm: Double,
    val snrDb: Double,
    val sinrDb: Double,
    val noiseFloorDbm: Double,
    val sensitivity: Sensitivity,
    val marginDb: Double,
    val receptionProbability: Double,
    val receptionBasis: String,
    val calibrationCorrectionDb: Double,
    val residualDb: Double,
    val trainingSupported: Boolean?,
    val uncertainty: UncertaintyBreakdown,
)

/**
 * Turns a [PhysicsSummary] into link-budget layers for one configuration and calibration. Pure and cheap; this is the
 * stage a coverage run repeats when only link-budget inputs or the calibration change.
 *
 * * RSSI mean = Pt − Lcable,tx − Lcable,rx − Lbody + path gain (+ calibration correction + kriged residual).
 * * Quantiles: analytic log-normal (P10/P90 = median ∓ 1.2816σ; median = mean in dB) in FAST/BALANCED, the
 *   [FadingModel] Monte Carlo (Rician K from the steady path, log-normal σ) in HIGH_ACCURACY.
 * * SINR = S/(N + I) in mW ([LoraPhy.sinrDb]) on the median level; margin = SINR − (sensitivity − N).
 * * Reception: a calibrated sigmoid fitted to labels when the calibration has one (its width already absorbs the
 *   shadowing); otherwise the lora [org.meshtastic.core.rfsim.lora.ReceptionModel] averaged over the location σ,
 *   E[P(SINR + σZ)], since a point prediction is uncertain by that much.
 */
class LinkEvaluator(private val config: SimulationConfig, private val calibration: EngineCalibration? = null) {
    val modulation = config.modem.modulation()
    private val rx = config.receiver
    private val reception = config.modem.reception
    val sensitivity: Sensitivity =
        LoraPhy.sensitivity(
            modulation,
            noiseFigureDb = rx.noiseFigureDb.value ?: LoraPhy.DEFAULT_NOISE_FIGURE_DB.value ?: DEFAULT_NF_DB,
            implementationLossDb = reception.implementationLossDb,
            chipset = rx.chipset,
            measuredDbm = rx.measuredSensitivityDbm,
        )
    private val interference = listOfNotNull(config.interferenceDbm)
    private val bodyMeanDb = rx.bodyLoss?.meanDb?.value ?: 0.0
    private val bodySigmaDb = rx.bodyLoss?.sigmaDb ?: 0.0
    private val conductedDbm =
        config.transmitter.txPowerDbm - config.transmitter.cableLossDb - rx.cableLossDb - bodyMeanDb
    private val presetName = config.modem.preset?.takeIf { config.modem.spreadingFactor == null }?.name

    /** The shadowing σ used when neither kriging nor calibration supplies one. */
    val defaultShadowing: Sourced<Double> =
        config.shadowingSigmaDb ?: FadingModel.defaultShadowingSigma(config.environment)

    fun evaluate(s: PhysicsSummary, position: LatLon, cellSeed: Long): LinkLayers {
        val physicsMean = conductedDbm + s.pathGainDb
        val sample = sample(s, position, physicsMean)
        val correction = calibration?.model?.correctionDb(sample) ?: 0.0
        val krig = calibration?.kriging?.predict(position)
        val residual = krig?.residualDb ?: 0.0
        val mean = physicsMean + correction + residual
        val shadow = shadowing(krig)
        val calSigma = calibrationSigma(sample)
        val q = quantiles(s, mean, shadow, cellSeed)
        val n = sensitivity.noiseFloorDbm
        val sinr = LoraPhy.sinrDb(q.median, n, interference)
        val threshold = sensitivity.dbm - n
        val (p, basis) = receive(sinr, threshold, q.locationSigma)
        val total =
            sqrt(
                q.locationSigma * q.locationSigma +
                    calSigma * calSigma +
                    s.buildingHeightSigmaDb * s.buildingHeightSigmaDb +
                    s.penetrationSigmaDb * s.penetrationSigmaDb +
                    bodySigmaDb * bodySigmaDb,
            )
        val unc =
            UncertaintyBreakdown(
                shadow,
                calSigma,
                s.buildingHeightSigmaDb,
                s.penetrationSigmaDb,
                bodySigmaDb,
                q.smallScale,
                total,
            )
        return LinkLayers(
            mean,
            q.median,
            q.p10,
            q.p90,
            q.median - n,
            sinr,
            n,
            sensitivity,
            sinr - threshold,
            p,
            basis,
            correction,
            residual,
            krig?.supported,
            unc,
        )
    }

    /** The calibration sample for this point (no measurement): physics prediction and its features. */
    fun sample(s: PhysicsSummary, position: LatLon, physicsRssiDbm: Double): CalibrationSample {
        val n = sensitivity.noiseFloorDbm
        val sinr = LoraPhy.sinrDb(physicsRssiDbm, n, interference)
        return CalibrationSample(
            id = "",
            sessionId = "",
            position = position,
            timestampMs = 0L,
            measuredRssiDbm = null,
            received = null,
            scope = SampleScope.DIRECT_LINK,
            physicsRssiDbm = physicsRssiDbm,
            physicsSinrDb = sinr,
            features = PhysicsFeatures.of(s, sinr - (sensitivity.dbm - n), sensitivity.dbm, presetName),
        )
    }

    /** Physics-only RSSI mean for [s] (no calibration; the body-loss prior mean is included), dBm. */
    fun physicsRssiDbm(s: PhysicsSummary): Double = conductedDbm + s.pathGainDb

    private fun shadowing(k: KrigingPrediction?): Sourced<Double> {
        val calibrated = calibration?.model?.shadowSigmaDb?.takeIf { it.isFinite() }
        return when {
            k != null && k.supported -> Sourced(sqrt(k.varianceDb2), ValueSource.INFERRED, KRIGED_CONFIDENCE)
            calibrated != null -> Sourced(calibrated, ValueSource.INFERRED, CALIBRATED_CONFIDENCE)
            else -> defaultShadowing
        }
    }

    private fun calibrationSigma(sample: CalibrationSample): Double = calibration
        ?.model
        ?.parameters
        ?.sumOf { p -> (p.term.regressor(sample) ?: 0.0).let { x -> p.posteriorSd * p.posteriorSd * x * x } }
        ?.let(::sqrt) ?: 0.0

    private class Quantiles(
        val median: Double,
        val p10: Double,
        val p90: Double,
        val locationSigma: Double,
        val smallScale: Double,
    )

    private fun quantiles(s: PhysicsSummary, mean: Double, shadow: Sourced<Double>, seed: Long): Quantiles {
        val sigma = shadow.value ?: 0.0
        return if (config.mode.monteCarloFading) {
            val f = FadingModel(config.monteCarloSamples, seed).evaluate(syntheticAggregate(s, mean), shadow)
            val spread = (f.p90Dbm - f.p10Dbm) / (2 * Z90)
            val small = sqrt((f.predictionSigmaDb * f.predictionSigmaDb - sigma * sigma).coerceAtLeast(0.0))
            Quantiles(f.medianDbm, f.p10Dbm, f.p90Dbm, spread, small)
        } else {
            Quantiles(mean, mean - Z90 * sigma, mean + Z90 * sigma, sigma, 0.0)
        }
    }

    private fun receive(sinrDb: Double, thresholdDb: Double, sigma: Double): Pair<Double, String> {
        val fitted = calibration?.model?.directReception
        return if (fitted != null) {
            fitted.probability(sinrDb) to "calibrated sigmoid (threshold ${fitted.thresholdDb} dB, n = ${fitted.n})"
        } else {
            val p = NormalExpectation.of(sigma) { dz -> reception.probability(sinrDb + dz, thresholdDb) }
            val what = if (reception.perCurve != null) "measured PER curve" else "LoRa logistic (assumed width)"
            p to "$what averaged over σ = ${(sigma * 10).toLong() / 10.0} dB"
        }
    }

    /**
     * The [FadingModel] reads only the total power and the steady (strongest deterministic) path, so a compact summary
     * is enough to rebuild its input with the calibrated mean: both are shifted by the same offset.
     */
    private fun syntheticAggregate(s: PhysicsSummary, meanDbm: Double): AggregateResult {
        val offset = meanDbm - s.pathGainDb
        val steady = s.steadyGainDb
        val dominant =
            PropagationPath(
                type = s.dominantType ?: PathType.DIRECT_LOS,
                distanceM = s.distanceM,
                departureAzimuthDeg = s.bearingDeg,
                departureElevationDeg = s.elevationAngleDeg,
                arrivalAzimuthDeg = 0.0,
                arrivalElevationDeg = 0.0,
                txGainDbi = s.txGainDbi,
                rxGainDbi = s.rxGainDbi,
                freeSpaceLossDb = 0.0,
                receivedPowerDbm = if (steady.isNaN()) meanDbm else steady + offset,
                propagationDelayNs = 0.0,
                confidence = 0.0,
                statistical = steady.isNaN(),
            )
        return AggregateResult(meanDbm, null, 0.0, 0.0, 0.0, dominant, emptyList())
    }

    companion object {
        /** Standard-normal 90 % quantile (P10/P90 = median ∓ 1.2816σ). */
        const val Z90 = 1.2815515655446004
        private const val DEFAULT_NF_DB = 6.0
        private const val KRIGED_CONFIDENCE = 0.7
        private const val CALIBRATED_CONFIDENCE = 0.6
    }
}
