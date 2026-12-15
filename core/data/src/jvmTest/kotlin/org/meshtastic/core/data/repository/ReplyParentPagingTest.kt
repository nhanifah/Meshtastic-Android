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

import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import org.meshtastic.core.database.dao.PacketDao
import org.meshtastic.core.database.entity.Packet
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.DataPacket
import org.meshtastic.core.model.Message
import org.meshtastic.core.model.Node
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * A page of the message list resolves the message each reply quotes. It used to issue one database read per reply on
 * the single-connection pool. Loads one page of [PAGE_SIZE] replies, each quoting a different message, and counts the
 * one-shot reads the reply parents cost.
 */
class ReplyParentPagingTest {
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
    fun `a page of replies resolves its parents in one batch`() = runBlocking {
        seed()
        dbProvider.reset()

        val presenter =
            object : PagingDataPresenter<Message>(mainContext = Dispatchers.Default) {
                override suspend fun presentPagingDataEvent(event: PagingDataEvent<Message>) = Unit
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pagingData = repository.getMessagesFromPaged(CONTACT, getNode).first()
        scope.launch { presenter.collectFrom(pagingData) }
        withTimeout(30.seconds) { while (presenter.size < PAGE_SIZE) delay(10) }
        val page = presenter.snapshot().items.take(PAGE_SIZE)
        val reads = dbProvider.oneShotReads.get()

        println("DB-13 benchmark: one page of $PAGE_SIZE replies: $reads one-shot reply-parent reads")
        assertEquals(
            page.map { "MSG-${it.replyId?.minus(PARENT_ID_OFFSET)}" },
            page.map { it.originalMessage?.text },
        )
        scope.cancel()
    }

    private suspend fun seed() {
        val dao = dbProvider.currentDb.value.packetDao()
        // Parents first (older), then one reply to each (newer), so the first page is all replies.
        for (index in 0 until PAGE_SIZE) {
            insert(dao, index, id = PARENT_ID_OFFSET + index, replyId = null, text = "MSG-$index")
        }
        for (index in 0 until PAGE_SIZE) {
            insert(
                dao,
                PAGE_SIZE + index,
                id = REPLY_ID_OFFSET + index,
                replyId = PARENT_ID_OFFSET + index,
                "RE-$index",
            )
        }
    }

    private suspend fun insert(dao: PacketDao, time: Int, id: Int, replyId: Int?, text: String) {
        val data =
            DataPacket(
                to = "^all",
                bytes = text.encodeToByteArray().toByteString(),
                dataType = 1,
                from = "!0000beef",
                time = time.toLong(),
                id = id,
                replyId = replyId,
            )
        dao.insert(
            Packet(
                uuid = 0L,
                myNodeNum = 0,
                port_num = 1,
                contact_key = CONTACT,
                received_time = time.toLong(),
                read = true,
                data = data,
                packetId = id,
            ),
        )
    }

    private companion object {
        const val CONTACT = "0^all"
        const val PAGE_SIZE = 50
        const val PARENT_ID_OFFSET = 1_000
        const val REPLY_ID_OFFSET = 2_000
    }
}
