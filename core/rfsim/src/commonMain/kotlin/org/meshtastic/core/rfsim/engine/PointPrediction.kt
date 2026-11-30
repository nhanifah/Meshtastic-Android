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
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.lora.BidirectionalLink
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.multipath.TracedPath
import org.meshtastic.core.rfsim.prop.DirectPathResult
import org.meshtastic.core.rfsim.prop.LosClass

/**
 * Where a prediction came from: the datasets of the scene, the parameters that are assumptions rather than
 * measurements, the engine version and the mode.
 */
@Serializable
data class PredictionProvenance(
    val datasets: List<DatasetInfo>,
    val assumptions: List<String>,
    val engineVersion: String,
    val mode: SimulationMode,
    val calibrationVersion: Int?,
)

/**
 * The full prediction at one receiver point.
 *
 * Geometry: [distanceM] (WGS84 geodesic), [bearingDeg] TX→RX, [elevationAngleDeg] of the direct ray at the TX (k-factor
 * curvature included). Gains: [txGainDbi]/[rxGainDbi] are the pattern gains of the dominant path (each path carries its
 * own). [directFamily] are the alternative direct paths (only the strongest is used), [reflections] the specular and
 * diffuse paths that add in power. [link] holds the RSSI distribution, SNR, SINR, sensitivity, margin, reception
 * probability and the uncertainty breakdown.
 */
@Suppress("LongParameterList") // a result holder: one field per output
class PointPrediction(
    val receiver: LatLon,
    val receiverHeightAglM: Double,
    val physics: PhysicsSummary,
    val link: LinkLayers,
    val direct: DirectPathResult,
    val reflections: List<TracedPath>,
    val provenance: PredictionProvenance,
    val warnings: List<String>,
) {
    val distanceM: Double
        get() = physics.distanceM

    val bearingDeg: Double
        get() = physics.bearingDeg

    val elevationAngleDeg: Double
        get() = physics.elevationAngleDeg

    val txGainDbi: Double
        get() = physics.txGainDbi

    val rxGainDbi: Double
        get() = physics.rxGainDbi

    val terrainElevationM: Double
        get() = physics.rxTerrainM

    val receiverElevationM: Double
        get() = physics.rxAntennaM

    val directFamily: List<PropagationPath>
        get() = direct.paths

    val aggregatedMeanPowerDbm: Double
        get() = link.meanRssiDbm

    val dominantMechanism: PathType?
        get() = physics.dominantType

    val obstructingBuildingCount: Int?
        get() = direct.obstructingBuildingCount

    val validReflectionCount: Int
        get() = physics.validReflections

    val fresnelClearanceRatio: Double?
        get() = direct.fresnel.minClearanceRatio

    val losClass: LosClass
        get() = direct.losClass

    val uncertaintyDb: Double
        get() = link.uncertainty.totalDb
}

/** Both directions of the link at one point (reciprocal path gain), with ACK reliability and asymmetry warnings. */
class BidirectionalPrediction(val forward: PointPrediction, val link: BidirectionalLink) {
    val asymmetric: Boolean
        get() = link.asymmetric

    val warnings: List<String>
        get() = link.warnings
}
