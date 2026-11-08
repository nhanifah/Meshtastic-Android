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

import kotlinx.coroutines.runBlocking
import org.meshtastic.core.database.MeshtasticDatabase
import org.meshtastic.core.database.entity.Packet
import org.meshtastic.core.database.getInMemoryDatabaseBuilder
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.MessageStatus
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.measureTimedValue

/**
 * The send queue is read on every connect. Reading it used to decode every stored packet's JSON and filter the status
 * in Kotlin; [PacketDao.getPacketsWithStatus] reads only the matching rows through `index_packet_status_received_time`.
 * Seeds [PACKET_COUNT] packets, [QUEUED_COUNT] of them queued, and prints both timings.
 */
class PacketStatusQueryBenchmarkTest {
    private val db: MeshtasticDatabase = getInMemoryDatabaseBuilder().build()
    private val dao = db.packetDao()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    @Test
    fun `queued packets are read by status without decoding the whole table`() = runBlocking {
        seed(db, PACKET_COUNT) { index ->
            if (index % (PACKET_COUNT / QUEUED_COUNT) == 0) MessageStatus.QUEUED else MessageStatus.RECEIVED
        }

        repeat(WARMUP_ROUNDS) {
            dao.getAllPersistedPackets()
            dao.getPacketsWithStatus(MessageStatus.QUEUED)
        }
        val (scanned, scanTime) =
            measureTimedValue {
                dao.getAllPersistedPackets().filter { it.data.status == MessageStatus.QUEUED }
            }
        val (indexed, indexTime) = measureTimedValue { dao.getPacketsWithStatus(MessageStatus.QUEUED) }

        println(
            "DB-04 benchmark: $PACKET_COUNT packets, ${indexed.size} queued. " +
                "decode-all + filter: $scanTime ($PACKET_COUNT rows decoded); " +
                "WHERE status = QUEUED: $indexTime (${indexed.size} rows decoded)",
        )
        assertEquals(QUEUED_COUNT, indexed.size)
        assertEquals(scanned.map { it.uuid }, indexed.map { it.uuid })
    }

    private companion object {
        const val PACKET_COUNT = 50_000
        const val QUEUED_COUNT = 50
        const val WARMUP_ROUNDS = 2
    }
}

/** Inserts [count] text packets, one per row, with the status [statusOf] picks for each index. */
internal suspend fun seed(db: MeshtasticDatabase, count: Int, statusOf: (Int) -> MessageStatus) {
    val dao = db.packetDao()
    for (index in 0 until count) {
        val data =
            DataPacket(to = "^all", bytes = null, dataType = 1, from = "!0000beef", time = index.toLong())
                .copy(status = statusOf(index), id = index + 1)
        dao.insert(
            Packet(
                uuid = 0L,
                myNodeNum = 0,
                port_num = 1,
                contact_key = "0^all",
                received_time = index.toLong(),
                read = true,
                data = data,
                packetId = index + 1,
            ),
        )
    }
}
