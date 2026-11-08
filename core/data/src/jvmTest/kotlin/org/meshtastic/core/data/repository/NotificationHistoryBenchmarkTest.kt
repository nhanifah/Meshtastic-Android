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
package org.meshtastic.core.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.meshtastic.core.database.entity.Packet
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.Message
import org.meshtastic.core.model.Node
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.measureTimedValue

/**
 * A conversation notification shows the newest 10 unread messages, or the newest 3 when fewer are unread. It used to
 * load the whole conversation (with reactions) to pick them. Seeds a [MESSAGE_COUNT]-message channel and compares the
 * two reads for both cases.
 */
class NotificationHistoryBenchmarkTest {
    private val dbProvider = CountingDatabaseProvider()
    private val dispatchers =
        CoroutineDispatchers(main = Dispatchers.Default, io = Dispatchers.Default, default = Dispatchers.Default)
    private val repository = PacketRepositoryImpl(dbProvider, dispatchers)
    private val getNode: suspend (String?) -> Node = { Node(num = 0) }

    @AfterTest
    fun tearDown() {
        dbProvider.close()
    }

    /** MeshNotificationManagerImpl's selection, applied to a newest-first list. */
    private fun select(history: List<Message>): List<Message> {
        val unread = history.filter { !it.read }
        return if (unread.size < CONTEXT) history.take(CONTEXT) else unread.take(UNREAD)
    }

    private suspend fun timed(block: suspend () -> List<Message>): Pair<List<Message>, Duration> {
        repeat(WARMUP_ROUNDS) { block() }
        val runs = (1..TIMED_ROUNDS).map { measureTimedValue { block() } }
        return runs.last().value to runs.map { it.duration }.sorted()[TIMED_ROUNDS / 2]
    }

    @Test
    fun `notification history reads only the rows it shows`() = runBlocking {
        for (unreadCount in listOf(2, 40)) {
            dbProvider.currentDb.value.packetDao().deleteAll()
            seed(unreadCount)
            val (full, fullTime) =
                timed { repository.getMessagesFrom(CONTACT, includeFiltered = false, getNode = getNode).first() }
            val (bounded, boundedTime) =
                timed { repository.getNotificationMessages(CONTACT, UNREAD, CONTEXT, getNode).first() }

            println(
                "DB-14 benchmark: $MESSAGE_COUNT-message channel, $unreadCount unread: whole conversation " +
                    "${full.size} rows in $fullTime; notification query ${bounded.size} rows in $boundedTime",
            )
            assertEquals(select(full).map { it.uuid }, select(bounded).map { it.uuid })
        }
    }

    private suspend fun seed(unreadCount: Int) {
        val dao = dbProvider.currentDb.value.packetDao()
        for (index in 0 until MESSAGE_COUNT) {
            val data =
                DataPacket(
                    to = "^all",
                    bytes = "MSG-$index".encodeToByteArray().toByteString(),
                    dataType = 1,
                    from = "!0000beef",
                    time = index.toLong(),
                    id = index + 1,
                )
            dao.insert(
                Packet(
                    uuid = 0L,
                    myNodeNum = 0,
                    port_num = 1,
                    contact_key = CONTACT,
                    received_time = index.toLong(),
                    // Unread messages scattered through the newest part of the history, with a filtered one among them.
                    read = (MESSAGE_COUNT - index) > unreadCount * 2 || index % 2 == 0,
                    data = data,
                    packetId = index + 1,
                    filtered = index == MESSAGE_COUNT - 3,
                ),
            )
        }
    }

    private companion object {
        const val CONTACT = "0^all"
        const val MESSAGE_COUNT = 10_000
        const val UNREAD = 10
        const val CONTEXT = 3
        const val WARMUP_ROUNDS = 2
        const val TIMED_ROUNDS = 5
    }
}
