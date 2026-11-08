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

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** MF-06: the shared terrain client must time out, retry transient server errors, and identify itself. */
class TerrainHttpClientTest {

    /** Short timeouts, so a test against a silent server ends in well under the runTest guard. */
    private val fastPolicy =
        TerrainHttpPolicy(
            connectTimeoutMs = SHORT_MS,
            socketTimeoutMs = SHORT_MS,
            requestTimeoutMs = SHORT_MS,
            maxRetries = 1,
            retryBaseDelayMs = 1,
        )

    /** Production timeouts (a loaded CI host can take >200 ms for a first request), but no wait between retries. */
    private val noWaitPolicy = TerrainHttpPolicy(retryBaseDelayMs = 1)

    @Test
    fun aServerThatNeverRepliesFailsTheTileWithinTheTimeout() = runTest(timeout = GUARD) {
        val silent = MockEngine { awaitCancellation() }
        val tiles = MapterhornTiles(terrainHttpClient(silent, fastPolicy), store = null)

        assertFails { tiles.bytes(12, 655, 1430) }
    }

    @Test
    fun aTransientServerErrorIsRetried() = runTest(timeout = GUARD) {
        var requests = 0
        val flaky = MockEngine {
            requests++
            if (requests == 1) respondError(HttpStatusCode.ServiceUnavailable) else respond(byteArrayOf(4, 2))
        }
        val tiles = MapterhornTiles(terrainHttpClient(flaky, noWaitPolicy), store = null)

        assertContentEquals(byteArrayOf(4, 2), tiles.bytes(12, 655, 1430))
        assertEquals(2, requests)
    }

    @Test
    fun requestsCarryTheMeshtasticUserAgent() = runTest(timeout = GUARD) {
        var userAgent: String? = null
        val recording = MockEngine { request ->
            userAgent = request.headers[HttpHeaders.UserAgent]
            respondError(HttpStatusCode.NotFound)
        }

        MapterhornTiles(terrainHttpClient(recording, noWaitPolicy), store = null).bytes(12, 655, 1430)

        assertTrue(userAgent.orEmpty().startsWith("Meshtastic"), "User-Agent was $userAgent")
    }

    private companion object {
        const val SHORT_MS = 200L
        val GUARD = 30.seconds
    }
}
