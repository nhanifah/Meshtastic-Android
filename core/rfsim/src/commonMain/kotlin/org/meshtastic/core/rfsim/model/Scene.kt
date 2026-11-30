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

package org.meshtastic.core.rfsim.model

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.Bounds2
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import org.meshtastic.core.rfsim.geo.StrTree
import org.meshtastic.core.rfsim.geo.Vec2

/** Wall materials with ITU-R P.2040 parameters (defined in the propagation package). */
@Serializable
enum class WallMaterial {
    CONCRETE,
    REINFORCED_CONCRETE,
    BRICK,
    GLASS,
    METAL_COATED_GLASS,
    METAL,
    WOOD,
    PLASTERBOARD,
    UNKNOWN,
}

/** How a building's height was obtained, in the priority order of the pipeline. */
@Serializable
enum class HeightSource {
    EXPLICIT_HEIGHT,
    LEVELS,
    EXTERNAL_DATASET,
    STATISTICAL,
}

/**
 * A building as it comes from a dataset (OSM, Microsoft ML footprints...). [heightM] is above ground; the ground itself
 * comes from the terrain model, so `surface = terrain + building height`.
 */
@Serializable
data class Building(
    val id: String,
    val outer: List<LatLon>,
    val holes: List<List<LatLon>> = emptyList(),
    val heightM: Double,
    val heightSigmaM: Double,
    val heightSource: HeightSource,
    val minHeightM: Double = 0.0,
    val material: WallMaterial = WallMaterial.UNKNOWN,
    val materialSource: ValueSource = ValueSource.UNKNOWN,
    val buildingType: String? = null,
    val dataset: String,
)

/** A [Building] projected into a scene's [LocalFrame], with its ground elevation (orthometric meters). */
data class LocalBuilding(
    val source: Building,
    val ring: List<Vec2>,
    val holes: List<List<Vec2>>,
    val groundM: Double,
) {
    val bounds: Bounds2 = Bounds2.of(ring)
    val baseM: Double
        get() = groundM + source.minHeightM

    val roofM: Double
        get() = groundM + source.heightM
}

/** A vegetation area (forest, park, tree row) with canopy height; ITU-R P.833 applies inside it. */
@Serializable
data class VegetationArea(
    val id: String,
    val outer: List<LatLon>,
    val canopyHeightM: Double,
    val canopySource: ValueSource,
    val kind: String,
    val dataset: String,
)

data class LocalVegetation(val source: VegetationArea, val ring: List<Vec2>, val groundM: Double) {
    val bounds: Bounds2 = Bounds2.of(ring)
}

/** Ground elevation, orthometric meters in [datum], or null where the dataset has no data. Synchronous by design. */
interface TerrainModel {
    val datum: VerticalDatum
    val info: DatasetInfo

    fun elevationM(p: LatLon): Double?
}

/** A flat terrain; used for tests and as the explicit degraded fallback (never silently). */
class FlatTerrain(private val heightM: Double = 0.0) : TerrainModel {
    override val datum = VerticalDatum.EGM2008
    override val info = DatasetInfo("flat-assumption", "1", "n/a")

    override fun elevationM(p: LatLon) = heightM
}

/** Why a scene is less than complete; the UI shows these as a degraded-mode banner. */
@Serializable data class SceneWarning(val code: String, val message: String)

/**
 * Everything the propagation engine reads for one simulation area: terrain, buildings and vegetation in a shared
 * [LocalFrame], each behind an R-tree.
 */
class Scene(
    val frame: LocalFrame,
    val terrain: TerrainModel,
    val buildings: List<LocalBuilding>,
    val vegetation: List<LocalVegetation> = emptyList(),
    val datasets: List<DatasetInfo> = emptyList(),
    val warnings: List<SceneWarning> = emptyList(),
) {
    val buildingIndex = StrTree(buildings.map { it.bounds to it })

    /** The buildings reduced to urban-form statistics (built once, on first use); null without buildings. */
    val morphology: UrbanMorphology? by lazy { UrbanMorphology.of(buildings) }
    val vegetationIndex = StrTree(vegetation.map { it.bounds to it })

    fun groundM(p: LatLon): Double? = terrain.elevationM(p)

    companion object {
        fun build(
            origin: LatLon,
            terrain: TerrainModel,
            buildings: List<Building>,
            vegetation: List<VegetationArea> = emptyList(),
            datasets: List<DatasetInfo> = emptyList(),
            warnings: List<SceneWarning> = emptyList(),
        ): Scene {
            val frame = LocalFrame(origin)
            var skipped = 0
            val local = buildings.mapNotNull { b ->
                val ring = b.outer.map { frame.toLocal(it).xy }
                val c = b.outer.centroid()
                val ground = terrain.elevationM(c)
                if (ground == null || ring.size < 3) {
                    skipped++
                    null
                } else {
                    LocalBuilding(b, ring, b.holes.map { h -> h.map { frame.toLocal(it).xy } }, ground)
                }
            }
            val veg = vegetation.mapNotNull { v ->
                val ground = terrain.elevationM(v.outer.centroid()) ?: return@mapNotNull null
                LocalVegetation(v, v.outer.map { frame.toLocal(it).xy }, ground)
            }
            return Scene(
                frame,
                terrain,
                local,
                veg,
                datasets + terrain.info,
                warnings +
                    listOfNotNull(
                        SceneWarning("BUILDING_NO_GROUND", "$skipped buildings have no terrain under them; skipped")
                            .takeIf { skipped > 0 },
                    ),
            )
        }
    }
}

fun List<LatLon>.centroid(): LatLon = LatLon(sumOf { it.latitude } / size, sumOf { it.longitude } / size)
