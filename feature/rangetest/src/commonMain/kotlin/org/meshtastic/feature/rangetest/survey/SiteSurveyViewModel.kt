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

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import org.koin.core.annotation.KoinViewModel
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.model.Node
import org.meshtastic.core.model.numChannels
import org.meshtastic.core.model.snrLimit
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.RadioConfigRepository
import org.meshtastic.core.repository.ServiceRepository
import org.meshtastic.core.ui.viewmodel.safeLaunch
import org.meshtastic.core.ui.viewmodel.stateInWhileSubscribed
import org.meshtastic.feature.rangetest.RangeTestBeacon
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.proto.Config.LoRaConfig.ModemPreset

/** The radio's frequency plan, for the Channel scan tab. */
data class SurveyRadioPlan(val region: String, val totalSlots: Int, val activeSlot: Int?, val scannable: Boolean)

/** Backs the Site Survey screen: the live beacon readings, the channel scan and the saved spots. */
@KoinViewModel
class SiteSurveyViewModel(
    private val monitor: SiteSurveyMonitor,
    private val scanner: SiteSurveyChannelScanner,
    private val spotStore: SiteSurveySpotStore,
    nodeRepository: NodeRepository,
    serviceRepository: ServiceRepository,
    radioConfigRepository: RadioConfigRepository,
) : ViewModel() {

    val live: StateFlow<SiteSurveyLiveState> = monitor.state

    val scan: StateFlow<SiteSurveyScanState> = scanner.state

    /** The preset's demodulation floor (dB), which the margin is measured from. LongFast when unknown. */
    val snrLimit: StateFlow<Float> =
        radioConfigRepository.localConfigFlow
            .map { config -> config.lora?.modem_preset.snrLimit }
            .stateInWhileSubscribed(initialValue = (null as ModemPreset?).snrLimit)

    val summary: StateFlow<SurveySummary?> =
        combine(monitor.state, snrLimit) { state, limit ->
            if (state.isRunning) SurveyMath.summarize(state.readings, state.noise, limit) else null
        }
            .stateInWhileSubscribed(initialValue = null)

    private val queryFlow = MutableStateFlow("")
    val query: StateFlow<String> = queryFlow

    private val showAllFlow = MutableStateFlow(false)
    val showAll: StateFlow<Boolean> = showAllFlow

    /** Nodes heard sending Range Test beacons since this screen opened: the readings a survey wants most. */
    private val beaconSenders: StateFlow<Set<Int>> =
        serviceRepository.meshPacketFlow
            .filter { RangeTestBeacon.parse(it) != null }
            .scan(emptySet<Int>()) { senders, packet -> senders + packet.from }
            .stateInWhileSubscribed(initialValue = emptySet())

    private val candidates =
        combine(nodeRepository.nodeDBbyNum, nodeRepository.myNodeInfo, beaconSenders) { nodes, me, senders ->
            nodes.values
                .filter { it.num != me?.myNodeNum && !it.isIgnored }
                // The picker keys rows by node number: one row per node.
                .distinctBy { it.num }
                .map { node -> node.toCandidate(node.num in senders) }
        }

    val picker: StateFlow<BeaconPickerList> =
        combine(candidates, queryFlow, showAllFlow) { all, query, showAll ->
            BeaconCandidates.pick(all, query, showAll)
        }
            .stateInWhileSubscribed(initialValue = BeaconPickerList(emptyList(), hiddenMatches = 0))

    /** Saved spots, best margin first; spots without a margin go last. */
    val spots: StateFlow<List<SurveySpot>> =
        spotStore.spots
            .map { list -> list.sortedWith(compareByDescending<SurveySpot> { it.marginDb ?: Float.NEGATIVE_INFINITY }) }
            .stateInWhileSubscribed(initialValue = emptyList())

    val radioPlan: StateFlow<SurveyRadioPlan?> =
        combine(radioConfigRepository.localConfigFlow, radioConfigRepository.channelSetFlow) { config, channels ->
            val lora = config.lora ?: return@combine null
            val total = lora.numChannels
            val primary = channels.settings.firstOrNull() ?: ChannelSettings.Builder().build()
            SurveyRadioPlan(
                region = lora.region.name,
                totalSlots = total,
                activeSlot = SiteSurveyChannelScanner.activeSlot(primary, lora).takeIf { it > 0 },
                scannable = total > 1 && lora.override_frequency == 0f,
            )
        }
            .stateInWhileSubscribed(initialValue = null)

    init {
        safeLaunch(tag = "siteSurveyLoadSpots") { spotStore.load() }
    }

    fun setQuery(query: String) {
        queryFlow.value = query
    }

    fun setShowAll(showAll: Boolean) {
        showAllFlow.value = showAll
    }

    fun selectBeacon(candidate: BeaconCandidate) {
        queryFlow.value = ""
        safeLaunch(tag = "siteSurveyStart") { monitor.start(candidate.num, candidate.name) }
    }

    fun stop() {
        safeLaunch(tag = "siteSurveyStop") { monitor.stop() }
    }

    fun resetReadings() = monitor.resetReadings()

    /**
     * Saves where the user stands now, from the readings of the last [SPOT_WINDOW_MS] (or the whole window when nothing
     * arrived that recently, so a slow beacon can still be saved).
     */
    fun saveSpot(name: String) {
        val state = monitor.state.value
        if (!state.isRunning) return
        val now = nowMillis
        val since = now - SPOT_WINDOW_MS
        val recent = state.readings.filter { it.timeMillis >= since }.ifEmpty { state.readings }
        val noise = state.noise.filter { it.timeMillis >= since }.ifEmpty { state.noise }
        val summary = SurveyMath.summarize(recent, noise, snrLimit.value)
        val first = (recent.map { it.timeMillis } + noise.map { it.timeMillis }).minOrNull() ?: now
        val spot =
            SurveySpot(
                id = now,
                name = name.trim().ifBlank { "Spot ${spots.value.size + 1}" },
                timeMillis = now,
                latitude = state.fix?.latitude,
                longitude = state.fix?.longitude,
                rssi = summary.rssi,
                snr = summary.snr,
                noiseFloor = summary.noiseFloor,
                marginDb = summary.marginDb,
                lossPercent = summary.lossPercent,
                readings = summary.readings,
                windowSeconds = ((now - first) / MILLIS_PER_SECOND).toInt(),
                hint = summary.hint,
                beaconName = state.beaconName,
            )
        safeLaunch(tag = "siteSurveySaveSpot") { spotStore.add(spot) }
    }

    fun deleteSpot(id: Long) {
        safeLaunch(tag = "siteSurveyDeleteSpot") { spotStore.delete(id) }
    }

    fun renameSpot(id: Long, name: String) {
        if (name.isBlank()) return
        safeLaunch(tag = "siteSurveyRenameSpot") { spotStore.rename(id, name.trim()) }
    }

    fun startScan() = scanner.start()

    fun cancelScan() = scanner.cancel()

    fun useSlot(slot: Int) = scanner.useSlot(slot)

    companion object {
        /** A saved spot summarizes this much of the most recent readings. */
        const val SPOT_WINDOW_MS = 2 * 60_000L
        private const val MILLIS_PER_SECOND = 1000L
    }
}

private fun Node.toCandidate(sendsBeacons: Boolean) = BeaconCandidate(
    num = num,
    name = user.long_name.ifBlank { user.short_name.ifBlank { user.id } },
    shortName = user.short_name,
    lastHeardSec = lastHeard,
    snr = snrOrNull,
    rssi = rssiOrNull,
    hopsAway = hopsAway,
    link = BeaconCandidates.link(viaMqtt, hopsAway),
    isFavorite = isFavorite,
    sendsBeacons = sendsBeacons,
)
