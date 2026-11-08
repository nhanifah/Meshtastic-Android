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

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** Timeout handling behind [KableBleConnection.connectAndAwait] (CC-03). */
class BleTimeoutsTest {

    // region CC-03: connectAndAwait must not swallow a caller's timeout

    @Test
    fun `own connect timeout is reported as a Timeout disconnect`() = runTest {
        val state = connectWithin(10.seconds) { awaitCancellation() }

        assertEquals(BleConnectionState.Disconnected(DisconnectReason.Timeout), state)
    }

    @Test
    fun `a shorter outer timeout propagates instead of becoming a disconnect state`() = runTest {
        var continuedAfterConnect = false

        val result =
            withTimeoutOrNull(1.seconds) {
                connectWithin(10.seconds) { awaitCancellation() }
                continuedAfterConnect = true
                "completed"
            }

        assertNull(result, "the caller's own timeout must win")
        assertFalse(continuedAfterConnect, "the caller's code must not keep running after its timeout fired")
    }

    // endregion
}
