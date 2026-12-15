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
package org.meshtastic.core.network.transport

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.di.CoroutineDispatchers
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** TR-10: the TCP reconnect loop backs off exponentially, capped at 60 s, with jitter. */
class TcpTransportBackoffTest {

    private object NoopListener : TcpTransport.Listener {
        override fun onConnected() = Unit

        override fun onDisconnected() = Unit

        override fun onPacketReceived(bytes: ByteArray) = Unit
    }

    /** Runs the real retry loop for [duration] against an attempt that always fails; returns attempt timestamps. */
    private fun TestScope.recordFailingAttempts(
        duration: kotlin.time.Duration,
        configure: TcpTransport.() -> Unit = {},
    ): List<Long> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport =
            TcpTransport(
                dispatchers = CoroutineDispatchers(io = dispatcher, main = dispatcher, default = dispatcher),
                scope = backgroundScope,
                listener = NoopListener,
            )
        val attempts = mutableListOf<Long>()
        transport.connectAttempt = {
            attempts += testScheduler.currentTime
            false
        }
        transport.configure()
        transport.start("192.0.2.1")
        advanceTimeBy(duration.inWholeMilliseconds)
        runCurrent()
        transport.stop()
        return attempts
    }

    @Test
    fun `reconnect delays never exceed the 60 s cap`() = runTest {
        val attempts =
            recordFailingAttempts(20.minutes) {
                reconnectBackoff =
                    ReconnectBackoff(1.seconds, 60.seconds, ReconnectBackoff.Jitter.Equal, random = Random(SEED))
            }
        val gaps = attempts.zipWithNext { a, b -> b - a }

        assertTrue(gaps.size >= 15, "a 20 minute outage must keep retrying, got ${gaps.size} retries")
        assertTrue(gaps.all { it <= 60_000L }, "TCP reconnect gaps must be capped at 60 s, got $gaps")
    }

    @Test
    fun `saturated reconnect delays are jittered rather than lockstep`() = runTest {
        val attempts =
            recordFailingAttempts(30.minutes) {
                reconnectBackoff =
                    ReconnectBackoff(1.seconds, 60.seconds, ReconnectBackoff.Jitter.Equal, random = Random(SEED))
            }
        val saturated = attempts.zipWithNext { a, b -> b - a }.drop(SATURATED_AFTER)

        assertTrue(saturated.size >= 10, "expected enough saturated retries, got ${saturated.size}")
        assertTrue(saturated.distinct().size > 1, "saturated gaps must vary with jitter, got $saturated")
        assertTrue(saturated.all { it in 30_000L..60_000L }, "equal jitter keeps gaps in [cap/2, cap], got $saturated")
    }

    @Test
    fun `backoff ceiling doubles from the initial delay up to the cap`() {
        val backoff = ReconnectBackoff(1.seconds, 60.seconds, ReconnectBackoff.Jitter.None)

        assertEquals(
            listOf(1, 2, 4, 8, 16, 32, 60, 60).map { it.seconds },
            (1..8).map(backoff::ceiling),
        )
        assertEquals(60.seconds, backoff.ceiling(Int.MAX_VALUE))
    }

    @Test
    fun `full jitter spreads delays across zero to the ceiling`() {
        val backoff = ReconnectBackoff(1.seconds, 30.seconds, ReconnectBackoff.Jitter.Full, random = Random(SEED))

        val delays = List(200) { backoff.delayFor(attempt = 10) }

        assertTrue(delays.all { it in 0.seconds..30.seconds })
        assertTrue(delays.any { it < 10.seconds } && delays.any { it > 20.seconds }, "delays must spread: $delays")
    }

    private companion object {
        const val SEED = 42
        const val SATURATED_AFTER = 7
    }
}
