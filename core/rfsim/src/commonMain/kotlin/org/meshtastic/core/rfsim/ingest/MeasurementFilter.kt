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

/**
 * Selection of measurements for dashboards and analyses. Every criterion is optional (null = no constraint). A range
 * criterion excludes measurements whose value is unknown. Distance uses [RFMeasurement.bestDistanceM]. [presets] needs
 * the sessions passed to [apply].
 */
@Serializable
data class MeasurementFilter(
    val sessionIds: Set<String>? = null,
    val segmentIds: Set<Int>? = null,
    val minDistanceM: Double? = null,
    val maxDistanceM: Double? = null,
    val minRssiDbm: Double? = null,
    val maxRssiDbm: Double? = null,
    val minSnrDb: Double? = null,
    val maxSnrDb: Double? = null,
    val kinds: Set<RowKind>? = null,
    val hops: Set<Int>? = null,
    val maxGpsAccuracyM: Double? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
    val transmitterIds: Set<String>? = null,
    val receiverIds: Set<String>? = null,
    val presets: Set<String>? = null,
    val calibrationEligibleOnly: Boolean = false,
    val excludeRejected: Boolean = false,
) {
    fun apply(
        measurements: List<RFMeasurement>,
        sessions: List<MeasurementSession> = emptyList(),
    ): List<RFMeasurement> {
        val presetOf = sessions.associate { it.sessionId to it.modem.presetName }
        return measurements.filter { matches(it, presetOf) }
    }

    fun matches(m: RFMeasurement, presetBySession: Map<String, String?> = emptyMap()): Boolean =
        identity(m, presetBySession) && values(m) && flags(m)

    private fun identity(m: RFMeasurement, presetBySession: Map<String, String?>): Boolean =
        (sessionIds == null || m.sessionId in sessionIds) &&
            (segmentIds == null || m.segmentId in segmentIds) &&
            (kinds == null || m.kind in kinds) &&
            (transmitterIds == null || m.originalTxId in transmitterIds) &&
            (receiverIds == null || m.receiverId in receiverIds) &&
            (presets == null || m.sessionId?.let { presetBySession[it] } in presets)

    private fun values(m: RFMeasurement): Boolean = within(m.bestDistanceM, minDistanceM, maxDistanceM) &&
        within(m.rssiDbm, minRssiDbm, maxRssiDbm) &&
        within(m.snrDb, minSnrDb, maxSnrDb) &&
        within(m.gpsAccuracyM, null, maxGpsAccuracyM) &&
        (hops == null || m.hops in hops) &&
        (fromMs == null || m.timestampMs >= fromMs) &&
        (toMs == null || m.timestampMs <= toMs)

    private fun flags(m: RFMeasurement): Boolean =
        (!calibrationEligibleOnly || m.calibrationEligible) && (!excludeRejected || !m.qcRejected)

    private fun within(value: Double?, min: Double?, max: Double?): Boolean =
        (min == null && max == null) || (value != null && value >= (min ?: value) && value <= (max ?: value))
}
