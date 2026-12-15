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

import co.touchlab.kermit.Logger
import okio.FileSystem
import okio.IOException
import okio.Path
import org.meshtastic.feature.map.terrain.TerrainTileStore

/**
 * Replaces [OfflineTerrainRepository]'s live region with a staged download without ever leaving it with no region.
 *
 * [commit] runs these steps, each a rename except the first and last:
 * 1. write the new manifest beside the live one ([pendingManifestPath]);
 * 2. move the live tiles aside to [retiredDir];
 * 3. move [stagingDir] into the live tiles' place;
 * 4. move the pending manifest over the live one — the commit point;
 * 5. delete [retiredDir], best-effort (a leftover is removed by the next [recoverInterrupted]).
 *
 * Steps 2–4 are renames inside one directory, so each is atomic on its own; [recoverInterrupted] makes the sequence as
 * a whole look atomic after a process death.
 */
internal class TerrainRegionSwap(
    private val fileSystem: FileSystem,
    private val tilesDir: Path,
    private val stagingDir: Path,
    private val retiredDir: Path,
    private val manifestPath: Path,
    private val pendingManifestPath: Path,
) {

    /**
     * An empty store to download into. A leftover from an earlier attempt is discarded, never resumed from: its tiles
     * may be for other bounds.
     */
    fun freshStagingStore(): TerrainTileStore {
        deleteIfExists(stagingDir)
        return TerrainTileStore(fileSystem, stagingDir)
    }

    /** Makes the staged tiles live, with [manifestJson] as their manifest. Throws [IOException] on a disk failure. */
    fun commit(manifestJson: String) {
        // A zero-tile download never created its staging directory; the swap still has to empty the live one.
        fileSystem.createDirectories(stagingDir)
        fileSystem.write(pendingManifestPath) { writeUtf8(manifestJson) }
        deleteIfExists(retiredDir)
        if (fileSystem.exists(tilesDir)) fileSystem.atomicMove(tilesDir, retiredDir)
        fileSystem.atomicMove(stagingDir, tilesDir)
        fileSystem.atomicMove(pendingManifestPath, manifestPath)
        bestEffort { deleteIfExists(retiredDir) }
    }

    /** Undoes whatever part of a failed [commit] ran before its commit point, putting the previous region back. */
    fun rollBack() = bestEffort {
        if (fileSystem.exists(retiredDir)) {
            deleteIfExists(tilesDir)
            fileSystem.atomicMove(retiredDir, tilesDir)
        }
        deleteIfExists(pendingManifestPath)
        deleteIfExists(stagingDir)
    }

    /**
     * Finishes or rolls back a [commit] a process death interrupted, so the manifest always describes the tiles beside
     * it:
     * - retired and live tiles both present: step 3 ran, so commit the pending manifest (if step 4 hadn't run) and drop
     *   the retired tiles;
     * - retired tiles but no live ones: died between steps 2 and 3, so put the retired tiles back;
     * - a pending manifest and nothing retired: died before step 3 (staging still there) — discard it — or, with no
     *   previous tiles to retire, after step 3 — commit it.
     *
     * Any staging directory left after that is an unfinished download, and is deleted.
     */
    fun recoverInterrupted() {
        val hadStaging = fileSystem.exists(stagingDir)
        when {
            fileSystem.exists(retiredDir) && fileSystem.exists(tilesDir) -> {
                if (fileSystem.exists(pendingManifestPath)) fileSystem.atomicMove(pendingManifestPath, manifestPath)
                deleteIfExists(retiredDir)
            }

            fileSystem.exists(retiredDir) -> {
                fileSystem.atomicMove(retiredDir, tilesDir)
                deleteIfExists(pendingManifestPath)
            }

            fileSystem.exists(pendingManifestPath) && hadStaging -> deleteIfExists(pendingManifestPath)

            fileSystem.exists(pendingManifestPath) -> fileSystem.atomicMove(pendingManifestPath, manifestPath)
        }
        deleteIfExists(stagingDir)
    }

    private fun deleteIfExists(path: Path) {
        if (fileSystem.exists(path)) fileSystem.deleteRecursively(path)
    }

    private inline fun bestEffort(block: () -> Unit) {
        try {
            block()
        } catch (error: IOException) {
            Logger.withTag(LOG_TAG).w(error) { "Offline-terrain cleanup step failed; retried on next load" }
        }
    }

    private companion object {
        const val LOG_TAG = "TerrainRegionSwap"
    }
}
