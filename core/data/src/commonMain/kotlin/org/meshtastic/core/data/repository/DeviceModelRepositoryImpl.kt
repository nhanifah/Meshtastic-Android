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
package org.meshtastic.core.data.repository

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.annotation.Single
import org.meshtastic.core.network.DeviceModelRemoteDataSource
import org.meshtastic.core.repository.DeviceModelRepository

/**
 * Memoizes per image name: a model is a few hundred KB to a few MB and the hero re-asks on every node detail open. The
 * flasher's yes/no answer is cached for the process lifetime (a short name per hardware model); a failed request is
 * not, so a later open retries. The model bytes themselves live in a [ModelLruCache] capped at [MODEL_CACHE_MAX_BYTES],
 * so browsing many node types cannot grow the heap without bound (DB-16).
 */
@Single
class DeviceModelRepositoryImpl(private val remote: DeviceModelRemoteDataSource) : DeviceModelRepository {
    private val lock = Mutex()
    private val existing = mutableSetOf<String>()
    private val absent = mutableSetOf<String>()
    private val models = ModelLruCache(MODEL_CACHE_MAX_BYTES)

    override suspend fun hasModel(imageFile: String): Boolean {
        val cached = lock.withLock {
            when (imageFile) {
                in existing -> true
                in absent -> false
                else -> null
            }
        }
        val answer =
            cached
                ?: remote.exists(imageFile)?.also { exists ->
                    lock.withLock { (if (exists) existing else absent) += imageFile }
                }
        return answer == true
    }

    override suspend fun getModel(imageFile: String): ByteArray? = lock.withLock { models.get(imageFile) }
        ?: remote.fetch(imageFile)?.also { bytes ->
            lock.withLock {
                models.put(imageFile, bytes)
                existing += imageFile
            }
        }

    companion object {
        /** Room for a handful of recently viewed models; the largest flasher models are a few MiB each. */
        internal const val MODEL_CACHE_MAX_BYTES: Long = 16L * 1024 * 1024
    }
}

/**
 * Least-recently-used byte cache bounded by total size. A read moves the entry to the most-recent end; a write evicts
 * from the least-recent end until the total fits [maxBytes]. A single value larger than [maxBytes] is not cached at
 * all. Not thread-safe: [DeviceModelRepositoryImpl] guards it with its mutex.
 */
internal class ModelLruCache(private val maxBytes: Long) {
    // LinkedHashMap iterates in insertion order on every platform; re-inserting on access makes that recency order.
    private val entries = LinkedHashMap<String, ByteArray>()
    var totalBytes: Long = 0
        private set

    val keys: List<String>
        get() = entries.keys.toList()

    fun get(key: String): ByteArray? {
        val value = entries.remove(key) ?: return null
        entries[key] = value
        return value
    }

    fun put(key: String, value: ByteArray) {
        entries.remove(key)?.let { totalBytes -= it.size }
        if (value.size > maxBytes) return
        entries[key] = value
        totalBytes += value.size
        val iterator = entries.entries.iterator()
        while (totalBytes > maxBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            iterator.remove()
            totalBytes -= eldest.value.size
        }
    }
}
