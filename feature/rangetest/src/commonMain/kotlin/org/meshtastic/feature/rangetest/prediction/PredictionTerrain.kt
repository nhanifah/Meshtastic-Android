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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.geodata.DecodedTile
import org.meshtastic.core.rfsim.geodata.TileTerrain
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.TerrainSurfaceKind
import org.meshtastic.core.rfsim.model.VerticalDatum
import org.meshtastic.feature.map.terrain.GeoBounds
import org.meshtastic.feature.map.terrain.MapterhornEndpoints
import org.meshtastic.feature.map.terrain.TerrainSource
import org.meshtastic.feature.map.terrain.TerrainTileFetcher
import org.meshtastic.feature.map.terrain.TerrainTileMath
import org.meshtastic.feature.map.terrain.TerrainTileStore
import org.meshtastic.feature.map.terrain.TileIndex
import org.meshtastic.feature.map.terrain.decodeTerrariumTile
import kotlin.math.PI
import kotlin.math.cos

/** Terrain for a prediction, or why there is none. */
sealed interface TerrainLoad {
    class Loaded(val model: TerrainModel, val info: DatasetInfo, val tiles: Int, val downloaded: Int) : TerrainLoad

    /** [downloaded] tiles were fetched before the failure; [reason] is for logs, not for display. */
    class Failed(val reason: String) : TerrainLoad
}

/**
 * Mapterhorn z[ZOOM] Terrarium terrain (the map's own hillshade source, ~19 m pixels at the equator) over the area a
 * prediction needs. Tiles are read from the app-private [store] first and fetched only when missing: a fetch is a plain
 * tile request for the area (no measurement, track or position is sent), and it happens only after the user starts a
 * prediction.
 *
 * Over Jakarta Mapterhorn serves Copernicus GLO-30, a radar surface model: roofs and canopy are partly in the heights.
 * The datum is declared EGM2008 (GLO-30's). Without a buildings dataset the surface model stays as it is.
 */
class PredictionTerrain
internal constructor(
    private val store: TerrainTileStore,
    private val io: CoroutineDispatcher,
    private val fetcher: () -> TerrainTileFetcher = { TerrainTileFetcher(MapterhornEndpoints.GLOBAL_PMTILES_URL) },
) {
    /** Tiles covering a disc of [radiusM] around [center]. */
    internal fun tilesFor(center: LatLon, radiusM: Double): List<TileIndex> =
        TerrainTileMath.tilesAt(ZOOM, box(center, radiusM))

    @Suppress("TooGenericExceptionCaught")
    suspend fun load(center: LatLon, radiusM: Double, onProgress: (done: Int, total: Int) -> Unit): TerrainLoad =
        withContext(io) {
            val tiles = tilesFor(center, radiusM)
            val decoded = HashMap<Pair<Int, Int>, DecodedTile?>()
            var downloaded = 0
            var remote: TerrainTileFetcher? = null
            try {
                tiles.forEachIndexed { k, t ->
                    currentCoroutineContext().ensureActive()
                    val cached = store.readTile(TerrainSource.GLOBAL, t)
                    val bytes =
                        cached
                            ?: (remote ?: fetcher().also { remote = it }).fetchTile(t.zoom, t.x, t.y)?.also {
                                store.writeTile(TerrainSource.GLOBAL, t, it)
                                downloaded++
                            }
                    decoded[t.x to t.y] = bytes?.let { b ->
                        decodeTerrariumTile(b).let { DecodedTile(it.width, it.height, it.elevations) }
                    }
                    onProgress(k + 1, tiles.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext TerrainLoad.Failed(e.message ?: e::class.simpleName.orEmpty())
            } finally {
                remote?.close()
            }
            if (decoded.values.all { it == null }) return@withContext TerrainLoad.Failed("no terrain tiles")
            val info =
                DatasetInfo(
                    name = "mapterhorn",
                    version = "z$ZOOM global archive",
                    license = MapterhornEndpoints.ATTRIBUTION,
                    resolutionM = EQUATOR_PX_M * cos(center.latitude * PI / HALF_TURN_DEG),
                    surfaceKind = TerrainSurfaceKind.DSM,
                )
            val model =
                TileTerrain(
                    provider = { _, x, y -> decoded[x to y] },
                    zoom = ZOOM,
                    datum = VerticalDatum.EGM2008,
                    info = info,
                    tileSizePx = decoded.values.firstNotNullOfOrNull { it?.width } ?: TILE_PX,
                    maxTiles = decoded.size.coerceAtLeast(1),
                )
            TerrainLoad.Loaded(model, info, tiles.size, downloaded)
        }

    private fun box(center: LatLon, radiusM: Double): GeoBounds {
        val n = Wgs84.direct(center, 0.0, radiusM)
        val e = Wgs84.direct(center, RIGHT_ANGLE_DEG, radiusM)
        val s = Wgs84.direct(center, HALF_TURN_DEG, radiusM)
        val w = Wgs84.direct(center, WEST_DEG, radiusM)
        return GeoBounds(south = s.latitude, west = w.longitude, north = n.latitude, east = e.longitude)
    }

    companion object {
        const val ZOOM = 12
        const val TILE_PX = 512
        private const val EQUATOR_PX_M = 40_075_016.686 / (1 shl ZOOM) / TILE_PX
        private const val RIGHT_ANGLE_DEG = 90.0
        private const val HALF_TURN_DEG = 180.0
        private const val WEST_DEG = 270.0

        internal fun store(fileSystem: FileSystem, dir: Path): TerrainTileStore = TerrainTileStore(fileSystem, dir)
    }
}
