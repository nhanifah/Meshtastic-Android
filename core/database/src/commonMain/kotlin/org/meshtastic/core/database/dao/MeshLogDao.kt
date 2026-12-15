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
package org.meshtastic.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow
import org.meshtastic.core.database.DatabaseConstants.SQLITE_MAX_BIND_PARAMETERS
import org.meshtastic.core.database.entity.LogSliceVersion
import org.meshtastic.core.database.entity.MeshLog
import org.meshtastic.core.database.entity.MeshLogRow

@Dao
@Suppress("TooManyFunctions")
interface MeshLogDao {

    companion object {
        /** The `portNum` that [getLogsFrom] and [getLogsSnapshot] read as "every port". */
        const val ANY_PORT = -1

        /**
         * Shared SQL for one node's logs on one port, used by both Flow and snapshot variants. "Any port" is a separate
         * query: `(:portNum = -1 OR port_num = :portNum)` stops SQLite from using the composite index and sorts the
         * node's whole history in a temp B-tree on every re-run.
         */
        private const val LOGS_FROM_PORT_QUERY =
            """
            SELECT * FROM log
            WHERE from_num = :fromNum AND port_num = :portNum
            ORDER BY received_date DESC LIMIT :maxItem
            """

        private const val LOGS_FROM_ANY_PORT_QUERY =
            """
            SELECT * FROM log
            WHERE from_num = :fromNum
            ORDER BY received_date DESC LIMIT :maxItem
            """
    }

    @Query("SELECT * FROM log ORDER BY received_date DESC LIMIT :maxItem")
    fun getAllLogs(maxItem: Int): Flow<List<MeshLog>>

    /**
     * Returns up to [pageSize] logs after ([afterReceivedDate], [afterRowId]), oldest first. Equal received dates stay
     * in rowid order, which is the order a scan of the received_date index returns. Start from [Long.MIN_VALUE] for
     * both and continue from the last row returned.
     */
    @Query(
        """
        SELECT rowid AS log_rowid, * FROM log
        WHERE (received_date, rowid) > (:afterReceivedDate, :afterRowId)
        ORDER BY received_date ASC, rowid ASC
        LIMIT :pageSize
        """,
    )
    suspend fun getLogsInReceiveOrderAfter(afterReceivedDate: Long, afterRowId: Long, pageSize: Int): List<MeshLogRow>

    /**
     * Retrieves [MeshLog]s matching 'from_num' (nodeNum) and 'port_num' (PortNum), newest first.
     *
     * @param portNum If [ANY_PORT], returns all logs regardless of port. If 0, returns logs with port 0.
     */
    fun getLogsFrom(fromNum: Int, portNum: Int, maxItem: Int): Flow<List<MeshLog>> = if (portNum == ANY_PORT) {
        getLogsFromAnyPort(fromNum, maxItem)
    } else {
        getLogsFromPort(fromNum, portNum, maxItem)
    }

    @Query(LOGS_FROM_PORT_QUERY)
    fun getLogsFromPort(fromNum: Int, portNum: Int, maxItem: Int): Flow<List<MeshLog>>

    @Query(LOGS_FROM_ANY_PORT_QUERY)
    fun getLogsFromAnyPort(fromNum: Int, maxItem: Int): Flow<List<MeshLog>>

    /** [LogSliceVersion] of the rows [getLogsFrom] reads for the same arguments. */
    fun observeLogsFromVersion(fromNum: Int, portNum: Int): Flow<LogSliceVersion> = if (portNum == ANY_PORT) {
        observeLogsFromAnyPortVersion(fromNum)
    } else {
        observeLogsFromPortVersion(fromNum, portNum)
    }

    @Query(
        """
        SELECT COUNT(*) AS row_count, MAX(rowid) AS max_rowid, MAX(received_date) AS max_received_date FROM log
        WHERE from_num = :fromNum AND port_num = :portNum
        """,
    )
    fun observeLogsFromPortVersion(fromNum: Int, portNum: Int): Flow<LogSliceVersion>

    @Query(
        """
        SELECT COUNT(*) AS row_count, MAX(rowid) AS max_rowid, MAX(received_date) AS max_received_date FROM log
        WHERE from_num = :fromNum
        """,
    )
    fun observeLogsFromAnyPortVersion(fromNum: Int): Flow<LogSliceVersion>

    /** [LogSliceVersion] of the rows [getLogsOnPort] reads for the same arguments. */
    @Query(
        """
        SELECT COUNT(*) AS row_count, MAX(rowid) AS max_rowid, MAX(received_date) AS max_received_date FROM log
        WHERE port_num = :portNum AND from_num != :excludeFromNum
        """,
    )
    fun observeLogsOnPortVersion(portNum: Int, excludeFromNum: Int): Flow<LogSliceVersion>

    /** One-shot read of [getLogsOnPort]. */
    @Query(
        """
        SELECT * FROM log
        WHERE port_num = :portNum AND from_num != :excludeFromNum
        ORDER BY received_date DESC LIMIT :maxItem
        """,
    )
    suspend fun getLogsOnPortSnapshot(portNum: Int, excludeFromNum: Int, maxItem: Int): List<MeshLog>

    /**
     * The newest log carrying the local radio's `MyNodeInfo`. The radio's config burst logs it under the local node on
     * port 0 as `MyInfo` (`MyNodeInfo` before 2.7), so this reads one row instead of decoding the node's whole port-0
     * history to find it.
     */
    @Query(
        """
        SELECT * FROM log
        WHERE from_num = 0 AND port_num = 0 AND type IN ('MyInfo', 'MyNodeInfo')
        ORDER BY received_date DESC LIMIT 1
        """,
    )
    fun getLatestMyNodeInfoLog(): Flow<MeshLog?>

    /** Retrieves [MeshLog]s on 'port_num' (PortNum) from any node except [excludeFromNum]. */
    @Query(
        """
        SELECT * FROM log
        WHERE port_num = :portNum AND from_num != :excludeFromNum
        ORDER BY received_date DESC LIMIT :maxItem
        """,
    )
    fun getLogsOnPort(portNum: Int, excludeFromNum: Int, maxItem: Int): Flow<List<MeshLog>>

    /**
     * Retrieves [MeshLog]s on 'port_num' (PortNum) from every node, received at or after [sinceReceivedDate], newest
     * first. Bounded by both the time window and [maxItem], so a long tail on a busy mesh cannot load the whole log.
     */
    @Query(
        """
        SELECT * FROM log
        WHERE port_num = :portNum AND received_date >= :sinceReceivedDate
        ORDER BY received_date DESC LIMIT :maxItem
        """,
    )
    fun getLogsOnPortSince(portNum: Int, sinceReceivedDate: Long, maxItem: Int): Flow<List<MeshLog>>

    @Insert suspend fun insert(log: MeshLog)

    /**
     * Snapshot + IGNORE-insert used by DatabaseMerger to carry telemetry/position/traceroute history across transports.
     * uuid is a unique string per row, so IGNORE is just belt-and-suspenders against a rare clash.
     */
    @Query("SELECT * FROM log")
    suspend fun getAllLogsSnapshot(): List<MeshLog>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(logs: List<MeshLog>)

    /** The first keyset page of logs in primary-key order; [getLogsPageForMerge] continues from its last uuid. */
    @Query("SELECT * FROM log ORDER BY uuid LIMIT :limit")
    suspend fun getFirstLogsPageForMerge(limit: Int): List<MeshLog>

    /** One keyset page of logs after [afterUuid] in primary-key order, so a merge never loads the whole table. */
    @Query("SELECT * FROM log WHERE uuid > :afterUuid ORDER BY uuid LIMIT :limit")
    suspend fun getLogsPageForMerge(afterUuid: String, limit: Int): List<MeshLog>

    @Query("DELETE FROM log")
    suspend fun deleteAll()

    @Query("DELETE FROM log WHERE uuid = :uuid")
    suspend fun deleteLog(uuid: String)

    @Query("DELETE FROM log WHERE uuid IN (:uuids)")
    suspend fun deleteLogsByUuid(uuids: List<String>)

    @Query("DELETE FROM log WHERE from_num = :fromNum AND port_num = :portNum")
    suspend fun deleteLogs(fromNum: Int, portNum: Int)

    /**
     * Deletes at most [limit] logs received before [cutoffTimestamp] and returns how many it removed. Callers repeat it
     * until it removes fewer than [limit], so a retention pass never holds the write lock for the whole backlog.
     */
    @Query(
        """
        DELETE FROM log WHERE rowid IN (
            SELECT rowid FROM log WHERE received_date < :cutoffTimestamp LIMIT :limit
        )
        """,
    )
    suspend fun deleteOlderThan(cutoffTimestamp: Long, limit: Int): Int

    /**
     * Suspend snapshot variant of [getLogsFrom] for one-shot reads (no Flow observer overhead). Used when a caller
     * needs to read-then-process-then-delete in two steps — the selection requires Kotlin parsing so it stays outside
     * the delete transaction, but the delete itself is atomic (see [deleteLogsByUuidAtomic]).
     */
    suspend fun getLogsSnapshot(fromNum: Int, portNum: Int, maxItem: Int): List<MeshLog> = if (portNum == ANY_PORT) {
        getLogsSnapshotFromAnyPort(fromNum, maxItem)
    } else {
        getLogsSnapshotFromPort(fromNum, portNum, maxItem)
    }

    @Query(LOGS_FROM_PORT_QUERY)
    suspend fun getLogsSnapshotFromPort(fromNum: Int, portNum: Int, maxItem: Int): List<MeshLog>

    @Query(LOGS_FROM_ANY_PORT_QUERY)
    suspend fun getLogsSnapshotFromAnyPort(fromNum: Int, maxItem: Int): List<MeshLog>

    /**
     * Returns one deterministic keyset page for bounded snapshot processing. [beforeReceivedDate] and [beforeUuid]
     * identify the last row of the previous page; null values start from the newest row.
     */
    @Query(
        """
        SELECT * FROM log
        WHERE from_num = :fromNum
          AND (:portNum = -1 OR port_num = :portNum)
          AND (
            :beforeReceivedDate IS NULL
            OR (received_date, uuid) < (:beforeReceivedDate, :beforeUuid)
          )
        ORDER BY received_date DESC, uuid DESC
        LIMIT :pageSize
        """,
    )
    suspend fun getLogsSnapshotPage(
        fromNum: Int,
        portNum: Int,
        beforeReceivedDate: Long?,
        beforeUuid: String?,
        pageSize: Int,
    ): List<MeshLog>

    /**
     * Atomically deletes all logs matching [uuids], chunking internally to stay under SQLite's bind-parameter limit.
     * The entire batch is all-or-nothing: a failure rolls back every chunk.
     */
    @Transaction
    suspend fun deleteLogsByUuidAtomic(uuids: List<String>) {
        if (uuids.isEmpty()) return
        for (chunk in uuids.chunked(SQLITE_MAX_BIND_PARAMETERS)) {
            deleteLogsByUuid(chunk)
        }
    }
}
