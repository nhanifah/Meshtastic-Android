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
package org.meshtastic.core.rfsim.geodata

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.IOException
import okio.Path
import org.meshtastic.core.rfsim.model.DatasetInfo

/** What a cached blob is: a dataset at a version, for one tile (`z/x/y`) or one bbox hash. */
@Serializable
data class DatasetKey(val dataset: String, val version: String, val area: String) {
    /** Stable file name: SHA-256 of the key, so no key text ever reaches the path. */
    val digest: String
        get() = "$dataset\u0000$version\u0000$area".encodeUtf8().sha256().hex()

    companion object {
        fun tile(dataset: String, version: String, z: Int, x: Int, y: Int) = DatasetKey(dataset, version, "$z/$x/$y")

        fun bbox(dataset: String, version: String, box: BoundingBox) =
            DatasetKey(dataset, version, "bbox:${box.hash()}")
    }
}

/** One manifest row: the bytes' SHA-256, when they were retrieved, under which licence. */
@Serializable
data class CacheEntry(
    val key: DatasetKey,
    val sha256: String,
    val sizeBytes: Long,
    val retrievedAtMs: Long,
    val license: String,
    val relativePath: String,
) {
    fun toDatasetInfo(resolutionM: Double? = null) =
        DatasetInfo(key.dataset, key.version, license, resolutionM, retrievedAtMs, sha256)
}

@Serializable internal data class CacheManifest(val schema: Int = 1, val entries: List<CacheEntry> = emptyList())

/**
 * A content-verified on-disk cache of raw dataset payloads (Overpass JSON, footprint GeoJSON, DEM tiles) under [root],
 * with a JSON manifest. Every read re-hashes the file and drops it when the SHA-256 no longer matches, so a corrupt or
 * truncated file is never served. Writes go to a temp file and are moved into place.
 *
 * Not safe for concurrent writers (one process, one thread writing); readers may run alongside.
 */
class DatasetCache(private val fileSystem: FileSystem, private val root: Path) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }
    private val manifestPath = root / MANIFEST
    private var manifest: Map<DatasetKey, CacheEntry>? = null

    fun put(key: DatasetKey, bytes: ByteArray, license: String, retrievedAtMs: Long): CacheEntry {
        val rel = "data/${safe(key.dataset)}/${safe(key.version)}/${key.digest}.bin"
        val target = root / rel
        target.parent?.let { fileSystem.createDirectories(it) }
        val tmp = root / "$rel.tmp"
        fileSystem.write(tmp) { write(bytes) }
        fileSystem.atomicMove(tmp, target)
        val entry =
            CacheEntry(key, bytes.toByteString().sha256().hex(), bytes.size.toLong(), retrievedAtMs, license, rel)
        save(entries() + (key to entry))
        return entry
    }

    /** The verified bytes, or null when absent or corrupt (a corrupt entry is removed). */
    fun get(key: DatasetKey): ByteArray? {
        val entry = entry(key) ?: return null
        val bytes =
            try {
                fileSystem.read(root / entry.relativePath) { readByteArray() }
            } catch (_: IOException) {
                null
            }
        val ok = bytes != null && bytes.toByteString().sha256().hex() == entry.sha256
        if (!ok) remove(key)
        return bytes.takeIf { ok }
    }

    fun entry(key: DatasetKey): CacheEntry? = entries()[key]

    fun entries(): Map<DatasetKey, CacheEntry> = manifest ?: load().also { manifest = it }

    fun remove(key: DatasetKey): Boolean {
        val entry = entries()[key] ?: return false
        fileSystem.delete(root / entry.relativePath, mustExist = false)
        save(entries() - key)
        return true
    }

    private fun load(): Map<DatasetKey, CacheEntry> {
        if (!fileSystem.exists(manifestPath)) return emptyMap()
        val text = fileSystem.read(manifestPath) { readUtf8() }
        return json.decodeFromString(CacheManifest.serializer(), text).entries.associateBy { it.key }
    }

    private fun save(entries: Map<DatasetKey, CacheEntry>) {
        fileSystem.createDirectories(root)
        val tmp = root / "$MANIFEST.tmp"
        val sorted = entries.values.sortedBy { it.relativePath }
        fileSystem.write(tmp) { writeUtf8(json.encodeToString(CacheManifest.serializer(), CacheManifest(1, sorted))) }
        fileSystem.atomicMove(tmp, manifestPath)
        manifest = entries
    }

    private fun safe(s: String): String =
        s.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.isEmpty() || it.all { c -> c == '.' }) "_" else it }

    private companion object {
        const val MANIFEST = "manifest.json"
    }
}
