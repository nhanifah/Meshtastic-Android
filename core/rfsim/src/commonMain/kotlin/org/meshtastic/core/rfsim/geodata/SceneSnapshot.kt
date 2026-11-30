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
package org.meshtastic.core.rfsim.geodata

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.SceneWarning
import org.meshtastic.core.rfsim.model.VegetationArea

/**
 * Everything needed to reproduce a simulation's inputs: the datasets (name, version, licence, checksum), SHA-256 hashes
 * of the exact building and vegetation sets used, the simulation parameters, and the degraded-mode warnings. Two runs
 * whose snapshots are equal used identical geodata.
 */
@Serializable
data class SceneSnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val origin: LatLon,
    val datasets: List<DatasetInfo>,
    val buildingCount: Int,
    val buildingSetHash: String,
    val vegetationCount: Int,
    val vegetationSetHash: String,
    /** Sorted by key so the JSON is byte-stable. */
    val parameters: Map<String, String>,
    val warnings: List<SceneWarning>,
    val degraded: Boolean,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    /** True when [buildings] is exactly the set this snapshot was taken with. */
    fun matchesBuildings(buildings: List<Building>): Boolean = hashBuildings(buildings) == buildingSetHash

    companion object {
        const val SCHEMA_VERSION = 1
        private val json = Json { encodeDefaults = true }

        fun fromJson(text: String): SceneSnapshot = json.decodeFromString(serializer(), text)

        /** SHA-256 of the canonical JSON of the buildings sorted by id; independent of input order. */
        fun hashBuildings(buildings: List<Building>): String =
            json.encodeToString(ListSerializer(Building.serializer()), buildings.sortedBy { it.id }).sha256Hex()

        fun hashVegetation(areas: List<VegetationArea>): String =
            json.encodeToString(ListSerializer(VegetationArea.serializer()), areas.sortedBy { it.id }).sha256Hex()

        fun of(
            origin: LatLon,
            datasets: List<DatasetInfo>,
            buildings: List<Building>,
            vegetation: List<VegetationArea>,
            parameters: Map<String, String>,
            warnings: List<SceneWarning>,
            degraded: Boolean,
        ) = SceneSnapshot(
            origin = origin,
            datasets = datasets.sortedWith(compareBy({ it.name }, { it.version })),
            buildingCount = buildings.size,
            buildingSetHash = hashBuildings(buildings),
            vegetationCount = vegetation.size,
            vegetationSetHash = hashVegetation(vegetation),
            parameters = parameters.entries.sortedBy { it.key }.associate { it.key to it.value },
            warnings = warnings,
            degraded = degraded,
        )

        private fun String.sha256Hex() = encodeUtf8().sha256().hex()
    }
}
