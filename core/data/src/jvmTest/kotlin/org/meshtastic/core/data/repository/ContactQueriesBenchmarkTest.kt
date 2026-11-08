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
import org.meshtastic.core.model.Node
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.measureTimedValue

/**
 * The contact list, node detail, AI assistant and conversation shortcuts all observe
 * [PacketRepositoryImpl.getContacts], which re-runs on every write to `packet`. Seeds [MESSAGE_COUNT] text messages
 * over [CONTACT_COUNT] conversations and prints the rows each emission decodes, plus the query count of the AI
 * assistant's recent-messages read.
 */
class ContactQueriesBenchmarkTest {
    private val dbProvider = CountingDatabaseProvider()
    private val dispatchers =
        CoroutineDispatchers(main = Dispatchers.Default, io = Dispatchers.Default, default = Dispatchers.Default)
    private val repository = PacketRepositoryImpl(dbProvider, dispatchers)
    private val getNode: suspend (String?) -> Node = { Node(num = 0) }

    @AfterTest
    fun tearDown() {
        dbProvider.close()
    }

    @Test
    fun `contacts emit one row per conversation`() = runBlocking {
        seed()
        dbProvider.reset()

        repeat(WARMUP_ROUNDS) { repository.getContacts().first() }
        val times = (1..TIMED_ROUNDS).map { measureTimedValue { repository.getContacts().first() }.duration }.sorted()
        val contacts = repository.getContacts().first()

        println(
            "DB-02 benchmark: getContacts over $MESSAGE_COUNT messages / $CONTACT_COUNT contacts: " +
                "median ${times[times.size / 2]} per emission (min ${times.first()}, max ${times.last()})",
        )
        assertEquals(CONTACT_COUNT, contacts.size)
        assertEquals(
            (0 until CONTACT_COUNT).map { "MSG-${MESSAGE_COUNT - CONTACT_COUNT + it}" }.toSet(),
            contacts.values.map { String(it.bytes!!.toByteArray()) }.toSet(),
        )
    }

    @Test
    fun `recent messages across contacts without a query per contact`() = runBlocking {
        seed()
        dbProvider.reset()

        val (legacy, legacyTime) =
            measureTimedValue {
                repository
                    .getContacts()
                    .first()
                    .keys
                    .flatMap {
                        repository
                            .getMessagesFrom(it, limit = PER_CONTACT, includeFiltered = false, getNode = getNode)
                            .first()
                    }
                    .sortedByDescending { it.receivedTime }
                    .take(LIMIT)
            }
        val legacyQueries = dbProvider.totalEmissions() + dbProvider.oneShotReads.get()
        val legacyRows = dbProvider.totalRows()
        println(
            "DB-02 benchmark: AI recent messages, query per contact: $legacyQueries queries, " +
                "$legacyRows rows decoded, $legacyTime",
        )
        assertEquals(LIMIT, legacy.size)

        dbProvider.reset()
        val (paged, pagedTime) =
            measureTimedValue { repository.getRecentMessages(LIMIT, perContactLimit = PER_CONTACT, getNode = getNode) }
        val pagedQueries = dbProvider.totalEmissions() + dbProvider.oneShotReads.get()
        println("DB-02 benchmark: AI recent messages, one paged read: $pagedQueries queries, $pagedTime")
        assertEquals(legacy.map { it.uuid }, paged.map { it.uuid })
    }

    @Test
    fun `message and unread counts of every contact come from one grouped query`() = runBlocking {
        seed()
        dbProvider.reset()

        val counts = repository.getContactMessageCounts().first()

        assertEquals(1L, dbProvider.totalEmissions() + dbProvider.oneShotReads.get())
        assertEquals(CONTACT_COUNT, counts.size)
        for ((key, value) in counts) {
            assertEquals(repository.getMessageCount(key), value.messageCount, key)
            assertEquals(repository.getUnreadCount(key), value.unreadCount, key)
        }
    }

    @Test
    fun `direct contact key resolves any key spelling and prefers the most recent`() = runBlocking {
        val dao = dbProvider.currentDb.value.packetDao()
        val node = "!0000abcd"
        for ((index, key) in listOf(node, "8$node", "0!0000ffff").withIndex()) {
            dao.insert(
                Packet(
                    uuid = 0L,
                    myNodeNum = 0,
                    port_num = 1,
                    contact_key = key,
                    received_time = index.toLong(),
                    read = true,
                    data = DataPacket(to = node, bytes = null, dataType = 1, id = index + 1),
                ),
            )
        }

        assertEquals("8$node", repository.getDirectContactKey(node).first())
        assertEquals(null, repository.getDirectContactKey("!00001234").first())
    }

    private suspend fun seed() {
        val dao = dbProvider.currentDb.value.packetDao()
        for (index in 0 until MESSAGE_COUNT) {
            val contact = index % CONTACT_COUNT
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
                    contact_key = "$contact!0000${1000 + contact}",
                    received_time = index.toLong(),
                    read = index % 3 != 0,
                    data = data,
                    packetId = index + 1,
                ),
            )
        }
    }

    private companion object {
        const val MESSAGE_COUNT = 20_000
        const val CONTACT_COUNT = 50
        const val PER_CONTACT = 5
        const val LIMIT = 50
        const val WARMUP_ROUNDS = 3
        const val TIMED_ROUNDS = 7
    }
}
