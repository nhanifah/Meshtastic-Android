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

/**
 * Packet delivery ratio from range-test measurements.
 *
 * Per segment, each seq counts once (TRACK rows never count): RECEIVED wins over MISSED for the same seq (the conflict
 * is counted), duplicates are ignored. The denominator is every seq from the first to the last observed one, or, when a
 * [SenderLog] for the segment is given, exactly the seqs the sender sent (stronger: losses before the first and after
 * the last reception count too). Seqs in the denominator without any row count as lost and have no position, so they
 * enter the overall and per-segment ratios but not the spatial breakdowns.
 */
object PdrCalculator {
    const val METRIC_NAME = "observed end-to-end PDR"
    const val LEVEL = "network"

    fun compute(
        measurements: List<RFMeasurement>,
        senderLogs: List<SenderLog> = emptyList(),
        sessions: List<MeasurementSession> = emptyList(),
        config: PdrConfig = PdrConfig(),
    ): PdrReport {
        val segments =
            measurements
                .filter { it.kind.isPacketEvent && it.seqUnwrapped != null }
                .groupBy { it.sessionId to it.segmentId }
                .toList()
                .sortedWith(compareBy({ it.first.first.orEmpty() }, { it.first.second }))
                .map { (key, rows) ->
                    val log = senderLogs.find { it.sessionId == key.first && it.segmentId == key.second }
                    resolve(key.first, key.second, rows, log)
                }
        val outcomes = segments.flatMap { it.second }
        val breakdowns = PdrBreakdowns(outcomes, sessions, config)
        return PdrReport(
            metricName = METRIC_NAME,
            level = LEVEL,
            overall = estimate(outcomes, config.z),
            segments = segments.map { it.first },
            byDistance = breakdowns.byDistance(),
            byGridCell = breakdowns.byGridCell(),
            byBearingSector = breakdowns.byBearing(),
            byTime = breakdowns.byTime(),
            byMobility = breakdowns.byMobility(),
            byEnvironment = breakdowns.byEnvironment(),
            directLink = directLink(outcomes, measurements, sessions, config),
        )
    }

    private fun resolve(
        sessionId: String?,
        segmentId: Int,
        rows: List<RFMeasurement>,
        log: SenderLog?,
    ): Pair<SegmentPdr, List<SeqOutcome>> {
        val bySeq = rows.groupBy { checkNotNull(it.seqUnwrapped) }
        val observed = bySeq.mapValues { (seq, same) ->
            val received = same.firstOrNull { it.kind == RowKind.RECEIVED }
            SeqOutcome(sessionId, segmentId, seq, received != null, received ?: same.first())
        }
        val wanted: Iterable<Long> = log?.sentSeqs?.distinct()?.sorted() ?: (bySeq.keys.min()..bySeq.keys.max())
        val outcomes = wanted.map { observed[it] ?: SeqOutcome(sessionId, segmentId, it, false, null) }
        val logSet = log?.sentSeqs?.toSet()
        val segment =
            SegmentPdr(
                sessionId = sessionId,
                segmentId = segmentId,
                denominator = if (log == null) DenominatorKind.OBSERVED_SEQ_RANGE else DenominatorKind.SENDER_LOG,
                firstSeq = outcomes.firstOrNull()?.seq,
                lastSeq = outcomes.lastOrNull()?.seq,
                unaccounted = outcomes.count { it.representative == null },
                conflicts =
                bySeq.values.count { s ->
                    s.any { it.kind == RowKind.RECEIVED } && s.any { it.kind == RowKind.MISSED }
                },
                duplicates = bySeq.values.sumOf { s -> s.groupBy { it.kind }.values.sumOf { it.size - 1 } },
                receivedOutsideLog =
                if (logSet == null) 0 else observed.values.count { it.received && it.seq !in logSet },
                estimate = estimate(outcomes, BinomialInterval.Z95),
            )
        return segment to outcomes
    }

    /** PDR, Wilson interval, lag-1 autocorrelation over consecutive seqs and the effective-sample-size interval. */
    internal fun estimate(outcomes: List<SeqOutcome>, z: Double): PdrEstimate {
        val n = outcomes.size
        val k = outcomes.count { it.received }
        val p = if (n == 0) null else k.toDouble() / n
        val ordered = outcomes.sortedWith(compareBy({ it.sessionId.orEmpty() }, { it.segmentId }, { it.seq }))
        val pairs =
            (0 until ordered.size - 1)
                .filter { i ->
                    val a = ordered[i]
                    val b = ordered[i + 1]
                    a.sessionId == b.sessionId && a.segmentId == b.segmentId && b.seq == a.seq + 1
                }
                .map { it to it + 1 }
        val rho = BinomialInterval.lag1(ordered.map { if (it.received) 1.0 else 0.0 }, pairs)
        val nEff = BinomialInterval.effectiveSampleSize(n, rho)
        val wilson = p?.let { BinomialInterval.wilson(it, n.toDouble(), z) }
        val effective = p?.let { BinomialInterval.wilson(it, nEff, z) }
        return PdrEstimate(k, n, p, wilson?.low, wilson?.high, rho, nEff, effective?.low, effective?.high)
    }

    private fun directLink(
        outcomes: List<SeqOutcome>,
        measurements: List<RFMeasurement>,
        sessions: List<MeasurementSession>,
        config: PdrConfig,
    ): DirectLinkPdr {
        val ids = measurements.map { it.sessionId }.toSet()
        val relevant = sessions.filter { it.sessionId in ids }
        val complete = relevant.isNotEmpty() && relevant.size == ids.size
        val hopLimitZero = complete && relevant.all { it.modem.hopLimit == 0 }
        val declared = complete && relevant.all { it.directLinkDeclaration != null }
        val direct = measurements.count { it.linkAttribution == LinkAttribution.DIRECT_CANDIDATE }
        val relayed = measurements.count { it.linkAttribution == LinkAttribution.RELAYED_CANDIDATE }
        return if ((hopLimitZero || declared) && relayed == 0) {
            val reason =
                if (hopLimitZero) {
                    "hop limit 0 on every session: every delivered beacon is direct"
                } else {
                    "user-declared direct link on every session (USER_PROVIDED assumption, not measured)"
                }
            DirectLinkPdr(true, reason, estimate(outcomes, config.z))
        } else {
            DirectLinkPdr(
                identifiable = false,
                reason =
                "not identifiable: MISSED rows carry no hop information (a lost beacon has no path), so losses " +
                    "cannot be split between the direct link and relays; received direct candidates $direct, " +
                    "relayed $relayed. Use the observed end-to-end PDR, or record with hop limit 0.",
                estimate = null,
            )
        }
    }
}
