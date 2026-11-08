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
package org.meshtastic.feature.map.terrain

import ch.poole.geo.pmtiles.HttpUrlConnectionChannel
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** MF-03: a terrain range request against a server that accepts but never answers must fail, not block forever. */
class TimedHttpRangeChannelTest {

    /** Accepts connections and never answers — a stalled CDN edge or a captive Wi-Fi. */
    private val server = ServerSocket(0, 0, InetAddress.getLoopbackAddress())
    private val accepted = CopyOnWriteArrayList<Socket>()
    private val acceptor = thread(isDaemon = true) { runCatching { while (true) accepted += server.accept() } }
    private val url = URI("http://127.0.0.1:${server.localPort}/planet.pmtiles").toURL()

    @AfterTest
    fun tearDown() {
        server.close()
        accepted.forEach { it.close() }
        acceptor.join(JOIN_MS)
    }

    @Test
    fun `the library channel without timeouts is still blocked on a silent server`() {
        // Characterizes the defect the timed channel fixes: HttpURLConnection's default read timeout is infinite.
        val finished = AtomicBoolean(false)
        val reader =
            thread(isDaemon = true) {
                runCatching { HttpUrlConnectionChannel(url).read(ByteBuffer.allocate(BUFFER_BYTES), 0) }
                finished.set(true)
            }
        reader.join(STILL_BLOCKED_AFTER_MS)

        assertTrue(!finished.get(), "the untimed channel returned instead of blocking")
    }

    @Test
    fun `a silent server fails the read within the read timeout`() {
        val channel = TimedHttpRangeChannel(url, connectTimeoutMs = TIMEOUT_MS, readTimeoutMs = TIMEOUT_MS)
        val started = System.nanoTime()

        assertFailsWith<SocketTimeoutException> { channel.read(ByteBuffer.allocate(BUFFER_BYTES), 0) }

        val elapsedMs = (System.nanoTime() - started) / NANOS_PER_MS
        assertTrue(elapsedMs < STILL_BLOCKED_AFTER_MS, "took $elapsedMs ms")
    }

    private companion object {
        const val TIMEOUT_MS = 200
        const val STILL_BLOCKED_AFTER_MS = 1_500L
        const val JOIN_MS = 1_000L
        const val BUFFER_BYTES = 16
    }
}

private const val NANOS_PER_MS = 1_000_000L
