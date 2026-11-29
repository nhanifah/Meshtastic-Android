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
package org.meshtastic.core.rfsim.eval

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import org.meshtastic.core.rfsim.engine.IngestObservations
import org.meshtastic.core.rfsim.engine.Observation
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geodata.BoundingBox
import org.meshtastic.core.rfsim.ingest.MeasurementQc
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RangeTestKml
import org.meshtastic.core.rfsim.ingest.RangeTestNormalizer
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor

/** One real session: user metadata merged with the KML target position, normalized + QC'd rows, observations. */
internal class LoadedSession(
    val name: String,
    val session: MeasurementSession,
    val measurements: List<RFMeasurement>,
    val observations: List<Observation>,
)

/**
 * Loads the user's git-ignored real sessions exactly as `RealSessionBridgeTest` does, plus [MeasurementQc] (weights, QC
 * rejection). Null when the fixture files are not in the workspace.
 */
internal object EvalSessions {
    const val RESOURCES = "src/jvmTest/resources"
    const val DAY1 = "daf70077-rangetest-buntut-tikus"
    const val DAY2 = "220890cb-rangetest-buntuttikus-day2"
    const val YAGI = "d8a2cd14-rangetest-yagi"
    val CALIBRATION = listOf(DAY1, DAY2)

    /** Metres per degree of latitude at the equator (the smallest value, so the 1 km margin is never short). */
    private const val M_PER_DEG_LAT_MIN = 110_574.0
    private const val M_PER_DEG_LON_EQ = 111_320.0
    private const val GRID_DEG = 0.01

    fun load(name: String, fs: FileSystem = FileSystem.SYSTEM): LoadedSession? {
        val kml = "$RESOURCES/$name.kml".toPath()
        val meta = "$RESOURCES/$name.meta.json".toPath()
        if (!fs.exists(kml) || !fs.exists(meta)) return null
        val parsed = fs.source(kml).buffer().use { RangeTestKml.read(it) }
        val fromKml = RangeTestKml.session(parsed, name)
        val user = SessionMetadata.fromJson(fs.read(meta) { readUtf8() })
        val session =
            user.copy(
                transmitter = user.transmitter.copy(position = fromKml.transmitter.position),
                metadataProvenance = fromKml.metadataProvenance + user.metadataProvenance,
            )
        val normalized = RangeTestNormalizer.normalize(parsed.rows, session)
        val qc = MeasurementQc.run(normalized, session = session).measurements
        return LoadedSession(name, session, qc, IngestObservations.from(qc, session))
    }

    /**
     * The geodata request box: all observation positions of [sessions] and [tx], grown by [marginM] on every side,
     * rounded outward to [GRID_DEG]. This box is the only location information that leaves the machine.
     */
    fun bbox(sessions: List<LoadedSession>, tx: LatLon, marginM: Double = 1_000.0): BoundingBox {
        val pts = sessions.flatMap { s -> s.observations.map { it.position } } + tx
        val south = pts.minOf { it.latitude }
        val north = pts.maxOf { it.latitude }
        val maxAbsLat = maxOf(abs(south), abs(north))
        val dLat = marginM / M_PER_DEG_LAT_MIN
        val dLon = marginM / (M_PER_DEG_LON_EQ * cos(maxAbsLat * PI / 180))
        return BoundingBox(
            south = floorGrid(south - dLat),
            west = floorGrid(pts.minOf { it.longitude } - dLon),
            north = ceilGrid(north + dLat),
            east = ceilGrid(pts.maxOf { it.longitude } + dLon),
        )
    }

    private fun floorGrid(v: Double) = Math.round(floor(v / GRID_DEG + 1e-9) * GRID_DEG * 100) / 100.0

    private fun ceilGrid(v: Double) = Math.round(ceil(v / GRID_DEG - 1e-9) * GRID_DEG * 100) / 100.0
}
