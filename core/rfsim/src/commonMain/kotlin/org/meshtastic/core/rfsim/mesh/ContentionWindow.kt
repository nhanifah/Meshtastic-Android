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
package org.meshtastic.core.rfsim.mesh

import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random

/**
 * Meshtastic rebroadcast timing, transcribed from firmware `src/mesh/RadioInterface.{h,cpp}` (master, 2026-11-29):
 *
 * * `CWmin = 3`, `CWmax = 8`; `getCWsize(snr) = map(snr, −20, 10, CWmin, CWmax)` (Arduino integer `map`).
 * * router window: `random(0, 2·CW) · slot`; client window: `2·CWmax·slot + random(0, 2^CW) · slot`.
 * * ROUTER_LATE on a duplicate: `getTxDelayMsecWeightedWorst = 2·CWmax·slot + 2^CW·slot`.
 * * channel busy (CAD) before sending: `getTxDelayMsec = random(0, 2^map(util%, 0, 100, CWmin, CWmax)) · slot`.
 * * `slotTimeMsec = max(2.25, NUM_SYM_CAD + 0.5) · 2^SF / BW_kHz + 0.2 + 0.4 + 7` with NUM_SYM_CAD = 2 (sub-GHz).
 *
 * A weak SNR gives a small CW and therefore an earlier slot: the farthest receivers rebroadcast first. Deviation:
 * firmware `map` does not clamp, so SNR outside −20..10 dB would give CW outside 3..8 (and wrap the uint8 below −20);
 * here CW is clamped to 3..8.
 */
object ContentionWindow {
    const val CW_MIN = 3
    const val CW_MAX = 8
    const val SNR_MIN_DB = -20
    const val SNR_MAX_DB = 10

    private const val CAD_SYMBOLS_SX127X = 2.25
    private const val NUM_SYM_CAD = 2
    private const val SX126X_EXTRA_SYMBOLS = 0.5
    private const val PROPAGATION_TURNAROUND_MAC_MS = 0.2 + 0.4 + 7

    /** Arduino `long map(long x, …)`: x truncated toward zero, integer arithmetic. */
    internal fun arduinoMap(x: Double, inMin: Int, inMax: Int, outMin: Int, outMax: Int): Int {
        val xi = x.toLong()
        return ((xi - inMin) * (outMax - outMin) / (inMax - inMin) + outMin).toInt()
    }

    fun cwSize(snrDb: Double): Int {
        val snr = if (snrDb.isNaN()) SNR_MIN_DB.toDouble() else snrDb
        return arduinoMap(snr, SNR_MIN_DB, SNR_MAX_DB, CW_MIN, CW_MAX).coerceIn(CW_MIN, CW_MAX)
    }

    /** Slot time in ms as the firmware stores it (uint32, truncated). */
    fun slotTimeMs(spreadingFactor: Int, bandwidthKhz: Double): Double {
        val symbolMs = (1 shl spreadingFactor) / bandwidthKhz
        val cadSymbols = max(CAD_SYMBOLS_SX127X, NUM_SYM_CAD + SX126X_EXTRA_SYMBOLS)
        return floor(cadSymbols * symbolMs + PROPAGATION_TURNAROUND_MAC_MS)
    }

    /** Rebroadcast delay after first reception, ms. */
    fun rebroadcastDelayMs(role: MeshRole, snrDb: Double, slotMs: Double, rnd: Random): Double {
        val cw = cwSize(snrDb)
        return if (role.earlyWindow) {
            rnd.nextInt(0, 2 * cw) * slotMs
        } else {
            (2 * CW_MAX + rnd.nextInt(0, 1 shl cw)) * slotMs
        }
    }

    /** Smallest / largest possible delay (ms) for [role] at [snrDb]; random(a, b) draws a..b−1. */
    fun delayBoundsMs(role: MeshRole, snrDb: Double, slotMs: Double): ClosedFloatingPointRange<Double> {
        val cw = cwSize(snrDb)
        return if (role.earlyWindow) {
            0.0..((2 * cw - 1) * slotMs)
        } else {
            (2 * CW_MAX * slotMs)..((2 * CW_MAX + (1 shl cw) - 1) * slotMs)
        }
    }

    /** `getTxDelayMsecWeightedWorst`: where ROUTER_LATE parks a pending rebroadcast on hearing a duplicate. */
    fun worstClientDelayMs(snrDb: Double, slotMs: Double): Double = (2 * CW_MAX + (1 shl cwSize(snrDb))) * slotMs

    /** Re-delay when CAD finds the channel busy. */
    fun channelBusyDelayMs(channelUtilizationPct: Double, slotMs: Double, rnd: Random): Double {
        val cw = arduinoMap(channelUtilizationPct, 0, PERCENT, CW_MIN, CW_MAX).coerceIn(CW_MIN, CW_MAX)
        return rnd.nextInt(0, 1 shl cw) * slotMs
    }

    private const val PERCENT = 100
}
