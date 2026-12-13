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
package org.meshtastic.feature.rangetest.survey

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SiteSurveySpotStoreTest {
    private val file = "/data/survey/spots.json".toPath()

    private fun spot(id: Long, margin: Float?) = SurveySpot(
        id = id,
        name = "Spot $id",
        timeMillis = id,
        latitude = -6.2,
        longitude = 106.8,
        marginDb = margin,
        hint = InterferenceHint.DESENSE,
    )

    @Test
    fun spotsSurviveANewStore() = runTest {
        val fs = FakeFileSystem()
        val io = StandardTestDispatcher(testScheduler)
        val store = SiteSurveySpotStore(fs, file, io)
        store.add(spot(1, 12f))
        store.add(spot(2, null))
        store.rename(1, "Roof")
        store.delete(2)

        val reopened = SiteSurveySpotStore(fs, file, io)
        reopened.load()
        assertEquals(listOf(spot(1, 12f).copy(name = "Roof")), reopened.spots.value)
    }

    @Test
    fun corruptFileStartsEmpty() = runTest {
        val fs = FakeFileSystem()
        fs.createDirectories(file.parent!!)
        fs.write(file) { writeUtf8("{not json") }
        val store = SiteSurveySpotStore(fs, file, StandardTestDispatcher(testScheduler))
        store.load()
        assertTrue(store.spots.value.isEmpty())
        // And the next save replaces the broken file.
        store.add(spot(3, 4f))
        val reopened = SiteSurveySpotStore(fs, file, StandardTestDispatcher(testScheduler))
        reopened.load()
        assertEquals(1, reopened.spots.value.size)
    }
}
