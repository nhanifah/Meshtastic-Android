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

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TerrainRegionExtractorTest {

    private val store = TerrainTileStore(FakeFileSystem(), "/regions/abc/terrain".toPath())

    /** Small enough to fit one z6 tile, so a regional archive URL resolves for it. */
    private val seattle = GeoBounds(south = 47.6, west = -122.4, north = 47.61, east = -122.39)

    private val regionalZoom = MapterhornEndpoints.GLOBAL_MAX_ZOOM + 2

    /** Serves a tile for every request when [hasCoverage], and none at all — sparse-archive style — otherwise. */
    private class FakeArchive(private val hasCoverage: Boolean) : TerrainRegionExtractor.TileArchive {
        override fun fetchTile(zoom: Int, x: Int, y: Int): ByteArray? = if (hasCoverage) byteArrayOf(1) else null

        override fun close() = Unit
    }

    private fun extractor(regionalHasCoverage: Boolean) = TerrainRegionExtractor(store) { url ->
        FakeArchive(hasCoverage = url == MapterhornEndpoints.GLOBAL_PMTILES_URL || regionalHasCoverage)
    }

    @Test
    fun `a regional archive that stores nothing does not report regional detail`() = runTest {
        val result = extractor(regionalHasCoverage = false).download(seattle, regionalZoom).last()

        assertIs<TerrainDownloadState.Complete>(result)
        assertEquals(false, result.hasRegionalDetail)
        assertTrue(result.tileCount > 0, "the global tier alone still counts")
        assertEquals(
            false,
            store.hasTile(TerrainSource.REGIONAL, TerrainTileMath.tileAt(regionalZoom, 47.605, -122.395)),
        )
    }

    @Test
    fun `a regional archive that stores tiles reports regional detail`() = runTest {
        val result = extractor(regionalHasCoverage = true).download(seattle, regionalZoom).last()

        assertIs<TerrainDownloadState.Complete>(result)
        assertEquals(true, result.hasRegionalDetail)
        assertTrue(store.hasTile(TerrainSource.REGIONAL, TerrainTileMath.tileAt(regionalZoom, 47.605, -122.395)))
    }

    // -----------------------------------------------------------------------
    // MF-03: per-tile retry and per-tile cancellation
    // -----------------------------------------------------------------------

    /** Counts fetches; throws an IOException for the first [failuresPerTile] attempts at each tile. */
    private class FlakyArchive(private val failuresPerTile: Int, private val onFetch: (Int) -> Unit = {}) :
        TerrainRegionExtractor.TileArchive {
        private val attempts = mutableMapOf<Triple<Int, Int, Int>, Int>()
        var fetches = 0
            private set

        override fun fetchTile(zoom: Int, x: Int, y: Int): ByteArray? {
            fetches++
            onFetch(fetches)
            val key = Triple(zoom, x, y)
            val attempt = (attempts[key] ?: 0) + 1
            attempts[key] = attempt
            if (attempt <= failuresPerTile) throw IOException("transient failure $attempt for $key")
            return byteArrayOf(1)
        }

        override fun close() = Unit
    }

    @Test
    fun `a tile that fails transiently is retried and the download completes`() = runTest {
        val archive = FlakyArchive(failuresPerTile = 1)
        val result = TerrainRegionExtractor(store) { archive }.download(seattle, globalZoom).last()

        assertIs<TerrainDownloadState.Complete>(result)
        assertTrue(result.tileCount > 0)
    }

    @Test
    fun `a tile that keeps failing ends the download as an IO error after bounded retries`() = runTest {
        val archive = FlakyArchive(failuresPerTile = Int.MAX_VALUE)
        val result = TerrainRegionExtractor(store) { archive }.download(seattle, globalZoom).last()

        assertIs<TerrainDownloadState.Failed>(result)
        assertEquals(TerrainDownloadFailure.IO_ERROR, result.reason)
        assertTrue(archive.fetches in 2..MAX_EXPECTED_ATTEMPTS, "retried, but boundedly: ${archive.fetches} fetches")
    }

    @Test
    fun `cancellation is honoured at the next tile not the next progress update`() = runTest {
        lateinit var job: Job
        val archive = FlakyArchive(failuresPerTile = 0) { fetch -> if (fetch == CANCEL_AT_FETCH) job.cancel() }
        job = launch { TerrainRegionExtractor(store) { archive }.download(seattle, globalZoom).collect {} }
        job.join()

        assertEquals(CANCEL_AT_FETCH, archive.fetches)
    }

    private val globalZoom = MapterhornEndpoints.GLOBAL_MAX_ZOOM

    private companion object {
        /** Below the extractor's progress stride (10), so only a per-tile check can stop here. */
        const val CANCEL_AT_FETCH = 3

        const val MAX_EXPECTED_ATTEMPTS = 5
    }
}
