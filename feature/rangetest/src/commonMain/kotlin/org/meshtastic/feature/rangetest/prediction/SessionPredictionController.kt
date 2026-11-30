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
package org.meshtastic.feature.rangetest.prediction

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.ObservationResidual
import org.meshtastic.core.rfsim.engine.SessionPrediction
import org.meshtastic.core.rfsim.engine.SessionPredictionEvent
import org.meshtastic.core.rfsim.engine.SessionPredictionResult
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.ui.util.RangeTestLatLng
import org.meshtastic.feature.rangetest.analysis.ChartPoint
import org.meshtastic.feature.rangetest.analysis.loadSessionSource
import org.meshtastic.feature.rangetest.importer.RangeTestImportRepository
import kotlin.math.abs

/**
 * Runs one session's prediction on demand ([start]) and keeps the layer, map image and point inspection in [state].
 * Nothing runs, and no terrain is downloaded, until the user starts it. Cancelling [scope] cancels the run.
 */
@Suppress("TooManyFunctions")
class SessionPredictionController(
    private val sessionId: Long,
    private val scope: CoroutineScope,
    private val dao: RangeTestDao,
    private val repository: RangeTestImportRepository,
    private val terrain: PredictionTerrain,
    private val dispatchers: CoroutineDispatchers,
    private val now: () -> Long,
) {
    private val stateFlow = MutableStateFlow(PredictionUiState())
    val state: StateFlow<PredictionUiState> = stateFlow.asStateFlow()

    private var result: SessionPredictionResult? = null
    private var runJob: Job? = null
    private var inspectJob: Job? = null
    private var runCounter = 0L

    fun start() {
        if (stateFlow.value.status.running) return
        runJob?.cancel()
        runJob = scope.launch { run() }
    }

    fun cancel() {
        runJob?.cancel()
        if (stateFlow.value.status.running) stateFlow.update { it.copy(status = PredictionStatus.Idle) }
    }

    fun setLayer(layer: PredictionLayer) {
        stateFlow.update { it.copy(layer = layer) }
        scope.launch { refreshMap() }
    }

    fun clearInspection() {
        inspectJob?.cancel()
        stateFlow.update {
            it.copy(inspection = null, inspectionUnavailable = false, map = it.map.copy(inspected = null))
        }
    }

    /** Predicts at [at] with the displayed model (the same physics and calibration as the raster). */
    fun inspect(at: RangeTestLatLng) {
        val r = result ?: return
        inspectJob?.cancel()
        inspectJob = scope.launch {
            val inspection =
                withContext(dispatchers.default) {
                    val p = LatLon(at.latitude, at.longitude)
                    r.predictor.predict(p)?.let { PredictionInspection.of(at, it, r.predictor.inspect(p)) }
                }
            stateFlow.update {
                it.copy(
                    inspection = inspection,
                    inspectionUnavailable = inspection == null,
                    map = it.map.copy(inspected = at),
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private suspend fun run() {
        try {
            stateFlow.update { it.copy(status = PredictionStatus.Terrain(0, 0), summary = null, inspection = null) }
            val entity = dao.getSession(sessionId) ?: return fail(PredictionFailure.NO_SOURCE)
            val source =
                loadSessionSource(entity, dao, repository, dispatchers.default)
                    ?: return fail(PredictionFailure.NO_SOURCE)
            val setup =
                withContext(dispatchers.default) { SessionPrediction.setup(source.measurements, source.metadata) }
                    ?: return fail(PredictionFailure.NO_TRANSMITTER)
            val tx = setup.config.transmitter.position
            val load =
                terrain.load(tx, setup.config.radiusM) { done, total ->
                    stateFlow.update { it.copy(status = PredictionStatus.Terrain(done, total)) }
                }
            val loaded =
                when (load) {
                    is TerrainLoad.Loaded -> load

                    is TerrainLoad.Failed -> {
                        Logger.withTag(TAG).w { "terrain unavailable: ${load.reason}" }
                        return fail(PredictionFailure.TERRAIN_UNAVAILABLE)
                    }
                }
            val scene =
                withContext(dispatchers.default) { SessionPrediction.scene(tx, loaded.model, loaded.info).scene }
            SessionPrediction.run(
                scene,
                source.measurements,
                source.metadata,
                dispatchers.default,
                now(),
            )
                .collect { e ->
                    when (e) {
                        SessionPredictionEvent.Calibrating ->
                            stateFlow.update { it.copy(status = PredictionStatus.Calibrating) }

                        is SessionPredictionEvent.Coverage -> {
                            val f = if (e.planned > 0) e.completed.toFloat() / e.planned else 0f
                            stateFlow.update { it.copy(status = PredictionStatus.Coverage(f)) }
                        }

                        is SessionPredictionEvent.Failed ->
                            fail(
                                if (e.reason == SessionPrediction.NO_TRANSMITTER_POSITION) {
                                    PredictionFailure.NO_TRANSMITTER
                                } else {
                                    PredictionFailure.OUTSIDE_TERRAIN
                                },
                            )

                        is SessionPredictionEvent.Done -> {
                            result = e.result
                            runCounter++
                            val summary = withContext(dispatchers.default) { summary(e.result, loaded) }
                            stateFlow.update { it.copy(status = PredictionStatus.Ready, summary = summary) }
                            refreshMap()
                        }
                    }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.withTag(TAG).e(e) { "prediction failed" }
            fail(PredictionFailure.ERROR)
        }
    }

    private fun fail(failure: PredictionFailure) {
        stateFlow.update { it.copy(status = PredictionStatus.Failed(failure)) }
    }

    private suspend fun refreshMap() {
        val r = result ?: return
        val layer = stateFlow.value.layer
        val version = runCounter * LAYER_SALT + layer.ordinal
        val map =
            withContext(dispatchers.default) {
                PredictionMapLayer(
                    heat = PredictionRender.heat(r, layer, version),
                    points =
                    if (layer == PredictionLayer.RESIDUAL) {
                        PredictionRender.residualPoints(r.residuals)
                    } else {
                        emptyList()
                    },
                )
            }
        stateFlow.update { it.copy(map = map.copy(inspected = it.map.inspected)) }
    }

    private fun summary(r: SessionPredictionResult, terrain: TerrainLoad.Loaded): PredictionSummary {
        val held = r.residuals.mapNotNull { res -> res.heldOutRssiDbm?.let { res.measuredRssiDbm - it } }
        return PredictionSummary(
            calibrationApplied = r.calibrationApplied,
            calibrationSkipReason = r.calibrationSkipReason,
            verdict = r.verdict,
            // FSPL last: it is the reference every other model has to beat.
            scores = r.scores.sortedBy { it.model == CalibrationBridge.FSPL },
            inSample = stats(r.residuals.map(ObservationResidual::residualDb)),
            heldOut = stats(held),
            chart = r.residuals.map { ChartPoint(it.measuredRssiDbm, it.predictedRssiDbm) },
            assumptions = r.setup.assumptions,
            inferred = r.setup.inferred,
            warnings = r.warnings,
            radiusM = r.setup.config.radiusM,
            cellSizeM = r.setup.config.effectiveCellSizeM,
            terrainTiles = terrain.tiles,
            terrainDownloaded = terrain.downloaded,
            budgetExhausted = r.coverage.stats.budgetExhausted,
        )
    }

    private fun stats(residuals: List<Double>): ResidualStats? = if (residuals.isEmpty()) {
        null
    } else {
        ResidualStats(residuals.size, residuals.sumOf { abs(it) } / residuals.size, residuals.average())
    }

    private companion object {
        const val TAG = "RangeTestPrediction"
        const val LAYER_SALT = 64L
    }
}
