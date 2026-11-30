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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import org.meshtastic.core.rfsim.calib.RssiMetrics
import org.meshtastic.core.rfsim.calib.SampleScope
import org.meshtastic.core.rfsim.calib.VerdictOutcome
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geodata.AssembledScene
import org.meshtastic.core.rfsim.geodata.DatasetResult
import org.meshtastic.core.rfsim.geodata.OverpassResult
import org.meshtastic.core.rfsim.geodata.SceneAssembler
import org.meshtastic.core.rfsim.geodata.SceneInputs
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.TerrainModel

/** One measured RSSI against the displayed model at the same point. */
data class ObservationResidual(
    val id: String,
    val position: LatLon,
    val measuredRssiDbm: Double,
    /** The displayed model (calibrated when [SessionPredictionResult.calibrationApplied]), in-sample. */
    val predictedRssiDbm: Double,
    /** The same model's spatial-block held-out prediction, when cross-validation ran. */
    val heldOutRssiDbm: Double?,
) {
    val residualDb: Double
        get() = measuredRssiDbm - predictedRssiDbm
}

/** Held-out accuracy of one model ([CalibrationBridge] names) under spatial-block cross-validation. */
data class ModelScore(val model: String, val rssi: RssiMetrics)

/**
 * The prediction layers of one session. [calibrationApplied] is true only when the spatial-block verdict of the
 * calibrated hybrid against its own physics is IMPROVED ([verdict]); otherwise the uncalibrated physics is shown and
 * [calibrationSkipReason] says why. [scores] are held-out (never in-sample) metrics.
 */
@Suppress("LongParameterList") // a result holder: one field per output
class SessionPredictionResult(
    val setup: SessionSetup,
    val scene: Scene,
    val observations: List<Observation>,
    val calibration: EngineCalibration?,
    val calibrationApplied: Boolean,
    val calibrationSkipReason: String?,
    val verdict: VerdictOutcome?,
    val scores: List<ModelScore>,
    val coverage: CoverageResult,
    val residuals: List<ObservationResidual>,
    val warnings: List<String>,
) {
    /** A point predictor with the displayed model, for map inspection. */
    val predictor: PointPredictor by lazy { PointPredictor(scene, setup.config, calibration) }
}

/** Progress of [SessionPrediction.run]. */
sealed interface SessionPredictionEvent {
    data object Calibrating : SessionPredictionEvent

    data class Coverage(val completed: Int, val planned: Int, val level: Int) : SessionPredictionEvent

    class Done(val result: SessionPredictionResult) : SessionPredictionEvent

    /** Nothing can be predicted: [reason] is one of the [SessionPrediction] failure codes. */
    data class Failed(val reason: String) : SessionPredictionEvent
}

/**
 * Prediction layers for one measurement session, from its metadata ([SessionSetups]) and its own measurements, on a
 * caller-supplied scene:
 *
 * 1. Observations from the QC'd measurements ([IngestObservations]: TRACK rows, QC rejects and records at the
 *    transmitter's site never count; relayed RSSI never enters).
 * 2. With at least [MIN_RSSI_SAMPLES] direct RSSI samples, [CalibrationBridge.compare] scores every model by spatial-
 *    block cross-validation, on the displayed mode's physics ([primaryModel]), and the calibration is fitted and
 *    applied only when the hybrid's verdict against that physics is IMPROVED.
 * 3. The coverage raster ([CoverageSimulation]) with the displayed model, and the in-sample and held-out residual at
 *    every measured RSSI.
 */
object SessionPrediction {
    const val MIN_RSSI_SAMPLES = 30
    const val NO_TRANSMITTER_POSITION = "no-transmitter-position"
    const val TRANSMITTER_OUTSIDE_TERRAIN = "transmitter-outside-terrain"

    /**
     * The scene. Without [osm] it is terrain alone (no buildings or vegetation dataset is requested, a stated warning).
     * With [osm], a surface-model terrain is replaced by its bare-earth estimate under the footprints and canopy
     * ([SceneAssembler]), and the buildings and vegetation are in the scene for the modes that trace them.
     */
    fun scene(origin: LatLon, terrain: TerrainModel, info: DatasetInfo, osm: OverpassResult? = null): AssembledScene =
        SceneAssembler()
            .assemble(
                SceneInputs(
                    origin = origin,
                    terrainPrimary = DatasetResult.Loaded(terrain, info),
                    osm = osm?.let { DatasetResult.Loaded(it, it.dataset) } ?: DatasetResult.NotRequested,
                    parameters = mapOf("buildings" to if (osm == null) "not requested" else "openstreetmap"),
                ),
            )

    /** The configuration a session predicts with, before any scene exists (for the terrain area). */
    fun setup(
        measurements: List<RFMeasurement>,
        session: MeasurementSession,
        mode: SimulationMode = DEFAULT_MODE,
    ): SessionSetup? = SessionSetups.build(session, IngestObservations.from(measurements, session), mode, cellM(mode))

    fun run(
        scene: Scene,
        measurements: List<RFMeasurement>,
        session: MeasurementSession,
        dispatcher: CoroutineDispatcher,
        nowMs: Long,
        mode: SimulationMode = DEFAULT_MODE,
        clutterFromBuildings: Boolean = false,
    ): Flow<SessionPredictionEvent> = channelFlow {
        val observations = IngestObservations.from(measurements, session)
        val base = SessionSetups.build(session, observations, mode, cellM(mode))
        if (base == null) {
            send(SessionPredictionEvent.Failed(NO_TRANSMITTER_POSITION))
            return@channelFlow
        }
        val setup =
            SessionSetup(
                config =
                base.config.copy(
                    refinementLevels = levels(mode),
                    budget = ResourceBudget(maxCells = MAX_CELLS),
                    clutterFromBuildings = clutterFromBuildings,
                ),
                terms = base.terms,
                assumptions = base.assumptions,
                inferred = base.inferred,
            )
        if (PointPredictor(scene, setup.config).transmitter == null) {
            send(SessionPredictionEvent.Failed(TRANSMITTER_OUTSIDE_TERRAIN))
            return@channelFlow
        }
        send(SessionPredictionEvent.Calibrating)
        val fit = withContext(dispatcher) { calibrate(scene, setup, observations, nowMs) }
        val sim = CoverageSimulation(scene, setup.config, fit.calibration)
        var coverage: CoverageResult? = null
        sim.run(dispatcher).collect { e ->
            when (e) {
                is CoverageEvent.Progress -> send(SessionPredictionEvent.Coverage(e.completed, e.planned, e.level))
                is CoverageEvent.Completed -> coverage = e.result
                is CoverageEvent.Tile -> Unit
            }
        }
        val result = requireNotNull(coverage)
        val residuals = withContext(dispatcher) { residuals(scene, setup, fit, observations) }
        val warnings = (result.warnings + scene.warnings.map { it.message }).distinct()
        send(
            SessionPredictionEvent.Done(
                SessionPredictionResult(
                    setup = setup,
                    scene = scene,
                    observations = observations,
                    calibration = fit.calibration,
                    calibrationApplied = fit.calibration != null,
                    calibrationSkipReason = fit.skipReason,
                    verdict = fit.report?.primary?.outcome,
                    scores = fit.scores,
                    coverage = result,
                    residuals = residuals,
                    warnings = warnings,
                ),
            ),
        )
    }

    private class Fit(
        val calibration: EngineCalibration?,
        val report: BridgeReport?,
        val scores: List<ModelScore>,
        val skipReason: String?,
        val heldOut: Map<String, Double>,
    )

    private suspend fun calibrate(
        scene: Scene,
        setup: SessionSetup,
        observations: List<Observation>,
        nowMs: Long,
    ): Fit {
        val usable = observations.filter { it.weight > 0.0 }
        val rssiCount = usable.count { it.scope == SampleScope.DIRECT_LINK && it.measuredRssiDbm != null }
        if (rssiCount < MIN_RSSI_SAMPLES) {
            return Fit(null, null, emptyList(), "only $rssiCount direct RSSI samples (< $MIN_RSSI_SAMPLES)", emptyMap())
        }
        val primary = primaryModel(setup.config.mode)
        val models =
            if (setup.config.mode == SimulationMode.FAST) {
                listOf(CalibrationBridge.TERRAIN)
            } else {
                listOf(CalibrationBridge.TERRAIN, CalibrationBridge.BUILDINGS, CalibrationBridge.BALANCED)
            }
        val bridge = CalibrationBridge(scene, setup.config, setup.terms, primary = primary, models = models)
        val samples = bridge.samples(usable)
        currentCoroutineContext().ensureActive()
        val report = bridge.compare(samples)
        currentCoroutineContext().ensureActive()
        val scores = report.comparison.models.map { ModelScore(it.name, it.pooledRssi) }
        val improved = report.improvementClaimed
        val shown = if (improved) CalibrationBridge.HYBRID else primary
        val heldOut =
            report.comparison
                .model(shown)
                .predictions
                .mapNotNull { p -> p.prediction.rssiDbm?.let { p.sampleId to it } }
                .toMap()
        return if (improved) {
            Fit(bridge.fit(samples, nowMs), report, scores, null, heldOut)
        } else {
            val reason = "calibration not better than physics under spatial-block CV (${report.primary.outcome})"
            Fit(null, report, scores, reason, heldOut)
        }
    }

    private fun residuals(
        scene: Scene,
        setup: SessionSetup,
        fit: Fit,
        observations: List<Observation>,
    ): List<ObservationResidual> {
        val predictor = PointPredictor(scene, setup.config, fit.calibration)
        return observations.mapNotNull { o ->
            val rssi = o.measuredRssiDbm ?: return@mapNotNull null
            if (o.scope != SampleScope.DIRECT_LINK) return@mapNotNull null
            val h = o.receiverHeightAglM ?: setup.config.receiver.heightAglM
            val p = predictor.predict(o.position, h) ?: return@mapNotNull null
            ObservationResidual(o.id, o.position, rssi, p.link.medianRssiDbm, fit.heldOut[o.id])
        }
    }

    /**
     * FAST by default: terrain delta-Bullington plus the P.2108 clutter statistic, which on the Jakarta sessions scored
     * as well as any calibrated model with buildings traced (`SceneComparisonTest`). BALANCED traces buildings and
     * first-order reflections. Finest cells: 100 m (FAST, two refinement levels, a 400 m coarse pass) and 50 m
     * (BALANCED, the top of its range, three levels); refined at the sensitivity edge and at strong gradients.
     */
    val DEFAULT_MODE = SimulationMode.FAST
    private const val FAST_CELL_M = 100.0
    private const val BALANCED_CELL_M = 50.0
    private const val MAX_CELLS = 40_000

    private fun cellM(mode: SimulationMode) = if (mode == SimulationMode.FAST) FAST_CELL_M else BALANCED_CELL_M

    private fun levels(mode: SimulationMode) = if (mode == SimulationMode.FAST) 2 else 3

    /** The bridge variant whose physics equals the displayed mode's, so the calibration applies to what is drawn. */
    fun primaryModel(mode: SimulationMode): String =
        if (mode == SimulationMode.FAST) CalibrationBridge.TERRAIN else CalibrationBridge.BALANCED
}
