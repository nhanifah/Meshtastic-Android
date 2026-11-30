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
package org.meshtastic.core.rfsim.eval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.rfsim.calib.CalibrationSample
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.Engine
import org.meshtastic.core.rfsim.engine.Observation
import org.meshtastic.core.rfsim.engine.SimulationConfig
import org.meshtastic.core.rfsim.geodata.SceneSnapshot
import java.io.File

@Serializable
internal data class SampleCacheFile(
    val key: String,
    val samples: List<CalibrationSample> = emptyList(),
    /** Observations the engine returned no sample for (outside the DEM). */
    val dropped: List<String> = emptyList(),
    /** Summed wall time of the parallel batches that produced [samples] + [dropped], ms. */
    val computeWallMs: Long = 0,
)

/**
 * Engine samples are expensive on a 77 k-building scene (the reflection ellipse search dominates), and the Gradle test
 * task has a 15 min ceiling, so samples are computed in time-boxed parallel batches and kept in the git-ignored
 * geo-cache, keyed by SHA-256 of (scene snapshot, simulation config, engine version, observation ids). A run that hits
 * its time box saves its progress and reports PENDING; the next run continues. The file holds receiver positions, so it
 * lives only beside the git-ignored fixtures and is never committed or uploaded.
 */
internal class SampleCache(private val dir: File = File(EvalPaths.GEO_CACHE, "samples")) {
    private val json = Json {
        allowSpecialFloatingPointValues = true
        ignoreUnknownKeys = true
    }

    fun key(snapshot: SceneSnapshot, config: SimulationConfig, obs: List<Observation>): String {
        val text =
            snapshot.toJson() +
                json.encodeToString(SimulationConfig.serializer(), config) +
                Engine.VERSION +
                obs.joinToString(",") { it.id }
        return text.encodeUtf8().sha256().hex()
    }

    /** Computes missing samples until [deadlineNs]; returns the (possibly partial) cache content. */
    fun fill(key: String, bridge: CalibrationBridge, obs: List<Observation>, deadlineNs: Long): SampleCacheFile {
        var state = load(key)
        val done = (state.samples.map { it.id } + state.dropped).toHashSet()
        val todo = obs.filter { it.id !in done }
        val batch = Runtime.getRuntime().availableProcessors() * PER_CORE
        for (part in todo.chunked(batch)) {
            if (System.nanoTime() > deadlineNs) break
            val t0 = System.nanoTime()
            val got = part.parallelStream().map { o -> o.id to bridge.samples(listOf(o)).firstOrNull() }.toList()
            state =
                state.copy(
                    samples = state.samples + got.mapNotNull { it.second },
                    dropped = state.dropped + got.filter { it.second == null }.map { it.first },
                    computeWallMs = state.computeWallMs + (System.nanoTime() - t0) / NS_PER_MS,
                )
            save(state)
        }
        return state
    }

    private fun file(key: String) = File(dir, "$key.json")

    private fun load(key: String): SampleCacheFile = file(key)
        .takeIf { it.exists() }
        ?.let { runCatching { json.decodeFromString(SampleCacheFile.serializer(), it.readText()) }.getOrNull() }
        ?.takeIf { it.key == key } ?: SampleCacheFile(key)

    private fun save(state: SampleCacheFile) {
        dir.mkdirs()
        val tmp = File(dir, "${state.key}.tmp")
        tmp.writeText(json.encodeToString(SampleCacheFile.serializer(), state))
        check(tmp.renameTo(file(state.key))) { "could not move sample cache into place" }
    }

    private companion object {
        const val PER_CORE = 4
        const val NS_PER_MS = 1_000_000L
    }
}
