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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okio.Buffer
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.meshtastic.core.common.util.CommonUri
import org.meshtastic.core.database.entity.RangeTestSampleKind
import org.meshtastic.core.database.entity.RangeTestSessionRole
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.core.rfsim.ingest.MetadataPaths
import org.meshtastic.core.rfsim.ingest.RangeTestKml
import org.meshtastic.core.rfsim.ingest.RowKind
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.feature.rangetest.RangeTestExport
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RangeTestImportViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val fs = FakeFileSystem()
    private val dao = FakeRangeTestDao()
    private val files =
        FakeFileService(
            mapOf(ImportFixtures.CSV_URI to ImportFixtures.CSV, ImportFixtures.KML_URI to ImportFixtures.KML),
        )
    private val repository = RangeTestImportRepository(fs, "/store".toPath(), dao, { IMPORTED_AT }, dispatcher)
    private val dispatchers = CoroutineDispatchers(io = dispatcher, main = dispatcher, default = dispatcher)

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        fs.checkNoOpenFiles()
    }

    private fun TestScope.open(uri: String): RangeTestImportViewModel =
        RangeTestImportViewModel(uri, repository, files, dispatchers).also { advanceUntilIdle() }

    @Test
    fun previewCountsRowsPerKindAndComputesObservedPdr() = runTest(dispatcher) {
        val vm = open(ImportFixtures.CSV_URI)
        val state = vm.state.value
        assertEquals(ImportPhase.PREVIEW, state.phase)
        assertEquals(ImportFormat.CSV, state.format)
        val summary = assertNotNull(state.parseSummary)
        assertEquals(6, summary.rowCount)
        assertEquals(mapOf(RowKind.RECEIVED to 3L, RowKind.TRACK to 2L, RowKind.MISSED to 1L), summary.kindCounts)
        val pdr = assertNotNull(state.analysis).summary.pdr.overall
        // Seqs 1..4 observed, seq 3 missed: 3 of 4 delivered, end to end.
        assertEquals(3, pdr.received)
        assertEquals(4, pdr.total)
        // Unknown metadata stays unknown: the transmitter position gap is reported, not filled in.
        assertTrue(state.analysis!!.completeness.gaps.any { it.path == MetadataPaths.TX_POSITION })
        assertTrue(state.timestampsAvailable)
    }

    @Test
    fun duplicateFileIsRefusedAndPointsAtTheExistingSession() = runTest(dispatcher) {
        val first = open(ImportFixtures.CSV_URI)
        first.confirm()
        advanceUntilIdle()
        val roomId = assertNotNull(first.state.value.roomSessionId)

        val again = open(ImportFixtures.CSV_URI)
        assertEquals(ImportPhase.DUPLICATE, again.state.value.phase)
        assertEquals(roomId, again.state.value.duplicateSessionId)
        assertEquals(1, dao.sessions.value.size)
    }

    @Test
    fun metadataProvenanceIsKeptThroughConfirm() = runTest(dispatcher) {
        val vm = open(ImportFixtures.CSV_URI)
        val txPower = "transmitter.profile.txPowerDbm"
        assertEquals(ValueSource.UNKNOWN, vm.state.value.metadata!!.provenanceOf(txPower))

        vm.editField(txPower, "22")
        vm.editField("receiver.typicalSpeedKmh", "30")
        vm.editField("transmitter.position", "not a position")
        vm.setSource(txPower, ValueSource.MEASURED)
        vm.confirm()
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(ImportPhase.DONE, state.phase)
        assertTrue("transmitter.position" in state.invalidFields)
        val stored = assertNotNull(repository.metadata(dao.sessions.value.single().importId!!))
        assertEquals(22.0, stored.transmitter.profile?.txPowerDbm)
        assertEquals(ValueSource.MEASURED, stored.provenanceOf(txPower))
        assertEquals(30.0, stored.receiver.typicalSpeedKmh)
        assertEquals(ValueSource.USER_PROVIDED, stored.provenanceOf("receiver.typicalSpeedKmh"))
        // No confidence number is invented for user input, and an invalid entry changes nothing.
        assertNull(stored.metadataConfidence[txPower])
        assertNull(stored.transmitter.position)
        assertEquals(ValueSource.UNKNOWN, stored.provenanceOf(MetadataPaths.TX_POSITION))
    }

    @Test
    fun clearingAFieldMakesItUnknownAgain() = runTest(dispatcher) {
        val vm = open(ImportFixtures.CSV_URI)
        vm.editField("modem.presetName", "LONG_FAST")
        vm.editField("modem.presetName", "  ")
        val meta = vm.state.value.metadata!!
        assertNull(meta.modem.presetName)
        assertEquals(ValueSource.UNKNOWN, meta.provenanceOf(MetadataPaths.PRESET))
    }

    @Test
    fun kmlImportStaysUntimedEverywhere() = runTest(dispatcher) {
        val vm = open(ImportFixtures.KML_URI)
        val preview = vm.state.value
        assertEquals(ImportFormat.KML, preview.format)
        assertFalse(preview.timestampsAvailable)
        // The KML target is the file's own statement: kept with its provenance, not a silent default.
        val meta = preview.metadata!!
        assertNotNull(meta.transmitter.position)
        assertEquals(ValueSource.MEASURED, meta.provenanceOf(MetadataPaths.TX_POSITION))
        assertEquals(RangeTestKml.ORIGIN_KML_TARGET, meta.metadataOrigin[MetadataPaths.TX_POSITION])
        val stats = assertNotNull(preview.analysis).summary.statistics
        assertFalse(stats.timestampsAvailable)
        assertNull(stats.durationS)

        vm.confirm()
        advanceUntilIdle()
        val session = dao.sessions.value.single()
        assertEquals(RangeTestSessionRole.RECEIVER, session.role)
        assertEquals(IMPORTED_AT, session.startedAt)
        val record = assertNotNull(repository.record(session.importId!!))
        assertFalse(record.timestampsAvailable)

        val samples = dao.getSamplesSnapshot(session.id)
        // Room's required time column holds the recording order only (0, 1, 2, …), in placemark order.
        assertEquals(samples.map { it.timeMillis }.sorted(), samples.map { it.timeMillis })
        assertTrue(samples.all { it.timeMillis < samples.size + 10 })
        assertEquals(
            listOf(RangeTestSampleKind.RECEIVED, RangeTestSampleKind.MISSED, RangeTestSampleKind.RECEIVED),
            samples.filter { it.kind != RangeTestSampleKind.TRACK }.map { it.kind },
        )

        val csv =
            Buffer().also { RangeTestExport.writeCsv(it, samples, timed = record.timestampsAvailable) }.readUtf8()
        assertTrue(csv.lines().drop(1).filter { it.isNotBlank() }.all { it.startsWith(",") })
    }

    @Test
    fun loadedMetadataJsonKeepsTheKmlTargetPositionItDoesNotState() = runTest(dispatcher) {
        val vm = open(ImportFixtures.KML_URI)
        val target = vm.state.value.metadata!!.transmitter.position
        vm.loadMetadataJson(
            """{"sessionId":"x","modem":{"presetName":"LONG_FAST"},
            "metadataProvenance":{"modem.presetName":"USER_PROVIDED"}}""",
        )
        val meta = vm.state.value.metadata!!
        assertFalse(vm.state.value.metadataJsonInvalid)
        assertEquals("LONG_FAST", meta.modem.presetName)
        assertEquals(ValueSource.USER_PROVIDED, meta.provenanceOf(MetadataPaths.PRESET))
        assertEquals(target, meta.transmitter.position)
        assertEquals(ValueSource.MEASURED, meta.provenanceOf(MetadataPaths.TX_POSITION))
        assertEquals(RangeTestKml.ORIGIN_KML_TARGET, meta.metadataOrigin[MetadataPaths.TX_POSITION])

        vm.loadMetadataJson("not json")
        assertTrue(vm.state.value.metadataJsonInvalid)
    }

    @Test
    fun deletingAnImportedSessionDeletesTheStoredRawFile() = runTest(dispatcher) {
        val vm = open(ImportFixtures.CSV_URI)
        vm.confirm()
        advanceUntilIdle()
        val session = dao.sessions.value.single()
        assertNotNull(repository.record(session.importId!!))

        repository.deleteSession(session.id)
        assertTrue(dao.sessions.value.isEmpty())
        assertNull(repository.record(session.importId!!))
        assertTrue(repository.measurements(session.importId!!).isEmpty())
        // Nothing is left behind except the empty store directories.
        assertTrue(fs.allPaths.none { it.name == "raw.csv" || it.name.endsWith(".part") })
    }

    @Test
    fun unreadableFileFails() = runTest(dispatcher) {
        val vm = open("file:///tmp/missing.csv")
        assertEquals(ImportPhase.FAILED, vm.state.value.phase)
        assertEquals(ImportFailure.READ_FAILED, vm.state.value.failure)
        assertIs<String>(CommonUri.parse(ImportFixtures.CSV_URI).toString())
    }

    private companion object {
        const val IMPORTED_AT = 1_800_000_000_000L
    }
}
