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

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import dev.mokkery.MockMode
import dev.mokkery.answering.returns
import dev.mokkery.every
import dev.mokkery.mock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.data.datasource.NodeInfoReadDataSource
import org.meshtastic.core.database.DatabaseManager
import org.meshtastic.core.database.MeshtasticDatabase
import org.meshtastic.core.database.MeshtasticDatabase.Companion.configureCommon
import org.meshtastic.core.database.MeshtasticDatabaseConstructor
import org.meshtastic.core.database.di.DatabaseDataStore
import org.meshtastic.core.database.di.asDatabaseDataStore
import org.meshtastic.core.database.entity.MeshLog
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.testing.FakeMeshLogPrefs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

/**
 * Log retention must reach every device database, not only the connected one (DB-12): a device that is not connected
 * keeps its audit log (positions included) on disk, and its old rows must still age out.
 */
class MeshLogRetentionAllDatabasesTest {
    // Real dispatchers: Room runs DAO calls on its own threads, which a virtual-time withDb deadline cannot wait for.
    private val dispatchers = CoroutineDispatchers(main = Dispatchers.IO, io = Dispatchers.IO, default = Dispatchers.Default)
    private lateinit var tmpDir: Path
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var datastore: DatabaseDataStore

    @BeforeTest
    fun setUp() {
        tmpDir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "retentionAllDbs-${Uuid.random()}"
        FileSystem.SYSTEM.createDirectories(tmpDir / "db")
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        datastore =
            PreferenceDataStoreFactory.createWithPath(
                scope = dataStoreScope,
                produceFile = { tmpDir / "test.preferences_pb" },
            )
                .asDatabaseDataStore()
    }

    @AfterTest
    fun tearDown() = runBlocking {
        dataStoreScope.coroutineContext[Job]?.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(tmpDir)
    }

    @Test
    fun retentionPrunesOldLogsInEveryDeviceDatabase() = runBlocking {
        val old = nowMillis - 60.days.inWholeMilliseconds
        val recent = nowMillis
        val seeding = FileDatabaseManager(datastore, dispatchers, tmpDir / "db")
        try {
            for (device in listOf(DEVICE_A, DEVICE_B, DEVICE_C)) {
                seeding.switchActiveDatabase(device)
                seeding.currentDb.value.seedLogs(old, recent)
            }
        } finally {
            seeding.close()
        }

        // A has an open but inactive pool, B is active, C is only a file on disk (never opened this session).
        val manager = FileDatabaseManager(datastore, dispatchers, tmpDir / "db")
        try {
            manager.switchActiveDatabase(DEVICE_A)
            manager.switchActiveDatabase(DEVICE_B)
            val prefs = FakeMeshLogPrefs().apply { setLoggingEnabled(true) }
            val nodeInfo = mock<NodeInfoReadDataSource>(MockMode.autofill)
            every { nodeInfo.myNodeInfoFlow() } returns MutableStateFlow(null)
            val repository = MeshLogRepositoryImpl(manager, dispatchers, prefs, nodeInfo)

            repository.deleteLogsOlderThan(RETENTION_DAYS)

            assertEquals(listOf("recent"), manager.currentDb.value.logUuids(), "active device B")
            manager.switchActiveDatabase(DEVICE_A)
            assertEquals(listOf("recent"), manager.currentDb.value.logUuids(), "inactive cached device A")
            manager.switchActiveDatabase(DEVICE_C)
            assertEquals(listOf("recent"), manager.currentDb.value.logUuids(), "device C with no open pool")
        } finally {
            manager.close()
        }
    }

    private suspend fun MeshtasticDatabase.seedLogs(old: Long, recent: Long) {
        meshLogDao().insert(MeshLog(uuid = "old", message_type = "Packet", received_date = old, raw_message = ""))
        meshLogDao().insert(MeshLog(uuid = "recent", message_type = "Packet", received_date = recent, raw_message = ""))
    }

    private suspend fun MeshtasticDatabase.logUuids(): List<String> =
        meshLogDao().getAllLogsSnapshot().map { it.uuid }.sorted()

    private class FileDatabaseManager(
        datastore: DatabaseDataStore,
        private val testDispatchers: CoroutineDispatchers,
        private val dir: Path,
    ) : DatabaseManager(datastore, testDispatchers) {
        override fun buildDatabase(dbName: String): MeshtasticDatabase = Room.databaseBuilder<MeshtasticDatabase>(
            name = (dir / "$dbName.db").toString(),
            factory = { MeshtasticDatabaseConstructor.initialize() },
        )
            .configureCommon()
            .setDriver(BundledSQLiteDriver())
            .build()

        override fun databaseFileFor(dbName: String): Path = dir / "$dbName.db"

        override fun listExistingDbNames(): List<String> = FileSystem.SYSTEM.list(dir)
            .map { it.name }
            .filter { it.endsWith(".db") }
            .map { it.removeSuffix(".db") }

        override fun createPoolLane(): CoroutineDispatcher = testDispatchers.io

        override fun applyPendingRestore(dbName: String) = Unit

        override fun deleteDatabaseFiles(dbName: String) = Unit

        override fun schedulePostSwitchMaintenance(dbName: String, db: MeshtasticDatabase) = Unit
    }

    private companion object {
        const val DEVICE_A = "x0000000000aa"
        const val DEVICE_B = "x0000000000bb"
        const val DEVICE_C = "x0000000000cc"
        const val RETENTION_DAYS = 30
    }
}
