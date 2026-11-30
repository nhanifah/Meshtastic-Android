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
package org.meshtastic.core.rfsim.eval

import okio.FileSystem
import okio.Path.Companion.toPath
import org.meshtastic.core.rfsim.geodata.BoundingBox
import org.meshtastic.core.rfsim.geodata.CacheEntry
import org.meshtastic.core.rfsim.geodata.DatasetCache
import org.meshtastic.core.rfsim.geodata.DatasetKey
import org.meshtastic.core.rfsim.geodata.OverpassQuery
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** A cached download: the bytes and their manifest row (SHA-256, retrieval time, licence). */
internal sealed interface Fetched {
    class Ok(val bytes: ByteArray, val entry: CacheEntry, val fromCache: Boolean) : Fetched

    /** The server says there is nothing here (HTTP 404, e.g. a tile past the deepest zoom). */
    data object Absent : Fetched

    class Failed(val reason: String) : Fetched
}

/**
 * Downloads geodata once and keeps it in a [DatasetCache] (SHA-256 manifest) under [EvalPaths.GEO_CACHE]. Only a
 * bounding box, XYZ tile indices of that box, or a place-name query are ever sent; never a track point. The User-Agent
 * names the tool only (Nominatim usage policy asks for an identifying UA; no personal data is included).
 */
internal class GeoFetcher(
    private val cache: DatasetCache = DatasetCache(FileSystem.SYSTEM, EvalPaths.GEO_CACHE.toPath()),
    private val offline: Boolean = System.getenv("RFSIM_OFFLINE") == "1",
) {
    private val http: HttpClient =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_S))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()

    /** Overpass `buildingsAndVegetation(box)` (ODbL). The cache key is the box; the version is the query text. */
    fun overpass(box: BoundingBox): Fetched {
        val query = OverpassQuery.buildingsAndVegetation(box, timeoutS = OVERPASS_TIMEOUT_S)
        val key = DatasetKey.bbox("overpass-osm", "q-" + query.hashCode().toUInt().toString(HEX), box)
        return cached(key, OSM_LICENSE, valid = { !overpassError(it) }) {
            val body = "data=" + URLEncoder.encode(query, Charsets.UTF_8)
            HttpRequest.newBuilder(URI(OVERPASS_URL))
                .timeout(Duration.ofSeconds(OVERPASS_TIMEOUT_S + 60L))
                .header("User-Agent", USER_AGENT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        }
    }

    /** One Mapterhorn Terrarium WebP tile (`https://tiles.mapterhorn.com/{z}/{x}/{y}.webp`). */
    fun mapterhornTile(z: Int, x: Int, y: Int): Fetched =
        cached(DatasetKey.tile(MAPTERHORN, "xyz-webp", z, x, y), MAPTERHORN_LICENSE) {
            HttpRequest.newBuilder(URI("https://tiles.mapterhorn.com/$z/$x/$y.webp"))
                .timeout(Duration.ofSeconds(REQUEST_S))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build()
        }

    /** A Nominatim search response (jsonv2), saved raw so the resolved place can be cited. */
    fun nominatim(query: String): Fetched =
        cached(DatasetKey("nominatim-search", "jsonv2-limit5", query), OSM_LICENSE) {
            HttpRequest.newBuilder(URI(nominatimUrl(query)))
                .timeout(Duration.ofSeconds(REQUEST_S))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build()
        }

    private fun cached(
        key: DatasetKey,
        license: String,
        valid: (ByteArray) -> Boolean = { true },
        request: () -> HttpRequest,
    ): Fetched {
        cache.get(key)?.let {
            return Fetched.Ok(it, cache.entry(key)!!, fromCache = true)
        }
        if (offline) return Fetched.Failed("offline (RFSIM_OFFLINE=1) and not cached")
        var last = "no attempt"
        repeat(ATTEMPTS) { attempt ->
            val outcome = runCatching {
                http.send(request(), HttpResponse.BodyHandlers.ofByteArray())
            }
                .fold(
                    { r ->
                        when {
                            r.statusCode() == HTTP_OK && valid(r.body()) ->
                                Fetched.Ok(r.body(), cache.put(key, r.body(), license, now()), false)

                            r.statusCode() == HTTP_OK -> Fetched.Failed("invalid payload (Overpass runtime error?)")

                            r.statusCode() == HTTP_NOT_FOUND -> Fetched.Absent

                            else -> Fetched.Failed("HTTP ${r.statusCode()}")
                        }
                    },
                    { Fetched.Failed("${it::class.simpleName}: ${it.message}") },
                )
            if (outcome !is Fetched.Failed) return outcome
            last = outcome.reason
            Thread.sleep(RETRY_MS * (attempt + 1))
        }
        return Fetched.Failed(last)
    }

    private fun overpassError(bytes: ByteArray): Boolean {
        val head = bytes.decodeToString(0, minOf(bytes.size, HEAD_BYTES))
        val tail = bytes.decodeToString(maxOf(0, bytes.size - HEAD_BYTES), bytes.size)
        return !head.trimStart().startsWith("{") || ("\"remark\"" in tail && "error" in tail)
    }

    companion object {
        const val USER_AGENT = "meshtastic-rfsim-eval/0.1"
        const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        const val MAPTERHORN = "mapterhorn-terrarium"
        const val OSM_LICENSE = "ODbL-1.0 (© OpenStreetMap contributors)"
        const val MAPTERHORN_LICENSE = "Mapterhorn mosaic; over Jakarta Copernicus GLO-30 (mapterhorn.com/attribution)"
        private const val OVERPASS_TIMEOUT_S = 180
        private const val CONNECT_S = 30L
        private const val REQUEST_S = 60L
        private const val ATTEMPTS = 3
        private const val RETRY_MS = 10_000L
        private const val HTTP_OK = 200
        private const val HTTP_NOT_FOUND = 404
        private const val HEAD_BYTES = 4096
        private const val HEX = 16

        fun nominatimUrl(query: String) = "https://nominatim.openstreetmap.org/search?q=" +
            URLEncoder.encode(query, Charsets.UTF_8) +
            "&format=jsonv2&limit=5"

        private fun now() = System.currentTimeMillis()
    }
}

/** Where the evaluation reads and writes. Plots go outside the repository (never committed). */
internal object EvalPaths {
    const val GEO_CACHE = "src/jvmTest/resources/geo-cache"

    val OUT: String = System.getenv("RFSIM_OUT") ?: (System.getProperty("user.home") + "/.rfsim-tools/eval")
}
