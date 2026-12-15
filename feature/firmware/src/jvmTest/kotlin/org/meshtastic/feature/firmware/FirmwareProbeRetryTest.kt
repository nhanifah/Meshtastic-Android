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
package org.meshtastic.feature.firmware

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.network.configureDefaultRetry
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A dead firmware mirror must fail fast (MF-13). The retriever probes up to four candidate URLs per update, each with a
 * HEAD and a manifest GET; under the shared client's retry policy (3 retries, exponential backoff) every probe of an
 * unreachable host costs ~14 s of backoff alone before the next fallback is even tried.
 *
 * The handler works on real IO threads, so the retry backoff is real time — which is exactly what is being measured.
 */
class FirmwareProbeRetryTest {
    private val calls = AtomicInteger()
    private val deadMirror = MockEngine {
        calls.incrementAndGet()
        throw IOException("connection refused")
    }
    private val failingMirror = MockEngine {
        calls.incrementAndGet()
        respondError(HttpStatusCode.ServiceUnavailable)
    }
    private val clients = mutableListOf<HttpClient>()

    @AfterTest fun tearDown() = clients.forEach { it.close() }

    private fun handlerOn(engine: MockEngine): JvmFirmwareFileHandler {
        val client = HttpClient(engine) { install(HttpRequestRetry) { configureDefaultRetry() } }
        clients += client
        return JvmFirmwareFileHandler(client)
    }

    @Test
    fun `a HEAD probe of an unreachable mirror is tried once and fails fast`() = runTest(timeout = 30.seconds) {
        val started = TimeSource.Monotonic.markNow()

        assertFalse(handlerOn(deadMirror).checkUrlExists(URL))

        assertEquals(1, calls.get(), "a mirror probe must not be retried")
        assertTrue(started.elapsedNow() < FAST, "probe took ${started.elapsedNow()}")
    }

    @Test
    fun `a HEAD probe answered with 5xx is tried once`() = runTest(timeout = 30.seconds) {
        assertFalse(handlerOn(failingMirror).checkUrlExists(URL))

        assertEquals(1, calls.get(), "a mirror probe must not be retried")
    }

    @Test
    fun `a manifest fetch from an unreachable mirror is tried once and fails fast`() = runTest(timeout = 30.seconds) {
        val started = TimeSource.Monotonic.markNow()

        assertNull(handlerOn(deadMirror).fetchText(URL))

        assertEquals(1, calls.get(), "a manifest probe must not be retried")
        assertTrue(started.elapsedNow() < FAST, "manifest fetch took ${started.elapsedNow()}")
    }

    private companion object {
        const val URL = "https://release.meshtastic.org/2.7.17/firmware-heltec-v3-2.7.17.mt.json"

        /** Well under the shared policy's first backoff step (2 s), so a single retry fails the assertion. */
        val FAST = 1.5.seconds
    }
}
