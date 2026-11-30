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
import org.meshtastic.core.rfsim.geo.LatLon

/**
 * What a sample says about the radio channel. [DIRECT_LINK] samples were heard straight from the transmitter (hops = 0)
 * and are the only ones whose RSSI says anything about the path loss of that link. [NETWORK] samples went through the
 * mesh (relayed, or hop count unknown) and are only usable for network-level delivery models.
 */
@Serializable
enum class SampleScope {
    DIRECT_LINK,
    NETWORK,
}

/**
 * One observation handed to the calibration, decoupled from the physics: the engine has already computed the physics
 * prediction for this exact tx/rx geometry and passes it in as plain numbers.
 *
 * @property measuredRssiDbm RSSI reported by the receiving radio, null for MISSED / unknown.
 * @property received true = RECEIVED, false = MISSED, null = not a reception label (e.g. TRACK fixes). TRACK rows are
 *   never labels.
 * @property physicsRssiDbm predicted received power for this geometry (dBm).
 * @property physicsSinrDb predicted SINR (dB) or null when the physics did not compute one.
 * @property features named physics terms (see [FeatureKeys]). Position is deliberately NOT a feature: [position] is
 *   used only to group samples spatially (CV blocks, kriging), never as a regression input.
 * @property weight QC weight in 0..1 from ingestion.
 */
@Serializable
data class CalibrationSample(
    val id: String,
    val sessionId: String,
    val routeId: String? = null,
    val txId: String? = null,
    val position: LatLon,
    val timestampMs: Long,
    val measuredRssiDbm: Double?,
    val received: Boolean?,
    val scope: SampleScope,
    val physicsRssiDbm: Double,
    val physicsSinrDb: Double? = null,
    val features: Map<String, Double> = emptyMap(),
    val weight: Double = 1.0,
)

/** Documented feature names. Anything else in [CalibrationSample.features] is allowed but must be named explicitly. */
object FeatureKeys {
    /** Pseudo-feature resolved from [CalibrationSample.physicsRssiDbm] (dBm). */
    const val PHYSICS_RSSI_DBM = "physicsRssiDbm"

    /** Pseudo-feature resolved from [CalibrationSample.physicsSinrDb] (dB). */
    const val PHYSICS_SINR_DB = "physicsSinrDb"

    /** Predicted link margin over receiver sensitivity (dB). */
    const val MARGIN_DB = "marginDb"

    /** Geodesic tx–rx distance (m). */
    const val DISTANCE_M = "distanceM"

    /** log10 of the tx–rx distance in km. */
    const val LOG10_DISTANCE_KM = "log10DistanceKm"

    /** Minimum first-Fresnel-zone clearance ratio along the path (h / r1, dimensionless). */
    const val FRESNEL_CLEARANCE = "fresnelClearance"

    /** Number of building walls / prisms crossed by the direct ray. */
    const val OBSTRUCTION_COUNT = "obstructionCount"

    /** Building penetration loss the physics applied (dB, positive). */
    const val BUILDING_LOSS_DB = "buildingLossDb"

    /** Diffraction loss the physics applied (dB, positive). */
    const val DIFFRACTION_LOSS_DB = "diffractionLossDb"

    /** Vegetation loss the physics applied (dB, positive). */
    const val VEGETATION_LOSS_DB = "vegetationLossDb"

    /** Length of the path inside clutter (km). */
    const val CLUTTER_PATH_KM = "clutterPathKm"

    /** 1 when a usable specular reflection path exists, else 0. */
    const val REFLECTION_AVAILABLE = "reflectionAvailable"

    /** Horizontal GPS uncertainty of the receiver fix (m). */
    const val GPS_UNCERTAINTY_M = "gpsUncertaintyM"

    /** Receiver ground speed (m/s). */
    const val SPEED_MPS = "speedMps"

    /** Channel utilization reported by the node (%). */
    const val CHANNEL_UTILIZATION_PCT = "channelUtilizationPct"

    /** Receiver sensitivity for the preset (dBm); needed only by the censored term. */
    const val SENSITIVITY_DBM = "sensitivityDbm"

    /** Prefix for one-hot preset indicators, e.g. `preset:LONG_FAST` = 1.0. */
    const val PRESET_PREFIX = "preset:"

    /** Names refused as regression inputs: position must never be a feature. */
    val FORBIDDEN: Set<String> = setOf("lat", "lon", "latitude", "longitude", "lng", "x", "y", "east", "north")

    /**
     * Resolves [name] for [sample]: the two physics pseudo-features come from fields, everything else from the map. A
     * missing one-hot preset indicator is 0 (the sample is on another preset), not unknown.
     */
    fun value(sample: CalibrationSample, name: String): Double? = when {
        name == PHYSICS_RSSI_DBM -> sample.physicsRssiDbm
        name == PHYSICS_SINR_DB -> sample.physicsSinrDb
        name.startsWith(PRESET_PREFIX) -> sample.features[name] ?: 0.0
        else -> sample.features[name]
    }?.takeIf { it.isFinite() }

    /** Throws when a caller tries to use position as a regression feature. */
    fun requireAllowed(names: Collection<String>) {
        val bad = names.filter { it.lowercase() in FORBIDDEN }
        require(bad.isEmpty()) { "Position must not be a regression feature: $bad" }
    }
}

/** Measured RSSI or NaN; only read after filtering on a non-null value. */
internal val CalibrationSample.measured: Double
    get() = measuredRssiDbm ?: Double.NaN

/** Physics SINR or NaN; only read after filtering on a non-null value. */
internal val CalibrationSample.sinr: Double
    get() = physicsSinrDb ?: Double.NaN
