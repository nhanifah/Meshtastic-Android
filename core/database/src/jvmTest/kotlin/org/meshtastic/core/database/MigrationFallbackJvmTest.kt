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

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import org.meshtastic.core.database.MeshtasticDatabase.Companion.configureCommon
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A database written by a newer build (a beta, then a downgrade to stable through F-Droid or Obtainium) has a
 * `user_version` this build has no migration for. Opening it must fail loudly and leave every row on disk, never drop
 * and recreate the tables underneath the user.
 */
class MigrationFallbackJvmTest {
    private val fileSystem = FileSystem.SYSTEM
    private val dir: Path = Files.createTempDirectory("meshtastic-fallback").toOkioPath()

    @AfterTest
    fun cleanUp() {
        fileSystem.deleteRecursively(dir)
    }

    private fun open(file: Path): MeshtasticDatabase =
        Room.databaseBuilder<MeshtasticDatabase>(
            name = file.toString(),
            factory = { MeshtasticDatabaseConstructor.initialize() },
        )
            .configureCommon()
            .setDriver(BundledSQLiteDriver())
            .build()

    private fun openAndQuery(file: Path) {
        val db = open(file)
        try {
            runBlocking { db.nodeInfoDao().getMyNodeEntity() }
        } finally {
            db.close()
        }
    }

    private fun seedRowsAndStampVersion(file: Path, rows: Int, version: Int) {
        openAndQuery(file)
        BundledSQLiteDriver().open(file.toString()).use { connection ->
            repeat(rows) { num ->
                connection.execSQL("INSERT INTO metadata (num, proto, timestamp) VALUES ($num, x'00', 1)")
            }
            connection.execSQL("PRAGMA user_version = $version")
        }
    }

    private fun countRows(file: Path, table: String): Long =
        BundledSQLiteDriver().open(file.toString()).use { connection ->
            connection.prepare("SELECT count(*) FROM $table").use {
                it.step()
                it.getLong(0)
            }
        }

    @Test
    fun `a database from a newer build fails to open and keeps its rows`() {
        val file = dir / "downgraded.db"
        seedRowsAndStampVersion(file, rows = 3, version = NEWER_BUILD_VERSION)

        val failure =
            assertFailsWith<IllegalStateException> { openAndQuery(file) }

        assertTrue("migration" in failure.message.orEmpty().lowercase(), failure.message)
        assertEquals(3, countRows(file, "metadata"))
    }

    private companion object {
        const val NEWER_BUILD_VERSION = 999
    }
}
