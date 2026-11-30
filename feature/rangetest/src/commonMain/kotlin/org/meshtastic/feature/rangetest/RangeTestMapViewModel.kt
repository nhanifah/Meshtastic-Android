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
package org.meshtastic.feature.rangetest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.koin.core.annotation.InjectedParam
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.CommonUri
import org.meshtastic.core.common.util.LocaleUnitsProvider
import org.meshtastic.core.common.util.MeasurementSystem
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.database.entity.RangeTestSessionEntity
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.repository.FileService
import org.meshtastic.core.ui.util.RangeTestLatLng
import org.meshtastic.core.ui.util.RangeTestMapData
import org.meshtastic.core.ui.util.RangeTestMapPin
import org.meshtastic.core.ui.util.RangeTestPointClass
import org.meshtastic.core.ui.viewmodel.safeLaunch
import org.meshtastic.core.ui.viewmodel.stateInWhileSubscribed
import org.meshtastic.feature.rangetest.importer.RangeTestImportRepository
import org.meshtastic.feature.rangetest.prediction.PredictionLayer
import org.meshtastic.feature.rangetest.prediction.PredictionOsm
import org.meshtastic.feature.rangetest.prediction.PredictionTerrain
import org.meshtastic.feature.rangetest.prediction.PredictionUiState
import org.meshtastic.feature.rangetest.prediction.SessionPredictionController

/** User-adjustable map presentation. */
data class RangeTestMapSettings(
    val metric: RangeTestMetric = RangeTestMetric.SNR,
    val includeRelayed: Boolean = false,
    val showRoute: Boolean = true,
    val view: RangeTestMapView = RangeTestMapView.HEATMAP,
    /** Point classes the user switched off in the points view. */
    val hiddenClasses: Set<RangeTestPointClass> = emptySet(),
)

data class RangeTestMapUiState(
    val session: RangeTestSessionEntity? = null,
    val settings: RangeTestMapSettings = RangeTestMapSettings(),
    val mapData: RangeTestMapData = RangeTestMapData(),
    val summary: RangeTestSummary = RangeTestSummary(),
    val pointCounts: Map<RangeTestPointClass, Int> = emptyMap(),
    val live: RangeTestRecorderState? = null,
    val prediction: PredictionUiState = PredictionUiState(),
    val loading: Boolean = true,
)

enum class RangeTestExportResult {
    SUCCESS,
    FAILURE,
}

/** The heatmap and summary of one session, recomputed only when samples or settings change. */
private data class RangeTestRendered(
    val session: RangeTestSessionEntity?,
    val settings: RangeTestMapSettings,
    val mapData: RangeTestMapData,
    val summary: RangeTestSummary,
    val pointCounts: Map<RangeTestPointClass, Int>,
)

// One small action per map control (view, metric, route, prediction, inspection): splitting them would scatter it.
@Suppress("TooManyFunctions", "LongParameterList")
@KoinViewModel
class RangeTestMapViewModel(
    @InjectedParam private val sessionId: Long,
    private val rangeTestDao: RangeTestDao,
    private val fileService: FileService,
    private val importRepository: RangeTestImportRepository,
    recorder: RangeTestRecorder,
    localeUnitsProvider: LocaleUnitsProvider,
    dispatchers: CoroutineDispatchers,
    predictionTerrain: PredictionTerrain,
    predictionOsm: PredictionOsm,
) : ViewModel() {

    private val prediction =
        SessionPredictionController(
            sessionId = sessionId,
            scope = viewModelScope,
            dao = rangeTestDao,
            repository = importRepository,
            terrain = predictionTerrain,
            osm = predictionOsm,
            dispatchers = dispatchers,
            now = { nowMillis },
        )

    private val settings = MutableStateFlow(RangeTestMapSettings())
    private val exportEvents = MutableSharedFlow<RangeTestExportResult>(extraBufferCapacity = 1)
    val exportResults: SharedFlow<RangeTestExportResult> = exportEvents.asSharedFlow()

    val units: StateFlow<MeasurementSystem> = localeUnitsProvider.measurementSystem

    private val live = recorder.state.map { state -> state.takeIf { it.sessionId == sessionId } }

    private val rendered =
        combine(rangeTestDao.getSessionFlow(sessionId), rangeTestDao.getSamples(sessionId), settings) {
                session,
                samples,
                settings,
            ->
            val targetLat = session?.targetLatitude
            val targetLon = session?.targetLongitude
            val sender =
                if (session != null && targetLat != null && targetLon != null) {
                    RangeTestMapPin(targetLat, targetLon, session.targetName)
                } else {
                    null
                }
            val version = (samples.lastOrNull()?.id ?: 0L) * VERSION_SALT + samples.size + settings.hashCode()
            RangeTestRendered(
                session = session,
                settings = settings,
                mapData =
                when (settings.view) {
                    RangeTestMapView.POINTS -> RangeTestPoints.mapData(samples, sender, settings)

                    // The layer itself comes from the prediction state; only the route and the sender are drawn
                    // here.
                    RangeTestMapView.PREDICTION ->
                        RangeTestPoints.mapData(samples, sender, settings).copy(points = emptyList())

                    RangeTestMapView.HEATMAP ->
                        RangeTestGrid.mapData(
                            samples = samples,
                            sender = sender,
                            receiver = null,
                            metric = settings.metric,
                            includeRelayed = settings.includeRelayed,
                            showRoute = settings.showRoute,
                            version = version,
                        )
                },
                summary = RangeTestGrid.summary(samples),
                pointCounts = RangeTestPoints.counts(samples),
            )
        }
            .flowOn(dispatchers.default)

    val uiState: StateFlow<RangeTestMapUiState> =
        combine(rendered, live, prediction.state) { r, live, p ->
            // The receiver and inspected pins' labels are filled in by the screen, which owns the localized text.
            val receiver = live?.fix?.let { RangeTestMapPin(it.latitude, it.longitude, label = "") }
            val base = r.mapData.copy(receiver = receiver)
            val mapData =
                if (r.settings.view == RangeTestMapView.PREDICTION) {
                    base.copy(
                        heat = p.map.heat,
                        points = p.map.points,
                        inspected = p.map.inspected?.let { RangeTestMapPin(it.latitude, it.longitude, label = "") },
                    )
                } else {
                    base
                }
            RangeTestMapUiState(
                session = r.session,
                settings = r.settings,
                mapData = mapData,
                summary = r.summary,
                pointCounts = r.pointCounts,
                live = live,
                prediction = p,
                loading = false,
            )
        }
            .stateInWhileSubscribed(initialValue = RangeTestMapUiState())

    fun setMetric(metric: RangeTestMetric) = settings.update { it.copy(metric = metric) }

    fun setIncludeRelayed(include: Boolean) = settings.update { it.copy(includeRelayed = include) }

    fun setShowRoute(show: Boolean) = settings.update { it.copy(showRoute = show) }

    fun setView(view: RangeTestMapView) = settings.update { it.copy(view = view) }

    /** Starts the session's prediction; it may download terrain tiles for the area (never measurements). */
    fun startPrediction() = prediction.start()

    fun cancelPrediction() = prediction.cancel()

    fun setPredictionLayer(layer: PredictionLayer) = prediction.setLayer(layer)

    /** Switching OSM on is the user's consent to one Overpass request with a box around the transmitter. */
    fun setPredictionUseOsm(use: Boolean) = prediction.setUseOsm(use)

    fun setPredictionParametricBuildings(on: Boolean) = prediction.setParametricBuildings(on)

    /** Map taps inspect the prediction at that point, in the prediction view only. */
    fun onMapTap(at: RangeTestLatLng) {
        if (settings.value.view == RangeTestMapView.PREDICTION) prediction.inspect(at)
    }

    fun clearInspection() = prediction.clearInspection()

    fun togglePointClass(pointClass: RangeTestPointClass) = settings.update {
        val hidden = it.hiddenClasses
        it.copy(hiddenClasses = if (pointClass in hidden) hidden - pointClass else hidden + pointClass)
    }

    fun exportCsv(uri: CommonUri) {
        safeLaunch(tag = "rangeTestExportCsv") {
            val samples = rangeTestDao.getSamplesSnapshot(sessionId)
            // Untimed imports (KML) hold a recording-order key in time_millis: never export it as a time.
            val timed =
                rangeTestDao.getSession(sessionId)?.importId?.let { importRepository.record(it)?.timestampsAvailable }
                    ?: true
            report(fileService.write(uri) { sink -> RangeTestExport.writeCsv(sink, samples, timed) })
        }
    }

    fun exportKml(uri: CommonUri) {
        safeLaunch(tag = "rangeTestExportKml") {
            val session = rangeTestDao.getSessionFlow(sessionId).first() ?: return@safeLaunch report(false)
            val samples = rangeTestDao.getSamplesSnapshot(sessionId)
            val metric = settings.value.metric
            report(fileService.write(uri) { sink -> RangeTestExport.writeKml(sink, session, samples, metric) })
        }
    }

    private companion object {
        const val VERSION_SALT = 1_000_003L
    }

    private fun report(ok: Boolean) {
        exportEvents.tryEmit(if (ok) RangeTestExportResult.SUCCESS else RangeTestExportResult.FAILURE)
    }
}
