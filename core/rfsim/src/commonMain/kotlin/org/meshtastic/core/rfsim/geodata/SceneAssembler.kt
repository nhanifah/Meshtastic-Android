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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.model.Building
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.FlatTerrain
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.SceneWarning
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.TerrainSurfaceKind
import org.meshtastic.core.rfsim.model.VegetationArea

/** The outcome of loading one dataset, as the feature layer's fetcher reports it. */
sealed interface DatasetResult<out T> {
    data class Loaded<T>(val value: T, val info: DatasetInfo) : DatasetResult<T>

    data class Failed(val dataset: String, val reason: String) : DatasetResult<Nothing>

    /** Not asked for (e.g. ML footprints switched off): no warning. */
    data object NotRequested : DatasetResult<Nothing>
}

/**
 * Inputs for one scene. [osm] supplies both buildings and vegetation; [mlFootprints] are already converted to buildings
 * ([MsFootprintParser.toBuildings]). [parameters] are recorded verbatim in the snapshot.
 */
data class SceneInputs(
    val origin: LatLon,
    val terrainPrimary: DatasetResult<TerrainModel>,
    val terrainFallback: DatasetResult<TerrainModel> = DatasetResult.NotRequested,
    val osm: DatasetResult<OverpassResult>,
    val mlFootprints: DatasetResult<List<Building>> = DatasetResult.NotRequested,
    val parameters: Map<String, String> = emptyMap(),
)

/** A scene plus what went wrong building it and the snapshot that reproduces it. */
class AssembledScene(
    val scene: Scene,
    val degraded: Boolean,
    val warnings: List<SceneWarning>,
    val snapshot: SceneSnapshot,
    val conflation: ConflationResult?,
)

/**
 * Combines terrain, building sources and vegetation into a base [Scene]. Missing or failed datasets never stop the
 * assembly and are never papered over: buildings are only ever the ones a dataset supplied (none are synthesized), a
 * missing DEM becomes an explicit flat assumption at [flatAssumptionHeightM], and every substitution is a
 * [SceneWarning]; any warning in [GeoWarnings.DEGRADING] marks the scene degraded.
 */
class SceneAssembler(
    private val conflation: BuildingConflation = BuildingConflation(),
    private val flatAssumptionHeightM: Double = 0.0,
    /** Bare-earth estimation for surface-model terrain ([BareEarthTerrain]); null switches it off. */
    private val bareEarth: BareEarthConfig? = BareEarthConfig(),
) {
    fun assemble(inputs: SceneInputs): AssembledScene {
        val warnings = mutableListOf<SceneWarning>()
        val datasets = mutableListOf<DatasetInfo>()
        val raw = terrain(inputs, warnings)
        val osm = (inputs.osm as? DatasetResult.Loaded)?.value
        osm?.let { datasets += it.dataset }
        (inputs.mlFootprints as? DatasetResult.Loaded)?.let { datasets += it.info }
        val (buildings, conflated) = buildings(inputs, warnings)
        val vegetation = osm?.vegetation.orEmpty()
        val terrain = bareEarth(inputs, raw, buildings, vegetation, warnings)
        if (osm == null) {
            warnings += SceneWarning(GeoWarnings.VEGETATION_UNAVAILABLE, "No OSM data: vegetation loss not modelled")
        } else {
            osmNotes(osm.stats, warnings)
        }
        val built = Scene.build(inputs.origin, terrain, buildings, vegetation, datasets, warnings)
        val stack = raw as? TerrainStack
        val all = built.warnings + stack?.warnings().orEmpty()
        val allDatasets = (built.datasets + stack?.layers.orEmpty()).distinct()
        val scene = Scene(built.frame, terrain, built.buildings, built.vegetation, allDatasets, all)
        val degraded = all.any { it.code in GeoWarnings.DEGRADING }
        val snapshot =
            SceneSnapshot.of(inputs.origin, allDatasets, buildings, vegetation, inputs.parameters, all, degraded)
        return AssembledScene(scene, degraded, all, snapshot, conflated)
    }

    /**
     * A surface-model DEM (either the loaded dataset's info or the model's own says [TerrainSurfaceKind.DSM]) under
     * footprints is replaced by its bare-earth estimate, so buildings and canopy are not counted twice.
     */
    private fun bareEarth(
        inputs: SceneInputs,
        raw: TerrainModel,
        buildings: List<Building>,
        vegetation: List<VegetationArea>,
        warnings: MutableList<SceneWarning>,
    ): TerrainModel {
        val loaded = inputs.terrainPrimary as? DatasetResult.Loaded ?: inputs.terrainFallback as? DatasetResult.Loaded
        val dsm = raw.info.surfaceKind == TerrainSurfaceKind.DSM || loaded?.info?.surfaceKind == TerrainSurfaceKind.DSM
        val cfg = bareEarth?.takeIf { dsm && raw !is FlatTerrain && buildings.isNotEmpty() }
        val est = cfg?.let { BareEarthTerrain.build(raw, LocalFrame(inputs.origin), buildings, vegetation, it) }
        est?.let { warnings += it.warning() }
        return est ?: raw
    }

    private fun terrain(inputs: SceneInputs, warnings: MutableList<SceneWarning>): TerrainModel {
        val primary = (inputs.terrainPrimary as? DatasetResult.Loaded)?.value
        val fallback = (inputs.terrainFallback as? DatasetResult.Loaded)?.value
        (inputs.terrainPrimary as? DatasetResult.Failed)?.let {
            warnings += SceneWarning(GeoWarnings.TERRAIN_PRIMARY_FAILED, "${it.dataset}: ${it.reason}")
        }
        return if (primary == null && fallback == null) {
            warnings +=
                SceneWarning(
                    GeoWarnings.TERRAIN_UNAVAILABLE_FLAT_ASSUMPTION,
                    "No DEM available: terrain assumed flat at $flatAssumptionHeightM m; diffraction by terrain absent",
                )
            FlatTerrain(flatAssumptionHeightM)
        } else {
            TerrainStack(primary, fallback)
        }
    }

    private fun buildings(
        inputs: SceneInputs,
        warnings: MutableList<SceneWarning>,
    ): Pair<List<Building>, ConflationResult?> {
        val osm = (inputs.osm as? DatasetResult.Loaded)?.value?.buildings
        val ml = (inputs.mlFootprints as? DatasetResult.Loaded)?.value
        (inputs.mlFootprints as? DatasetResult.Failed)?.let {
            warnings += SceneWarning(GeoWarnings.BUILDINGS_ML_UNAVAILABLE, "${it.dataset}: ${it.reason}")
        }
        return when {
            osm != null && ml != null -> conflation.conflate(osm, ml).let { it.buildings to it }

            osm != null -> osm to null

            ml != null -> {
                warnings += SceneWarning(GeoWarnings.BUILDINGS_OSM_UNAVAILABLE, "OSM failed: ML footprints only")
                ml to null
            }

            else -> {
                warnings +=
                    SceneWarning(GeoWarnings.BUILDINGS_UNAVAILABLE, "No building data: obstruction by buildings absent")
                emptyList<Building>() to null
            }
        }
    }

    private fun osmNotes(stats: OverpassStats, warnings: MutableList<SceneWarning>) {
        val broken = stats.incompleteWays + stats.unclosedRings
        if (broken > 0) {
            warnings +=
                SceneWarning(GeoWarnings.OSM_GEOMETRY_INCOMPLETE, "$broken OSM ways/rings had incomplete geometry")
        }
        if (stats.vegetationHolesDropped > 0) {
            warnings +=
                SceneWarning(
                    GeoWarnings.VEGETATION_HOLES_DROPPED,
                    "${stats.vegetationHolesDropped} vegetation clearings ignored (canopy over-stated there)",
                )
        }
    }
}
