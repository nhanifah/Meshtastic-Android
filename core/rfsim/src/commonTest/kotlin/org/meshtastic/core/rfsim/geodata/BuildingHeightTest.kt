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
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.HeightSource
import org.meshtastic.core.rfsim.model.ValueSource
import org.meshtastic.core.rfsim.model.WallMaterial
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BuildingHeightTest {
    // ~11 m × 11 m synthetic footprint.
    private val footprint = Fixtures.square(0.0, 0.0, 1.0).dropLast(1).map { Fixtures.ll(it.first, it.second) }
    private val estimator = BuildingHeightEstimator(EnvironmentType.SUBURBAN)

    @Test
    fun parsesOsmLengthUnits() {
        assertEquals(12.0, LengthParser.parseMeters("12"))
        assertEquals(12.0, LengthParser.parseMeters("12 m"))
        assertEquals(12.5, LengthParser.parseMeters("12.5m"))
        assertEquals(12.0, LengthParser.parseMeters("12 metres"))
        // 1 ft = 0.3048 m exactly (international foot, 1959).
        assertEquals(12.192, LengthParser.parseMeters("40 ft")!!, 1e-9)
        assertEquals(12.192, LengthParser.parseMeters("40'")!!, 1e-9)
        assertEquals(3.81, LengthParser.parseMeters("12'6\"")!!, 1e-9)
        assertEquals(0.0, LengthParser.parseMeters("0", allowZero = true))
    }

    @Test
    fun rejectsNonsenseLengths() {
        listOf("tall", "-5", "0", "1e3", "12,5", "5000", "10;12", "", "12'13\"", "NaN", "ten m").forEach {
            assertNull(LengthParser.parseMeters(it), "should reject '$it'")
        }
        assertNull(LengthParser.parseLevels("3 floors"))
        assertNull(LengthParser.parseLevels("-1"))
        assertEquals(2.5, LengthParser.parseLevels("2.5"))
    }

    @Test
    fun levelsPathUsesClassFloorHeightRoofAndCombinedSigma() {
        val e = estimator.estimate(HeightTags(levels = "3", roofHeight = "2"), "house", footprint)
        assertEquals(HeightSource.LEVELS, e.source)
        assertEquals(3 * 3.0 + 2.0, e.heightM, 1e-9)
        // sqrt((3·0.3)² + 1² + (0.1·2)²)
        assertEquals(sqrt(0.81 + 1.0 + 0.04), e.sigmaM, 1e-9)
        val office = estimator.estimate(HeightTags(levels = "3"), "office", footprint)
        assertEquals(3 * 3.9, office.heightM, 1e-9, "CTBUH office floor-to-floor 3.9 m")
    }

    @Test
    fun statisticalPathHasLargerSigmaThanLevelsAndExplicit() {
        val explicit = estimator.estimate(HeightTags(height = "9"), "house", footprint)
        val levels = estimator.estimate(HeightTags(levels = "3"), "house", footprint)
        val stat = estimator.estimate(HeightTags(), "house", footprint)
        assertEquals(HeightSource.EXPLICIT_HEIGHT, explicit.source)
        assertEquals(HeightSource.STATISTICAL, stat.source)
        assertTrue(stat.sigmaM > levels.sigmaM, "stat ${stat.sigmaM} vs levels ${levels.sigmaM}")
        assertTrue(levels.sigmaM > explicit.sigmaM, "levels ${levels.sigmaM} vs explicit ${explicit.sigmaM}")
        // Log-normal sd at s = 0.45: median·exp(s²/2)·sqrt(exp(s²) − 1) ≈ 0.5243·median.
        assertEquals(0.5243 * stat.heightM, stat.sigmaM, 0.001 * stat.heightM)
    }

    @Test
    fun statisticalHeightsDependOnTypeAndEnvironment() {
        val house = estimator.estimate(HeightTags(), "house", footprint).heightM
        val shed = estimator.estimate(HeightTags(), "shed", footprint).heightM
        val flats = estimator.estimate(HeightTags(), "apartments", footprint).heightM
        val dense = BuildingHeightEstimator(EnvironmentType.DENSE_URBAN).estimate(HeightTags(), "apartments", footprint)
        assertTrue(shed < house && house < flats, "$shed < $house < $flats")
        assertTrue(dense.heightM > flats)
        assertNotEquals(house, flats)
    }

    @Test
    fun nonsenseHeightFallsThroughToLevelsAndIsReported() {
        val e = estimator.estimate(HeightTags(height = "very tall", levels = "2"), "apartments", footprint)
        assertEquals(HeightSource.LEVELS, e.source)
        assertEquals(listOf("height=very tall"), e.rejected)
    }

    @Test
    fun externalSourceIsThirdAndMinHeightIsValidated() {
        val src =
            object : ExternalHeightSource {
                override val info = DatasetInfo("synthetic-raster", "1", "test")

                override fun heightFor(outer: List<LatLon>) = ExternalHeight(15.0, 3.0, info.name)
            }
        val withExt = BuildingHeightEstimator(externalSources = listOf(src))
        assertEquals(HeightSource.EXTERNAL_DATASET, withExt.estimate(HeightTags(), null, footprint).source)
        assertEquals(HeightSource.LEVELS, withExt.estimate(HeightTags(levels = "1"), null, footprint).source)
        val raised = estimator.estimate(HeightTags(height = "20", minHeight = "8"), "office", footprint)
        assertEquals(8.0, raised.minHeightM)
        val bad = estimator.estimate(HeightTags(height = "5", minHeight = "8"), "office", footprint)
        assertEquals(0.0, bad.minHeightM)
        assertEquals(1, bad.rejected.size)
    }

    @Test
    fun materialFromTagsElsePriorElseUnknown() {
        val tagged = MaterialInference.estimate(mapOf("facade:material" to "glass"), BuildingClass.RETAIL)
        assertEquals(WallMaterial.GLASS, tagged.material)
        val inferred = MaterialInference.estimate(emptyMap(), BuildingClass.INDUSTRIAL)
        assertEquals(ValueSource.INFERRED, inferred.source)
        assertEquals(WallMaterial.METAL, inferred.material)
        assertEquals(1.0, inferred.probabilities.values.sum(), 1e-9)
        val unknown = MaterialInference.estimate(mapOf("building:material" to "stone"), BuildingClass.UNKNOWN)
        assertEquals(WallMaterial.UNKNOWN, unknown.material)
        assertEquals(ValueSource.UNKNOWN, unknown.source)
        BuildingClass.entries.forEach { c ->
            val p = MaterialInference.prior(c)
            if (p.isNotEmpty()) assertEquals(1.0, p.values.sum(), 1e-9, c.name)
        }
    }
}
