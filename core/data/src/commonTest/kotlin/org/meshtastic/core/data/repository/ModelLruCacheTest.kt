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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The device-model byte cache stays within its size cap and evicts the least recently used model first (DB-16). */
class ModelLruCacheTest {

    @Test
    fun evictsTheLeastRecentlyUsedModelOnceOverTheCap() {
        val cache = ModelLruCache(maxBytes = 10)
        cache.put("a", ByteArray(4))
        cache.put("b", ByteArray(4))
        assertNotNull(cache.get("a"), "reading a makes b the least recently used")

        cache.put("c", ByteArray(4))

        assertNull(cache.get("b"))
        assertEquals(listOf("a", "c"), cache.keys)
        assertEquals(8, cache.totalBytes)
    }

    @Test
    fun totalNeverExceedsTheCapAcrossManyModels() {
        val cache = ModelLruCache(maxBytes = 3 * MIB)
        repeat(50) { cache.put("model-$it", ByteArray(MIB.toInt())) }

        assertTrue(cache.totalBytes <= 3 * MIB)
        assertEquals(listOf("model-47", "model-48", "model-49"), cache.keys)
    }

    @Test
    fun aModelLargerThanTheCapIsNotCachedAndEvictsNothing() {
        val cache = ModelLruCache(maxBytes = 10)
        cache.put("small", ByteArray(4))

        cache.put("huge", ByteArray(11))

        assertNull(cache.get("huge"))
        assertEquals(listOf("small"), cache.keys)
        assertEquals(4, cache.totalBytes)
    }

    @Test
    fun replacingAKeyAccountsForTheOldValue() {
        val cache = ModelLruCache(maxBytes = 10)
        cache.put("a", ByteArray(6))
        cache.put("a", ByteArray(2))

        assertEquals(2, cache.totalBytes)
    }

    private companion object {
        const val MIB = 1_048_576L
    }
}
