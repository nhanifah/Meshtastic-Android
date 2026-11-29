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

import co.touchlab.kermit.Logger
import okio.ByteString.Companion.toByteString
import org.meshtastic.core.takserver.TAKPacketConversion.toCoTMessage
import org.meshtastic.proto.MemberRole
import org.meshtastic.proto.PortNum
import org.meshtastic.proto.TAKPacket
import org.meshtastic.proto.Team

/**
 * A TAK unit heard on the mesh: someone's position report (PLI) with the team and role it was sent under.
 *
 * Read by Meshtastic itself, so ATAK mode works without the ATAK app: the reports come from other Meshtastic phones in
 * ATAK mode and from ATAK users whose radios share our channel.
 */
data class TacticalUnit(
    val uid: String,
    val callsign: String,
    val latitude: Double,
    val longitude: Double,
    val team: Team,
    val role: MemberRole,
    val speedMetersPerSecond: Double?,
    val courseDegrees: Double?,
    val battery: Int?,
    val timeSeconds: Long,
    val staleSeconds: Long,
    /** The mesh node that sent the report. */
    val senderNodeNum: Int,
)

/** Decoding of TAK position reports from the mesh, and picking the live ones. Pure, so it is tested off-device. */
object TacticalUnits {
    /** The uid prefix Meshtastic puts on its own reports, followed by the node's user id. */
    const val MESHTASTIC_UID_PREFIX = "MESHTASTIC-"

    /** The TAK ports, as mesh-log port numbers. */
    val PORTS: List<Int> = listOf(PortNum.ATAK_PLUGIN.value, PortNum.ATAK_PLUGIN_V2.value)

    /**
     * The unit in [payload] received on [portNum] from [senderNodeNum], or null when it is not a position report (chat,
     * shapes, routes) or cannot be read.
     *
     * Times are taken from [receivedSeconds], when we heard it, not from the sender's clock: a phone's clock can be
     * off, and a legacy report carries no time at all. The report keeps its own lifetime, within [MIN_LIFETIME_SECONDS]
     * and [MAX_LIFETIME_SECONDS].
     */
    @Suppress("TooGenericExceptionCaught")
    fun decode(portNum: Int, payload: ByteArray, senderNodeNum: Int, receivedSeconds: Long): TacticalUnit? {
        val cot =
            try {
                when (portNum) {
                    PortNum.ATAK_PLUGIN_V2.value ->
                        CoTXmlParser(TakV2Compressor.decompressToXml(payload)).parse().getOrNull()

                    PortNum.ATAK_PLUGIN.value -> {
                        val packet = TAKPacket.ADAPTER.decode(payload.toByteString())
                        // A compressed v1 packet carries unishox2 bytes in its strings; the radio also delivers a
                        // decompressed copy, which is the one worth reading.
                        if (packet.is_compressed) null else packet.toCoTMessage()
                    }

                    else -> null
                }
            } catch (e: Exception) {
                // Any failure here is a malformed packet (bad protobuf, bad zstd frame, bad XML): not a unit.
                Logger.d(e) { "Unreadable TAK packet on port $portNum" }
                null
            }
        return cot?.toTacticalUnit(senderNodeNum, receivedSeconds)
    }

    /** The newest report of each unit in [units] that is still live at [nowSeconds], ordered by callsign. */
    fun live(units: List<TacticalUnit>, nowSeconds: Long): List<TacticalUnit> = units
        .groupBy { it.uid }
        .mapNotNull { (_, reports) -> reports.maxByOrNull { it.timeSeconds } }
        .filter { it.staleSeconds > nowSeconds }
        .sortedBy { it.callsign }

    /** Shortest and longest time a report stays on the map. */
    const val MIN_LIFETIME_SECONDS = 60L
    const val MAX_LIFETIME_SECONDS = 60 * 60L

    /** The uid Meshtastic sends its reports under for the node whose user id is [userId]. */
    fun meshtasticUid(userId: String): String = MESHTASTIC_UID_PREFIX + userId
}

private const val POSITION_COT_PREFIX = "a-"

private fun CoTMessage.toTacticalUnit(senderNodeNum: Int, receivedSeconds: Long): TacticalUnit? {
    if (!type.startsWith(POSITION_COT_PREFIX) || (latitude == 0.0 && longitude == 0.0)) return null
    val groupName = group?.name
    val roleName = group?.role
    return TacticalUnit(
        uid = uid,
        callsign = contact?.callsign?.ifBlank { null } ?: uid,
        latitude = latitude,
        longitude = longitude,
        team =
        groupName?.let { Team.fromValue(TakConversionHelpers.getTeamValue(it.replace(' ', '_'))) }
            ?: Team.Unspecifed_Color,
        role =
        roleName?.let { MemberRole.fromValue(TakConversionHelpers.getMemberRoleValue(it)) }
            ?: MemberRole.Unspecifed,
        speedMetersPerSecond = track?.speed,
        courseDegrees = track?.course,
        battery = status?.battery,
        timeSeconds = receivedSeconds,
        staleSeconds =
        receivedSeconds +
            (stale.epochSeconds - time.epochSeconds).coerceIn(
                TacticalUnits.MIN_LIFETIME_SECONDS,
                TacticalUnits.MAX_LIFETIME_SECONDS,
            ),
        senderNodeNum = senderNodeNum,
    )
}
