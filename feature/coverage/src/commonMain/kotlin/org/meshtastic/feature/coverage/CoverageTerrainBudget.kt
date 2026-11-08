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

import okio.FileSystem
import okio.Path

/**
 * Keeps the coverage terrain cache under [dir] from growing without bound: every estimate writes the tiles for ground
 * it hadn't seen, and nothing else ever removes them.
 *
 * Once the cache passes [maxBytes], [prune] deletes the oldest-written tiles until it is back to [targetBytes]; the gap
 * between the two keeps every estimate from paying for a prune. Oldest-written rather than least-recently-read, for the
 * same reason [TerrainCache] evicts in insertion order: a sweep's working set is one contiguous disc, and Okio cannot
 * update a file's access time to track reads. A pruned tile is only ever a re-download.
 *
 * Only the coverage cache is pruned: downloaded map regions' terrain lives elsewhere and belongs to its regions.
 */
internal class CoverageTerrainBudget(
    private val fileSystem: FileSystem,
    private val dir: Path,
    private val maxBytes: Long = MAX_BYTES,
    private val targetBytes: Long = TARGET_BYTES,
) {
    /** Blocking file I/O; returns the bytes freed. */
    fun prune(): Long {
        val files =
            if (fileSystem.exists(dir)) {
                fileSystem
                    .listRecursively(dir)
                    .mapNotNull { path ->
                        fileSystem.metadataOrNull(path)?.takeIf { it.isRegularFile }?.let { path to it }
                    }
                    .toList()
            } else {
                emptyList()
            }
        var total = files.sumOf { (_, metadata) -> metadata.size ?: 0L }
        var freed = 0L
        if (total > maxBytes) {
            for ((path, metadata) in files.sortedBy { (_, metadata) -> metadata.lastModifiedAtMillis ?: 0L }) {
                if (total <= targetBytes) break
                val size = metadata.size ?: 0L
                fileSystem.delete(path, mustExist = false)
                total -= size
                freed += size
            }
        }
        return freed
    }

    companion object {
        /** About 25 discs of fresh ground at z12 (~70 tiles of up to ~110 KB each). */
        const val MAX_BYTES = 200L * 1024 * 1024
        const val TARGET_BYTES = 150L * 1024 * 1024
    }
}
