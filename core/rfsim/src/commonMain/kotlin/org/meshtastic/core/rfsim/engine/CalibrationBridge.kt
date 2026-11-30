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
package org.meshtastic.core.rfsim.engine

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.antenna.AntennaOrientation
import org.meshtastic.core.rfsim.antenna.AntennaPattern
import org.meshtastic.core.rfsim.calib.CalibratedHybridPredictor
import org.meshtastic.core.rfsim.calib.CalibrationModel
import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.calib.CalibrationTerm
import org.meshtastic.core.rfsim.calib.ComparisonReport
import org.meshtastic.core.rfsim.calib.FeaturePredictor
import org.meshtastic.core.rfsim.calib.FoldScheme
import org.meshtastic.core.rfsim.calib.ImprovementVerdict
import org.meshtastic.core.rfsim.calib.KrigingConfig
import org.meshtastic.core.rfsim.calib.ModelComparison
import org.meshtastic.core.rfsim.calib.ReceptionModel
import org.meshtastic.core.rfsim.calib.ResidualKriging
import org.meshtastic.core.rfsim.calib.RssiCalibrator
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.calib.TrainingProvenance
import org.meshtastic.core.rfsim.calib.VerdictOutcome
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.prop.P525

/**
 * A measured observation, independent of the file format. [measuredRssiDbm] null for a miss; [received] null for a
 * non-label (track fix). [scope] DIRECT_LINK only when the packet is known to come straight from the transmitter.
 */
@Serializable
data class Observation(
    val id: String,
    val position: LatLon,
    val measuredRssiDbm: Double?,
    val received: Boolean?,
    val scope: SampleScope,
    val sessionId: String,
    val routeId: String? = null,
    val timestampMs: Long = 0L,
    val weight: Double = 1.0,
    val receiverHeightAglM: Double? = null,
    /** RX hardware/antenna group ([IngestObservations.receiverGroup]); one bridge fits one group only. */
    val receiverGroup: String? = null,
    /** Reported horizontal GPS accuracy (68 % radius) of the fix, meters; null when not reported. */
    val gpsAccuracyM: Double? = null,
)

/** Output of [CalibrationBridge.compare]. [improvementClaimed] is true only for an IMPROVED primary verdict. */
class BridgeReport(
    val samples: List<CalibrationSample>,
    val comparison: ComparisonReport,
    /** Calibrated hybrid vs each uncalibrated physics model. */
    val verdicts: List<ImprovementVerdict>,
    /** Calibrated hybrid vs its own physics (the bridge's [CalibrationBridge.primary] variant). */
    val primary: ImprovementVerdict,
) {
    val improvementClaimed: Boolean
        get() = primary.outcome == VerdictOutcome.IMPROVED
}

/**
 * Bridges measurements to the calib package. For every observation it runs the engine (same scene, same config) to
 * build a [CalibrationSample]: the physics RSSI/SINR are those of BALANCED with first-order reflections, the features
 * are [PhysicsFeatures], and the RSSI/SINR of four uncalibrated physics variants are added as features so
 * [ModelComparison] can score them on the same folds:
 *
 * | model               | feature          | physics                                                          |
 * |---------------------|------------------|------------------------------------------------------------------|
 * | `fspl`              | `rssi:fspl`      | P.525 over the 3D distance, pattern gains along the straight ray |
 * | `terrain`           | `rssi:terrain`   | FAST: terrain delta-Bullington + P.2108 clutter                  |
 * | `buildings`         | `rssi:buildings` | BALANCED without reflections                                     |
 * | `balanced`          | `rssi:balanced`  | BALANCED with first-order reflections (= the sample's physics)   |
 * | `calibrated-hybrid` | —                | robust calibration + kriging + sigmoid on top of `balanced`      |
 *
 * Validation is spatial block cross-validation; the verdict is the calib block bootstrap. An improvement is claimed
 * only when the verdict says IMPROVED, never otherwise.
 *
 * Every received RSSI is checked against the pre-registered free-space upper bound ([PhysicalBoundCheck], [bounds];
 * null switches the check off). The result is always reported in the sample's features ([BOUND_EXCESS_DB],
 * [IMPLAUSIBLE_ABOVE_FREE_SPACE]); with [excludeImplausible] (default) a sample above the bound gets weight 0, so it
 * never enters the fit, the kriging field or the reception sigmoid. Held-out metrics still score it.
 */
class CalibrationBridge(
    val scene: Scene,
    val config: SimulationConfig,
    val terms: List<CalibrationTerm> = CalibrationPriors.terms(config.receiver.bodyLoss),
    val kriging: KrigingConfig? = KrigingConfig(),
    val bounds: PhysicalBoundConfig? = PhysicalBoundConfig(),
    val excludeImplausible: Boolean = true,
    /** The physics the calibration is fitted on (and each sample's physics): [TERRAIN], [BUILDINGS] or [BALANCED]. */
    val primary: String = BALANCED,
    /** The physics variants computed and scored; must contain [primary]. Fewer variants, fewer traces per sample. */
    val models: List<String> = listOf(TERRAIN, BUILDINGS, BALANCED),
) {
    init {
        require(primary in models && models.all { it in PHYSICS }) { "primary $primary must be one of $models" }
    }

    private val boundCheck = bounds?.let { PhysicalBoundCheck(config, it) }

    private val balanced = config.copy(mode = SimulationMode.BALANCED, reflectionOrder = 1)
    private val variants =
        listOf(
            TERRAIN to { PointPredictor(scene, balanced.copy(mode = SimulationMode.FAST, reflectionOrder = 0)) },
            BUILDINGS to { PointPredictor(scene, balanced.copy(reflectionOrder = 0)) },
            BALANCED to { PointPredictor(scene, balanced) },
        )
            .filter { it.first in models }
            .map { (name, make) -> name to make() }
    private val main = variants.first { it.first == primary }.second
    private val evaluator = main.evaluator
    private val rxPattern = AntennaPattern.of(config.receiver.antenna)

    /** One sample per observation the terrain covers (observations outside the DEM are dropped). */
    fun samples(observations: List<Observation>): List<CalibrationSample> {
        val groups = observations.filter { it.weight > 0 }.mapNotNull { it.receiverGroup }.toSet()
        require(groups.size <= 1) {
            "receiver groups $groups would share one RX-gain/constant offset; calibrate them separately"
        }
        return observations.mapNotNull(::sample)
    }

    private fun sample(o: Observation): CalibrationSample? {
        val h = o.receiverHeightAglM ?: config.receiver.heightAglM
        val physics = variants.map { (name, p) -> name to p.physics(o.position, h) }
        val s = physics.first { it.first == primary }.second ?: return null
        val features = HashMap<String, Double>()
        for ((name, ps) in physics) {
            ps?.let { put(features, name, evaluator.physicsRssiDbm(it)) }
        }
        put(features, FSPL, fsplRssiDbm(s))
        val bound = boundCheck?.check(o.measuredRssiDbm, s.distanceM, o.gpsAccuracyM)
        val implausible = bound?.flag == PhysicalBoundFlag.IMPLAUSIBLE_ABOVE_FREE_SPACE
        bound?.let {
            features[BOUND_EXCESS_DB] = it.excessDb
            features[IMPLAUSIBLE_ABOVE_FREE_SPACE] = if (implausible) 1.0 else 0.0
        }
        val base = evaluator.sample(s, o.position, evaluator.physicsRssiDbm(s))
        return base.copy(
            id = o.id,
            sessionId = o.sessionId,
            routeId = o.routeId,
            txId = config.transmitter.id,
            timestampMs = o.timestampMs,
            measuredRssiDbm = o.measuredRssiDbm,
            received = o.received,
            scope = o.scope,
            features = base.features + features,
            weight = if (implausible && excludeImplausible) 0.0 else o.weight,
        )
    }

    /** Spatial-block CV of all five models and the bootstrap verdicts of the hybrid against each physics model. */
    fun compare(
        samples: List<CalibrationSample>,
        blockSizeM: Double = DEFAULT_BLOCK_M,
        folds: Int = DEFAULT_FOLDS,
    ): BridgeReport {
        val baselines = listOf(FSPL) + models
        val predictors =
            baselines.map { FeaturePredictor(it, rssiKey(it), sinrKey(it)) } +
                CalibratedHybridPredictor(HYBRID, terms, kriging = kriging)
        val scheme = FoldScheme.SpatialBlock(blockSizeM, folds, config.seed)
        val report = ModelComparison.run(samples, predictors, scheme)
        val verdicts = baselines.map {
            ModelComparison.verdict(report, samples, it, HYBRID, blockSizeM = blockSizeM, seed = config.seed)
        }
        return BridgeReport(samples, report, verdicts, verdicts.first { it.baseline == primary })
    }

    /**
     * The final calibration fitted on all [samples] (only to be used when [compare] supports it): robust RSSI terms,
     * sigmoids on the calibrated SINR (direct and network scopes kept separate), and the residual kriging field.
     */
    fun fit(samples: List<CalibrationSample>, trainedAtMs: Long, foldLabel: String? = null): EngineCalibration {
        val cal = RssiCalibrator.fit(samples, terms)
        val shifted = samples.map { s -> s.copy(physicsSinrDb = s.physicsSinrDb?.plus(cal.correctionDb(s))) }
        val rssi = RssiCalibrator.rssiSamples(samples)
        val krig = kriging?.let { cfg ->
            val res = DoubleArray(rssi.size) { (rssi[it].measuredRssiDbm ?: Double.NaN) - cal.predictRssiDbm(rssi[it]) }
            ResidualKriging.fit(rssi.map { it.position }, res, cfg)
        }
        val model =
            CalibrationModel(
                provenance = TrainingProvenance.of(samples, foldLabel, trainedAtMs),
                parameters = cal.parameters,
                shadowSigmaDb = cal.shadowSigmaDb,
                directReception = ReceptionModel.fitSigmoid(shifted, SampleScope.DIRECT_LINK),
                networkReception = ReceptionModel.fitSigmoid(shifted, SampleScope.NETWORK),
                variogram = krig?.variogram,
                notes = listOf("fitted by ${Engine.VERSION} CalibrationBridge on $primary physics"),
            )
        return EngineCalibration(model, krig)
    }

    private fun put(features: MutableMap<String, Double>, name: String, rssiDbm: Double) {
        val n = evaluator.sensitivity.noiseFloorDbm
        features[rssiKey(name)] = rssiDbm
        features[sinrKey(name)] = LoraPhy.sinrDb(rssiDbm, n, listOfNotNull(config.interferenceDbm))
    }

    /** P.525 FSPL over the 3D distance with the TX/RX pattern gains along the straight ray, same link budget. */
    private fun fsplRssiDbm(s: PhysicsSummary): Double {
        val tx = main.transmitter ?: return Double.NaN
        val dh = s.rxAntennaM - tx.antennaAmslM
        val d3 = kotlin.math.sqrt(s.distanceM * s.distanceM + dh * dh)
        val gt = tx.pattern.gainDbi(AntennaOrientation.direction(s.bearingDeg, s.elevationAngleDeg))
        val gr = rxPattern.gainDbi(AntennaOrientation.direction(s.bearingDeg + HALF_TURN_DEG, -s.elevationAngleDeg))
        val gain = gt + gr - P525.fsplDb(d3, config.modem.frequencyMHz)
        return evaluator.physicsRssiDbm(s.copy(pathGainDb = gain))
    }

    companion object {
        const val FSPL = "fspl"
        const val TERRAIN = "terrain"
        const val BUILDINGS = "buildings"
        const val BALANCED = "balanced"
        const val HYBRID = "calibrated-hybrid"
        const val DEFAULT_BLOCK_M = 500.0
        const val DEFAULT_FOLDS = 5
        private const val HALF_TURN_DEG = 180.0

        /** Feature: measured RSSI minus the [PhysicalBoundCheck] upper bound, dB (> 0 = implausible). */
        const val BOUND_EXCESS_DB = "qc:boundExcessDb"

        /** Feature: 1 when the RSSI is above the free-space upper bound ([PhysicalBoundFlag]), else 0. */
        const val IMPLAUSIBLE_ABOVE_FREE_SPACE = "qc:implausibleAboveFreeSpace"

        private val PHYSICS = setOf(TERRAIN, BUILDINGS, BALANCED)

        fun rssiKey(model: String) = "rssi:$model"

        fun sinrKey(model: String) = "sinr:$model"
    }
}
