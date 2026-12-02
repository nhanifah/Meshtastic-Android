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
package org.meshtastic.feature.messaging.ui.contact

import org.meshtastic.core.model.Contact
import kotlin.test.Test
import kotlin.test.assertEquals

class WhatsappChatListTest {
    private fun chat(key: String, time: Long?, unread: Int = 0, pinned: Boolean = false) = Contact(
        contactKey = key,
        shortName = key,
        longName = key,
        lastMessageTime = time,
        lastMessageText = null,
        unreadCount = unread,
        messageCount = 0,
        isMuted = false,
        isUnmessageable = false,
        isPinned = pinned,
    )

    private val primary = chat("0^all", time = 1_000)
    private val longFast = chat("1^all", time = 3_000, unread = 1)
    private val emptyChannel = chat("2^all", time = null)
    private val dm = chat("!abcd1234", time = 2_000)
    private val pinnedDm = chat("!feed0001", time = 500, pinned = true)

    @Test
    fun channelsAndDmsShareOneListNewestFirstWithPinsOnTop() {
        val order = whatsappChatList(listOf(primary, emptyChannel, dm, longFast, pinnedDm)).map { it.contactKey }

        assertEquals(listOf("!feed0001", "1^all", "!abcd1234", "0^all", "2^all"), order)
    }

    @Test
    fun unreadAndGroupFiltersNarrowTheList() {
        val all = listOf(primary, emptyChannel, dm, longFast, pinnedDm)

        assertEquals(listOf("1^all"), whatsappChatList(all, WhatsappChatFilter.Unread).map { it.contactKey })
        assertEquals(
            listOf("1^all", "0^all", "2^all"),
            whatsappChatList(all, WhatsappChatFilter.Groups).map { it.contactKey },
        )
    }
}
