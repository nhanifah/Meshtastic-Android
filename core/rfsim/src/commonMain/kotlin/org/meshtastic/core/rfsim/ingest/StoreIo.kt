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

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.Source
import okio.buffer
import okio.use

/** File helpers for [RangeTestStore]. */
internal object StoreIo {
    const val RAW = "raw.csv"
    const val MEASUREMENTS = "measurements.jsonl"
    const val REPORT = "report.json"
    const val METADATA = "metadata.json"
    const val MANIFEST = "manifest.json"
    const val MAX_STORED_ISSUES = 1000

    val lineJson: Json = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
    }

    /** Copies [source] to [target] byte for byte; returns (SHA-256 hex, size in bytes). */
    fun hashCopy(fileSystem: FileSystem, source: Source, target: Path): Pair<String, Long> {
        val hashing = HashingSink.sha256(fileSystem.sink(target))
        val size = hashing.buffer().use { it.writeAll(source) }
        return hashing.hash.hex() to size
    }

    fun <T> write(fileSystem: FileSystem, path: Path, serializer: KSerializer<T>, value: T) {
        fileSystem.write(path) { writeUtf8(SessionMetadata.json.encodeToString(serializer, value)) }
    }

    fun <T> read(fileSystem: FileSystem, path: Path, serializer: KSerializer<T>): T? = if (fileSystem.exists(path)) {
        fileSystem.read(path) { SessionMetadata.json.decodeFromString(serializer, readUtf8()) }
    } else {
        null
    }

    fun writeMeasurements(fileSystem: FileSystem, path: Path, measurements: List<RFMeasurement>) {
        fileSystem.write(path) {
            measurements.forEach { writeUtf8(lineJson.encodeToString(RFMeasurement.serializer(), it)).writeUtf8("\n") }
        }
    }

    fun report(result: ParseResult, qc: QcResult?): ValidationReport = ValidationReport(
        summary = result.summary,
        issues = result.issues.take(MAX_STORED_ISSUES),
        issuesTruncated = result.issues.size > MAX_STORED_ISSUES,
        qcFlagCounts = qc?.flagCounts.orEmpty(),
        qcRejected = qc?.rejectedCount ?: 0,
        calibrationEligible = qc?.calibrationEligibleCount ?: 0,
        segments = qc?.segments.orEmpty(),
        metadata = qc?.metadata,
    )
}
