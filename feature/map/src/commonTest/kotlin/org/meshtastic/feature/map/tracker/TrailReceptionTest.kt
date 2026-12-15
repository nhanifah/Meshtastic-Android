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
package org.meshtastic.feature.map.tracker

import org.meshtastic.core.model.Node
import org.meshtastic.proto.MeshPacket
import org.meshtastic.proto.Position
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrailReceptionTest {
    private val sender = 0x11223344
    private val us = node(num = 0x0A0B0C01, latitude = -6.0)

    private fun fix(reception: PointReception?) =
        SelectedTrailPoint(sender, TrailPoint(latitude = -6.30, longitude = 106.8, timeSeconds = 1, reception))

    @Test
    fun `a packet records its hops and last relay byte and signal`() {
        val packet =
            MeshPacket.Builder()
                .also {
                    it.hop_start = 3
                    it.hop_limit = 1
                    it.relay_node = 0x1AB
                    it.rx_snr = -7.5f
                    it.rx_rssi = -112
                }
                .build()

        assertEquals(
            PointReception(hopsAway = 2, relayByte = 0xAB, snr = -7.5f, rssi = -112, viaMqtt = false),
            packet.toReception(),
        )
    }

    @Test
    fun `old firmware records no hops and no relay`() {
        val reception = MeshPacket.Builder().build().toReception()

        assertNull(reception.hopsAway)
        assertNull(reception.relayByte)
    }

    @Test
    fun `a fix heard directly is drawn straight to our radio`() {
        val path = receptionPath(fix(PointReception(hopsAway = 0)), listOf(us), us)

        assertEquals(ReceptionRoute.Direct, path.route)
        assertEquals(listOf(-6.30 to 106.8, -6.0 to 106.75), path.line)
    }

    @Test
    fun `a relayed fix is drawn through the relay that ends in the recorded byte`() {
        val relay = node(num = 0x555500AB, latitude = -6.25)
        val other = node(num = 0x55550012, latitude = -6.5)

        val path = receptionPath(fix(PointReception(hopsAway = 2, relayByte = 0xAB)), listOf(us, relay, other), us)

        val route = assertIs<ReceptionRoute.Relayed>(path.route)
        assertEquals(relay.num, route.relay?.num)
        assertTrue(route.certain)
        assertEquals(listOf(-6.30 to 106.8, -6.25 to 106.75, -6.0 to 106.75), path.line)
    }

    @Test
    fun `two nodes sharing the relay byte pick the nearer and say it is a guess`() {
        val near = node(num = 0x010000AB, latitude = -6.375)
        val far = node(num = 0x020000AB, latitude = -5.0)

        val route = receptionPath(fix(PointReception(hopsAway = 1, relayByte = 0xAB)), listOf(far, near), us).route

        val relayed = assertIs<ReceptionRoute.Relayed>(route)
        assertEquals(near.num, relayed.relay?.num)
        assertFalse(relayed.certain)
    }

    @Test
    fun `an unknown relay draws no line`() {
        val path = receptionPath(fix(PointReception(hopsAway = 1, relayByte = 0xEE)), listOf(us), us)

        val route = assertIs<ReceptionRoute.Relayed>(path.route)
        assertNull(route.relay)
        assertTrue(path.line.isEmpty())
    }

    @Test
    fun `the sender as its own last relay is direct`() {
        val route = receptionPath(fix(PointReception(relayByte = 0x44)), listOf(us), us).route

        assertEquals(ReceptionRoute.Direct, route)
    }

    @Test
    fun `mqtt and own and unrecorded fixes draw no line`() {
        assertEquals(ReceptionRoute.Mqtt, receptionPath(fix(PointReception(viaMqtt = true)), listOf(us), us).route)
        assertEquals(ReceptionRoute.Unknown, receptionPath(fix(PointReception()), listOf(us), us).route)
        val own = SelectedTrailPoint(us.num, TrailPoint(-6.0, 106.75, 1))
        val path = receptionPath(own, listOf(us), us)
        assertEquals(ReceptionRoute.Own, path.route)
        assertTrue(path.line.isEmpty())
    }

    private fun node(num: Int, latitude: Double) = Node(
        num = num,
        position =
        Position.Builder()
            .also {
                it.latitude_i = (latitude * 1e7).toInt()
                it.longitude_i = (106.75 * 1e7).toInt()
            }
            .build(),
    )
}
