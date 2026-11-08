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
package org.meshtastic.feature.map.maplibre

import org.meshtastic.core.model.Node
import org.meshtastic.feature.map.maplibre.geojson.stacksToFeatureCollection
import org.meshtastic.feature.map.stackCoincident
import org.meshtastic.proto.Position
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime

/**
 * MF-10: the isolation ranking runs in composition on every node emission. Its sort used to re-scan a node's
 * neighbourhood on every comparison — O(n log n) scans, each allocating — instead of once per node.
 */
class NodesByIsolationBenchmarkTest {

    private fun node(num: Int, latitudeI: Int, longitudeI: Int) = Node(
        num = num,
        position =
        Position.Builder()
            .also { wb ->
                wb.latitude_i = latitudeI
                wb.longitude_i = longitudeI
            }
            .build(),
    )

    /** A city-sized mesh: [count] nodes scattered over roughly 20 km, dense enough that most have neighbours. */
    private fun mesh(count: Int): List<Node> {
        val random = Random(SEED)
        return List(count) { i ->
            node(
                num = i + 1,
                latitudeI = BASE_LATITUDE_I + random.nextInt(SPREAD_I),
                longitudeI = BASE_LONGITUDE_I + random.nextInt(SPREAD_I),
            )
        }
    }

    @Test
    fun `ranking a thousand nodes stays within one frame`() {
        val nodes = mesh(NODE_COUNT)
        repeat(WARMUP_RUNS) { nodesByIsolation(nodes, ZOOM, RADIUS_PX) }

        val elapsed = measureTime { repeat(MEASURED_RUNS) { nodesByIsolation(nodes, ZOOM, RADIUS_PX) } }
        val perEmission = elapsed / MEASURED_RUNS
        println("nodesByIsolation: $NODE_COUNT nodes, zoom $ZOOM -> $perEmission per emission")

        assertTrue(perEmission.inWholeMilliseconds < FRAME_BUDGET_MS, "took $perEmission per emission")
    }

    /** The rest of what NodeLayers recomputes per node emission, for scale: stacking and the GeoJSON source. */
    @Test
    fun `stacking and geojson for a thousand nodes`() {
        val nodes = mesh(NODE_COUNT)
        repeat(WARMUP_RUNS) { stacksToFeatureCollection(stackCoincident(nodes, null), null) }

        val elapsed = measureTime {
            repeat(MEASURED_RUNS) { stacksToFeatureCollection(stackCoincident(nodes, null), null) }
        }
        println(
            "stackCoincident + stacksToFeatureCollection: $NODE_COUNT nodes -> ${elapsed / MEASURED_RUNS} per emission",
        )
    }

    @Test
    fun `the loneliest nodes come first`() {
        val cluster = List(5) { node(num = it + 1, latitudeI = BASE_LATITUDE_I + it, longitudeI = BASE_LONGITUDE_I) }
        val loner = node(num = 99, latitudeI = BASE_LATITUDE_I + SPREAD_I, longitudeI = BASE_LONGITUDE_I + SPREAD_I)

        val ranked = nodesByIsolation(cluster + loner, ZOOM, RADIUS_PX)

        assertEquals(99, ranked.first().num)
        // Equally crowded nodes keep their input order: the sort is stable.
        assertEquals(listOf(1, 2, 3, 4, 5), ranked.drop(1).map { it.num })
    }

    private companion object {
        const val SEED = 42
        const val NODE_COUNT = 1_000
        const val ZOOM = 12
        const val RADIUS_PX = 50
        const val BASE_LATITUDE_I = 406_000_000
        const val BASE_LONGITUDE_I = -740_000_000
        const val SPREAD_I = 2_000_000
        const val WARMUP_RUNS = 20
        const val MEASURED_RUNS = 50
        const val FRAME_BUDGET_MS = 16
    }
}
