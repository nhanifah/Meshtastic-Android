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
package org.meshtastic.core.ble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration

/**
 * Runs [connect] within [timeout] and reports the outcome as a [BleConnectionState].
 *
 * Only *our own* timeout becomes [DisconnectReason.Timeout]. A `TimeoutCancellationException` is also what a caller's
 * shorter outer `withTimeout` throws through us; `ensureActive()` rethrows that one, so the caller's deadline is not
 * turned into a disconnect state its code keeps running after (CC-03).
 */
// The caller's cancellation is rethrown by ensureActive(); only our own deadline is mapped to a state.
@Suppress("TooGenericExceptionCaught", "SwallowedException", "SuspendFunSwallowedCancellation")
internal suspend fun connectWithin(timeout: Duration, connect: suspend () -> Unit): BleConnectionState = try {
    withTimeout(timeout) {
        connect()
        BleConnectionState.Connected
    }
} catch (_: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    BleConnectionState.Disconnected(DisconnectReason.Timeout)
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    BleConnectionState.Disconnected(DisconnectReason.ConnectionFailed)
}
