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
package org.meshtastic.feature.node.model

import org.meshtastic.core.model.MeshLog
import org.meshtastic.proto.Data
import org.meshtastic.proto.FromRadio
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.PortNum
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NeighborInfoEntryTest {

    private fun log(uuid: String, time: Long, id: Int, requestId: Int = 0, wantResponse: Boolean = false) = MeshLog(
        uuid = uuid,
        message_type = "Packet",
        received_date = time,
        raw_message = "",
        portNum = PortNum.NEIGHBORINFO_APP.value,
        fromRadio =
        FromRadio.Builder()
            .also { radio ->
                radio.packet =
                    MeshPacket.Builder()
                        .also { packet ->
                            packet.id = id
                            packet.decoded =
                                Data.Builder()
                                    .also { data ->
                                        data.portnum = PortNum.NEIGHBORINFO_APP
                                        data.request_id = requestId
                                        data.want_response = wantResponse
                                    }
                                    .build()
                        }
                        .build()
            }
            .build(),
    )

    @Test
    fun broadcastsAloneMakeTheLogAvailable() {
        // The reported bug: neighbor info heard only through the node's broadcasts hid the menu.
        val state = MetricsState(neighborInfoResults = listOf(log("b1", time = 100, id = 7)))
        assertTrue(state.hasNeighborInfoLogs())
    }

    @Test
    fun noRequestsAndNoResultsHidesTheLog() {
        assertFalse(MetricsState().hasNeighborInfoLogs())
    }

    @Test
    fun responseFoldsIntoItsRequestAndBroadcastsStandAlone() {
        val request = log("req", time = 100, id = 42, wantResponse = true)
        val response = log("res", time = 110, id = 43, requestId = 42)
        val broadcast = log("bc", time = 200, id = 44)
        val unanswered = log("req2", time = 50, id = 45, wantResponse = true)

        val entries = neighborInfoEntries(listOf(request, unanswered), listOf(response, broadcast))

        assertEquals(listOf("bc", "req", "req2"), entries.map { it.log.uuid })
        assertEquals(NeighborInfoEntry.Received(broadcast), entries[0])
        assertEquals("res", (entries[1] as NeighborInfoEntry.Requested).response?.uuid)
        assertNull((entries[2] as NeighborInfoEntry.Requested).response)
    }

    @Test
    fun ourOwnOutgoingRequestsAreNotShownAsReceived() {
        // On the local node's page, results come from the same sender as our requests to other nodes.
        val outgoingRequest = log("out", time = 100, id = 9, wantResponse = true)
        assertTrue(neighborInfoEntries(emptyList(), listOf(outgoingRequest)).isEmpty())
    }
}
