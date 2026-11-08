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
package org.meshtastic.feature.node.metrics

import kotlin.test.Test
import kotlin.test.assertEquals

class MetricListKeysTest {

    @Test
    fun `keys of existing samples survive a newer one arriving at the top`() {
        val before = listOf(300L, 200L, 100L).timeKeys { it }
        val after = listOf(400L, 300L, 200L, 100L).timeKeys { it }

        assertEquals(before, after.drop(1))
    }

    @Test
    fun `samples sharing a time still get unique keys`() {
        val keys = listOf(200L, 100L, 100L, 100L).timeKeys { it }

        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `a duplicate time keeps its key when a newer sample arrives`() {
        val before = listOf(100L, 100L).timeKeys { it }
        val after = listOf(200L, 100L, 100L).timeKeys { it }

        assertEquals(before, after.drop(1))
    }
}
