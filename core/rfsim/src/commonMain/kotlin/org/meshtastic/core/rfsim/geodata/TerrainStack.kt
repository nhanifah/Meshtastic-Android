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
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.SceneWarning
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.VerticalDatum
import kotlin.concurrent.Volatile

/**
 * Terrain by priority: [primary] (Copernicus GLO-30) where it has data, else [fallback] (SRTM GL1). At least one must
 * be present; with neither, the scene assembler uses an explicit flat assumption instead of building a stack.
 *
 * The datums differ (GLO-30 is EGM2008, SRTM is EGM96; the two geoids differ by up to a few meters). No geoid
 * conversion is applied here; [warnings] says so whenever fallback samples were mixed in. Sample counters are
 * approximate under concurrent use — they only drive warnings.
 */
class TerrainStack(val primary: TerrainModel?, val fallback: TerrainModel?) : TerrainModel {
    init {
        require(primary != null || fallback != null) { "TerrainStack needs at least one layer" }
    }

    override val datum: VerticalDatum = primary?.datum ?: fallback?.datum ?: VerticalDatum.UNKNOWN

    override val info: DatasetInfo = checkNotNull(primary?.info ?: fallback?.info)

    /** All layers present, for provenance. */
    val layers: List<DatasetInfo> = listOfNotNull(primary?.info, fallback?.info)

    @Volatile
    var primarySamples: Long = 0
        private set

    @Volatile
    var fallbackSamples: Long = 0
        private set

    @Volatile
    var missingSamples: Long = 0
        private set

    override fun elevationM(p: LatLon): Double? {
        val a = primary?.elevationM(p)
        val b = if (a == null) fallback?.elevationM(p) else null
        when {
            a != null -> primarySamples++
            b != null -> fallbackSamples++
            else -> missingSamples++
        }
        return a ?: b
    }

    /** Degraded-mode warnings for what sampling has hit so far. */
    fun warnings(): List<SceneWarning> = buildList {
        if (primary == null) {
            add(SceneWarning(GeoWarnings.TERRAIN_FALLBACK_SRTM, "Primary DEM unavailable; using ${info.name}"))
        } else if (fallbackSamples > 0) {
            add(
                SceneWarning(
                    GeoWarnings.TERRAIN_PARTIAL_FALLBACK_SRTM,
                    "$fallbackSamples samples outside ${primary.info.name} used ${fallback?.info?.name}",
                ),
            )
        }
        if (primary != null && fallback != null && fallbackSamples > 0 && primary.datum != fallback.datum) {
            add(
                SceneWarning(
                    GeoWarnings.TERRAIN_MIXED_DATUM,
                    "Mixed vertical datums ${primary.datum}/${fallback.datum} without geoid conversion (meters)",
                ),
            )
        }
        if (missingSamples > 0) {
            add(SceneWarning(GeoWarnings.TERRAIN_GAPS, "$missingSamples terrain samples had no data in any DEM"))
        }
    }
}
