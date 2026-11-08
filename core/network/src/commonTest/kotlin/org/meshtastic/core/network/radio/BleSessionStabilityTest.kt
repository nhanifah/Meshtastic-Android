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
package org.meshtastic.core.network.radio

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * TR-03: a BLE session counts as stable only after a long uptime, and never when it ended with an internal failure.
 *
 * With the old 5 s threshold a link that dropped every 6–20 s reset the failure counter on each drop and reconnected
 * every ~3 s forever, with no backoff.
 */
class BleSessionStabilityTest {

    @Test
    fun `sessions that keep dropping after 6 s back off 5 then 10 then 20 s and signal transient`() = runTest {
        val policy = BleReconnectPolicy(maxFailures = Int.MAX_VALUE)
        val attemptTimes = mutableListOf<Long>()
        var transientSignals = 0

        val job = launch {
            policy.execute(
                attempt = {
                    attemptTimes += testScheduler.currentTime
                    delay(SESSION)
                    BleReconnectPolicy.Outcome.Disconnected(
                        wasStable = policy.isStableSession(SESSION, internalFailure = null),
                        wasIntentional = false,
                    )
                },
                onTransientDisconnect = { transientSignals++ },
                onPermanentDisconnect = {},
            )
        }
        advanceTimeBy(2.minutes.inWholeMilliseconds)
        job.cancel()

        val settleMs = BleReconnectPolicy.DEFAULT_SETTLE_DELAY.inWholeMilliseconds
        val gaps = attemptTimes.zipWithNext { a, b -> b - a }.take(3)
        // Each gap is the 6 s session, the backoff, then the settle delay before the next attempt.
        assertEquals(
            listOf(5_000L, 10_000L, 20_000L).map { SESSION.inWholeMilliseconds + it + settleMs },
            gaps,
            "short sessions must escalate the backoff instead of reconnecting immediately",
        )
        assertTrue(transientSignals >= 1, "the failure threshold must surface a transient disconnect")
    }

    @Test
    fun `stability needs about a minute of uptime`() {
        val policy = BleReconnectPolicy()

        assertFalse(policy.isStableSession(20.seconds, internalFailure = null))
        assertFalse(policy.isStableSession(59.seconds, internalFailure = null))
        assertTrue(policy.isStableSession(60.seconds, internalFailure = null))
    }

    @Test
    fun `a session that ended with an internal failure is never stable`() {
        val policy = BleReconnectPolicy()

        assertFalse(policy.isStableSession(10.minutes, internalFailure = IllegalStateException("write failed")))
    }

    private companion object {
        val SESSION = 6.seconds
    }
}
