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

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.readRawBytes
import io.ktor.http.Parameters
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.geodata.BoundingBox
import org.meshtastic.core.rfsim.geodata.BuildingHeightEstimator
import org.meshtastic.core.rfsim.geodata.DatasetCache
import org.meshtastic.core.rfsim.geodata.DatasetKey
import org.meshtastic.core.rfsim.geodata.OverpassParser
import org.meshtastic.core.rfsim.geodata.OverpassQuery
import org.meshtastic.core.rfsim.geodata.OverpassResult
import org.meshtastic.core.rfsim.model.EnvironmentType
import kotlin.math.ceil
import kotlin.math.floor

/** OSM buildings and vegetation for a prediction, or why there are none. */
sealed interface OsmLoad {
    class Loaded(val result: OverpassResult, val fromCache: Boolean, val bytes: Long) : OsmLoad

    class Failed(val reason: String) : OsmLoad
}

/**
 * OpenStreetMap buildings and vegetation from the public Overpass API, for the prediction's bare-earth terrain and,
 * when the user asks for it, building and reflection tracing.
 *
 * What leaves the device: one Overpass query whose only location is a bounding box around the transmitter (the
 * prediction radius, rounded outward to a 0.01° grid so nearby sessions share it). No measurement, route or receiver
 * position is ever sent. The request is made only after the user switches OSM on for the prediction; the response is
 * kept in app-private storage and reused for the same box.
 */
class PredictionOsm
internal constructor(
    private val http: HttpClient,
    private val cache: DatasetCache,
    private val io: CoroutineDispatcher,
    private val now: () -> Long,
) {
    /** The box a prediction of [radiusM] around [center] queries. */
    internal fun box(center: LatLon, radiusM: Double): BoundingBox {
        val n = Wgs84.direct(center, 0.0, radiusM).latitude
        val e = Wgs84.direct(center, EAST_DEG, radiusM).longitude
        val s = Wgs84.direct(center, SOUTH_DEG, radiusM).latitude
        val w = Wgs84.direct(center, WEST_DEG, radiusM).longitude
        return BoundingBox(south = down(s), west = down(w), north = up(n), east = up(e))
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun load(center: LatLon, radiusM: Double, environment: EnvironmentType): OsmLoad = withContext(io) {
        val box = box(center, radiusM)
        val query = OverpassQuery.buildingsAndVegetation(box, timeoutS = SERVER_TIMEOUT_S)
        val key = DatasetKey.bbox(DATASET, query.length.toString(), box)
        try {
            val cached = cache.get(key)
            val bytes = cached ?: fetch(query)?.also { cache.put(key, it, OverpassQuery.attribution(), now()) }
            if (bytes == null) return@withContext OsmLoad.Failed("overpass request failed")
            val retrieved = cache.entry(key)?.retrievedAtMs ?: now()
            val parsed =
                OverpassParser(BuildingHeightEstimator(environment), retrieved).parse(bytes.decodeToString())
            OsmLoad.Loaded(parsed, cached != null, bytes.size.toLong())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            OsmLoad.Failed(e.message ?: e::class.simpleName.orEmpty())
        }
    }

    private suspend fun fetch(query: String): ByteArray? {
        val response =
            http.submitForm(url = OVERPASS_URL, formParameters = Parameters.build { append("data", query) }) {
                timeout {
                    requestTimeoutMillis = REQUEST_TIMEOUT_MS
                    socketTimeoutMillis = REQUEST_TIMEOUT_MS
                }
            }
        if (!response.status.isSuccess()) return null
        val bytes = response.readRawBytes()
        // Overpass reports a server-side timeout or memory error inside a 200 response.
        val head = bytes.copyOf(minOf(bytes.size, HEAD_BYTES)).decodeToString()
        return bytes.takeUnless { "\"remark\"" in head && "runtime error" in head }
    }

    companion object {
        const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        private const val DATASET = "openstreetmap-overpass"
        private const val SERVER_TIMEOUT_S = 180
        private const val REQUEST_TIMEOUT_MS = 240_000L
        private const val HEAD_BYTES = 4096
        private const val GRID_DEG = 0.01
        private const val EAST_DEG = 90.0
        private const val SOUTH_DEG = 180.0
        private const val WEST_DEG = 270.0
        private const val EPS = 1e-9

        private fun down(v: Double) = floor(v / GRID_DEG + EPS) * GRID_DEG

        private fun up(v: Double) = ceil(v / GRID_DEG - EPS) * GRID_DEG

        internal fun cache(fileSystem: FileSystem, dir: Path) = DatasetCache(fileSystem, dir)
    }
}
