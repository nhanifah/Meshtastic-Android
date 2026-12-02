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
package org.meshtastic.feature.messaging.component

import org.meshtastic.core.model.MessageStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WhatsappTickTest {
    @Test
    fun ticksFollowDeliveryState() {
        assertEquals(WhatsappTick.Pending, whatsappTickFor(null))
        assertEquals(WhatsappTick.Pending, whatsappTickFor(MessageStatus.UNKNOWN))
        assertEquals(WhatsappTick.Pending, whatsappTickFor(MessageStatus.QUEUED))
        assertEquals(WhatsappTick.Sent, whatsappTickFor(MessageStatus.ENROUTE))
        assertEquals(WhatsappTick.Sent, whatsappTickFor(MessageStatus.SFPP_ROUTING))
        assertEquals(WhatsappTick.Relayed, whatsappTickFor(MessageStatus.DELIVERED))
        assertEquals(WhatsappTick.Relayed, whatsappTickFor(MessageStatus.SFPP_CONFIRMED))
        assertEquals(WhatsappTick.Failed, whatsappTickFor(MessageStatus.ERROR))
    }

    @Test
    fun onlyTheRecipientsOwnAckIsBlue() {
        // RECEIVED is set only when the DM's destination node acknowledged; an implicit ack from a relay is DELIVERED.
        val blue = MessageStatus.entries.filter { whatsappTickFor(it) == WhatsappTick.Acknowledged }
        assertEquals(listOf(MessageStatus.RECEIVED), blue)
    }

    @Test
    fun metaSpacerLeavesRoomForTicksAndKeepsOneBreakPoint() {
        val withTick = whatsappMetaSpacer("09:15", hasTick = true)
        val withoutTick = whatsappMetaSpacer("09:15", hasTick = false)

        assertTrue(withTick.length > withoutTick.length)
        assertEquals(' ', withTick.first())
        assertTrue(withTick.drop(1).all { it == ' ' })
    }
}
