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
import kotlinx.serialization.json.Json
import org.meshtastic.core.rfsim.geodata.SceneSnapshot
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.Scene

/**
 * Everything needed to reproduce a run: the full [config] (including the seed), the scene's datasets, the geodata
 * [sceneSnapshot] (building/vegetation set hashes) when the scene was assembled by the geodata package, the calibration
 * model version and the engine version. Two runs with equal snapshots on the same platform give identical rasters.
 */
@Serializable
data class SimulationSnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val config: SimulationConfig,
    val datasets: List<DatasetInfo>,
    val sceneSnapshot: SceneSnapshot? = null,
    val calibrationVersion: Int? = null,
    val calibrationTrainedAtMs: Long? = null,
    val engineVersion: String = Engine.VERSION,
) {
    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val SCHEMA_VERSION = 1

        /** Special floats are allowed: k = ∞ is the documented flat-earth setting. */
        private val JSON = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            allowSpecialFloatingPointValues = true
        }

        fun fromJson(text: String): SimulationSnapshot = JSON.decodeFromString(serializer(), text).also {
            require(it.schemaVersion <= SCHEMA_VERSION) {
                "snapshot schema ${it.schemaVersion} is newer than this code"
            }
        }

        fun of(
            config: SimulationConfig,
            scene: Scene,
            sceneSnapshot: SceneSnapshot? = null,
            calibration: EngineCalibration? = null,
        ) = SimulationSnapshot(
            config = config,
            datasets = scene.datasets.sortedWith(compareBy({ it.name }, { it.version })),
            sceneSnapshot = sceneSnapshot,
            calibrationVersion = calibration?.model?.version,
            calibrationTrainedAtMs = calibration?.model?.provenance?.trainedAtMs,
        )
    }
}
