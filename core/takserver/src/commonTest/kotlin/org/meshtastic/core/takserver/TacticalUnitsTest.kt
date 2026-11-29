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
package org.meshtastic.core.takserver

import org.meshtastic.core.model.Node
import org.meshtastic.core.takserver.TAKPacketV2Conversion.toTAKPacketV2
import org.meshtastic.proto.Contact
import org.meshtastic.proto.GeoChat
import org.meshtastic.proto.Group
import org.meshtastic.proto.MemberRole
import org.meshtastic.proto.PLI
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.Position
import org.meshtastic.proto.TAKPacket
import org.meshtastic.proto.Team
import org.meshtastic.proto.User
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TacticalUnitsTest {
    private val received = 1_800_000_000L

    private fun legacyPli(team: Team = Team.Red, role: MemberRole = MemberRole.TeamLead, compressed: Boolean = false) =
        TAKPacket.Builder()
            .also { t ->
                t.is_compressed = compressed
                t.contact =
                    Contact.Builder()
                        .also {
                            it.callsign = "ALPHA"
                            it.device_callsign = "ANDROID-1234"
                        }
                        .build()
                t.group =
                    Group.Builder()
                        .also {
                            it.role = role
                            it.team = team
                        }
                        .build()
                t.pli =
                    PLI.Builder()
                        .also {
                            it.latitude_i = -62_000_000
                            it.longitude_i = 1_068_000_000
                            it.altitude = 40
                            it.speed = 3
                            it.course = 90
                        }
                        .build()
            }
            .build()
            .encode()

    @Test
    fun `a legacy position report decodes to a unit with its team and role`() {
        val unit = TacticalUnits.decode(PortNum.ATAK_PLUGIN.value, legacyPli(), senderNodeNum = 7, received)

        assertNotNull(unit)
        assertEquals("ANDROID-1234", unit.uid)
        assertEquals("ALPHA", unit.callsign)
        assertEquals(Team.Red, unit.team)
        assertEquals(MemberRole.TeamLead, unit.role)
        assertEquals(-6.2, unit.latitude, 1e-6)
        assertEquals(106.8, unit.longitude, 1e-6)
        assertEquals(7, unit.senderNodeNum)
        assertEquals(received, unit.timeSeconds)
        assertTrue(unit.staleSeconds > received)
    }

    @Test
    fun `a team with a space in its name keeps its colour`() {
        val unit = TacticalUnits.decode(PortNum.ATAK_PLUGIN.value, legacyPli(team = Team.Dark_Blue), 7, received)

        assertEquals(Team.Dark_Blue, unit?.team)
    }

    @Test
    fun `a compressed legacy report is skipped`() {
        assertNull(TacticalUnits.decode(PortNum.ATAK_PLUGIN.value, legacyPli(compressed = true), 7, received))
    }

    @Test
    fun `chat is not a unit`() {
        val chat =
            TAKPacket.Builder()
                .also { t ->
                    t.contact = Contact.Builder().also { it.callsign = "ALPHA" }.build()
                    t.chat = GeoChat.Builder().also { it.message = "hi" }.build()
                }
                .build()
                .encode()

        assertNull(TacticalUnits.decode(PortNum.ATAK_PLUGIN.value, chat, 7, received))
    }

    @Test
    fun `garbage on a TAK port is not a unit`() {
        assertNull(TacticalUnits.decode(PortNum.ATAK_PLUGIN.value, byteArrayOf(1, 2, 3, 4, 5), 7, received))
        assertNull(TacticalUnits.decode(PortNum.ATAK_PLUGIN_V2.value, byteArrayOf(1, 2, 3, 4, 5), 7, received))
    }

    @Test
    fun `a current position report decodes to a unit`() {
        val cot =
            CoTMessage.pli(
                uid = "MESHTASTIC-!abcd",
                callsign = "BRAVO",
                latitude = -6.25,
                longitude = 106.85,
                team = "Green",
                role = "Medic",
            )
        val wire = TakV2Compressor.compress(assertNotNull(cot.toTAKPacketV2()))

        val unit = TacticalUnits.decode(PortNum.ATAK_PLUGIN_V2.value, wire, senderNodeNum = 9, received)

        assertNotNull(unit)
        assertEquals("MESHTASTIC-!abcd", unit.uid)
        assertEquals("BRAVO", unit.callsign)
        assertEquals(Team.Green, unit.team)
        assertEquals(MemberRole.Medic, unit.role)
        assertEquals(-6.25, unit.latitude, 1e-5)
    }

    @Test
    fun `live keeps each unit's newest report and drops stale ones`() {
        val old = unit("a", time = 100, stale = 1_000)
        val new = unit("a", time = 200, stale = 1_100)
        val gone = unit("b", time = 100, stale = 400)

        val live = TacticalUnits.live(listOf(old, new, gone), nowSeconds = 500)

        assertEquals(listOf(new), live)
    }

    @Test
    fun `our own report carries our uid, team and role`() {
        val node =
            Node(
                num = 1,
                user =
                User.Builder()
                    .also {
                        it.id = "!abcd"
                        it.long_name = "Charlie"
                        it.short_name = "CHL"
                    }
                    .build(),
                position =
                Position.Builder()
                    .also {
                        it.latitude_i = -62_000_000
                        it.longitude_i = 1_068_000_000
                    }
                    .build(),
            )

        val report = TacticalUnitBeacon.selfReport(node, Team.Blue, MemberRole.HQ)

        assertNotNull(report)
        assertEquals("MESHTASTIC-!abcd", report.uid)
        assertEquals("CHL", report.contact?.callsign)
        assertEquals("Blue", report.group?.name)
        assertEquals("HQ", report.group?.role)
    }

    @Test
    fun `no report is made without a position`() {
        val node = Node(num = 1, user = User.Builder().also { it.id = "!abcd" }.build())

        assertNull(TacticalUnitBeacon.selfReport(node, Team.Blue, MemberRole.HQ))
    }

    private fun unit(uid: String, time: Long, stale: Long) = TacticalUnit(
        uid = uid,
        callsign = uid,
        latitude = 1.0,
        longitude = 1.0,
        team = Team.Cyan,
        role = MemberRole.TeamMember,
        speedMetersPerSecond = null,
        courseDegrees = null,
        battery = null,
        timeSeconds = time,
        staleSeconds = stale,
        senderNodeNum = 1,
    )
}
