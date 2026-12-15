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
import kotlin.time.Duration.Companion.milliseconds

/**
 * Remembers when this process last released a GATT session per BLE address.
 *
 * [BleReconnectPolicy]'s settle delay exists so the firmware can drop its side of the *previous* GATT session before
 * the next connect. A transport is recreated for every service-level restart, so the instance itself cannot tell a
 * reconnect from a first connect; this process-wide record can. A connect with no recent release (cold start, a device
 * picked for the first time, Bluetooth re-enabled long after the old link died) skips the settle entirely, and a quick
 * restart waits only for the part of the settle that has not elapsed yet.
 *
 * Bounded to [capacity] addresses (oldest evicted first); a user only ever cycles between a handful of radios.
 */
internal class GattReleaseTracker(
    private val clockMillis: () -> Long = { nowMillis },
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val lock = SynchronizedObject()
    private val releases = LinkedHashMap<String, Long>()

    fun recordRelease(address: String) {
        val key = address.uppercase()
        val now = clockMillis()
        synchronized(lock) {
            releases.remove(key)
            releases[key] = now
            while (releases.size > capacity) releases.remove(releases.keys.first())
        }
    }

    /** The part of [settle] still owed to the last GATT release for [address]; zero when there was none recently. */
    fun remainingSettle(address: String, settle: Duration): Duration {
        val releasedAt = synchronized(lock) { releases[address.uppercase()] } ?: return Duration.ZERO
        val elapsed = (clockMillis() - releasedAt).coerceAtLeast(0).milliseconds
        return (settle - elapsed).coerceAtLeast(Duration.ZERO)
    }

    companion object {
        private const val DEFAULT_CAPACITY = 8

        /** Shared across transport instances, which the service recreates on every restart. */
        val shared = GattReleaseTracker()
    }
}
