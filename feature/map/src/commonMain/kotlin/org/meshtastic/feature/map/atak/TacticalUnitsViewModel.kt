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
package org.meshtastic.feature.map.atak

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.nowSeconds
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.MeshLog
import org.meshtastic.core.repository.AtakModePrefs
import org.meshtastic.core.repository.MeshLogRepository
import org.meshtastic.core.takserver.TacticalUnit
import org.meshtastic.core.takserver.TacticalUnits
import org.meshtastic.core.ui.viewmodel.stateInWhileSubscribed
import kotlin.time.Duration.Companion.seconds

/** What ATAK mode draws on the main map. Empty, with [enabled] false, while the tactical map is off. */
data class TacticalMapState(val enabled: Boolean = false, val units: List<TacticalUnit> = emptyList()) {
    /** Nodes drawn as a unit rather than as a chip. */
    val unitNodeNums: Set<Int> = units.mapTo(mutableSetOf()) { it.senderNodeNum }
}

/**
 * The TAK units heard on the mesh, for ATAK mode's map. Read from the mesh log, so units heard while the map was closed
 * are there when it opens; nothing is read while the tactical map is off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@KoinViewModel
class TacticalUnitsViewModel(
    atakModePrefs: AtakModePrefs,
    meshLogRepository: MeshLogRepository,
    dispatchers: CoroutineDispatchers,
) : ViewModel() {
    val state: StateFlow<TacticalMapState> =
        atakModePrefs.tacticalMap
            .flatMapLatest { enabled ->
                if (!enabled) {
                    flowOf(TacticalMapState())
                } else {
                    val sinceMillis = (nowSeconds - TacticalUnits.MAX_LIFETIME_SECONDS) * MILLIS_PER_SECOND
                    val (v1, v2) = TacticalUnits.PORTS
                    combine(
                        meshLogRepository.getLogsOnPortSince(v1, sinceMillis, MAX_UNIT_LOGS),
                        meshLogRepository.getLogsOnPortSince(v2, sinceMillis, MAX_UNIT_LOGS),
                    ) { legacy, current ->
                        legacy + current
                    }
                        .conflate()
                        .map { logs -> logs.toTacticalUnits() }
                        .transformLatest { reports ->
                            // Re-emitted when the next unit goes stale, so it leaves the map on time.
                            while (true) {
                                val now = nowSeconds
                                val live = TacticalUnits.live(reports, now)
                                emit(TacticalMapState(enabled = true, units = live))
                                val next = live.minOfOrNull { it.staleSeconds } ?: break
                                delay((next - now).coerceAtLeast(1).seconds)
                            }
                        }
                        .distinctUntilChanged()
                        .flowOn(dispatchers.default)
                }
            }
            .stateInWhileSubscribed(initialValue = TacticalMapState(enabled = atakModePrefs.tacticalMap.value))

    private companion object {
        const val MAX_UNIT_LOGS = 2_000
        const val MILLIS_PER_SECOND = 1000L
    }
}

/** The units in these TAK-port logs. Our own reports, logged as [MeshLog.NODE_NUM_LOCAL], are left out. */
internal fun List<MeshLog>.toTacticalUnits(): List<TacticalUnit> = mapNotNull { log ->
    if (log.fromNum == MeshLog.NODE_NUM_LOCAL) return@mapNotNull null
    val decoded = log.meshPacket?.decoded ?: return@mapNotNull null
    TacticalUnits.decode(
        portNum = decoded.portnum.value,
        payload = decoded.payload.toByteArray(),
        senderNodeNum = log.fromNum,
        receivedSeconds = log.received_date / MILLIS,
    )
}

private const val MILLIS = 1000L
