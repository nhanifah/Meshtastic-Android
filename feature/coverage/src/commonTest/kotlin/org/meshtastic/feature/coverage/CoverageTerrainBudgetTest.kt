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
package org.meshtastic.feature.coverage

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.meshtastic.feature.map.terrain.TerrainSource
import org.meshtastic.feature.map.terrain.TerrainTileStore
import org.meshtastic.feature.map.terrain.TileIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** MF-09: the coverage terrain cache is capped, however many estimates run. */
@OptIn(ExperimentalTime::class)
class CoverageTerrainBudgetTest {

    /** Advances one second per file written, so "oldest" is well defined. */
    private val clock =
        object : Clock {
            var now = Instant.fromEpochSeconds(0)

            override fun now(): Instant = now.also { now += 1.seconds }
        }
    private val fileSystem = FakeFileSystem(clock)
    private val dir = "/cache/terrain/coverage".toPath()
    private val store = TerrainTileStore(fileSystem, dir)
    private val budget = CoverageTerrainBudget(fileSystem, dir, maxBytes = MAX, targetBytes = TARGET)

    /** One estimate's worth of new ground: [TILES_PER_ESTIMATE] tiles nobody has fetched before. */
    private fun runEstimate(index: Int) {
        repeat(TILES_PER_ESTIMATE) { n ->
            store.writeTile(TerrainSource.GLOBAL, TileIndex(12, index, n), ByteArray(TILE_BYTES))
        }
        budget.prune()
    }

    @Test
    fun theCacheStaysUnderItsCapAfterManyEstimates() {
        repeat(ESTIMATES) { runEstimate(it) }

        assertTrue(store.sizeBytes() <= MAX, "cache is ${store.sizeBytes()} bytes, cap $MAX")
    }

    @Test
    fun pruningDropsTheOldestTilesAndKeepsTheNewest() {
        repeat(ESTIMATES) { runEstimate(it) }

        assertTrue(store.hasTile(TerrainSource.GLOBAL, TileIndex(12, ESTIMATES - 1, TILES_PER_ESTIMATE - 1)))
        assertTrue(!store.hasTile(TerrainSource.GLOBAL, TileIndex(12, 0, 0)))
    }

    @Test
    fun aCacheUnderItsCapIsLeftAlone() {
        runEstimate(0)

        assertEquals(0L, budget.prune())
        assertEquals((TILES_PER_ESTIMATE * TILE_BYTES).toLong(), store.sizeBytes())
    }

    private companion object {
        const val TILE_BYTES = 1_000
        const val TILES_PER_ESTIMATE = 10
        const val ESTIMATES = 20
        const val MAX = 50_000L
        const val TARGET = 40_000L
    }
}
