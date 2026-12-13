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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SurveyMathTest {
    private val longFastLimit = -17.5f

    private fun reading(seq: Int?, rssi: Int? = -98, snr: Float = 3.5f, t: Long = seq?.toLong() ?: 0L) =
        SurveyReading(t, rssi, snr, seq)

    @Test
    fun marginIsSnrAboveTheFloorWithoutNoise() {
        assertEquals(21f, SurveyMath.margin(3.5f, rssi = -98, noiseFloor = null, snrLimit = longFastLimit))
    }

    @Test
    fun marginTakesTheWorseOfSnrAndRssiOverNoise() {
        // RSSI over noise is 14 dB: 31.5 dB above the floor, so SNR (21 dB above) decides.
        assertEquals(21f, SurveyMath.margin(3.5f, -98, -112, longFastLimit))
        // On a noisy channel RSSI over noise is only -8 dB: 9.5 dB above the floor, worse than SNR.
        assertEquals(9.5f, SurveyMath.margin(3.5f, -98, -90, longFastLimit))
    }

    @Test
    fun bandsFollowTheGaugeColours() {
        assertEquals(MarginBand.POOR, SurveyMath.band(4.9f))
        assertEquals(MarginBand.MARGINAL, SurveyMath.band(5f))
        assertEquals(MarginBand.MARGINAL, SurveyMath.band(9.9f))
        assertEquals(MarginBand.GOOD, SurveyMath.band(10f))
    }

    @Test
    fun lossCountsGapsBetweenSequenceNumbers() {
        val readings = listOf(1, 2, 4, 5, 6, 10).map { reading(it) }
        // 10 sent (1..10), 6 arrived.
        assertEquals(40, SurveyMath.lossPercent(readings))
    }

    @Test
    fun lossIgnoresDuplicatesAndNeedsTwoSequencedReadings() {
        assertEquals(0, SurveyMath.lossPercent(listOf(reading(3), reading(3), reading(4))))
        assertNull(SurveyMath.lossPercent(listOf(reading(3), reading(null))))
    }

    @Test
    fun loudBeaconWithPoorSnrIsDesense() {
        // -80 dBm over a -115 dBm floor should give ~35 dB SNR; -5 dB is overload.
        assertEquals(InterferenceHint.DESENSE, SurveyMath.hint(-80, -5f, -115, 0, readings = 5))
    }

    @Test
    fun loudBeaconWithHeavyLossIsDesense() {
        assertEquals(InterferenceHint.DESENSE, SurveyMath.hint(-85, 8f, null, 35, readings = 5))
    }

    @Test
    fun raisedNoiseFloorIsNoisy() {
        assertEquals(InterferenceHint.NOISY, SurveyMath.hint(-110, -2f, -98, 0, readings = 5))
    }

    @Test
    fun consistentReadingsAreClear() {
        assertEquals(InterferenceHint.CLEAR, SurveyMath.hint(-98, 10f, -112, 0, readings = 5))
    }

    @Test
    fun tooFewReadingsAreUnknown() {
        assertEquals(InterferenceHint.UNKNOWN, SurveyMath.hint(-98, 10f, null, null, readings = 1))
    }

    @Test
    fun summaryUsesMedians() {
        val readings =
            listOf(
                reading(1, rssi = -100, snr = 2f),
                reading(2, rssi = -98, snr = 4f),
                reading(3, rssi = -60, snr = 30f), // one odd packet must not swing the result
            )
        val noise = listOf(NoiseSample(1, -113), NoiseSample(2, -112), NoiseSample(3, -111))
        val summary = SurveyMath.summarize(readings, noise, longFastLimit)
        assertEquals(-98, summary.rssi)
        assertEquals(4f, summary.snr)
        assertEquals(-112, summary.noiseFloor)
        assertEquals(21.5f, summary.marginDb)
        assertEquals(0, summary.lossPercent)
        assertEquals(InterferenceHint.CLEAR, summary.hint)
    }

    @Test
    fun emptySummaryHasNoMargin() {
        val summary = SurveyMath.summarize(emptyList(), emptyList(), longFastLimit)
        assertNull(summary.marginDb)
        assertEquals(InterferenceHint.UNKNOWN, summary.hint)
    }

    @Test
    fun gaugeFractionClamps() {
        assertEquals(0f, SurveyMath.gaugeFraction(-3f))
        assertEquals(0.5f, SurveyMath.gaugeFraction(10f))
        assertEquals(1f, SurveyMath.gaugeFraction(40f))
    }

    @Test
    fun quietestSlotPrefersLowestNoiseThenLowerSlot() {
        val results =
            listOf(
                SlotNoise(1, 920.125f, -116),
                SlotNoise(2, 920.375f, -118),
                SlotNoise(3, 920.625f, -118),
                SlotNoise(4, 920.875f, null),
            )
        assertEquals(2, SurveyMath.quietestSlot(results)?.slot)
        assertNull(SurveyMath.quietestSlot(listOf(SlotNoise(1, 920f, null))))
    }
}
