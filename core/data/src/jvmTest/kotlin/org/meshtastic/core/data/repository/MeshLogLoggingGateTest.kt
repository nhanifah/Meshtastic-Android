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
package org.meshtastic.core.data.repository

import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.meshtastic.core.data.datasource.NodeInfoReadDataSource
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.MeshLog
import org.meshtastic.core.repository.MeshLogCleanupPolicy
import org.meshtastic.core.repository.MeshLogPrefs
import org.meshtastic.core.testing.FakeDatabaseProvider
import org.meshtastic.proto.FromRadio
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The user's "logging off" choice must hold from the first packet (DB-11). The prefs' `loggingEnabled` StateFlow starts
 * at its default (`true`) until DataStore's first read completes, so a packet that arrives during startup used to be
 * written to the audit log — positions included — even though the persisted setting is `false`.
 */
class MeshLogLoggingGateTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val dispatchers = CoroutineDispatchers(main = testDispatcher, io = testDispatcher, default = testDispatcher)
    private val dbProvider = FakeDatabaseProvider()

    @AfterTest
    fun tearDown() {
        dbProvider.close()
    }

    @Test
    fun aPacketArrivingBeforePrefsLoadIsNotLoggedWhenLoggingIsOff() = runTest(testDispatcher) {
        val prefs = SlowMeshLogPrefs(persistedLoggingEnabled = false)
        val nodeInfo = mock<NodeInfoReadDataSource>(MockMode.autofill)
        every { nodeInfo.myNodeInfoFlow() } returns MutableStateFlow(null)
        val repository = MeshLogRepositoryImpl(dbProvider, dispatchers, prefs, nodeInfo)

        val insert = launch { repository.insert(log("startup-packet")) }
        prefs.finishLoad()
        insert.join()

        assertEquals(0, dbProvider.currentDb.value.meshLogDao().getAllLogsSnapshot().size)
    }

    @Test
    fun aPacketIsLoggedWhenThePersistedSettingIsOn() = runTest(testDispatcher) {
        val prefs = SlowMeshLogPrefs(persistedLoggingEnabled = true)
        val nodeInfo = mock<NodeInfoReadDataSource>(MockMode.autofill)
        every { nodeInfo.myNodeInfoFlow() } returns MutableStateFlow(null)
        val repository = MeshLogRepositoryImpl(dbProvider, dispatchers, prefs, nodeInfo)

        val insert = launch { repository.insert(log("packet")) }
        prefs.finishLoad()
        insert.join()

        assertEquals(1, dbProvider.currentDb.value.meshLogDao().getAllLogsSnapshot().size)
    }

    private fun log(uuid: String) = MeshLog(
        uuid = uuid,
        message_type = "Packet",
        received_date = 1L,
        raw_message = "",
        fromRadio = FromRadio.Builder().build(),
    )

    /**
     * Mirrors `MeshLogPrefsImpl` with a DataStore whose first read is slow: the StateFlows show their defaults until
     * [finishLoad], and the persisted read suspends until then.
     */
    private class SlowMeshLogPrefs(private val persistedLoggingEnabled: Boolean) : MeshLogPrefs {
        private val loaded = CompletableDeferred<Unit>()
        override val retentionDays: StateFlow<Int> = MutableStateFlow(MeshLogPrefs.DEFAULT_RETENTION_DAYS)
        override val loggingEnabled = MutableStateFlow(true)

        fun finishLoad() {
            loggingEnabled.value = persistedLoggingEnabled
            loaded.complete(Unit)
        }

        override fun setRetentionDays(days: Int) = Unit

        override fun setLoggingEnabled(enabled: Boolean) = Unit

        override suspend fun awaitCleanupPolicy(): MeshLogCleanupPolicy {
            loaded.await()
            return MeshLogCleanupPolicy(persistedLoggingEnabled, MeshLogPrefs.DEFAULT_RETENTION_DAYS)
        }
    }
}
