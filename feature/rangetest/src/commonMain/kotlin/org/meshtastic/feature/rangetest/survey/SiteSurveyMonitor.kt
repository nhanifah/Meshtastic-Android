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

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.annotation.Single
import org.meshtastic.core.common.di.ApplicationCoroutineScope
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.model.TelemetryType
import org.meshtastic.core.model.noiseFloorOrNull
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.PhoneLocationProvider
import org.meshtastic.core.repository.PhoneLocationState
import org.meshtastic.core.repository.RadioController
import org.meshtastic.core.repository.ServiceRepository
import org.meshtastic.feature.rangetest.RangeTestBeacon
import org.meshtastic.feature.rangetest.RangeTestFix
import org.meshtastic.feature.rangetest.RangeTestRecorder
import org.meshtastic.feature.rangetest.RangeTestSignal
import org.meshtastic.proto.MeshPacket

/** Live state of the survey: the beacon being measured and the readings of the last [SiteSurveyMonitor.WINDOW_MS]. */
data class SiteSurveyLiveState(
    val beaconNum: Int? = null,
    val beaconName: String? = null,
    /** Packets from the beacon that came through a relay or MQTT: they say nothing about our spot, so not counted. */
    val indirectPackets: Int = 0,
    val startedAt: Long? = null,
    val readings: List<SurveyReading> = emptyList(),
    val noise: List<NoiseSample> = emptyList(),
    val lastHeardAt: Long? = null,
    val fix: RangeTestFix? = null,
) {
    val isRunning: Boolean
        get() = beaconNum != null
}

/**
 * Watches one beacon node for the site survey. Every packet heard from it (on any port) gives an RSSI and SNR; a
 * range-test beacon also gives a sequence number, from which loss is counted. Our own radio's noise floor is asked for
 * every [NOISE_POLL_MS] with a `LOCAL_STATS` telemetry request: the request never leaves the radio, so it costs no
 * airtime.
 *
 * Application-scoped, so the readings survive leaving the screen; only one survey runs at a time.
 */
@Single
class SiteSurveyMonitor(
    private val serviceRepository: ServiceRepository,
    private val nodeRepository: NodeRepository,
    private val radioController: RadioController,
    private val phoneLocationProvider: PhoneLocationProvider,
    private val applicationScope: ApplicationCoroutineScope,
    dispatchers: CoroutineDispatchers,
) {
    private val mutex = Mutex()
    private val serial = dispatchers.default.limitedParallelism(1)
    private var job: Job? = null
    private val stateFlow = MutableStateFlow(SiteSurveyLiveState())
    val state: StateFlow<SiteSurveyLiveState> = stateFlow.asStateFlow()

    suspend fun start(beaconNum: Int, beaconName: String) = mutex.withLock {
        job?.cancel()
        stateFlow.value = SiteSurveyLiveState(beaconNum = beaconNum, beaconName = beaconName, startedAt = nowMillis)
        job =
            applicationScope.launch(serial) {
                coroutineScope {
                    launch { pollNoiseFloor() }
                    launch { collectNoiseFloor() }
                    launch { trackFix() }
                    serviceRepository.meshPacketFlow
                        .filter { it.from == beaconNum && it.decoded != null }
                        .collect { packet ->
                            if (!heardDirect(packet)) {
                                stateFlow.update { it.copy(indirectPackets = it.indirectPackets + 1) }
                                return@collect
                            }
                            val beacon = RangeTestBeacon.parse(packet)
                            // The sender's end-of-run notice repeats the last sequence number: not a reading.
                            if (beacon?.isEnd == true) return@collect
                            val now = nowMillis
                            val reading =
                                SurveyReading(now, RangeTestSignal.rssiOrNull(packet), packet.rx_snr, beacon?.seq)
                            stateFlow.update { s ->
                                s.copy(
                                    readings = (s.readings + reading).trimmed(now) { it.timeMillis },
                                    lastHeardAt = now,
                                )
                            }
                        }
                }
            }
    }

    suspend fun stop() = mutex.withLock {
        job?.cancel()
        job = null
        stateFlow.value = SiteSurveyLiveState()
    }

    /** Forgets the readings so far, for example after moving to a new spot; the beacon stays selected. */
    fun resetReadings() = stateFlow.update {
        it.copy(readings = emptyList(), noise = emptyList(), indirectPackets = 0, startedAt = nowMillis)
    }

    private suspend fun pollNoiseFloor() {
        while (currentCoroutineContext().isActive) {
            val myNum = nodeRepository.myNodeInfo.value?.myNodeNum
            if (myNum != null) {
                try {
                    radioController.requestTelemetry(
                        radioController.generatePacketId(),
                        myNum,
                        TelemetryType.LOCAL_STATS.ordinal,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    // Disconnected or the queue is full: the next poll tries again.
                    Logger.d(e) { "Site survey noise poll skipped" }
                }
            }
            delay(NOISE_POLL_MS)
        }
    }

    private suspend fun collectNoiseFloor() {
        // The current value is whatever the radio last reported, possibly long ago: only fresh reports count.
        nodeRepository.localStats.drop(1).collect { stats ->
            val floor = stats.noiseFloorOrNull ?: return@collect
            val now = nowMillis
            stateFlow.update { s ->
                s.copy(noise = (s.noise + NoiseSample(now, floor)).trimmed(now) { it.timeMillis })
            }
        }
    }

    private suspend fun trackFix() {
        combine(
            phoneLocationProvider.locationUpdates().onStart { emit(PhoneLocationState(true, true, null)) },
            nodeRepository.ourNodeInfo,
        ) { phone, ourNode ->
            RangeTestRecorder.bestFix(phone, ourNode, nowMillis)
        }
            .catch { Logger.w(it) { "Site survey location stream failed" } }
            .collect { fix -> if (fix != null) stateFlow.update { it.copy(fix = fix) } }
    }

    private inline fun <T> List<T>.trimmed(now: Long, time: (T) -> Long): List<T> = filter {
        now - time(it) <= WINDOW_MS
    }
        .takeLast(MAX_SAMPLES)

    companion object {
        /** Readings older than this drop out of the live window. */
        const val WINDOW_MS = 5 * 60_000L
        const val NOISE_POLL_MS = 10_000L
        private const val MAX_SAMPLES = 600
    }
}

/**
 * Only a packet our radio caught straight from the beacon measures this spot. A relayed copy carries the relay's signal
 * and an MQTT copy none; a sender too old to fill hop_start is taken as direct.
 */
internal fun heardDirect(packet: MeshPacket): Boolean =
    packet.via_mqtt != true && (RangeTestSignal.hops(packet) ?: 0) == 0
