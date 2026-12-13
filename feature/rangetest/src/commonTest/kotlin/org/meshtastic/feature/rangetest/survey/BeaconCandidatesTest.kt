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
package org.meshtastic.feature.rangetest.survey

import org.meshtastic.proto.MeshPacket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BeaconCandidatesTest {

    private fun node(
        num: Int,
        name: String = "Node $num",
        link: BeaconLink = BeaconLink.DIRECT,
        lastHeard: Int = 100,
        favorite: Boolean = false,
        beacons: Boolean = false,
    ) = BeaconCandidate(
        num = num,
        name = name,
        shortName = name.take(4),
        lastHeardSec = lastHeard,
        snr = 5f,
        rssi = -100,
        hopsAway = if (link == BeaconLink.DIRECT) 0 else 2,
        link = link,
        isFavorite = favorite,
        sendsBeacons = beacons,
    )

    @Test
    fun linkPrefersMqttAndTreatsUnknownHopsAsRelayed() {
        assertEquals(BeaconLink.DIRECT, BeaconCandidates.link(viaMqtt = false, hopsAway = 0))
        assertEquals(BeaconLink.RELAYED, BeaconCandidates.link(viaMqtt = false, hopsAway = 3))
        assertEquals(BeaconLink.RELAYED, BeaconCandidates.link(viaMqtt = false, hopsAway = -1))
        assertEquals(BeaconLink.MQTT, BeaconCandidates.link(viaMqtt = true, hopsAway = 0))
    }

    @Test
    fun hidesIndirectNodesUnlessAskedAndCountsThem() {
        val all = listOf(node(1), node(2, link = BeaconLink.MQTT), node(3, link = BeaconLink.RELAYED))

        val direct = BeaconCandidates.pick(all, query = "", showAll = false)
        assertEquals(listOf(1), direct.rows.map { it.num })
        assertEquals(2, direct.hiddenMatches)

        val everything = BeaconCandidates.pick(all, query = "", showAll = true)
        assertEquals(listOf(1, 3, 2), everything.rows.map { it.num })
        assertEquals(0, everything.hiddenMatches)
    }

    @Test
    fun searchMatchesNameShortNameAndNodeId() {
        val tracker = 0x9eb76170.toInt()
        val all = listOf(node(0x1f2c3c11, name = "Station Alfi"), node(tracker, name = "Tracker"))

        assertEquals(listOf(0x1f2c3c11), BeaconCandidates.pick(all, "alfi", false).rows.map { it.num })
        assertEquals(listOf(0x1f2c3c11), BeaconCandidates.pick(all, "STAT", false).rows.map { it.num })
        assertEquals(listOf(tracker), BeaconCandidates.pick(all, "!9eb7", false).rows.map { it.num })
        assertEquals(listOf(tracker), BeaconCandidates.pick(all, " 6170 ", false).rows.map { it.num })
        assertTrue(BeaconCandidates.pick(all, "nothing", false).rows.isEmpty())
    }

    @Test
    fun hiddenCountFollowsTheSearch() {
        val all = listOf(node(1, name = "Alpha"), node(2, name = "Alpha relay", link = BeaconLink.RELAYED))

        assertEquals(1, BeaconCandidates.pick(all, "alpha", false).hiddenMatches)
        assertEquals(0, BeaconCandidates.pick(all, "zulu", false).hiddenMatches)
    }

    @Test
    fun ordersBeaconSendersThenFavouritesThenMostRecent() {
        val all =
            listOf(
                node(1, lastHeard = 500),
                node(2, lastHeard = 100, favorite = true),
                node(3, lastHeard = 50, beacons = true),
                node(4, lastHeard = 900),
            )

        assertEquals(listOf(3, 2, 4, 1), BeaconCandidates.pick(all, "", false).rows.map { it.num })
    }

    @Test
    fun nodeIdIsPaddedLowercaseHex() {
        assertEquals("!00000abc", node(0xabc).id)
        assertEquals("!9eb76170", node(0x9eb76170.toInt()).id)
    }

    @Test
    fun onlyPacketsHeardStraightFromTheBeaconCount() {
        fun packet(start: Int, limit: Int, mqtt: Boolean = false) =
            MeshPacket.Builder().hop_start(start).hop_limit(limit).via_mqtt(mqtt).build()

        assertTrue(heardDirect(packet(start = 3, limit = 3)))
        assertFalse(heardDirect(packet(start = 3, limit = 1)))
        assertFalse(heardDirect(packet(start = 3, limit = 3, mqtt = true)))
        // Old firmware leaves hop_start at 0: no way to tell, so it is taken as direct.
        assertTrue(heardDirect(packet(start = 0, limit = 3)))
    }
}
