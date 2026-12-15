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

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * UI-11: the metrics logs are newest first, so a sample arriving at the top used to shift the index baked into every
 * key below it, and the list rebuilt every row instead of inserting one.
 */
@OptIn(ExperimentalTestApi::class)
class MetricListKeysReuseTest {

    @Test
    fun `a new sample creates only its own row`() = runComposeUiTest {
        var samples by mutableStateOf(listOf(300L, 200L, 100L))
        val created = mutableListOf<Long>()
        setContent {
            // A plain list, as the screens pass it: rows and keys from the same value.
            val current = samples
            val keys = remember(current) { current.timeKeys { it } }
            LazyColumn {
                itemsIndexed(current, key = { index, _ -> keys[index] }) { _, time ->
                    remember { created += time }
                    Text("$time")
                }
            }
        }
        waitForIdle()
        created.clear()

        samples = listOf(400L) + samples
        waitForIdle()

        assertEquals(listOf(400L), created)
    }
}
