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
package org.meshtastic.core.rfsim.ingest

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PdrAndStatisticsTest {
    @Test
    fun wilsonMatchesNewcombe1998() {
        // Newcombe (1998) Stat. Med. 17:857, Table I, method 3 (Wilson score without continuity correction).
        val cases =
            listOf(
                Triple(81 to 263, 0.2553, 0.3662),
                Triple(15 to 148, 0.0624, 0.1605),
                Triple(0 to 20, 0.0, 0.1611),
                Triple(1 to 29, 0.0061, 0.1718),
            )
        cases.forEach { (kn, lo, hi) ->
            val i = assertNotNull(BinomialInterval.wilson(kn.first.toDouble() / kn.second, kn.second.toDouble()))
            assertEquals(lo, i.low, 5e-5, "low $kn")
            assertEquals(hi, i.high, 5e-5, "high $kn")
        }
        assertNull(BinomialInterval.wilson(0.5, 0.0))
    }

    @Test
    fun lag1AndEffectiveSampleSize() {
        // 1,1,0,0,1,1,0,0: mean 0.5, variance 0.25, lag-1 products sum 0.25 over 7 pairs → r1 = 1/7;
        // n_eff = 8 (1 − 1/7) / (1 + 1/7) = 6 (Wilks 2011 eq. 5.12).
        val x = listOf(1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0)
        val rho = assertNotNull(BinomialInterval.lag1(x, (0 until 7).map { it to it + 1 }))
        assertEquals(1.0 / 7, rho, 1e-12)
        assertEquals(6.0, BinomialInterval.effectiveSampleSize(8, rho), 1e-12)
        assertEquals(8.0, BinomialInterval.effectiveSampleSize(8, -0.5), 0.0, "negative ρ clamped")
        assertNull(BinomialInterval.lag1(listOf(1.0, 1.0), listOf(0 to 1)), "constant series")
    }

    @Test
    fun fixturePdrReceivedWinsTrackExcluded() {
        val pdr = PdrCalculator.compute(SyntheticFixture.qc().measurements)
        assertEquals(PdrCalculator.METRIC_NAME, pdr.metricName)
        assertEquals(5, pdr.overall.received)
        assertEquals(7, pdr.overall.total, "TRACK and UNKNOWN rows are not in the denominator")
        val s0 = pdr.segments[0]
        assertEquals(4, s0.estimate.received)
        assertEquals(5, s0.estimate.total)
        assertEquals(1, s0.conflicts)
        assertEquals(1, s0.duplicates)
        assertEquals(21L, s0.firstSeq)
        assertEquals(25L, s0.lastSeq)
        assertEquals(DenominatorKind.OBSERVED_SEQ_RANGE, s0.denominator)
        assertEquals(1, pdr.segments[1].estimate.received)
        assertEquals(2, pdr.segments[1].estimate.total)
        val e = pdr.overall
        assertTrue(assertNotNull(e.wilsonLow) < 5.0 / 7 && 5.0 / 7 < assertNotNull(e.wilsonHigh))
        assertTrue(e.effectiveSampleSize <= e.total)
    }

    @Test
    fun senderLogGivesStrongerDenominator() {
        val log = SenderLog("fixture", 0, (20L..26L).toList())
        val pdr = PdrCalculator.compute(SyntheticFixture.qc().measurements, senderLogs = listOf(log))
        val s0 = pdr.segments[0]
        assertEquals(DenominatorKind.SENDER_LOG, s0.denominator)
        assertEquals(4, s0.estimate.received)
        assertEquals(7, s0.estimate.total)
        assertEquals(2, s0.unaccounted, "seq 20 and 26: sent, never seen")
    }

    @Test
    fun directLinkPdrOnlyWhenIdentifiable() {
        val sessions = listOf(SyntheticFixture.session())
        val pdr = PdrCalculator.compute(SyntheticFixture.qc().measurements, sessions = sessions)
        assertFalse(pdr.directLink.identifiable)
        assertNull(pdr.directLink.estimate)
        assertTrue("MISSED" in pdr.directLink.reason)
        val direct = SyntheticFixture.session(hopLimit = 0)
        val onlyDirect =
            MeasurementQc.run(
                RangeTestNormalizer.normalize(SyntheticFixture.rows().filter { it.hops != 1 }, direct),
                QcConfig(),
                direct,
            )
        val pdr0 = PdrCalculator.compute(onlyDirect.measurements, sessions = listOf(direct))
        assertTrue(pdr0.directLink.identifiable)
        assertNotNull(pdr0.directLink.estimate)
    }

    @Test
    fun breakdowns() {
        val sessions = listOf(SyntheticFixture.session())
        val pdr = PdrCalculator.compute(SyntheticFixture.qc().measurements, sessions = sessions)
        assertEquals(7, pdr.byDistance.sumOf { it.estimate.total })
        assertEquals("0-250 m", pdr.byDistance.first().key)
        assertEquals(listOf("90°"), pdr.byBearingSector.map { it.key })
        assertEquals(listOf("UNKNOWN"), pdr.byEnvironment.map { it.key })
        assertTrue(pdr.byMobility.isNotEmpty())
        assertTrue(pdr.byTime.isNotEmpty())
        assertEquals(7, pdr.byGridCell.sumOf { it.estimate.total })
    }

    @Test
    fun dashboardStatistics() {
        val s = SessionStatistics.of(SyntheticFixture.qc().measurements)
        assertEquals(15, s.totalRows)
        assertEquals(6, s.kindCounts[RowKind.RECEIVED])
        assertEquals(9, s.packetEvents)
        assertEquals(7, s.uniqueSeqs)
        assertEquals(1, s.duplicateRows)
        assertEquals(2, s.segmentCount)
        assertEquals(mapOf(0 to 3, 1 to 1), s.receivedHops)
        assertEquals(3, s.directCandidates)
        assertEquals(1, s.relayedCandidates)
        assertEquals(2, s.hopsUnknownReceived)
        val rssi = assertNotNull(s.rssiDbm)
        assertEquals(-102.0, rssi.min)
        assertEquals(-90.0, rssi.max)
        assertEquals(-99.5, rssi.median)
        assertEquals(1.0, assertNotNull(s.snrDb).median)
        assertEquals(120.0, s.durationS)
        assertTrue(s.timestampsAvailable)
        assertEquals(3 * 110.672, s.routeDistanceM, 0.01)
        assertEquals(442.7, assertNotNull(s.reportedDistanceM).max)
        assertEquals(14, s.locationSources["PHONE"])
        assertEquals(9, s.distanceSeries.sumOf { it.packetEvents })
    }

    @Test
    fun quantileType7() {
        // R: quantile(c(1, 2, 3, 4), 0.25, type = 7) = 1.75; median of an even count is the mean of the middle two.
        assertEquals(1.75, SummaryStats.quantile(listOf(1.0, 2.0, 3.0, 4.0), 0.25), 1e-12)
        assertEquals(2.5, SummaryStats.quantile(listOf(1.0, 2.0, 3.0, 4.0), 0.5), 1e-12)
    }

    @Test
    fun filterSelects() {
        val ms = SyntheticFixture.qc().measurements
        val sessions = listOf(SyntheticFixture.session())
        assertEquals(3, MeasurementFilter(calibrationEligibleOnly = true).apply(ms).size)
        assertEquals(3, MeasurementFilter(kinds = setOf(RowKind.MISSED)).apply(ms).size)
        assertEquals(1, MeasurementFilter(hops = setOf(1)).apply(ms).size)
        assertEquals(2, MeasurementFilter(minRssiDbm = -96.0).apply(ms).size)
        assertEquals(ms.size, MeasurementFilter(presets = setOf("LONG_FAST")).apply(ms, sessions).size)
        assertEquals(0, MeasurementFilter(presets = setOf("SHORT_FAST")).apply(ms, sessions).size)
        assertEquals(5, MeasurementFilter(maxDistanceM = 250.0).apply(ms).size)
        assertTrue(MeasurementFilter(excludeRejected = true).apply(ms).none { it.qcRejected })
    }
}
