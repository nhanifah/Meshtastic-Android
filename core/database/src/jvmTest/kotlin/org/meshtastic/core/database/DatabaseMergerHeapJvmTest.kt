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
import okio.Path.Companion.toPath
import org.meshtastic.core.database.MeshtasticDatabase.Companion.configureCommon
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * A merge must not hold the whole source history in memory (DB-03). The merge runs in a child JVM capped at
 * [CHILD_MAX_HEAP] over a source database of [LOG_ROWS] audit-log rows of about 1 KiB each (≈ 200 MiB of row data), so
 * loading the table into one list cannot fit. The child reports peak heap and duration; the parent checks the rows.
 */
class DatabaseMergerHeapJvmTest {
    private val fileSystem = FileSystem.SYSTEM
    private val dir: Path = Files.createTempDirectory("meshtastic-merge-heap").toOkioPath()

    @AfterTest
    fun cleanUp() {
        fileSystem.deleteRecursively(dir)
    }

    @Test
    fun mergingTwoHundredThousandLogsFitsInACappedHeap() {
        val source = dir / "source.db"
        val dest = dir / "dest.db"
        createSchema(source)
        createSchema(dest)
        seedLogs(source, LOG_ROWS)

        val result = runMergeInChildJvm(source, dest)

        println("DB-03 merge of $LOG_ROWS logs at -Xmx$CHILD_MAX_HEAP: exit=${result.exitCode} ${result.output}")
        assertEquals(0, result.exitCode, "merge in a capped heap failed: ${result.output}")
        assertTrue("peakHeapMiB=" in result.output, result.output)
        assertEquals(LOG_ROWS.toLong(), countRows(dest, "log"))
        assertEquals(1L, countRows(dest, "merge_marker"))
    }

    private data class ChildResult(val exitCode: Int, val output: String)

    private fun runMergeInChildJvm(source: Path, dest: Path): ChildResult {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val command =
            listOf(
                java,
                "-Xmx$CHILD_MAX_HEAP",
                "--enable-native-access=ALL-UNNAMED",
                "-cp",
                System.getProperty("java.class.path"),
                MergeInCappedHeap::class.java.name,
                source.toString(),
                dest.toString(),
            )
        val log = (dir / "child.log").toFile()
        val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start()
        val finished = process.waitFor(CHILD_TIMEOUT_MINUTES, TimeUnit.MINUTES)
        if (!finished) process.destroyForcibly().waitFor()
        val output =
            log.readLines().filter {
                "peakHeapMiB" in it || "OutOfMemoryError" in it || "Exception" in it
            }
        return ChildResult(if (finished) process.exitValue() else -1, output.take(OUTPUT_LINES).joinToString(" | "))
    }

    private fun createSchema(file: Path) {
        val db = openRoom(file)
        try {
            runBlocking { db.nodeInfoDao().getMyNodeEntity() }
        } finally {
            db.close()
        }
    }

    private fun seedLogs(file: Path, rows: Int) {
        val payload = "x".repeat(LOG_PAYLOAD_CHARS)
        BundledSQLiteDriver().open(file.toString()).use { connection ->
            connection.execSQL("BEGIN")
            connection
                .prepare(
                    "INSERT INTO log (uuid, type, received_date, message, from_num, port_num) VALUES (?, 'Packet', ?, ?, 1, 67)",
                )
                .use { statement ->
                    repeat(rows) { i ->
                        statement.bindText(1, "log-%08d".format(i))
                        statement.bindLong(2, i.toLong())
                        statement.bindText(3, payload)
                        statement.step()
                        statement.reset()
                    }
                }
            connection.execSQL("COMMIT")
        }
    }

    private fun countRows(file: Path, table: String): Long =
        BundledSQLiteDriver().open(file.toString()).use { connection ->
            connection.prepare("SELECT count(*) FROM $table").use {
                it.step()
                it.getLong(0)
            }
        }

    /** Entry point of the capped child JVM: merges argv[0] into argv[1] and prints peak heap and duration. */
    object MergeInCappedHeap {
        @JvmStatic
        fun main(args: Array<String>) {
            val source = openRoom(args[0].toPath())
            val dest = openRoom(args[1].toPath())
            val start = TimeSource.Monotonic.markNow()
            runBlocking { DatabaseMerger.merge(source, dest, sourceName = "source") }
            val elapsed = start.elapsedNow()
            val peakBytes =
                ManagementFactory.getMemoryPoolMXBeans()
                    .filter { it.type == MemoryType.HEAP }
                    .sumOf { it.peakUsage.used }
            println("peakHeapMiB=${peakBytes / BYTES_PER_MIB} durationMs=${elapsed.inWholeMilliseconds}")
            source.close()
            dest.close()
            exitProcess(0)
        }
    }

    private companion object {
        const val LOG_ROWS = 200_000
        const val LOG_PAYLOAD_CHARS = 1_024
        const val CHILD_MAX_HEAP = "128m"
        const val CHILD_TIMEOUT_MINUTES = 10L
        const val OUTPUT_LINES = 5
        const val BYTES_PER_MIB = 1_048_576L

        fun openRoom(file: Path): MeshtasticDatabase = Room.databaseBuilder<MeshtasticDatabase>(
            name = file.toString(),
            factory = { MeshtasticDatabaseConstructor.initialize() },
        )
            .configureCommon()
            .setDriver(BundledSQLiteDriver())
            .build()
    }
}
