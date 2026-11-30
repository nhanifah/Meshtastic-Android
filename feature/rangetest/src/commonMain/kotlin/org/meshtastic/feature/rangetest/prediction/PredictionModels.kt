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

import org.meshtastic.core.rfsim.calib.VerdictOutcome
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.ModelScore
import org.meshtastic.core.rfsim.engine.PathInspection
import org.meshtastic.core.rfsim.engine.PointPrediction
import org.meshtastic.core.rfsim.engine.SimulationMode
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.ui.util.RangeTestHeatRaster
import org.meshtastic.core.ui.util.RangeTestLatLng
import org.meshtastic.core.ui.util.RangeTestMapPoint
import org.meshtastic.feature.rangetest.analysis.ChartPoint

/** Why no prediction could be made. */
enum class PredictionFailure {
    /** The session's measurements or metadata are not available. */
    NO_SOURCE,

    /** The metadata has no transmitter position. */
    NO_TRANSMITTER,

    /** Terrain tiles could not be read or downloaded (offline, or not supported on this platform). */
    TERRAIN_UNAVAILABLE,

    /** The OSM buildings could not be downloaded (offline, or Overpass busy or timed out). */
    OSM_UNAVAILABLE,

    /** The terrain has no elevation under the transmitter. */
    OUTSIDE_TERRAIN,

    /** The engine failed. */
    ERROR,
}

sealed interface PredictionStatus {
    /** Nothing computed yet: the user starts it (it may download terrain). */
    data object Idle : PredictionStatus

    data class Terrain(val done: Int, val total: Int) : PredictionStatus

    data object Osm : PredictionStatus

    data object Assembling : PredictionStatus

    data object Calibrating : PredictionStatus

    data class Coverage(val fraction: Float) : PredictionStatus

    data object Ready : PredictionStatus

    data class Failed(val failure: PredictionFailure) : PredictionStatus

    val running: Boolean
        get() = this is Terrain || this is Osm || this is Assembling || this is Calibrating || this is Coverage
}

/** Bias and MAE of measured − predicted over [n] direct RSSI samples, dB. */
data class ResidualStats(val n: Int, val maeDb: Double, val biasDb: Double)

/**
 * What the panel says about a finished prediction. [inSample] scores the displayed model on the data it may have been
 * fitted to; only [heldOut] (spatial-block CV) is evidence of accuracy. [chart] is measured (x) against predicted (y).
 */
data class PredictionSummary(
    val calibrationApplied: Boolean,
    val calibrationSkipReason: String?,
    val verdict: VerdictOutcome?,
    val scores: List<ModelScore>,
    val inSample: ResidualStats?,
    val heldOut: ResidualStats?,
    val chart: List<ChartPoint>,
    val assumptions: List<String>,
    val inferred: List<String>,
    val warnings: List<String>,
    val radiusM: Double,
    val cellSizeM: Double,
    val terrainTiles: Int,
    val terrainDownloaded: Int,
    val budgetExhausted: Boolean,
    val mode: SimulationMode,
    /** The [CalibrationBridge] model the map shows: the calibrated hybrid, or the mode's own physics. */
    val displayedModel: String,
    val osmBuildings: Int?,
    val osmFromCache: Boolean?,
    val osmBytes: Long?,
    /** The surface-model terrain was replaced by its bare-earth estimate under the OSM footprints and canopy. */
    val bareEarth: Boolean,
    val parametricBuildings: Boolean,
)

/**
 * What the next run uses. [useOsm] is the user's consent to the Overpass request; [parametricBuildings] (it needs OSM)
 * takes each point's P.2108 clutter height and street width from the buildings' statistics instead of the environment's
 * table values. Buildings are never traced one by one in the app.
 */
data class PredictionOptions(val useOsm: Boolean = false, val parametricBuildings: Boolean = false)

/** Terrain/surface profile for the inspection chart; heights orthometric meters along [distanceM]. */
class ProfileSeries(
    val distanceM: DoubleArray,
    val terrainM: DoubleArray,
    val surfaceM: DoubleArray,
    val losM: DoubleArray,
    val fresnelLowerM: DoubleArray,
)

/** The prediction at one tapped point. */
data class PredictionInspection(
    val position: RangeTestLatLng,
    val distanceM: Double,
    val bearingDeg: Double,
    val medianRssiDbm: Double,
    val p10RssiDbm: Double,
    val p90RssiDbm: Double,
    val snrDb: Double,
    val marginDb: Double,
    val receptionProbability: Double,
    val uncertaintyDb: Double,
    val mechanism: PathType?,
    val lineOfSight: Boolean,
    val fresnelClearanceRatio: Double?,
    val calibrationCorrectionDb: Double,
    val trainingSupported: Boolean?,
    val profile: ProfileSeries?,
    val warnings: List<String>,
) {
    companion object {
        fun of(at: RangeTestLatLng, p: PointPrediction, path: PathInspection?): PredictionInspection {
            val profile = path?.let {
                ProfileSeries(
                    distanceM = it.distanceM,
                    terrainM = it.terrainM,
                    surfaceM = it.surfaceM,
                    losM = it.losM,
                    fresnelLowerM = DoubleArray(it.losM.size) { k -> it.losM[k] - it.fresnelRadiusM[k] },
                )
            }
            return PredictionInspection(
                position = at,
                distanceM = p.distanceM,
                bearingDeg = p.bearingDeg,
                medianRssiDbm = p.link.medianRssiDbm,
                p10RssiDbm = p.link.p10RssiDbm,
                p90RssiDbm = p.link.p90RssiDbm,
                snrDb = p.link.snrDb,
                marginDb = p.link.marginDb,
                receptionProbability = p.link.receptionProbability,
                uncertaintyDb = p.uncertaintyDb,
                mechanism = p.dominantMechanism,
                lineOfSight = p.physics.lineOfSight,
                fresnelClearanceRatio = p.fresnelClearanceRatio,
                calibrationCorrectionDb = p.link.calibrationCorrectionDb,
                trainingSupported = p.link.trainingSupported,
                profile = profile,
                warnings = p.warnings,
            )
        }
    }
}

/** What the map draws in the prediction view (on top of the sender pin and the route). */
data class PredictionMapLayer(
    val heat: RangeTestHeatRaster? = null,
    val points: List<RangeTestMapPoint> = emptyList(),
    val inspected: RangeTestLatLng? = null,
)

data class PredictionUiState(
    val status: PredictionStatus = PredictionStatus.Idle,
    val options: PredictionOptions = PredictionOptions(),
    val layer: PredictionLayer = PredictionLayer.MEDIAN_RSSI,
    val summary: PredictionSummary? = null,
    val inspection: PredictionInspection? = null,
    /** Tapped where the terrain has no data (or outside the raster): nothing to show. */
    val inspectionUnavailable: Boolean = false,
    val map: PredictionMapLayer = PredictionMapLayer(),
)
