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

import dev.mokkery.MockMode
import dev.mokkery.matcher.any
import dev.mokkery.mock
import dev.mokkery.verify
import dev.mokkery.verify.VerifyMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.ble.BleConnection
import org.meshtastic.core.ble.BleConnectionFactory
import org.meshtastic.core.ble.BleConnectionState
import org.meshtastic.core.ble.BleDevice
import org.meshtastic.core.ble.DisconnectReason
import org.meshtastic.core.ble.isBlePermissionFailure
import org.meshtastic.core.repository.RadioInterfaceService
import org.meshtastic.core.testing.FakeBleConnection
import org.meshtastic.core.testing.FakeBleConnectionFactory
import org.meshtastic.core.testing.FakeBleDevice
import org.meshtastic.core.testing.FakeBleScanner
import org.meshtastic.core.testing.FakeBluetoothRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * TR-06: a revoked Bluetooth permission makes every connect throw `SecurityException`. Retrying cannot fix that, so the
 * transport must report a permanent disconnect (with a message for the user) instead of backing off forever.
 */
class BlePermissionFailureJvmTest {

    private val scanner = FakeBleScanner()
    private val bluetoothRepository = FakeBluetoothRepository()
    private val connection = FakeBleConnection()
    private val service: RadioInterfaceService = mock(MockMode.autofill)
    private val address = "00:11:22:33:44:55"

    @BeforeTest
    fun setup() {
        bluetoothRepository.setHasPermissions(true)
        bluetoothRepository.setBluetoothEnabled(true)
    }

    private suspend fun CoroutineScope.transport(factory: BleConnectionFactory): BleRadioTransport {
        val device = FakeBleDevice(address = address, name = "Test Device")
        bluetoothRepository.bond(device)
        scanner.emitDevice(device)
        return newTransport(factory)
    }

    private fun CoroutineScope.newTransport(factory: BleConnectionFactory) = BleRadioTransport(
        scope = this,
        scanner = scanner,
        bluetoothRepository = bluetoothRepository,
        connectionFactory = factory,
        callback = service,
        address = address,
    )

    @Test
    fun `SecurityException from connect is a permanent disconnect and is not retried`() = runTest {
        connection.connectException = SecurityException("Need android.permission.BLUETOOTH_CONNECT")
        val bleTransport = transport(FakeBleConnectionFactory(connection))
        bleTransport.start()
        try {
            advanceTimeBy(LONG_OUTAGE_MS)

            verify { service.onDisconnect(isPermanent = true, errorMessage = any()) }
            assertEquals(1, connection.connectAndAwaitCalls, "a permission failure must not be retried")
        } finally {
            bleTransport.close()
        }
    }

    @Test
    fun `permission failure carried in ConnectionFailed state is permanent`() = runTest {
        val permissionDenied = SecurityException("Need android.permission.BLUETOOTH_CONNECT")
        val factory =
            object : BleConnectionFactory {
                override fun create(scope: CoroutineScope, tag: String): BleConnection =
                    object : BleConnection by connection {
                        override suspend fun connectAndAwait(device: BleDevice, timeout: Duration): BleConnectionState =
                            BleConnectionState.Disconnected(DisconnectReason.ConnectionFailed(permissionDenied))
                    }
            }
        val bleTransport = transport(factory)
        bleTransport.start()
        try {
            advanceTimeBy(LONG_OUTAGE_MS)

            verify { service.onDisconnect(isPermanent = true, errorMessage = any()) }
        } finally {
            bleTransport.close()
        }
    }

    @Test
    fun `ordinary connect failures stay transient`() = runTest {
        connection.connectException = IllegalStateException("GATT busy")
        val bleTransport = transport(FakeBleConnectionFactory(connection))
        bleTransport.start()
        try {
            advanceTimeBy(LONG_OUTAGE_MS)

            verify(mode = VerifyMode.not) { service.onDisconnect(isPermanent = true, errorMessage = any()) }
            assertTrue(connection.connectAndAwaitCalls > 1)
        } finally {
            bleTransport.close()
        }
    }

    @Test
    fun `permission classification walks the cause chain`() {
        assertTrue(RuntimeException("wrapped", SecurityException("denied")).isBlePermissionFailure())
        assertFalse(IllegalStateException("busy").isBlePermissionFailure())
    }

    private companion object {
        const val LONG_OUTAGE_MS = 300_000L
    }
}
