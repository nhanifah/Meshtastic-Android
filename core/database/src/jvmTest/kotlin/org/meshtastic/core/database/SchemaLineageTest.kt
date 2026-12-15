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

import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SchemaLineageTest {

    private val schemaDir = File("schemas/${MeshtasticDatabase::class.qualifiedName}")

    private val dbFile = File.createTempFile("meshtastic-lineage", ".db").apply { delete() }

    @AfterTest
    fun cleanUp() {
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
    }

    /** The hashes in [SchemaLineage.IDENTITY_HASHES] are the exported ones, and a new export must be listed. */
    @Test
    fun hashesMatchEveryExportedSchemaFromTheDivergence() {
        val exported =
            schemaDir
                .listFiles { f -> f.extension == "json" }!!
                .map { Json.parseToJsonElement(it.readText()).jsonObject }
                .associate { schema ->
                    val database = schema.getValue("database").jsonObject
                    database.getValue("version").jsonPrimitive.int to
                        database.getValue("identityHash").jsonPrimitive.content
                }
                .filterKeys { it >= SchemaLineage.FIRST_DIVERGED_VERSION }

        assertEquals(exported, SchemaLineage.IDENTITY_HASHES)
    }

    @Test
    fun onlyAKnownVersionWithAnotherHashIsForeign() {
        val v71 = SchemaLineage.IDENTITY_HASHES.getValue(71)
        assertFalse(SchemaLineage.isForeign(SchemaStamp(71, v71)))
        // Upstream Meshtastic's own v71, the file a Windows desktop user was stuck on.
        assertTrue(SchemaLineage.isForeign(SchemaStamp(71, "63e72a5627e615f359ab3e4a25a53c65")))
        assertTrue(SchemaLineage.isForeign(SchemaStamp(68, "2ad95edf00000000000000000000000")))
        // Shared history migrates; a newer version is a downgrade; no hash means Room never finished creating it.
        assertFalse(SchemaLineage.isForeign(SchemaStamp(67, "anything")))
        assertFalse(SchemaLineage.isForeign(SchemaStamp(500, "anything")))
        assertFalse(SchemaLineage.isForeign(SchemaStamp(71, null)))
    }

    @Test
    fun readsTheStampRoomWrote() = runTest {
        val latest = SchemaLineage.IDENTITY_HASHES.keys.max()
        createRoomDatabase(latest)

        val stamp = SchemaLineage.readStamp(dbFile.path)

        assertEquals(SchemaStamp(latest, SchemaLineage.IDENTITY_HASHES.getValue(latest)), stamp)
        assertFalse(SchemaLineage.isForeign(stamp!!))
    }

    @Test
    fun detectsAFileStampedByAnotherLine() = runTest {
        createRoomDatabase(71)
        BundledSQLiteDriver().open(dbFile.path).let { connection ->
            connection.execSQL("UPDATE room_master_table SET identity_hash = '63e72a5627e615f359ab3e4a25a53c65'")
            connection.close()
        }

        assertTrue(SchemaLineage.isForeign(SchemaLineage.readStamp(dbFile.path)!!))
    }

    @Test
    fun aPlainSqliteFileHasNoHash() {
        BundledSQLiteDriver().open(dbFile.path).let { connection ->
            connection.execSQL("CREATE TABLE t(x)")
            connection.close()
        }

        assertEquals(SchemaStamp(0, null), SchemaLineage.readStamp(dbFile.path))
    }

    @Test
    fun aFileThatIsNotADatabaseHasNoStamp() {
        dbFile.writeText("not a database at all, just some text that is long enough to fill a header")

        assertNull(SchemaLineage.readStamp(dbFile.path))
    }

    private suspend fun createRoomDatabase(version: Int) {
        MigrationTestHelper(
            schemaDirectoryPath = Path("schemas"),
            databasePath = dbFile.toPath(),
            driver = BundledSQLiteDriver(),
            databaseClass = MeshtasticDatabase::class,
            databaseFactory = { MeshtasticDatabaseConstructor.initialize() },
        )
            .createDatabase(version)
            .close()
    }
}
