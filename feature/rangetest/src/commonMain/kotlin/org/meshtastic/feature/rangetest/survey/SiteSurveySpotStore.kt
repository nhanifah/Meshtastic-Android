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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.IOException
import okio.Path

/** A place the user stood with the survey node, and what the link looked like there. */
@Serializable
data class SurveySpot(
    val id: Long,
    val name: String,
    val timeMillis: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val rssi: Int? = null,
    val snr: Float? = null,
    val noiseFloor: Int? = null,
    val marginDb: Float? = null,
    val lossPercent: Int? = null,
    val readings: Int = 0,
    val windowSeconds: Int = 0,
    val hint: InterferenceHint = InterferenceHint.UNKNOWN,
    val beaconName: String? = null,
)

/**
 * Saved spots, kept as one small JSON file in app-private storage (next to the range-test imports). The file holds a
 * few dozen spots at most, so it is rewritten whole on every change; a write goes to a temporary file first and is
 * moved into place, so a crash never leaves half a file.
 */
class SiteSurveySpotStore(
    private val fileSystem: FileSystem,
    private val file: Path,
    private val io: CoroutineDispatcher,
) {
    private val mutex = Mutex()
    private val spotsFlow = MutableStateFlow<List<SurveySpot>>(emptyList())
    private var loaded = false

    val spots: StateFlow<List<SurveySpot>> = spotsFlow.asStateFlow()

    suspend fun load() = mutex.withLock { ensureLoaded() }

    suspend fun add(spot: SurveySpot) = update { it + spot }

    suspend fun delete(id: Long) = update { list -> list.filterNot { it.id == id } }

    suspend fun rename(id: Long, name: String) = update { list ->
        list.map { if (it.id == id) it.copy(name = name) else it }
    }

    suspend fun clear() = update { emptyList() }

    private suspend fun update(change: (List<SurveySpot>) -> List<SurveySpot>) = mutex.withLock {
        ensureLoaded()
        val next = change(spotsFlow.value)
        withContext(io) { write(next) }
        spotsFlow.value = next
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        spotsFlow.value = withContext(io) { read() }
        loaded = true
    }

    private fun read(): List<SurveySpot> = try {
        if (fileSystem.exists(file)) {
            JSON.decodeFromString(SERIALIZER, fileSystem.read(file) { readUtf8() })
        } else {
            emptyList()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        // A corrupt file loses the saved spots but must not take the screen down with it.
        Logger.w(e) { "Site survey spots unreadable; starting empty" }
        emptyList()
    }

    private fun write(spots: List<SurveySpot>) {
        file.parent?.let { fileSystem.createDirectories(it) }
        val temp = file.parent?.let { it / "${file.name}.tmp" } ?: return
        try {
            fileSystem.write(temp) { writeUtf8(JSON.encodeToString(SERIALIZER, spots)) }
            fileSystem.atomicMove(temp, file)
        } catch (e: IOException) {
            Logger.e(e) { "Site survey spots not saved" }
            throw e
        }
    }

    private companion object {
        val SERIALIZER = ListSerializer(SurveySpot.serializer())
        val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}
