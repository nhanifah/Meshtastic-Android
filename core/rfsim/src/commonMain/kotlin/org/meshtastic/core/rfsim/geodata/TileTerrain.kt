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

package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.VerticalDatum
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Supplies decoded XYZ tiles synchronously (from memory, the [DatasetCache], or a blocking fetch the feature layer
 * owns). Null means the source has no tile there; an exception propagates to the sampler's caller.
 */
fun interface TerrainTileProvider {
    fun tile(z: Int, x: Int, y: Int): DecodedTile?
}

/**
 * A [TerrainModel] over Web-Mercator XYZ tiles at one [zoom], stitched on demand: bilinear interpolation between pixel
 * centres reads across tile edges, so there are no seams. Tiles of a size other than [tileSizePx] are treated as no
 * data rather than resampled.
 *
 * Web Mercator (EPSG:3857) pixel coordinates: X = (λ+180)/360 · 2^z · S, Y = (1 − ln(tan φ + sec φ)/π)/2 · 2^z · S,
 * valid for |φ| ≤ 85.0511°; outside that, null.
 *
 * Thread-safety: the cache is a copy-on-write snapshot, so concurrent samplers never see a torn map; two racing misses
 * may fetch the same tile twice, which is harmless. LRU order is approximate under concurrency.
 */
class TileTerrain(
    private val provider: TerrainTileProvider,
    val zoom: Int,
    override val datum: VerticalDatum,
    override val info: DatasetInfo,
    val tileSizePx: Int = 512,
    private val maxTiles: Int = 64,
) : TerrainModel {
    init {
        require(zoom in 0..MAX_ZOOM && tileSizePx > 0 && maxTiles > 0)
    }

    private class Entry(val tile: DecodedTile?, var lastUse: Long)

    @Volatile private var cache: Map<Long, Entry> = emptyMap()

    @Volatile private var clock = 0L

    /** Tiles requested from [provider] so far (cache misses). */
    var fetches: Int = 0
        private set

    private val tilesPerAxis = 1L shl zoom
    private val worldPx = tilesPerAxis * tileSizePx

    override fun elevationM(p: LatLon): Double? {
        if (abs(p.latitude) > MAX_MERCATOR_LAT) return null
        val phi = p.latitude * PI / 180
        // Continuous pixel coordinates whose integer values are pixel centres.
        val gx = (p.longitude + 180) / 360 * worldPx - 0.5
        val gy = (1 - ln(tan(phi) + 1 / cos(phi)) / PI) / 2 * worldPx - 0.5
        val x0 = floor(gx).toLong()
        val y0 = floor(gy).toLong()
        val tx = gx - x0
        val ty = gy - y0
        var acc = 0.0
        var valid = true
        for (k in 0 until 4) {
            val dx = k and 1
            val dy = k shr 1
            val w = (if (dx == 0) 1 - tx else tx) * (if (dy == 0) 1 - ty else ty)
            if (w > 0.0) {
                val v = pixel(x0 + dx, y0 + dy)
                if (v.isNaN()) valid = false else acc += w * v
            }
        }
        return if (valid) acc else null
    }

    /** Elevation of global pixel ([px], [py]); x wraps around the antimeridian, y clamps at the poles' edge. */
    private fun pixel(px: Long, py: Long): Float {
        val x = ((px % worldPx) + worldPx) % worldPx
        val y = py.coerceIn(0, worldPx - 1)
        val tile = tile((x / tileSizePx).toInt(), (y / tileSizePx).toInt())
        return tile?.at((x % tileSizePx).toInt(), (y % tileSizePx).toInt()) ?: Float.NaN
    }

    private fun tile(x: Int, y: Int): DecodedTile? {
        val key = (x.toLong() shl 32) or y.toLong()
        val now = ++clock
        cache[key]?.let {
            it.lastUse = now
            return it.tile
        }
        fetches++
        val fetched = provider.tile(zoom, x, y)?.takeIf { it.width == tileSizePx && it.height == tileSizePx }
        val next = LinkedHashMap(cache)
        next[key] = Entry(fetched, now)
        while (next.size > maxTiles) next.remove(next.minBy { it.value.lastUse }.key)
        cache = next
        return fetched
    }

    private companion object {
        const val MAX_ZOOM = 24
        const val MAX_MERCATOR_LAT = 85.05112878
    }
}
