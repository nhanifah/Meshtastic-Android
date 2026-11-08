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

import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.ble.BleConnectionFactory
import org.meshtastic.core.ble.BleScanner
import org.meshtastic.core.common.state.RadioOperationLock
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.DeviceHardware
import org.meshtastic.core.model.FirmwareRelease
import org.meshtastic.core.repository.FirmwareUpdateStatusRepository
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.RadioController
import org.meshtastic.feature.firmware.ota.DefaultEsp32OtaUpdateEnvironment
import org.meshtastic.feature.firmware.ota.Esp32OtaUpdateHandler
import org.meshtastic.feature.firmware.ota.dfu.SecureDfuHandler
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * On Android, MeshService stays in the foreground and holds its OperationWakeLock exactly while [RadioOperationLock]
 * has a holder (MF-08). So every firmware transfer must run inside that lock, or a backgrounded, screen-off flash loses
 * its process priority and CPU. This pins the firmware side of that contract.
 *
 * jvmTest rather than commonTest: the real USB handler logs through Kermit, which reaches the stubbed
 * `android.util.Log` on the Android host-test target.
 */
class FirmwareUpdateKeepAliveContractTest {
    private val fileHandler: FirmwareFileHandler = mock(MockMode.autofill)
    private val radioController: RadioController = mock(MockMode.autofill)
    private val nodeRepository: NodeRepository = mock(MockMode.autofill)
    private val bleScanner: BleScanner = mock(MockMode.autofill)
    private val bleConnectionFactory: BleConnectionFactory = mock(MockMode.autofill)
    private val firmwareRetriever = FirmwareRetriever(fileHandler)
    private val dispatchers =
        CoroutineDispatchers(
            io = Dispatchers.Unconfined,
            main = Dispatchers.Unconfined,
            default = Dispatchers.Unconfined,
        )

    private val serialAddress = "s/dev/ttyUSB0"
    private val lock = RadioOperationLock()

    private val manager =
        DefaultFirmwareUpdateManager(
            radioPrefs = mock(MockMode.autofill) { every { devAddr } returns MutableStateFlow(serialAddress) },
            secureDfuHandler =
            SecureDfuHandler(
                firmwareRetriever = firmwareRetriever,
                firmwareFileHandler = fileHandler,
                radioController = radioController,
                bleScanner = bleScanner,
                bleConnectionFactory = bleConnectionFactory,
                dispatchers = dispatchers,
            ),
            usbUpdateHandler = UsbUpdateHandler(firmwareRetriever, radioController, nodeRepository),
            esp32OtaUpdateHandler =
            Esp32OtaUpdateHandler(
                firmwareRetriever = firmwareRetriever,
                firmwareFileHandler = fileHandler,
                radioController = radioController,
                nodeRepository = nodeRepository,
                firmwareUpdateStatusRepository = FirmwareUpdateStatusRepository(),
                environment = DefaultEsp32OtaUpdateEnvironment(),
                bleScanner = bleScanner,
                bleConnectionFactory = bleConnectionFactory,
                dispatchers = dispatchers,
            ),
            radioOperationLock = lock,
        )

    @Test
    fun `a firmware update runs while the radio operation lock is held`() = runTest {
        val heldDuringUpdate = mutableListOf<Boolean>()

        manager.startUpdate(
            release = FirmwareRelease(id = "v2.7.17"),
            hardware = DeviceHardware(hwModelSlug = "RAK4631", platformioTarget = "rak4631", architecture = "nrf52840"),
            address = serialAddress,
            updateState = { heldDuringUpdate += lock.isActive },
            firmwareUri = null,
        )

        assertTrue(heldDuringUpdate.isNotEmpty(), "the handler reports progress during the update")
        assertTrue(heldDuringUpdate.all { it }, "every progress report must happen under the radio operation lock")
        assertFalse(lock.isActive, "the lock is released once the update ends")
    }
}
