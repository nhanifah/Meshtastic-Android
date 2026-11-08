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

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.meshtastic.core.common.util.nowMillis
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Lets a repeated event through at most once per [interval] and counts the ones in between, so a burst of refusals
 * produces one warning that says how many there were instead of one warning each.
 */
internal class RateLimitedReport(
    private val interval: Duration = DEFAULT_INTERVAL,
    private val clockMillis: () -> Long = { nowMillis },
) {
    private val lock = SynchronizedObject()
    private var lastReportMillis: Long? = null
    private var suppressed = 0
    private var recorded = 0

    /** Total events recorded, reported or not. */
    val total: Int
        get() = synchronized(lock) { recorded }

    /**
     * Records one event. Returns how many earlier events were folded into this report when it should be logged now, or
     * `null` when it falls inside the current interval and was only counted.
     */
    fun record(): Int? = synchronized(lock) {
        recorded++
        val now = clockMillis()
        val last = lastReportMillis
        if (last == null || now - last >= interval.inWholeMilliseconds) {
            lastReportMillis = now
            suppressed.also { suppressed = 0 }
        } else {
            suppressed++
            null
        }
    }

    internal companion object {
        val DEFAULT_INTERVAL = 30.seconds
    }
}
