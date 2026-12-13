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

import kotlinx.serialization.Serializable

/** One packet heard from the survey beacon. [seq] is set only for range-test beacons, which carry a sequence number. */
data class SurveyReading(val timeMillis: Long, val rssi: Int?, val snr: Float, val seq: Int?)

/** One noise-floor reading reported by our own radio (`LocalStats.noise_floor`). */
data class NoiseSample(val timeMillis: Long, val noiseFloorDbm: Int)

/** How much room a link has above the demodulation floor, in the three bands the gauge paints. */
enum class MarginBand {
    POOR,
    MARGINAL,
    GOOD,
}

/** What the readings say about interference around the node, for example from a nearby cell tower. */
@Serializable
enum class InterferenceHint {
    /** Not enough readings to judge. */
    UNKNOWN,

    /** The noise floor is low and the beacon's SNR matches its RSSI. */
    CLEAR,

    /** The noise floor on our channel is raised: something transmits in or next to it. */
    NOISY,

    /**
     * The beacon arrives loud but its SNR is far worse than RSSI over the noise floor predicts, or many beacons go
     * missing despite a loud signal. Typical of a receiver overloaded by a strong out-of-channel transmitter such as a
     * GSM900/LTE B8 downlink right above the 920–923 MHz band.
     */
    DESENSE,
}

/** Median figures over a window of readings: what the Live tab shows and what a saved spot keeps. */
data class SurveySummary(
    val readings: Int,
    val rssi: Int?,
    val snr: Float?,
    val noiseFloor: Int?,
    val marginDb: Float?,
    val lossPercent: Int?,
    val hint: InterferenceHint,
)

/**
 * Pure rules of the site survey. The margin follows `determineSignalQuality` in core:ui: the worse of SNR above the
 * preset's demodulation floor and RSSI-over-noise above that same floor, so a loud packet on a noisy channel still
 * rates badly.
 */
object SurveyMath {
    /** Margin (dB) at which the gauge turns from red to amber. */
    const val MARGIN_MARGINAL_DB = 5f

    /** Margin (dB) at which the gauge turns green. */
    const val MARGIN_GOOD_DB = 10f

    /** Top of the gauge scale. */
    const val MARGIN_GAUGE_MAX_DB = 20f

    /** Noise floor above this (dBm) counts as a raised floor. Quiet sub-GHz channels read about -110 to -120 dBm. */
    const val NOISY_FLOOR_DBM = -105

    /** RSSI above this (dBm) is a loud beacon: it should demodulate with ease unless the receiver is overloaded. */
    const val LOUD_RSSI_DBM = -100

    /** How far (dB) SNR may fall short of RSSI over the noise floor before it points to desense. */
    const val SNR_SHORTFALL_DB = 10f

    /** Loss (%) that, with a loud beacon, also points to desense. */
    const val DESENSE_LOSS_PERCENT = 20

    private const val PERCENT = 100
    private const val MIN_READINGS = 3

    fun margin(snr: Float, rssi: Int?, noiseFloor: Int?, snrLimit: Float): Float {
        val snrMargin = snr - snrLimit
        return if (rssi != null && noiseFloor != null) minOf(snrMargin, (rssi - noiseFloor) - snrLimit) else snrMargin
    }

    fun band(marginDb: Float): MarginBand = when {
        marginDb >= MARGIN_GOOD_DB -> MarginBand.GOOD
        marginDb >= MARGIN_MARGINAL_DB -> MarginBand.MARGINAL
        else -> MarginBand.POOR
    }

    /**
     * Beacons lost out of those expected, from the sequence numbers seen: the span from the first to the last sequence
     * number is what was sent, the distinct numbers are what arrived. Null without at least two sequenced readings.
     */
    fun lossPercent(readings: List<SurveyReading>): Int? {
        val seqs = readings.mapNotNull { it.seq }.distinct()
        if (seqs.size < 2) return null
        // At least two distinct numbers, so the span is at least 2.
        val expected = seqs.max() - seqs.min() + 1
        return ((expected - seqs.size) * PERCENT / expected).coerceIn(0, PERCENT)
    }

    @Suppress("ReturnCount")
    fun hint(rssi: Int?, snr: Float?, noiseFloor: Int?, lossPercent: Int?, readings: Int): InterferenceHint {
        if (readings < MIN_READINGS && noiseFloor == null) return InterferenceHint.UNKNOWN
        val loud = rssi != null && rssi > LOUD_RSSI_DBM
        val snrShortfall =
            rssi != null && snr != null && noiseFloor != null && (rssi - noiseFloor) - snr > SNR_SHORTFALL_DB
        val lossyWhileLoud = loud && lossPercent != null && lossPercent >= DESENSE_LOSS_PERCENT
        if (readings >= MIN_READINGS && loud && (snrShortfall || lossyWhileLoud)) return InterferenceHint.DESENSE
        if (noiseFloor != null && noiseFloor > NOISY_FLOOR_DBM) return InterferenceHint.NOISY
        return if (readings >= MIN_READINGS) InterferenceHint.CLEAR else InterferenceHint.UNKNOWN
    }

    /** Medians over [readings] and [noise]; the margin uses the median readings so one odd packet cannot swing it. */
    fun summarize(readings: List<SurveyReading>, noise: List<NoiseSample>, snrLimit: Float): SurveySummary {
        val rssi = readings.mapNotNull { it.rssi }.medianInt()
        val snr = readings.map { it.snr }.medianFloat()
        val noiseFloor = noise.map { it.noiseFloorDbm }.medianInt()
        val loss = lossPercent(readings)
        return SurveySummary(
            readings = readings.size,
            rssi = rssi,
            snr = snr,
            noiseFloor = noiseFloor,
            marginDb = snr?.let { margin(it, rssi, noiseFloor, snrLimit) },
            lossPercent = loss,
            hint = hint(rssi, snr, noiseFloor, loss, readings.size),
        )
    }

    /** Gauge needle position, 0–1, for [marginDb] on a 0..[MARGIN_GAUGE_MAX_DB] scale. */
    fun gaugeFraction(marginDb: Float): Float = (marginDb / MARGIN_GAUGE_MAX_DB).coerceIn(0f, 1f)

    /** The slot with the lowest noise floor; ties go to the lower slot number. */
    fun quietestSlot(results: List<SlotNoise>): SlotNoise? =
        results.filter { it.noiseFloor != null }.minWithOrNull(compareBy({ it.noiseFloor }, { it.slot }))

    private fun List<Int>.medianInt(): Int? = if (isEmpty()) null else sorted()[size / 2]

    private fun List<Float>.medianFloat(): Float? = if (isEmpty()) null else sorted()[size / 2]
}

/** Noise measured on one frequency slot during a channel scan; [noiseFloor] is null when the radio reported none. */
@Serializable data class SlotNoise(val slot: Int, val frequencyMhz: Float, val noiseFloor: Int?)
