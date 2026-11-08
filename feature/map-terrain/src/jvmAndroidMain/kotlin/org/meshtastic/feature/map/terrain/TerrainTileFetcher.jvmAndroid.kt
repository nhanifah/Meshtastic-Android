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
package org.meshtastic.feature.map.terrain

import ch.poole.geo.pmtiles.Constants
import ch.poole.geo.pmtiles.Reader
import ch.poole.geo.pmtiles.UrlFileChannel
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream

actual fun TerrainTileFetcher(pmtilesUrl: String): TerrainTileFetcher = PmtilesTerrainTileFetcher(pmtilesUrl)

/**
 * Backed by `ch.poole.geo.pmtiles:Reader` (MIT-licensed), the same library the base offline layer uses for Protomaps.
 */
private class PmtilesTerrainTileFetcher(pmtilesUrl: String) : TerrainTileFetcher {

    private val reader: Reader = Reader(TimedHttpRangeChannel(URI(pmtilesUrl).toURL()))

    override fun fetchTile(zoom: Int, x: Int, y: Int): ByteArray? {
        val raw = reader.getTile(zoom, x, y) ?: return null
        return if (reader.tileCompression == Constants.COMPRESSION_GZIP) gunzip(raw) else raw
    }

    override fun close() {
        reader.close()
    }

    /**
     * Bounded, not a bare `GZIPInputStream(...).readBytes()`: `download.mapterhorn.com` is a fixed first-party URL, but
     * a compromised or MITM'd response is still a real defense-in-depth gap — an unbounded gunzip is a classic zip-bomb
     * vector. A Terrarium tile decodes to at most 256×256×4 bytes (~256KB); [MAX_DECOMPRESSED_TILE_BYTES] is a generous
     * multiple of that, not a tight fit.
     */
    private fun gunzip(bytes: ByteArray): ByteArray {
        GZIPInputStream(bytes.inputStream()).use { gzip ->
            val buffer = ByteArray(GUNZIP_BUFFER_BYTES)
            val output = ByteArrayOutputStream()
            var totalRead = 0
            while (true) {
                val read = gzip.read(buffer)
                if (read == -1) break
                totalRead += read
                if (totalRead > MAX_DECOMPRESSED_TILE_BYTES) {
                    throw IOException("Decompressed terrain tile exceeds $MAX_DECOMPRESSED_TILE_BYTES bytes")
                }
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }
    }

    private companion object {
        private const val MAX_DECOMPRESSED_TILE_BYTES = 8 * 1024 * 1024
        private const val GUNZIP_BUFFER_BYTES = 8192
    }
}

/**
 * The PMTiles library's own `HttpUrlConnectionChannel`, plus connect and read timeouts. That one never sets either, so
 * `HttpURLConnection`'s default of *infinite* applies, and a stalled range request on a weak link would block its
 * download thread — and the download — forever instead of failing into [TerrainRegionExtractor]'s per-tile retry.
 *
 * Same request shape as the library's: one `Range: bytes=<pos>-<pos+capacity-1>` GET per read into the buffer's backing
 * array, with an ETag check so a source replaced mid-download fails rather than mixing two archives' bytes.
 */
internal class TimedHttpRangeChannel(
    private val url: URL,
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
) : UrlFileChannel() {
    private var savedETag: String? = null

    override fun read(dst: ByteBuffer, position: Long): Int {
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = true
        val length = dst.capacity()
        connection.setRequestProperty(RANGE_HEADER, "bytes=$position-${position + length - 1}")
        // Closing the stream (not disconnect()) hands the connection back to the keep-alive pool for the next tile.
        connection.inputStream.use { input ->
            val eTag = connection.getHeaderField(ETAG_HEADER)
            if (eTag != null) {
                val previous = savedETag
                savedETag = eTag
                if (previous != null && previous != eTag) throw IOException("Terrain archive changed mid-download")
            }
            dst.rewind()
            val array = dst.array()
            var total = 0
            while (total < length) {
                val read = input.read(array, total, length - total)
                if (read == -1) break
                total += read
            }
            return total
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 15_000
    }
}
