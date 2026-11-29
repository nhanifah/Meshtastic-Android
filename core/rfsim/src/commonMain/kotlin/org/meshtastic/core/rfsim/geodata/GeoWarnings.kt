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

/** [org.meshtastic.core.rfsim.model.SceneWarning] codes raised by this package. */
object GeoWarnings {
    const val BUILDINGS_UNAVAILABLE = "BUILDINGS_UNAVAILABLE"
    const val BUILDINGS_OSM_UNAVAILABLE = "BUILDINGS_OSM_UNAVAILABLE"
    const val BUILDINGS_ML_UNAVAILABLE = "BUILDINGS_ML_UNAVAILABLE"
    const val VEGETATION_UNAVAILABLE = "VEGETATION_UNAVAILABLE"
    const val TERRAIN_PRIMARY_FAILED = "TERRAIN_PRIMARY_FAILED"
    const val TERRAIN_FALLBACK_SRTM = "TERRAIN_FALLBACK_SRTM"
    const val TERRAIN_PARTIAL_FALLBACK_SRTM = "TERRAIN_PARTIAL_FALLBACK_SRTM"
    const val TERRAIN_UNAVAILABLE_FLAT_ASSUMPTION = "TERRAIN_UNAVAILABLE_FLAT_ASSUMPTION"
    const val TERRAIN_MIXED_DATUM = "TERRAIN_MIXED_DATUM"
    const val TERRAIN_GAPS = "TERRAIN_GAPS"
    const val HEIGHT_DATUM_UNCONVERTED = "HEIGHT_DATUM_UNCONVERTED"
    const val OSM_GEOMETRY_INCOMPLETE = "OSM_GEOMETRY_INCOMPLETE"
    const val VEGETATION_HOLES_DROPPED = "VEGETATION_HOLES_DROPPED"

    /** The DEM is a surface model: ground under buildings/canopy was estimated ([BareEarthTerrain]); not degrading. */
    const val TERRAIN_DSM_GROUND_ESTIMATED = "TERRAIN_DSM_GROUND_ESTIMATED"

    /** Codes that mean a dataset was missing, failed or replaced: the scene is flagged degraded. */
    val DEGRADING: Set<String> =
        setOf(
            BUILDINGS_UNAVAILABLE,
            BUILDINGS_OSM_UNAVAILABLE,
            BUILDINGS_ML_UNAVAILABLE,
            VEGETATION_UNAVAILABLE,
            TERRAIN_PRIMARY_FAILED,
            TERRAIN_FALLBACK_SRTM,
            TERRAIN_PARTIAL_FALLBACK_SRTM,
            TERRAIN_UNAVAILABLE_FLAT_ASSUMPTION,
            TERRAIN_GAPS,
        )
}
