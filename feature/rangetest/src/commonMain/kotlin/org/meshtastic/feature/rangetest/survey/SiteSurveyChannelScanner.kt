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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.annotation.Single
import org.meshtastic.core.common.di.ApplicationCoroutineScope
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.model.Channel
import org.meshtastic.core.model.ConnectionState
import org.meshtastic.core.model.TelemetryType
import org.meshtastic.core.model.noiseFloorOrNull
import org.meshtastic.core.model.numChannels
import org.meshtastic.core.repository.NodeRepository
import org.meshtastic.core.repository.RadioConfigRepository
import org.meshtastic.core.repository.RadioController
import org.meshtastic.proto.ChannelSettings
import org.meshtastic.proto.Config
import org.meshtastic.proto.Config.LoRaConfig

/** Why a channel scan stopped early. */
enum class ScanError {
    /** No LoRa config yet, or the region has a single slot (or a fixed one), so there is nothing to compare. */
    NOT_SCANNABLE,

    /** The radio did not come back after a slot change. */
    RECONNECT_TIMEOUT,

    /** The scan was cancelled; the original slot was put back. */
    CANCELLED,

    /** Anything else; the original slot was put back. */
    FAILED,
}

data class SiteSurveyScanState(
    val running: Boolean = false,
    val slot: Int? = null,
    val totalSlots: Int = 0,
    val results: List<SlotNoise> = emptyList(),
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val error: ScanError? = null,
)

/**
 * Measures the noise floor on every frequency slot of the radio's region. The radio listens on one frequency only, so
 * each slot means a LoRa config write (`channel_num`), which reboots the radio; the app then waits for it to reconnect,
 * asks for `LOCAL_STATS` a few times and keeps the median noise floor. While a slot other than its own is set, the
 * radio is off its mesh.
 *
 * The original `channel_num` is always written back at the end, also when the scan fails or is cancelled. The scan runs
 * in the application scope so leaving the screen cannot strand the radio on a test slot.
 */
@Single
class SiteSurveyChannelScanner(
    private val radioConfigRepository: RadioConfigRepository,
    private val radioController: RadioController,
    private val nodeRepository: NodeRepository,
    private val applicationScope: ApplicationCoroutineScope,
) {
    private val mutex = Mutex()
    private var job: Job? = null
    private val stateFlow = MutableStateFlow(SiteSurveyScanState())
    val state: StateFlow<SiteSurveyScanState> = stateFlow.asStateFlow()

    fun start() {
        if (job?.isActive == true) return
        job = applicationScope.launch { mutex.withLock { scan() } }
    }

    fun cancel() {
        job?.cancel()
    }

    /** Moves the radio to [slot] for good. Every other radio of the mesh has to use the same slot. */
    fun useSlot(slot: Int) {
        if (job?.isActive == true) return
        job = applicationScope.launch {
            mutex.withLock {
                val lora = radioConfigRepository.localConfigFlow.first().lora ?: return@withLock
                try {
                    applySlot(lora, slot)
                } catch (e: CancellationException) {
                    throw e
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    Logger.e(e) { "Site survey: could not set slot $slot" }
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun scan() {
        val lora = radioConfigRepository.localConfigFlow.first().lora
        val total = lora?.numChannels ?: 0
        if (lora == null || total <= 1 || lora.override_frequency != 0f) {
            stateFlow.value = SiteSurveyScanState(error = ScanError.NOT_SCANNABLE, finishedAt = nowMillis)
            return
        }
        val primary =
            radioConfigRepository.channelSetFlow.first().settings.firstOrNull() ?: ChannelSettings.Builder().build()
        stateFlow.value = SiteSurveyScanState(running = true, totalSlots = total, startedAt = nowMillis)
        var error: ScanError? = null
        try {
            for (slot in 1..total) {
                stateFlow.update { it.copy(slot = slot) }
                applySlot(lora, slot)
                val floor = sampleNoiseFloor()
                val frequency = slotFrequency(primary, lora, slot)
                stateFlow.update { it.copy(results = it.results + SlotNoise(slot, frequency, floor)) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ReconnectTimeout) {
            Logger.w(e) { "Site survey scan: radio did not reconnect" }
            error = ScanError.RECONNECT_TIMEOUT
        } catch (e: Exception) {
            Logger.e(e) { "Site survey scan failed" }
            error = ScanError.FAILED
        } finally {
            if (!currentCoroutineContext().isActive) error = ScanError.CANCELLED
            withContext(NonCancellable) {
                restoreSlot(lora)
                stateFlow.update { it.copy(running = false, slot = null, finishedAt = nowMillis, error = error) }
            }
        }
    }

    /** Puts the radio back on its own slot. Runs under NonCancellable; any other failure is only logged. */
    private suspend fun restoreSlot(lora: LoRaConfig) {
        try {
            // A cancel can land mid-reboot: the write only reaches a connected radio.
            withTimeoutOrNull(RECONNECT_WAIT_MS) {
                radioController.connectionState.first { it == ConnectionState.Connected }
            }
            applySlot(lora, lora.channel_num)
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Logger.e(e) { "Site survey scan: original slot not restored" }
        }
    }

    /** Writes [slot] when the radio is on another one and waits for the reboot that follows. */
    private suspend fun applySlot(base: LoRaConfig, slot: Int) {
        val current = radioConfigRepository.localConfigFlow.first().lora ?: base
        if (current.channel_num == slot) return
        radioController.setLocalConfig(Config.Builder().also { wb -> wb.lora = current.withSlot(slot) }.build())
        awaitReboot()
    }

    private suspend fun awaitReboot() {
        val connection = radioController.connectionState
        // A LoRa change reboots the radio; if it does not drop the link within this time, it applied the change live.
        withTimeoutOrNull(DISCONNECT_WAIT_MS) { connection.first { it != ConnectionState.Connected } }
        withTimeoutOrNull(RECONNECT_WAIT_MS) { connection.first { it == ConnectionState.Connected } }
            ?: throw ReconnectTimeout()
        delay(SETTLE_MS)
    }

    /** Median of the noise-floor reports that arrive within [SAMPLE_MS], asking for one every [SAMPLE_POLL_MS]. */
    private suspend fun sampleNoiseFloor(): Int? {
        val values = mutableListOf<Int>()
        withTimeoutOrNull(SAMPLE_MS) {
            coroutineScope {
                launch {
                    nodeRepository.localStats.drop(1).collect { stats -> stats.noiseFloorOrNull?.let(values::add) }
                }
                while (true) {
                    requestLocalStats()
                    delay(SAMPLE_POLL_MS)
                }
            }
        }
        return values.sorted().getOrNull(values.size / 2)
    }

    private suspend fun requestLocalStats() {
        val myNum = nodeRepository.myNodeInfo.value?.myNodeNum ?: return
        try {
            radioController.requestTelemetry(
                radioController.generatePacketId(),
                myNum,
                TelemetryType.LOCAL_STATS.ordinal,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Logger.d(e) { "Site survey scan: noise request skipped" }
        }
    }

    private class ReconnectTimeout : Exception("radio did not reconnect")

    companion object {
        private const val DISCONNECT_WAIT_MS = 15_000L
        private const val RECONNECT_WAIT_MS = 120_000L
        private const val SETTLE_MS = 3_000L
        private const val SAMPLE_MS = 25_000L
        private const val SAMPLE_POLL_MS = 5_000L

        /** Centre frequency (MHz) of [slot] for the radio's region and preset. */
        fun slotFrequency(primary: ChannelSettings, lora: LoRaConfig, slot: Int): Float =
            Channel(primary, lora.withSlot(slot)).radioFreq

        /**
         * The slot the radio is on now: the explicit `channel_num`, or the one hashed from the primary channel name.
         */
        fun activeSlot(primary: ChannelSettings, lora: LoRaConfig): Int = Channel(primary, lora).channelNum

        private fun LoRaConfig.withSlot(slot: Int): LoRaConfig =
            newBuilder().also { wb -> wb.channel_num = slot }.build()
    }
}
