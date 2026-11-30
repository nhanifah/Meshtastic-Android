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
import kotlinx.serialization.json.Json

/** Which data a model was trained on. Contains ids and counts only — no positions. */
@Serializable
data class TrainingProvenance(
    val sessionIds: List<String>,
    val sampleCount: Int,
    val rssiSampleCount: Int,
    val labelCount: Int,
    val foldScheme: String?,
    val firstTimestampMs: Long?,
    val lastTimestampMs: Long?,
    val trainedAtMs: Long,
) {
    companion object {
        fun of(samples: List<CalibrationSample>, foldScheme: String?, trainedAtMs: Long) = TrainingProvenance(
            sessionIds = samples.map { it.sessionId }.distinct().sorted(),
            sampleCount = samples.size,
            rssiSampleCount = RssiCalibrator.rssiSamples(samples).size,
            labelCount = samples.count { it.received != null },
            foldScheme = foldScheme,
            firstTimestampMs = samples.minOfOrNull { it.timestampMs },
            lastTimestampMs = samples.maxOfOrNull { it.timestampMs },
            trainedAtMs = trainedAtMs,
        )
    }
}

/**
 * A versioned, serializable calibration. The kriging residual field is not stored (it would embed measurement
 * positions); only its variogram is, so a consumer can re-krige from data it is allowed to hold.
 */
@Serializable
data class CalibrationModel(
    val version: Int = CURRENT_VERSION,
    val provenance: TrainingProvenance,
    val parameters: List<CalibratedParameter>,
    val shadowSigmaDb: Double,
    val directReception: SigmoidReception? = null,
    val networkReception: SigmoidReception? = null,
    val directLogistic: LogisticReception? = null,
    val networkLogistic: LogisticReception? = null,
    val variogram: VariogramModel? = null,
    val notes: List<String> = emptyList(),
) {
    fun correctionDb(sample: CalibrationSample): Double = parameters.sumOf { it.correctionDb(sample) }

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val CURRENT_VERSION = 1

        private val JSON = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            allowSpecialFloatingPointValues = true
        }

        /** Decodes a model; refuses versions newer than this code understands. */
        fun fromJson(json: String): CalibrationModel = JSON.decodeFromString(serializer(), json).also {
            require(it.version <= CURRENT_VERSION) {
                "Calibration model v${it.version} is newer than v$CURRENT_VERSION"
            }
        }
    }
}
