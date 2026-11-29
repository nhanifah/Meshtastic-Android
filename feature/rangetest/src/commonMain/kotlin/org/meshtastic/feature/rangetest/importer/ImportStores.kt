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
package org.meshtastic.feature.rangetest.importer

import okio.FileSystem
import okio.Path
import org.meshtastic.core.rfsim.ingest.MeasurementSession
import org.meshtastic.core.rfsim.ingest.RFMeasurement
import org.meshtastic.core.rfsim.ingest.RangeTestStore
import org.meshtastic.core.rfsim.ingest.SessionMetadata
import org.meshtastic.core.rfsim.ingest.ValidationReport

/**
 * The on-disk side of imports under one root:
 * - `csv/`: the `core:rfsim` [RangeTestStore] (raw bytes + SHA-256, measurements, report, metadata, manifest);
 * - `kml/`: [KmlSessionStore], the same layout for KML;
 * - `records/<id>.json`: the app's [ImportRecord] (format, untimed flag);
 * - `staging/`: picked files waiting for confirmation.
 */
internal class ImportStores(val fileSystem: FileSystem, root: Path) {
    val csv = RangeTestStore(fileSystem, root / "csv")
    val kml = KmlSessionStore(fileSystem, root / "kml")
    val stagingDir: Path = root / "staging"
    private val recordsDir = root / "records"

    fun exists(id: String): Boolean = csv.manifest(id) != null || kml.exists(id)

    fun record(id: String): ImportRecord? {
        val path = recordsDir / "$id.json"
        if (!fileSystem.exists(path)) return null
        return fileSystem.read(path) { SessionMetadata.json.decodeFromString(ImportRecord.serializer(), readUtf8()) }
    }

    fun writeRecord(record: ImportRecord) {
        fileSystem.createDirectories(recordsDir)
        fileSystem.write(recordsDir / "${record.storeId}.json") {
            writeUtf8(SessionMetadata.json.encodeToString(ImportRecord.serializer(), record))
        }
    }

    fun measurements(id: String): List<RFMeasurement> =
        if (kml.exists(id)) kml.measurements(id) else csv.readMeasurements(id)

    fun metadata(id: String): MeasurementSession? = if (kml.exists(id)) kml.metadata(id) else csv.readMetadata(id)

    fun report(id: String): ValidationReport? = if (kml.exists(id)) kml.report(id) else csv.readReport(id)

    /** Removes the raw file and everything derived from it. */
    fun delete(id: String) {
        csv.delete(id)
        kml.delete(id)
        fileSystem.delete(recordsDir / "$id.json", mustExist = false)
    }
}
