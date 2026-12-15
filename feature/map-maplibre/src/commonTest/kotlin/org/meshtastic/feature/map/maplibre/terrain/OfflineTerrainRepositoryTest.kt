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
package org.meshtastic.feature.map.maplibre.terrain

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.meshtastic.feature.map.terrain.GeoBounds
import org.meshtastic.feature.map.terrain.TerrainDownloadState
import org.meshtastic.feature.map.terrain.TerrainRegionExtractor
import org.meshtastic.feature.map.terrain.TerrainSource
import org.meshtastic.feature.map.terrain.TerrainTileStore
import org.meshtastic.feature.map.terrain.TileIndex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

class OfflineTerrainRepositoryTest {

    private val fileSystem = FakeFileSystem()
    private val baseDir = "/terrain".toPath()

    private fun repository() = OfflineTerrainRepository(fileSystem, baseDir)

    @Test
    fun `region is null before anything is downloaded`() = runTest {
        val repository = repository()
        repository.refresh()
        assertNull(repository.region.value)
    }

    // A single-tile, single-zoom bounding box that fits in one z6 archive, so the fake extractor's fetch below is a
    // network-free, single-tile round trip through TerrainTileStore rather than a real download.
    private val tinyBounds = GeoBounds(south = 47.6, west = -122.4, north = 47.61, east = -122.39)

    @Test
    fun `an orphaned tile directory with no manifest is cleared on load`() = runTest {
        // Simulates a process death mid-download: tiles on disk, no manifest ever written.
        val store = TerrainTileStore(fileSystem, baseDir / "tiles")
        store.writeTile(TerrainSource.GLOBAL, TileIndex(5, 1, 1), byteArrayOf(1, 2, 3))
        assertTrue(store.sizeBytes() > 0L)

        val repository = repository()
        repository.refresh()

        assertNull(repository.region.value)
        assertEquals(0L, store.sizeBytes())
    }

    @Test
    fun `a corrupt manifest is deleted along with its tile directory not just ignored`() = runTest {
        // A manifest that fails to parse must not be left on disk to permanently retain its tiles' disk usage with
        // no region shown and no delete action available to reclaim it.
        fileSystem.createDirectories(baseDir)
        fileSystem.write(baseDir / "manifest.json") { writeUtf8("not valid json") }
        val store = TerrainTileStore(fileSystem, baseDir / "tiles")
        store.writeTile(TerrainSource.GLOBAL, TileIndex(5, 1, 1), byteArrayOf(1, 2, 3))
        assertTrue(store.sizeBytes() > 0L)

        val repository = repository()
        repository.refresh()

        assertNull(repository.region.value)
        assertTrue(!fileSystem.exists(baseDir / "manifest.json"))
        assertEquals(0L, store.sizeBytes())
    }

    @Test
    fun `a manifest with no tile directory still loads as a region`() = runTest {
        // The manifest and the tile directory are independent on disk; this only exercises manifest read/write, not
        // the orphan-tile cleanup above.
        val repository = repository()
        writeManifestDirectly(
            OfflineTerrainRegion(
                south = tinyBounds.south,
                west = tinyBounds.west,
                north = tinyBounds.north,
                east = tinyBounds.east,
                maxZoom = 10,
                hasRegionalDetail = false,
                tileCount = 3,
                byteSize = 900,
            ),
        )

        repository.refresh()

        val region = repository.region.value
        assertEquals(3L, region?.tileCount)
        assertEquals(900L, region?.byteSize)
    }

    @Test
    fun `delete clears both the manifest and the region state`() = runTest {
        val repository = repository()
        writeManifestDirectly(
            OfflineTerrainRegion(
                south = 0.0,
                west = 0.0,
                north = 1.0,
                east = 1.0,
                maxZoom = 10,
                hasRegionalDetail = false,
                tileCount = 1,
                byteSize = 1,
            ),
        )
        repository.refresh()
        assertTrue(repository.region.value != null)

        repository.delete()

        assertNull(repository.region.value)
        assertTrue(!fileSystem.exists(baseDir / "manifest.json"))
    }

    @Test
    fun `download with zero tiles still emits Complete and persists an empty region`() = runTest {
        val repository = repository()
        // A box at maxZoom -1 requests no zoom levels at all, so TerrainRegionExtractor's own totalTiles==0 short
        // circuit fires with no network access — the same "zero is a real, successful outcome" case its own flow
        // documents.
        val states = repository.download(tinyBounds, maxZoom = -1).toList()

        assertEquals(1, states.size)
        val region = repository.region.value
        assertEquals(0L, region?.tileCount)
        assertTrue(fileSystem.exists(baseDir / "manifest.json"))
    }

    @Test
    fun `tileUrlTemplate is an absolute three-slash file url with z x y placeholders`() {
        val repository = OfflineTerrainRepository(fileSystem, "/data/terrain".toPath())

        assertEquals(
            "file:///data/terrain/tiles/global/{z}/{x}/{y}.webp",
            repository.tileUrlTemplate(TerrainSource.GLOBAL),
        )
        assertEquals(
            "file:///data/terrain/tiles/regional/{z}/{x}/{y}.webp",
            repository.tileUrlTemplate(TerrainSource.REGIONAL),
        )
    }

    @Test
    fun `tileUrlTemplate percent-encodes reserved characters but leaves the z x y placeholders literal`() {
        // A Windows/macOS username with a space is the common real-world case; # and % are less common but just as
        // real (a fragment delimiter and the escape prefix itself, respectively).
        val repository = OfflineTerrainRepository(fileSystem, "/data/My Terrain #1 100%/dir".toPath())

        assertEquals(
            "file:///data/My%20Terrain%20%231%20100%25/dir/tiles/global/{z}/{x}/{y}.webp",
            repository.tileUrlTemplate(TerrainSource.GLOBAL),
        )
    }

    // -----------------------------------------------------------------------
    // MF-03: a failed or cancelled re-download must leave the previous region intact
    // -----------------------------------------------------------------------

    /** Global tiers z0..12 over [tinyBounds]: enough tiles (>10) for at least one InProgress emission. */
    private val reDownloadZoom = 12

    /**
     * Serves one byte per tile; throws an IOException on every fetch from the [failAt]th tile onwards. [onFetch] sees
     * each fetch's 1-based number before it is served.
     */
    private class ScriptedArchive(
        private val failAt: Int = Int.MAX_VALUE,
        private val payload: Byte = 1,
        private val onFetch: (Int) -> Unit = {},
    ) : TerrainRegionExtractor.TileArchive {
        var fetches = 0
            private set

        override fun fetchTile(zoom: Int, x: Int, y: Int): ByteArray? {
            fetches++
            onFetch(fetches)
            if (fetches >= failAt) throw IOException("injected failure at fetch $fetches")
            return byteArrayOf(payload)
        }

        override fun close() = Unit
    }

    private fun repositoryWith(archive: () -> TerrainRegionExtractor.TileArchive) =
        OfflineTerrainRepository(fileSystem, baseDir) { store ->
            TerrainRegionExtractor(store, retryBaseDelay = Duration.ZERO) { archive() }
        }

    private suspend fun downloadInitialRegion(): OfflineTerrainRegion {
        val repository = repositoryWith { ScriptedArchive(payload = 7) }
        val last = repository.download(tinyBounds, reDownloadZoom).last()
        assertIs<TerrainDownloadState.Complete>(last)
        return assertNotNull(repository.region.value)
    }

    private val sampleTile = TileIndex(0, 0, 0)

    @Test
    fun `a re-download that fails partway keeps the previous region and its tiles`() = runTest {
        val previous = downloadInitialRegion()

        val repository = repositoryWith { ScriptedArchive(failAt = 5, payload = 9) }
        repository.refresh()
        val last = repository.download(tinyBounds, reDownloadZoom).last()

        assertIs<TerrainDownloadState.Failed>(last)
        assertEquals(previous, repository.region.value, "the previous region must still be reported")
        assertTrue(fileSystem.exists(baseDir / "manifest.json"), "the previous manifest must survive")
        assertContentEquals(byteArrayOf(7), repository.tileStore.readTile(TerrainSource.GLOBAL, sampleTile))

        // And it survives a reload from disk, not just in memory.
        val reloaded = repositoryWith { ScriptedArchive() }
        reloaded.refresh()
        assertEquals(previous, reloaded.region.value)
        assertContentEquals(byteArrayOf(7), reloaded.tileStore.readTile(TerrainSource.GLOBAL, sampleTile))
    }

    @Test
    fun `a re-download cancelled partway keeps the previous region and its tiles`() = runTest {
        val previous = downloadInitialRegion()

        // Cancelled from inside the second fetch, so the extractor's next per-tile check is guaranteed to see it.
        // Cancelling from the collector instead raced the download: on a fast machine the whole region could finish
        // and swap in before the cancellation reached it.
        lateinit var downloadJob: Job
        val repository = repositoryWith {
            ScriptedArchive(payload = 9) { fetch -> if (fetch == 2) downloadJob.cancel() }
        }
        repository.refresh()
        downloadJob = launch { repository.download(tinyBounds, reDownloadZoom).collect {} }
        downloadJob.join()

        assertEquals(previous, repository.region.value)
        assertContentEquals(byteArrayOf(7), repository.tileStore.readTile(TerrainSource.GLOBAL, sampleTile))
        val reloaded = repositoryWith { ScriptedArchive() }
        reloaded.refresh()
        assertEquals(previous, reloaded.region.value)
    }

    @Test
    fun `a successful re-download replaces the previous tiles and leaves no staging behind`() = runTest {
        downloadInitialRegion()

        val repository = repositoryWith { ScriptedArchive(payload = 9) }
        repository.refresh()
        val last = repository.download(tinyBounds, reDownloadZoom).last()

        assertIs<TerrainDownloadState.Complete>(last)
        assertContentEquals(byteArrayOf(9), repository.tileStore.readTile(TerrainSource.GLOBAL, sampleTile))
        assertEquals(listOf(baseDir / "manifest.json", baseDir / "tiles"), fileSystem.list(baseDir).sorted())
    }

    @Test
    fun `a swap interrupted after the live tiles were retired is rolled back on load`() = runTest {
        val previous = downloadInitialRegion()
        // Process death between "live tiles -> retired" and "staging -> live".
        fileSystem.atomicMove(baseDir / "tiles", baseDir / "tiles.retired")
        TerrainTileStore(fileSystem, baseDir / "tiles.staging")
            .writeTile(TerrainSource.GLOBAL, sampleTile, byteArrayOf(9))
        fileSystem.write(baseDir / "manifest.json.pending") {
            writeUtf8(Json.encodeToString(previous.copy(maxZoom = 3)))
        }

        val reloaded = repositoryWith { ScriptedArchive() }
        reloaded.refresh()

        assertEquals(previous, reloaded.region.value)
        assertContentEquals(byteArrayOf(7), reloaded.tileStore.readTile(TerrainSource.GLOBAL, sampleTile))
        assertEquals(listOf(baseDir / "manifest.json", baseDir / "tiles"), fileSystem.list(baseDir).sorted())
    }

    @Test
    fun `a swap interrupted after the new tiles went live is committed on load`() = runTest {
        val previous = downloadInitialRegion()
        val next = previous.copy(maxZoom = 3)
        // Process death between "staging -> live" and "pending manifest -> manifest".
        fileSystem.atomicMove(baseDir / "tiles", baseDir / "tiles.retired")
        TerrainTileStore(fileSystem, baseDir / "tiles").writeTile(TerrainSource.GLOBAL, sampleTile, byteArrayOf(9))
        fileSystem.write(baseDir / "manifest.json.pending") { writeUtf8(Json.encodeToString(next)) }

        val reloaded = repositoryWith { ScriptedArchive() }
        reloaded.refresh()

        assertEquals(next, reloaded.region.value)
        assertContentEquals(byteArrayOf(9), reloaded.tileStore.readTile(TerrainSource.GLOBAL, sampleTile))
        assertEquals(listOf(baseDir / "manifest.json", baseDir / "tiles"), fileSystem.list(baseDir).sorted())
    }

    private fun writeManifestDirectly(region: OfflineTerrainRegion) {
        val manifestPath = baseDir / "manifest.json"
        fileSystem.createDirectories(baseDir)
        fileSystem.write(manifestPath) { writeUtf8(Json.encodeToString(region)) }
    }
}
