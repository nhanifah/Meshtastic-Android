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
package org.meshtastic.core.rfsim.geodata

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.meshtastic.core.rfsim.model.FlatTerrain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CacheAndSceneTest {
    private val fs = FakeFileSystem()
    private val root = "/cache/geodata".toPath()

    @AfterTest fun noLeaks() = fs.checkNoOpenFiles()

    @Test
    fun cacheRoundTripsThroughTheManifest() {
        val key = DatasetKey.tile(GeoDatasets.COPERNICUS_GLO30, "2023_1", 12, 3264, 2116)
        val bytes = "abc".encodeToByteArray()
        val entry = DatasetCache(fs, root).put(key, bytes, GeoDatasets.COPERNICUS_LICENSE, 1_700_000_000_000)
        // FIPS 180-2 Appendix B.1 test vector: SHA-256("abc").
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", entry.sha256)
        val reopened = DatasetCache(fs, root)
        assertContentEquals(bytes, reopened.get(key))
        val info = reopened.entry(key)!!.toDatasetInfo(30.0)
        assertEquals(entry.sha256, info.checksum)
        assertEquals(1_700_000_000_000, info.retrievedAtMs)
        val bboxKey = DatasetKey.bbox(GeoDatasets.OSM, "2026-11-20", BoundingBox(-6.21, 106.8, -6.2, 106.81))
        reopened.put(bboxKey, "{}".encodeToByteArray(), GeoDatasets.OSM_LICENSE, 1)
        assertEquals(2, DatasetCache(fs, root).entries().size)
    }

    @Test
    fun corruptFileIsDroppedNotServed() {
        val cache = DatasetCache(fs, root)
        val key = DatasetKey("../evil/../../x", "v1", "0/0/0")
        val entry = cache.put(key, byteArrayOf(1, 2, 3), "test", 0)
        assertFalse(".." in entry.relativePath.split('/'), "key text cannot escape the cache root")
        fs.write(root / entry.relativePath) { write(byteArrayOf(9, 9, 9)) }
        assertNull(cache.get(key))
        assertNull(DatasetCache(fs, root).entry(key))
        assertNull(cache.get(DatasetKey("absent", "1", "x")))
    }

    @Test
    fun snapshotIsOrderIndependentAndRoundTrips() {
        val a = Fixtures.building("way/1", 0.0, 0.0, 1.0)
        val b = Fixtures.building("way/2", 3.0, 0.0, 1.0)
        assertEquals(SceneSnapshot.hashBuildings(listOf(a, b)), SceneSnapshot.hashBuildings(listOf(b, a)))
        assertNotEquals(SceneSnapshot.hashBuildings(listOf(a, b)), SceneSnapshot.hashBuildings(listOf(a)))
        val snap =
            SceneSnapshot.of(
                Fixtures.ll(0.0, 0.0),
                listOf(GeoDatasets.osm("v"), GeoDatasets.copernicusGlo30("2023_1")),
                listOf(a, b),
                emptyList(),
                mapOf("mode" to "BALANCED", "freq_hz" to "869525000"),
                emptyList(),
                degraded = false,
            )
        assertEquals(listOf("freq_hz", "mode"), snap.parameters.keys.toList())
        assertEquals(snap, SceneSnapshot.fromJson(snap.toJson()))
        assertTrue(snap.matchesBuildings(listOf(b, a)))
    }

    @Test
    fun fullDataGivesAnUndegradedScene() {
        val osm = OverpassParser().parse(Fixtures.overpassGeom)
        val out =
            SceneAssembler()
                .assemble(
                    SceneInputs(
                        origin = Fixtures.ll(0.0, 0.0),
                        terrainPrimary = DatasetResult.Loaded(FlatTerrain(12.0), GeoDatasets.copernicusGlo30("1")),
                        osm = DatasetResult.Loaded(osm, osm.dataset),
                    ),
                )
        assertFalse(out.degraded, out.warnings.toString())
        assertEquals(osm.buildings.size, out.scene.buildings.size)
        assertEquals(12.0, out.scene.buildings[0].groundM)
        assertEquals(osm.buildings.size, out.snapshot.buildingCount)
        assertTrue(out.scene.datasets.any { it.name == GeoDatasets.OSM })
    }

    @Test
    fun missingDatasetsAreWarnedAndNothingIsSynthesized() {
        val srtm = FlatTerrain(3.0)
        val out =
            SceneAssembler()
                .assemble(
                    SceneInputs(
                        origin = Fixtures.ll(0.0, 0.0),
                        terrainPrimary = DatasetResult.Failed(GeoDatasets.COPERNICUS_GLO30, "HTTP 503"),
                        terrainFallback = DatasetResult.Loaded(srtm, GeoDatasets.srtmGl1("3")),
                        osm = DatasetResult.Failed(GeoDatasets.OSM, "timeout"),
                    ),
                )
        val codes = out.warnings.map { it.code }.toSet()
        assertTrue(GeoWarnings.BUILDINGS_UNAVAILABLE in codes, codes.toString())
        assertTrue(GeoWarnings.VEGETATION_UNAVAILABLE in codes)
        assertTrue(GeoWarnings.TERRAIN_FALLBACK_SRTM in codes)
        assertTrue(GeoWarnings.TERRAIN_PRIMARY_FAILED in codes)
        assertTrue(out.degraded)
        assertTrue(out.scene.buildings.isEmpty())
        assertTrue(out.snapshot.degraded)
    }

    @Test
    fun noTerrainFallsBackToAnExplicitFlatAssumptionAndMlOnlyIsFlagged() {
        val ml = listOf(Fixtures.building("ms:a", 0.0, 0.0, 1.0, "ms@1"))
        val out =
            SceneAssembler()
                .assemble(
                    SceneInputs(
                        origin = Fixtures.ll(0.0, 0.0),
                        terrainPrimary = DatasetResult.NotRequested,
                        osm = DatasetResult.Failed(GeoDatasets.OSM, "offline"),
                        mlFootprints = DatasetResult.Loaded(ml, GeoDatasets.msFootprints("1")),
                    ),
                )
        val codes = out.warnings.map { it.code }
        assertTrue(GeoWarnings.TERRAIN_UNAVAILABLE_FLAT_ASSUMPTION in codes)
        assertTrue(GeoWarnings.BUILDINGS_OSM_UNAVAILABLE in codes)
        assertEquals(1, out.scene.buildings.size)
        assertEquals(0.0, out.scene.buildings[0].groundM)
    }
}
