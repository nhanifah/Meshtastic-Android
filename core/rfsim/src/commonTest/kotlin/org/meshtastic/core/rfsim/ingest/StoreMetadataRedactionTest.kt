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

import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.ValueSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreMetadataRedactionTest {
    private val root = "/rangetest".toPath()

    @Test
    fun sha256MatchesFips180Example() {
        // FIPS 180-2 Appendix B.1: SHA-256("abc").
        val fs = FakeFileSystem()
        val out = RangeTestStore(fs, root).import(Buffer().writeUtf8("abc"), "abc.csv", 0)
        val rejected = assertIs<ImportOutcome.Rejected>(out)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", rejected.sha256)
        assertTrue(RangeTestStore(fs, root).list().isEmpty())
    }

    @Test
    fun importKeepsRawRefusesDuplicateAndDeletes() {
        val fs = FakeFileSystem()
        val store = RangeTestStore(fs, root)
        val imported =
            assertIs<ImportOutcome.Imported>(
                store.import(SyntheticFixture.buffer(), "fixture.csv", 1234, SyntheticFixture.session()),
            )
        val id = imported.manifest.sessionId
        assertEquals(SyntheticFixture.text.encodeUtf8().sha256().hex(), imported.manifest.sha256)
        assertTrue(imported.manifest.private)
        assertEquals(15, imported.manifest.rowCount)
        val raw = fs.read(assertNotNull(store.rawPath(id))) { readByteString() }
        assertEquals(SyntheticFixture.text.encodeUtf8(), raw, "raw preserved byte for byte, BOM and CRLF included")
        val ms = store.readMeasurements(id)
        assertEquals(15, ms.size)
        assertEquals(SyntheticFixture.qc(SyntheticFixture.session().copy(sessionId = id)).measurements, ms)
        assertEquals(id, assertNotNull(store.readMetadata(id)).sessionId)
        assertEquals(1, assertNotNull(store.readReport(id)).summary.malformedCount)
        val dup = assertIs<ImportOutcome.Duplicate>(store.import(SyntheticFixture.buffer(), "again.csv", 99))
        assertEquals(id, dup.existingSessionId)
        assertEquals(1, store.list().size)
        assertTrue(store.delete(id))
        assertNull(store.rawPath(id))
        assertFalse(fs.exists(root / "sessions" / id))
        assertFalse(store.delete(id))
    }

    @Test
    fun previewStoresNothing() {
        val fs = FakeFileSystem()
        val preview = RangeTestStore(fs, root).preview(SyntheticFixture.buffer(), 3)
        assertEquals(3, preview.rows.size)
        assertEquals(15, preview.report.summary.rowCount)
        assertEquals(SyntheticFixture.text.encodeUtf8().sha256().hex(), preview.sha256)
        assertFalse(fs.exists(root))
    }

    @Test
    fun deviceConfigMappingAndJsonRoundTrip() {
        val values =
            DeviceConfigValues(
                nodeId = "!a1b2c3d4",
                firmwareVersion = "2.6.11",
                region = "EU_868",
                modemPresetName = "LONG_FAST",
                txPowerDbm = 0,
                hopLimit = 3,
            )
        val s = SessionMetadata.applyDeviceConfig(MeasurementSession("x"), values, StationRole.TRANSMITTER)
        assertEquals("EU_868", s.modem.region)
        assertEquals("LONG_FAST", s.modem.presetName)
        assertNull(s.transmitter.profile?.txPowerDbm, "tx_power 0 = regional default, not a known power")
        assertEquals(ValueSource.MEASURED, s.provenanceOf(MetadataPaths.PRESET))
        assertEquals(SessionMetadata.ORIGIN_DEVICE_CONFIG, s.metadataOrigin[MetadataPaths.REGION])
        assertEquals(ValueSource.UNKNOWN, s.provenanceOf(MetadataPaths.TX_POWER))
        val full =
            s.copy(
                environment = EnvironmentInfo(EnvironmentType.URBAN),
                transmitter = s.transmitter.copy(position = LatLon(1.0, 2.0)),
            )
        assertEquals(full, SessionMetadata.fromJson(SessionMetadata.toJson(full)))
    }

    @Test
    fun missingMetadataSaysWhatItBlocks() {
        val none = SessionMetadata.completeness(null)
        assertTrue(none.blocks(Analysis.CALCULATED_DISTANCE))
        val txGap = none.gaps.single { it.path == MetadataPaths.TX_POSITION }
        assertTrue(Analysis.BEARING_SECTORS in txGap.blocks && Analysis.CALIBRATION in txGap.blocks)
        val some = SessionMetadata.completeness(SyntheticFixture.session())
        assertFalse(some.blocks(Analysis.CALCULATED_DISTANCE))
        assertTrue(some.blocks(Analysis.LINK_BUDGET))
        assertTrue(some.score > none.score)
    }

    @Test
    fun redactionModes() {
        val ms = SyntheticFixture.qc().measurements
        val rounded = Redaction.apply(ms, RedactionMode.RoundCoordinates(2)).measurements
        assertEquals(106.8, assertNotNull(rounded[1].receiverPosition).longitude, 1e-12)
        assertEquals("106.8", rounded[1].rawRow["longitude"])
        val grid = Redaction.apply(ms, RedactionMode.GridAggregation(1000.0))
        assertTrue(grid.measurements.isEmpty())
        assertEquals(ms.size, grid.cells.sumOf { it.rows })
        val zone = Redaction.apply(ms, RedactionMode.PrivacyZone(emptyList(), 50.0, includeStartEnd = true))
        assertTrue(zone.droppedCount >= 2)
        assertTrue(zone.measurements.none { it.receiverPosition == ms.first().receiverPosition })
        assertEquals(ms, Redaction.apply(ms, RedactionMode.Exact).measurements)
        assertEquals(ms, SyntheticFixture.qc().measurements, "redaction never alters the normalized data")
    }
}
