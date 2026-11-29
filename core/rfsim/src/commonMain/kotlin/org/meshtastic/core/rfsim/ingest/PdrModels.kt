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

import kotlinx.serialization.Serializable

/** Where the PDR denominator came from. */
@Serializable
enum class DenominatorKind {
    /** Every seq from the first to the last observed one in the segment; nothing before or after is known. */
    OBSERVED_SEQ_RANGE,

    /** The sender's own list of sent seqs: losses at the start and end of the run are counted too. */
    SENDER_LOG,
}

/** The seqs the sender actually transmitted in one segment (e.g. from a SENDER-role session). */
@Serializable data class SenderLog(val sessionId: String?, val segmentId: Int, val sentSeqs: List<Long>)

/**
 * A packet delivery ratio with its uncertainty. [wilsonLow]/[wilsonHigh] treat outcomes as independent;
 * [effectiveLow]/[effectiveHigh] use the effective sample size from lag-1 autocorrelation (losses come in bursts, so
 * the independent interval is too narrow).
 */
@Serializable
data class PdrEstimate(
    val received: Int,
    val total: Int,
    val pdr: Double?,
    val wilsonLow: Double?,
    val wilsonHigh: Double?,
    val lag1Autocorrelation: Double?,
    val effectiveSampleSize: Double,
    val effectiveLow: Double?,
    val effectiveHigh: Double?,
)

@Serializable data class PdrBin(val key: String, val lower: Double?, val upper: Double?, val estimate: PdrEstimate)

@Serializable
data class SegmentPdr(
    val sessionId: String?,
    val segmentId: Int,
    val denominator: DenominatorKind,
    val firstSeq: Long?,
    val lastSeq: Long?,
    /** Seqs in the denominator with neither a RECEIVED nor a MISSED row (counted as lost, no position). */
    val unaccounted: Int,
    /** Seqs with both a RECEIVED and a MISSED row; RECEIVED wins. */
    val conflicts: Int,
    /** Extra rows for a seq already seen with the same kind. */
    val duplicates: Int,
    /** Received seqs absent from the sender log (only with [DenominatorKind.SENDER_LOG]); not counted. */
    val receivedOutsideLog: Int,
    val estimate: PdrEstimate,
)

/** Direct-link PDR exists only when losses can be attributed to the direct link. */
@Serializable data class DirectLinkPdr(val identifiable: Boolean, val reason: String, val estimate: PdrEstimate?)

/**
 * PDR report. [metricName] is deliberately "observed end-to-end PDR": with managed flooding a beacon counts as
 * delivered whether it came directly or over relays, so this is a network-level ratio, not a link property.
 */
@Serializable
data class PdrReport(
    val metricName: String,
    val level: String,
    val overall: PdrEstimate,
    val segments: List<SegmentPdr>,
    val byDistance: List<PdrBin>,
    val byGridCell: List<PdrBin>,
    val byBearingSector: List<PdrBin>,
    val byTime: List<PdrBin>,
    val byMobility: List<PdrBin>,
    val byEnvironment: List<PdrBin>,
    val directLink: DirectLinkPdr,
)

private const val DEFAULT_TIME_BIN_MS = 5L * 60L * 1000L

/** Bin sizes for the PDR breakdowns. */
@Serializable
data class PdrConfig(
    val distanceBinM: Double = 250.0,
    val gridCellM: Double = 250.0,
    val bearingSectors: Int = 8,
    val timeBinMs: Long = DEFAULT_TIME_BIN_MS,
    val z: Double = BinomialInterval.Z95,
)

/** One seq's resolved outcome; [representative] is its RECEIVED row (or MISSED row), null when unaccounted. */
internal class SeqOutcome(
    val sessionId: String?,
    val segmentId: Int,
    val seq: Long,
    val received: Boolean,
    val representative: RFMeasurement?,
)
