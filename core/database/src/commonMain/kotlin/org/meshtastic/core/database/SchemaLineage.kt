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

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import co.touchlab.kermit.Logger

/** The schema version and Room identity hash stamped in a database file. */
data class SchemaStamp(val version: Int, val identityHash: String?)

/**
 * Tells this build's schema line apart from upstream Meshtastic's.
 *
 * The two lines share every schema up to [FIRST_DIVERGED_VERSION]; from there each numbers its own, different schemas
 * with the same versions. Room trusts the number: it skips migrations for a file already at its version and then fails
 * every query on the identity hash, and it runs this line's migrations over an upstream file of an older version, which
 * fail their own check. Either way the app is stuck until the file goes, so a file carrying a version of this line with
 * another line's hash is moved aside before Room opens it.
 */
object SchemaLineage {
    /** The first version whose schema differs between this line and upstream. */
    const val FIRST_DIVERGED_VERSION = 68

    /**
     * This line's identity hash for every version from [FIRST_DIVERGED_VERSION] on, from the exported schemas.
     * `SchemaLineageTest` fails when a new version is exported without its hash here.
     */
    val IDENTITY_HASHES: Map<Int, String> =
        mapOf(
            68 to "ea2542f77aa3ef45416820c22f381255",
            69 to "093e2ed61aefb4fa8f5a0cb6ddb25c06",
            70 to "4dccf3d7d9819f143bf02d0c51579c4e",
            71 to "6f531474fb35096d8d2affb532331e03",
            72 to "23be92fd528660e22ad855c18bd17c2b",
        )

    /**
     * Whether a file stamped [stamp] came from another schema line. Older shared versions migrate normally. A newer
     * version has no migration path here, so its open fails and [DatabaseManager] backs a device database up before
     * starting a fresh one.
     */
    fun isForeign(stamp: SchemaStamp): Boolean {
        val expected = IDENTITY_HASHES[stamp.version] ?: return false
        return stamp.identityHash != null && stamp.identityHash != expected
    }

    /**
     * Reads the stamp of the database file at [path], or null when it is not a readable database yet (Room creates it,
     * and a damaged file is left to the corruption recovery).
     */
    @Suppress("TooGenericExceptionCaught") // Any failure to read means "not ours to judge"; Room reports it on open.
    fun readStamp(path: String): SchemaStamp? = try {
        val connection = BundledSQLiteDriver().open(path)
        try {
            SchemaStamp(version = userVersion(connection), identityHash = identityHash(connection))
        } finally {
            connection.close()
        }
    } catch (e: Exception) {
        Logger.d(e) { "No schema stamp readable; leaving the file to Room" }
        null
    }

    private fun userVersion(connection: SQLiteConnection): Int =
        connection.prepare("PRAGMA user_version").use { statement ->
            if (statement.step()) statement.getLong(0).toInt() else 0
        }

    private fun identityHash(connection: SQLiteConnection): String? {
        val hasMasterTable =
            connection.prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'room_master_table'").use {
                it.step()
            }
        if (!hasMasterTable) return null
        return connection.prepare("SELECT identity_hash FROM room_master_table WHERE id = 42").use { statement ->
            if (statement.step()) statement.getText(0) else null
        }
    }
}
