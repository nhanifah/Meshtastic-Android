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
package org.meshtastic.core.database

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import org.meshtastic.core.database.MeshtasticDatabase.Companion.configureCommon
import org.meshtastic.core.database.di.DatabaseDataStore
import org.meshtastic.core.database.di.asDatabaseDataStore
import org.meshtastic.core.database.entity.Packet
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.NodeAddress
import org.meshtastic.proto.PortNum
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * LRU eviction bounds open connection pools, never a device's chat history (DB-06): a device that falls out of the
 * cache keeps its database file, and switching back to it shows the messages it had.
 */
class DatabaseManagerCacheEvictionJvmTest {

    private lateinit var tmpDir: Path
    private lateinit var persistentDir: Path
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var datastore: DatabaseDataStore
    private lateinit var dispatchers: CoroutineDispatchers
    private lateinit var testDispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        tmpDir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "cacheEviction-${Uuid.random()}"
        persistentDir = tmpDir / "persistent"
        FileSystem.SYSTEM.createDirectories(persistentDir)
        testDispatcher = UnconfinedTestDispatcher()
        dataStoreScope = CoroutineScope(SupervisorJob() + testDispatcher)
        datastore =
            PreferenceDataStoreFactory.createWithPath(
                scope = dataStoreScope,
                produceFile = { tmpDir / "test.preferences_pb" },
            )
                .asDatabaseDataStore()
        dispatchers = CoroutineDispatchers(testDispatcher, testDispatcher, testDispatcher)
    }

    @AfterTest
    fun tearDown() = runTest(testDispatcher) {
        dataStoreScope.coroutineContext[Job]?.cancelAndJoin()
        FileSystem.SYSTEM.deleteRecursively(tmpDir)
    }

    @Test
    fun connectingToSixDevicesKeepsTheFirstDevicesMessages() = runTest(testDispatcher) {
        val manager = FilePersistentManager(datastore, dispatchers, persistentDir)
        try {
            val addresses = (1..DEVICES).map { "x0000000000%02d".format(it) }
            manager.switchActiveDatabase(addresses.first())
            val firstDb = manager.currentDb.value
            firstDb.packetDao().insert(textPacket("hello from the first radio"))
            val firstDbName = buildDbName(addresses.first())

            addresses.drop(1).forEach { manager.switchActiveDatabase(it) }
            // The first device is the least recently used, so it is the one LRU victim over the default limit of 5.
            datastore.edit { prefs ->
                addresses.forEachIndexed { index, address ->
                    prefs[longPreferencesKey("db_last_used:${buildDbName(address)}")] = (index + 1).toLong()
                }
            }

            manager.debugEnforceCacheLimit()

            assertTrue(firstDb in manager.closedDatabases, "eviction must still close the LRU device's pool")
            assertTrue(
                FileSystem.SYSTEM.exists(persistentDir / "$firstDbName.db"),
                "eviction must keep the evicted device's database file",
            )
            assertEquals(DEVICES, manager.cachedDeviceDbCount(), "every device database is still on disk")

            manager.switchActiveDatabase(addresses.first())
            val reopened = manager.currentDb.value
            assertTrue(reopened !== firstDb, "switching back opens a new pool on the kept file")
            assertEquals(1, reopened.packetDao().getMessageCount(CONTACT))
        } finally {
            manager.close()
            runCurrent()
        }
    }

    private fun textPacket(text: String) = Packet(
        uuid = 0L,
        myNodeNum = 0,
        port_num = PortNum.TEXT_MESSAGE_APP.value,
        contact_key = CONTACT,
        received_time = 1L,
        read = true,
        data =
        DataPacket(
            to = NodeAddress.ID_BROADCAST,
            bytes = text.encodeToByteArray().toByteString(),
            dataType = PortNum.TEXT_MESSAGE_APP.value,
        ),
        messageText = text,
    )

    private class FilePersistentManager(
        datastore: DatabaseDataStore,
        private val testDispatchers: CoroutineDispatchers,
        private val persistentDir: Path,
    ) : DatabaseManager(datastore, testDispatchers) {
        val closedDatabases = mutableListOf<MeshtasticDatabase>()

        override fun buildDatabase(dbName: String): MeshtasticDatabase = Room.databaseBuilder<MeshtasticDatabase>(
            name = (persistentDir / "$dbName.db").toString(),
            factory = { MeshtasticDatabaseConstructor.initialize() },
        )
            .configureCommon()
            .setDriver(BundledSQLiteDriver())
            .build()

        override fun databaseFileFor(dbName: String): Path = persistentDir / "$dbName.db"

        override fun listExistingDbNames(): List<String> = FileSystem.SYSTEM.list(persistentDir)
            .map { it.name }
            .filter { DatabaseManager.isDatabaseFileName(it) }
            .map { it.removeSuffix(".db") }
            .distinct()

        override fun closeDatabase(database: MeshtasticDatabase) {
            closedDatabases += database
            super.closeDatabase(database)
        }

        override fun createPoolLane(): kotlinx.coroutines.CoroutineDispatcher = testDispatchers.io

        override fun deleteDatabaseFiles(dbName: String) {
            listOf("$dbName.db", "$dbName.db-wal", "$dbName.db-shm", "$dbName.db-journal").forEach { fileName ->
                FileSystem.SYSTEM.delete(persistentDir / fileName, mustExist = false)
            }
        }

        override fun schedulePostSwitchMaintenance(dbName: String, db: MeshtasticDatabase) = Unit
    }

    private companion object {
        const val DEVICES = 6
        const val CONTACT = "0!broadcast"
    }
}
