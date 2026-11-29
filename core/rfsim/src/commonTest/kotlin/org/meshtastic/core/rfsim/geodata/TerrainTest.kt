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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.VerticalDatum
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TerrainTest {
    private val info = DatasetInfo("synthetic-dem", "1", "test")

    private fun argb(r: Int, g: Int, b: Int, a: Int = 255) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun terrariumAndMapboxDecodeReferencePixels() {
        // Terrarium: rgb(128,0,0) is sea level by construction (128·256 − 32768 = 0).
        assertEquals(0.0, TerrariumDecoder.elevationM(128, 0, 0))
        // 129·256 + 44 + 128/256 − 32768 = 300.5 m.
        assertEquals(300.5, TerrariumDecoder.elevationM(129, 44, 128))
        // Lowest encodable value.
        assertEquals(-32768.0, TerrariumDecoder.elevationM(0, 0, 0))
        // Mapbox Terrain-RGB: rgb(1,134,160) is 0 m (−10000 + 100000·0.1), the docs' sea-level example.
        assertEquals(0.0, TerrariumDecoder.mapboxElevationM(1, 134, 160), 1e-9)
        val tile = TerrariumDecoder.decode(intArrayOf(argb(129, 44, 128), argb(0, 0, 0, a = 0)), 2, 1)
        assertEquals(300.5f, tile.at(0, 0))
        assertTrue(tile.at(1, 0).isNaN(), "alpha 0 is no data")
    }

    private val grid =
        GriddedTerrain(
            rows = 2,
            cols = 2,
            transform = GeoTransform(originLon = 0.0, pixelWidthDeg = 1.0, originLat = 2.0, pixelHeightDeg = -1.0),
            values = floatArrayOf(0f, 10f, 20f, 30f),
            nodata = -9999f,
            datum = VerticalDatum.EGM2008,
            info = info,
        )

    @Test
    fun bilinearBetweenCellCentres() {
        // Pixel-is-area: sample centres at lon 0.5/1.5, lat 1.5/0.5.
        assertEquals(0.0, grid.elevationM(LatLon(1.5, 0.5))!!, 1e-9)
        assertEquals(15.0, grid.elevationM(LatLon(1.0, 1.0))!!, 1e-9)
        assertEquals(5.0, grid.elevationM(LatLon(1.5, 1.0))!!, 1e-9)
        // fr = 0.25, fc = 0.5: rows interpolate to 5 and 25, then 0.75·5 + 0.25·25 = 10.
        assertEquals(10.0, grid.elevationM(LatLon(1.25, 1.0))!!, 1e-9)
        // Between the last centre and the raster edge: clamped to the edge sample, not extrapolated.
        assertEquals(10.0, grid.elevationM(LatLon(1.5, 1.9))!!, 1e-9)
        assertNull(grid.elevationM(LatLon(1.0, 2.5)), "outside the raster")
    }

    @Test
    fun nodataIsNeverInterpolatedAcross() {
        val holed =
            GriddedTerrain(
                2,
                2,
                grid.transform,
                floatArrayOf(0f, -9999f, 20f, Float.NaN),
                -9999f,
                VerticalDatum.EGM2008,
                info,
            )
        assertNull(holed.elevationM(LatLon(1.0, 1.0)))
        assertNull(holed.elevationM(LatLon(1.5, 1.5)))
        // On a valid sample the nodata neighbours have zero weight.
        assertEquals(20.0, holed.elevationM(LatLon(0.5, 0.5))!!, 1e-9)
        assertEquals(10.0, holed.elevationM(LatLon(1.0, 0.5))!!, 1e-9)
    }

    @Test
    fun pixelIsPointSamplesOnTheCornerGrid() {
        val hgt =
            GriddedTerrain(
                2,
                2,
                GeoTransform(0.0, 1.0, 1.0, -1.0),
                floatArrayOf(0f, 10f, 20f, 30f),
                null,
                VerticalDatum.EGM96,
                info,
                pixelIsPoint = true,
            )
        assertEquals(0.0, hgt.elevationM(LatLon(1.0, 0.0))!!, 1e-9)
        assertEquals(15.0, hgt.elevationM(LatLon(0.5, 0.5))!!, 1e-9)
        assertNull(hgt.elevationM(LatLon(1.2, 0.0)))
    }

    @Test
    fun tileTerrainStitchesAcrossTileEdgesAndCachesTiles() {
        // Zoom 1, 2-px tiles: tile (0,0) is 100 m everywhere, tile (1,0) is 200 m.
        val tiles =
            mutableMapOf(
                Triple(1, 0, 0) to DecodedTile(2, 2, FloatArray(4) { 100f }),
                Triple(1, 1, 0) to DecodedTile(2, 2, FloatArray(4) { 200f }),
            )
        val t = TileTerrain({ z, x, y -> tiles[Triple(z, x, y)] }, 1, VerticalDatum.EGM2008, info, tileSizePx = 2)
        // lon 0 lies on the seam between pixel 1 (tile 0) and pixel 2 (tile 1): halfway → 150 m.
        assertEquals(150.0, t.elevationM(LatLon(45.0, 0.0))!!, 1e-6)
        assertEquals(100.0, t.elevationM(LatLon(45.0, -90.0))!!, 1e-6)
        val before = t.fetches
        t.elevationM(LatLon(45.0, -90.0))
        assertEquals(before, t.fetches, "second read is a cache hit")
        // Southern tiles are absent → no data, not zero.
        assertNull(t.elevationM(LatLon(-45.0, -90.0)))
        assertNull(t.elevationM(LatLon(89.0, 0.0)), "beyond Web Mercator")
    }

    @Test
    fun stackPrefersPrimaryThenFallbackAndWarns() {
        val partial =
            GriddedTerrain(
                1,
                1,
                GeoTransform(0.0, 1.0, 1.0, -1.0),
                floatArrayOf(5f),
                null,
                VerticalDatum.EGM2008,
                DatasetInfo(GeoDatasets.COPERNICUS_GLO30, "1", "x"),
            )
        val srtm =
            object : TerrainModel {
                override val datum = VerticalDatum.EGM96
                override val info = DatasetInfo(GeoDatasets.SRTM_GL1, "3", "x")

                override fun elevationM(p: LatLon) = 7.0
            }
        val stack = TerrainStack(partial, srtm)
        assertEquals(5.0, stack.elevationM(LatLon(0.5, 0.5)))
        assertEquals(7.0, stack.elevationM(LatLon(10.0, 10.0)))
        val codes = stack.warnings().map { it.code }
        assertEquals(listOf(GeoWarnings.TERRAIN_PARTIAL_FALLBACK_SRTM, GeoWarnings.TERRAIN_MIXED_DATUM), codes)
        val onlySrtm = TerrainStack(null, srtm)
        assertEquals(listOf(GeoWarnings.TERRAIN_FALLBACK_SRTM), onlySrtm.warnings().map { it.code })
    }

    @Test
    fun ellipsoidalHeightNeedsAGeoidModel() {
        val p = LatLon(0.5, 0.5)
        val none = VerticalDatums.ellipsoidalToOrthometric(p, 50.0, 5.0, null)
        assertEquals(50.0, none.heightM, "kept, not shifted by an invented undulation")
        assertEquals(VerticalDatum.WGS84_ELLIPSOID, none.datum)
        assertTrue(none.sigmaM > 100.0)
        assertNotNull(none.warning)
        // Synthetic 1-cell undulation grid N = 30 m.
        val geoid =
            GriddedGeoid(
                GriddedTerrain(
                    1,
                    1,
                    GeoTransform(0.0, 1.0, 1.0, -1.0),
                    floatArrayOf(30f),
                    null,
                    VerticalDatum.WGS84_ELLIPSOID,
                    info,
                ),
                VerticalDatum.EGM2008,
                sigmaM = 0.1,
            )
        val h = VerticalDatums.ellipsoidalToOrthometric(p, 50.0, 5.0, geoid)
        assertEquals(20.0, h.heightM, 1e-9)
        assertEquals(VerticalDatum.EGM2008, h.datum)
        assertNull(h.warning)
    }
}
