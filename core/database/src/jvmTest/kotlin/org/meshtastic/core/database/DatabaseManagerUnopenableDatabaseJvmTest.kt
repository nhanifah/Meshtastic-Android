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
import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path
import org.meshtastic.core.database.MeshtasticDatabase.Companion.configureCommon
import org.meshtastic.core.database.di.DatabaseDataStore
import org.meshtastic.core.database.di.asDatabaseDataStore
import org.meshtastic.core.di.CoroutineDispatchers
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * A device database this build has no migration for (written by a newer build, then downgraded) fails to open since
 * DB-05. The switch must keep the original rows in a backup beside the database and start a usable empty one, instead
 * of publishing a pool whose every query throws and crash-loops the app (DB-05b).
 */
class DatabaseManagerUnopenableDatabaseJvmTest {

    private lateinit var tmpDir: Path
    private lateinit var persistentDir: Path
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var datastore: DatabaseDataStore
    private lateinit var dispatchers: CoroutineDispatchers
    private lateinit var testDispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        tmpDir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "unopenableDatabase-${Uuid.random()}"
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
    fun aDatabaseFromANewerBuildIsBackedUpAndReplacedByAUsableOne() = runTest(testDispatcher) {
        val dbFile = createDeviceDatabase()
        BundledSQLiteDriver().open(dbFile.toString()).use { connection ->
            repeat(SEEDED_ROWS) { num ->
                connection.execSQL("INSERT INTO metadata (num, proto, timestamp) VALUES ($num, x'00', 1)")
            }
            connection.execSQL("PRAGMA user_version = $NEWER_BUILD_VERSION")
        }

        val manager = FilePersistentManager(datastore, dispatchers, persistentDir)
        try {
            manager.switchActiveDatabase(ADDRESS)

            // The published pool is usable: a real DAO query succeeds on a fresh, empty database.
            assertNull(manager.currentDb.value.nodeInfoDao().getMyNodeEntity())
            assertEquals(0L, manager.currentDb.value.metadataCount())
        } finally {
            manager.close()
            runCurrent()
        }

        val backups = FileSystem.SYSTEM.list(persistentDir).filter { it.name.startsWith("${dbFile.name}.bak-") }
        val backup = backups.singleOrNull { !it.name.endsWith("-wal") && !it.name.endsWith("-shm") }
        assertTrue(backup != null, "expected one backup database, found ${backups.map { it.name }}")
        assertEquals(SEEDED_ROWS.toLong(), countRows(backup, "metadata"))
        assertEquals(NEWER_BUILD_VERSION.toLong(), userVersion(backup))
        assertTrue(
            FileSystem.SYSTEM.list(persistentDir).none { DatabaseManager.isDatabaseFileName(it.name) && ".bak-" in it.name },
            "a backup must never be listed as a device database",
        )
    }

    private suspend fun MeshtasticDatabase.metadataCount(): Long =
        useReaderConnection { connection ->
            connection.usePrepared("SELECT count(*) FROM metadata") {
                it.step()
                it.getLong(0)
            }
        }

    private fun countRows(file: Path, table: String): Long =
        BundledSQLiteDriver().open(file.toString()).use { connection ->
            connection.prepare("SELECT count(*) FROM $table").use {
                it.step()
                it.getLong(0)
            }
        }

    private fun userVersion(file: Path): Long = BundledSQLiteDriver().open(file.toString()).use { connection ->
        connection.prepare("PRAGMA user_version").use {
            it.step()
            it.getLong(0)
        }
    }

    private suspend fun TestScope.createDeviceDatabase(): Path {
        val manager = FilePersistentManager(datastore, dispatchers, persistentDir)
        manager.switchActiveDatabase(ADDRESS)
        manager.currentDb.value.metadataCount()
        val dbName = manager.builtNames.last { it != DatabaseConstants.DEFAULT_DB_NAME }
        manager.close()
        runCurrent()
        return persistentDir / "$dbName.db"
    }

    private class FilePersistentManager(
        datastore: DatabaseDataStore,
        private val testDispatchers: CoroutineDispatchers,
        private val persistentDir: Path,
    ) : DatabaseManager(datastore, testDispatchers) {
        val builtNames = mutableListOf<String>()

        override fun buildDatabase(dbName: String): MeshtasticDatabase {
            builtNames += dbName
            return Room.databaseBuilder<MeshtasticDatabase>(
                name = (persistentDir / "$dbName.db").toString(),
                factory = { MeshtasticDatabaseConstructor.initialize() },
            )
                .configureCommon()
                .setDriver(BundledSQLiteDriver())
                .build()
        }

        override fun databaseFileFor(dbName: String): Path = persistentDir / "$dbName.db"

        override fun createPoolLane(): kotlinx.coroutines.CoroutineDispatcher = testDispatchers.io

        override fun deleteDatabaseFiles(dbName: String) {
            listOf("$dbName.db", "$dbName.db-wal", "$dbName.db-shm", "$dbName.db-journal").forEach { fileName ->
                FileSystem.SYSTEM.delete(persistentDir / fileName, mustExist = false)
            }
        }

        override fun schedulePostSwitchMaintenance(dbName: String, db: MeshtasticDatabase) = Unit
    }

    private companion object {
        const val ADDRESS = "x0123456789ab"
        const val SEEDED_ROWS = 3
        const val NEWER_BUILD_VERSION = 999
    }
}
