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

import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Exponential reconnect backoff with jitter: the single configuration object for a retry loop's delays, so tests can
 * swap in a seeded [random] or [Jitter.None] instead of patching constants.
 *
 * Attempt `n` (1-based) has a ceiling of `initial * multiplier^(n-1)`, capped at [max]. The returned delay is that
 * ceiling spread by [jitter]:
 * - [Jitter.Full] — uniform in `[0, ceiling]`. For shared servers (the public MQTT broker), where many clients reconnect
 *   after the same outage and must not arrive in lockstep.
 * - [Jitter.Equal] — uniform in `[ceiling / 2, ceiling]`. For a single peer (one radio over TCP), where spreading still
 *   breaks retry synchronisation but a near-zero delay would just hammer a device that is still recovering.
 * - [Jitter.None] — exactly the ceiling. Deterministic schedules for tests.
 */
internal class ReconnectBackoff(
    val initial: Duration,
    val max: Duration,
    private val jitter: Jitter,
    private val multiplier: Int = DEFAULT_MULTIPLIER,
    private val random: Random = Random.Default,
) {
    enum class Jitter {
        None,
        Equal,
        Full,
    }

    init {
        require(initial.isPositive() && max >= initial) { "Backoff needs 0 < initial <= max" }
        require(multiplier >= 1) { "Backoff multiplier must be >= 1" }
    }

    /** The un-jittered delay for [attempt] (1-based); attempts below 1 are treated as the first. */
    fun ceiling(attempt: Int): Duration {
        var delay = initial
        repeat((attempt - 1).coerceAtLeast(0)) {
            if (delay >= max) return max
            delay *= multiplier
        }
        return minOf(delay, max)
    }

    /** The jittered delay to wait before retry [attempt] (1-based). */
    fun delayFor(attempt: Int): Duration {
        val ceilingMs = ceiling(attempt).inWholeMilliseconds
        return when (jitter) {
            Jitter.None -> ceilingMs
            Jitter.Full -> random.nextLong(from = 0, until = ceilingMs + 1)
            Jitter.Equal -> ceilingMs / 2 + random.nextLong(from = 0, until = ceilingMs - ceilingMs / 2 + 1)
        }.milliseconds
    }

    companion object {
        const val DEFAULT_MULTIPLIER = 2
    }
}
