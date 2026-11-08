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

import androidx.room3.useReaderConnection
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.meshtastic.core.database.MeshtasticDatabase
import org.meshtastic.core.database.entity.Packet
import org.meshtastic.core.database.entity.ReactionEntity
import org.meshtastic.core.database.getInMemoryDatabaseBuilder
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.MessageStatus
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An SF++ status event names a message by the 8-byte prefix of its hash. The lookup used to compute `substr` over every
 * row of `packet` and `reactions` and returned whichever match SQLite met first when two rows shared a prefix.
 */
class SfppPrefixLookupTest {
    private val db: MeshtasticDatabase = getInMemoryDatabaseBuilder().build()
    private val dao = db.packetDao()

    @AfterTest
    fun tearDown() {
        db.close()
    }

    private val sharedPrefix = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    private val olderHash = (sharedPrefix + byteArrayOf(10, 11, 12, 13)).toByteString()
    private val newerHash = (sharedPrefix + byteArrayOf(20, 21, 22, 23)).toByteString()

    private fun packet(packetId: Int, receivedTime: Long, hash: okio.ByteString) = Packet(
        uuid = 0L,
        myNodeNum = 0,
        port_num = 1,
        contact_key = "0^all",
        received_time = receivedTime,
        read = true,
        data = DataPacket(to = "^all", bytes = null, dataType = 1, id = packetId, status = MessageStatus.ENROUTE),
        packetId = packetId,
        sfpp_hash = hash,
    )

    private fun reaction(packetId: Int, timestamp: Long, hash: okio.ByteString) = ReactionEntity(
        replyId = packetId,
        userId = "!0000beef",
        emoji = "👍",
        timestamp = timestamp,
        packetId = packetId,
        status = MessageStatus.ENROUTE,
        sfpp_hash = hash,
    )

    @Test
    fun `two packets sharing a hash prefix resolve to the newest one`() = runBlocking {
        // Inserted oldest first, so a scan without ORDER BY meets the older row first.
        dao.insert(packet(packetId = 1, receivedTime = 1_000, hash = olderHash))
        dao.insert(packet(packetId = 2, receivedTime = 2_000, hash = newerHash))
        dao.insert(reaction(packetId = 1, timestamp = 1_000, hash = olderHash))
        dao.insert(reaction(packetId = 2, timestamp = 2_000, hash = newerHash))

        assertEquals(2, dao.findPacketBySfppHash(sharedPrefix.toByteString())?.packetId)
        assertEquals(2, dao.findReactionBySfppHash(sharedPrefix.toByteString())?.packetId)

        dao.applySFPPStatusByHash(sharedPrefix.toByteString(), MessageStatus.SFPP_CONFIRMED, rxTime = 0L)

        val statuses = dao.findPacketsWithId(1).single().data.status to dao.findPacketsWithId(2).single().data.status
        assertEquals(MessageStatus.ENROUTE to MessageStatus.SFPP_CONFIRMED, statuses)
    }

    @Test
    fun `the prefix lookups seek an index instead of scanning`() = runBlocking {
        for ((table, order) in listOf("packet" to "received_time DESC", "reactions" to "timestamp DESC")) {
            val plan =
                db.useReaderConnection { connection ->
                    connection.usePrepared(
                        "EXPLAIN QUERY PLAN SELECT * FROM $table WHERE sfpp_prefix = substr(?, 1, 8) " +
                            "ORDER BY $order LIMIT 1",
                    ) { statement ->
                        statement.bindBlob(1, sharedPrefix)
                        buildList {
                            while (statement.step()) add(statement.getText(QUERY_PLAN_DETAIL_COLUMN))
                        }
                    }
                }
            assertTrue(plan.any { "index_${table}_sfpp_prefix" in it }, "$table: $plan")
            assertTrue(plan.none { it.startsWith("SCAN $table") }, "$table: $plan")
        }
    }

    private companion object {
        const val QUERY_PLAN_DETAIL_COLUMN = 3
    }
}
