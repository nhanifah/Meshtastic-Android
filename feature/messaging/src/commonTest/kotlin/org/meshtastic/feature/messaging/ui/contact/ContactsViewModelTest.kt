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
package org.meshtastic.feature.messaging.ui.contact

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import dev.mokkery.MockMode
import dev.mokkery.answering.calls
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.everySuspend
import dev.mokkery.matcher.any
import dev.mokkery.mock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okio.ByteString.Companion.encodeUtf8
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.ConnectionState
import org.meshtastic.core.model.ContactSettings
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.MyNodeInfo
import org.meshtastic.core.model.Node
import org.meshtastic.core.repository.ConnectionStateProvider
import org.meshtastic.core.repository.ContactMessageCounts
import org.meshtastic.core.repository.PacketRepository
import org.meshtastic.core.repository.RadioConfigRepository
import org.meshtastic.core.testing.FakeNodeRepository
import org.meshtastic.core.testing.FakeUiPrefs
import org.meshtastic.core.ui.util.SnackbarManager
import org.meshtastic.proto.ChannelSet
import org.meshtastic.proto.User
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class ContactsViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val dispatchers = CoroutineDispatchers(io = testDispatcher, main = testDispatcher, default = testDispatcher)
    private lateinit var viewModel: ContactsViewModel
    private val nodeRepository = FakeNodeRepository()
    private val packetRepository: PacketRepository = mock(MockMode.autofill)
    private val radioConfigRepository: RadioConfigRepository = mock(MockMode.autofill)
    private val connectionStateProvider: ConnectionStateProvider = mock(MockMode.autofill)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)

        every { connectionStateProvider.connectionState } returns MutableStateFlow(ConnectionState.Disconnected)
        every { packetRepository.getUnreadCountTotal() } returns MutableStateFlow(0)
        every { radioConfigRepository.channelSetFlow } returns MutableStateFlow(ChannelSet.Builder().build())
        every { packetRepository.getContactMessageCounts() } returns MutableStateFlow(emptyMap())

        viewModel =
            ContactsViewModel(
                savedStateHandle = SavedStateHandle(),
                nodeRepository = nodeRepository,
                packetRepository = packetRepository,
                snackbarManager = SnackbarManager(),
                radioConfigRepository = radioConfigRepository,
                connectionStateProvider = connectionStateProvider,
                uiPrefs = FakeUiPrefs(),
                dispatchers = dispatchers,
            )
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun testInitialization() {
        assertNotNull(viewModel)
    }

    @Test
    fun `unreadCountTotal reflects updates from repository`() = runTest(testDispatcher) {
        val countFlow = MutableStateFlow(0)
        every { packetRepository.getUnreadCountTotal() } returns countFlow

        // Re-init VM
        viewModel =
            ContactsViewModel(
                SavedStateHandle(),
                nodeRepository,
                packetRepository,
                SnackbarManager(),
                radioConfigRepository,
                connectionStateProvider,
                FakeUiPrefs(),
                dispatchers,
            )

        viewModel.unreadCountTotal.test {
            assertEquals(0, awaitItem())
            countFlow.value = 5
            assertEquals(5, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `toggleSectionCollapse flips section membership`() = runTest(testDispatcher) {
        viewModel.collapsedSections.test {
            assertEquals(emptySet(), awaitItem())

            viewModel.toggleSectionCollapse(ContactSection.CHANNELS.key)
            assertTrue(ContactSection.CHANNELS.key in awaitItem())

            viewModel.toggleSectionCollapse(ContactSection.CHANNELS.key)
            assertFalse(ContactSection.CHANNELS.key in awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `collapsedSections restores persisted state from SavedStateHandle`() = runTest(testDispatcher) {
        viewModel =
            ContactsViewModel(
                SavedStateHandle(mapOf("collapsed_contact_sections" to ContactSection.DIRECT_MESSAGES.key)),
                nodeRepository,
                packetRepository,
                SnackbarManager(),
                radioConfigRepository,
                connectionStateProvider,
                FakeUiPrefs(),
                dispatchers,
            )

        viewModel.collapsedSections.test {
            assertEquals(setOf(ContactSection.DIRECT_MESSAGES.key), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `contact settings are queried once however often the screen reads them`() = runTest(testDispatcher) {
        var subscriptions = 0
        val settings = MutableStateFlow(mapOf("0^all" to ContactSettings(contactKey = "0^all", isMuted = true)))
        every { packetRepository.getContactSettings() } returns
            flow {
                subscriptions++
                emitAll(settings)
            }
        every { packetRepository.getContacts() } returns MutableStateFlow(emptyMap())
        viewModel =
            ContactsViewModel(
                SavedStateHandle(),
                nodeRepository,
                packetRepository,
                SnackbarManager(),
                radioConfigRepository,
                connectionStateProvider,
                FakeUiPrefs(),
                dispatchers,
            )

        backgroundScope.launch { viewModel.contactList.collect {} }
        // ContactsScreen reads the settings on every recomposition; three of them here.
        repeat(SCREEN_READS) {
            backgroundScope.launch { viewModel.contactSettings.collect {} }
        }
        assertEquals(1, subscriptions, "settings table subscribed $subscriptions times")
        assertEquals(true, viewModel.contactSettings.first { it.isNotEmpty() }["0^all"]?.isMuted)
    }

    @Test
    fun `contact name follows a display name change`() = runTest(testDispatcher) {
        val peer =
            Node(
                num = 2,
                user =
                User.Builder()
                    .also { wb ->
                        wb.id = "!00000002"
                        wb.long_name = "Broadcast"
                        wb.short_name = "BC"
                    }
                    .build(),
            )
        nodeRepository.setNodes(listOf(peer))
        nodeRepository.setMyNodeInfo(
            MyNodeInfo(
                myNodeNum = 1,
                hasGPS = false,
                model = null,
                firmwareVersion = null,
                couldUpdate = false,
                shouldUpdate = false,
                currentPacketId = 0L,
                messageTimeoutMsec = 0,
                minAppVersion = 0,
                maxChannels = 8,
                hasWifi = false,
                channelUtilization = 0f,
                airUtilTx = 0f,
                deviceId = null,
            ),
        )
        nodeRepository.setMyId("!00000001")
        val dm = DataPacket(to = "!00000001", from = "!00000002", bytes = "hi".encodeUtf8(), dataType = 1)
        every { packetRepository.getContacts() } returns MutableStateFlow(mapOf("0!00000002" to dm))
        every { packetRepository.getContactSettings() } returns MutableStateFlow(emptyMap())
        viewModel =
            ContactsViewModel(
                SavedStateHandle(),
                nodeRepository,
                packetRepository,
                SnackbarManager(),
                radioConfigRepository,
                connectionStateProvider,
                FakeUiPrefs(),
                dispatchers,
            )

        viewModel.contactList.test {
            var latest = awaitItem()
            while (latest.none { it.contactKey == "0!00000002" }) latest = awaitItem()
            assertEquals("Broadcast", latest.single { it.contactKey == "0!00000002" }.longName)

            nodeRepository.setNodeDisplayName(2, "Nickname")

            var renamed = awaitItem()
            while (renamed.single { it.contactKey == "0!00000002" }.longName != "Nickname") renamed = awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `contact list counts come from one grouped query not two per conversation`() = runTest(testDispatcher) {
        nodeRepository.setMyNodeInfo(myNodeInfo())
        nodeRepository.setMyId("!00000001")
        val dms =
            (1..DM_CONTACTS).associate { i ->
                val id = "!" + (i + 1).toString(HEX).padStart(8, '0')
                "0$id" to DataPacket(to = "!00000001", from = id, bytes = "hi".encodeUtf8(), dataType = 1)
            }
        val contacts = MutableStateFlow(dms)
        every { packetRepository.getContacts() } returns contacts
        every { packetRepository.getContactSettings() } returns MutableStateFlow(emptyMap())
        every { packetRepository.getContactMessageCounts() } returns
            MutableStateFlow(dms.keys.associateWith { ContactMessageCounts(messageCount = 7, unreadCount = 2) })
        var perContactQueries = 0
        everySuspend { packetRepository.getUnreadCount(any()) } calls
            {
                perContactQueries++
                2
            }
        everySuspend { packetRepository.getMessageCount(any()) } calls
            {
                perContactQueries++
                7
            }
        viewModel =
            ContactsViewModel(
                SavedStateHandle(),
                nodeRepository,
                packetRepository,
                SnackbarManager(),
                radioConfigRepository,
                connectionStateProvider,
                FakeUiPrefs(),
                dispatchers,
            )

        viewModel.contactList.test {
            var latest = awaitItem()
            while (latest.size < DM_CONTACTS) latest = awaitItem()
            // A new message arrives: the contacts query emits again.
            val start = TimeSource.Monotonic.markNow()
            contacts.value = dms + ("0!00000002" to dms.getValue("0!00000002").copy(time = 1L))
            latest = awaitItem()
            val rebuild = start.elapsedNow()
            println(
                "ContactsViewModelTest: $DM_CONTACTS DMs, 2 list emissions -> per-contact count queries " +
                    "$perContactQueries, rebuild ${rebuild.inWholeMicroseconds} us",
            )
            assertEquals(0, perContactQueries)
            assertTrue(latest.all { it.unreadCount == 2 && it.messageCount == 7 })
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun myNodeInfo() = MyNodeInfo(
        myNodeNum = 1,
        hasGPS = false,
        model = null,
        firmwareVersion = null,
        couldUpdate = false,
        shouldUpdate = false,
        currentPacketId = 0L,
        messageTimeoutMsec = 0,
        minAppVersion = 0,
        maxChannels = 8,
        hasWifi = false,
        channelUtilization = 0f,
        airUtilTx = 0f,
        deviceId = null,
    )

    private companion object {
        const val SCREEN_READS = 3
        const val DM_CONTACTS = 120
        const val HEX = 16
    }
}
