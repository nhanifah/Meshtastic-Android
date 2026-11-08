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
package org.meshtastic.core.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Embedded
import androidx.room3.Entity
import androidx.room3.Ignore
import androidx.room3.Index
import androidx.room3.PrimaryKey
import co.touchlab.kermit.Logger
import org.meshtastic.core.model.util.decodeOrNull
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.MyNodeInfo
import org.meshtastic.proto.NodeInfo
import org.meshtastic.proto.Position
import org.meshtastic.core.model.MeshLog as ExternalMeshLog

/**
 * Represents a log entry in the database.
 *
 * Logs are used for auditing radio traffic, telemetry history, and debugging.
 *
 * @property uuid Unique identifier for this log entry.
 * @property message_type The type of message (e.g., "Packet", "Telemetry", "LogRecord").
 * @property received_date Timestamp when the log was recorded.
 * @property raw_message A string representation of the raw data.
 * @property fromNum The node number that sent the packet.
 * @property portNum The application port number associated with the data.
 * @property fromRadio The decoded [FromRadio] protobuf object.
 */
@Suppress("EmptyCatchBlock", "SwallowedException", "ConstructorParameterNaming")
@Entity(
    tableName = "log",
    // Every hot query filters on from_num and/or port_num and reads newest first, so each index ends in received_date
    // and the rows come back in order without a temp B-tree sort. The single-column from_num and port_num indexes
    // were prefixes of these and are gone.
    indices =
    [
        Index(value = ["from_num", "port_num", "received_date"]),
        Index(value = ["from_num", "received_date"]),
        Index(value = ["port_num", "received_date"]),
        Index(value = ["received_date"]),
    ],
)
data class MeshLog(
    @PrimaryKey val uuid: String,
    @ColumnInfo(name = "type") val message_type: String,
    @ColumnInfo(name = "received_date") val received_date: Long,
    @ColumnInfo(name = "message") val raw_message: String,
    @ColumnInfo(name = "from_num", defaultValue = "0") val fromNum: Int = 0,
    @ColumnInfo(name = "port_num", defaultValue = "0") val portNum: Int = 0,
    @ColumnInfo(name = "from_radio", typeAffinity = ColumnInfo.BLOB, defaultValue = "x''")
    val fromRadio: FromRadio = FromRadio.Builder().build(),
) {

    @Ignore
    val meshPacket: MeshPacket?
        get() = fromRadio.packet

    @Ignore
    val nodeInfo: NodeInfo?
        get() = fromRadio.node_info

    @Ignore
    val myNodeInfo: MyNodeInfo?
        get() = fromRadio.my_info

    @Ignore
    val position: Position?
        get() =
            fromRadio.packet?.decoded?.payload?.let {
                if (fromRadio.packet?.decoded?.portnum == org.meshtastic.proto.PortNum.POSITION_APP) {
                    Position.ADAPTER.decodeOrNull(it, Logger)
                } else {
                    null
                }
            } ?: nodeInfo?.position

    companion object {
        /**
         * The node number used to represent the local node in the logs.
         *
         * Using 0 instead of the actual node number ensures log continuity even if the radio hardware or local ID
         * changes.
         */
        const val NODE_NUM_LOCAL = 0
    }
}

/**
 * A cheap fingerprint of one slice of `log`: how many rows it holds, its newest rowid and its newest receive time. A
 * Flow over it re-runs on every write to `log` like any other, but reads only index entries, so a repository can reload
 * and decode the slice's rows only when this changes instead of on every packet any node sends.
 */
data class LogSliceVersion(
    @ColumnInfo(name = "row_count") val rowCount: Long,
    @ColumnInfo(name = "max_rowid") val maxRowId: Long?,
    @ColumnInfo(name = "max_received_date") val maxReceivedDate: Long?,
)

/** A [MeshLog] with its rowid, the cursor that continues a receive-order page read. */
data class MeshLogRow(@ColumnInfo(name = "log_rowid") val rowId: Long, @Embedded val log: MeshLog)

fun MeshLog.asExternalModel() = ExternalMeshLog(
    uuid = uuid,
    message_type = message_type,
    received_date = received_date,
    raw_message = raw_message,
    fromNum = fromNum,
    portNum = portNum,
    fromRadio = fromRadio,
)

fun ExternalMeshLog.asEntity() = MeshLog(
    uuid = uuid,
    message_type = message_type,
    received_date = received_date,
    raw_message = raw_message,
    fromNum = fromNum,
    portNum = portNum,
    fromRadio = fromRadio,
)
