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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.meshtastic.core.model.ConnectionState
import org.meshtastic.core.model.Node
import org.meshtastic.core.repository.AtakModePrefs
import org.meshtastic.core.repository.MeshConfigHandler
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.ServiceRepository
import org.meshtastic.proto.MemberRole
import org.meshtastic.proto.Team
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds

/**
 * Sends our own position to the mesh as a TAK unit while [AtakModePrefs.broadcastUnit] is on and the radio is
 * connected, so other Meshtastic phones in ATAK mode draw us in our team colour. No ATAK app or TAK server is involved.
 *
 * The team and role are the radio's own TAK module settings. One report goes out every [INTERVAL_SECONDS].
 */
class TacticalUnitBeacon(
    private val takMeshIntegration: TAKMeshIntegration,
    private val nodeRepository: NodeRepository,
    private val meshConfigHandler: MeshConfigHandler,
    private val serviceRepository: ServiceRepository,
    private val atakModePrefs: AtakModePrefs,
) {
    @Volatile private var job: Job? = null

    fun start(scope: CoroutineScope) {
        job?.cancel()
        job = scope.launch {
            combine(atakModePrefs.broadcastUnit, serviceRepository.connectionState) { enabled, state ->
                enabled && state == ConnectionState.Connected
            }
                .collectLatest { active ->
                    if (!active) return@collectLatest
                    while (true) {
                        sendOnce()
                        delay(INTERVAL_SECONDS.seconds)
                    }
                }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun sendOnce() {
        val node = nodeRepository.ourNodeInfo.value ?: return
        val takConfig = meshConfigHandler.moduleConfig.value.tak
        val report = selfReport(node, takConfig?.team, takConfig?.role) ?: return
        val sent = takMeshIntegration.sendToMesh(report)
        Logger.d { "ATAK mode unit report sent=$sent" }
    }

    companion object {
        const val INTERVAL_SECONDS = 120L

        /** Our TAK position report, or null while we have no position or user id. */
        fun selfReport(node: Node, team: Team?, role: MemberRole?): CoTMessage? {
            if (node.validPosition == null || node.user.id.isBlank()) return null
            return CoTMessage.pli(
                uid = TacticalUnits.meshtasticUid(node.user.id),
                callsign = node.user.toTakCallsign(),
                latitude = node.latitude,
                longitude = node.longitude,
                speed = (node.position.ground_speed ?: 0).toDouble(),
                course = (node.position.ground_track ?: 0) * GROUND_TRACK_TO_DEGREES,
                team = TakConversionHelpers.teamToColorName(team),
                role = TakConversionHelpers.roleToName(role),
                battery = node.batteryLevel?.takeIf { it in 1..MAX_BATTERY } ?: DEFAULT_TAK_BATTERY,
                staleMinutes = STALE_MINUTES,
            )
        }

        private const val STALE_MINUTES = 10
        private const val MAX_BATTERY = 100
        private const val GROUND_TRACK_TO_DEGREES = 1e-5
    }
}
