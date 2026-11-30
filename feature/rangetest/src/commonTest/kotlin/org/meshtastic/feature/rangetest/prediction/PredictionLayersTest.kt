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
package org.meshtastic.feature.rangetest.prediction

import org.meshtastic.core.rfsim.engine.ObservationResidual
import org.meshtastic.core.rfsim.geo.LatLon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PredictionLayersTest {
    private fun rgb(argb: Int) = Triple(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF)

    @Test
    fun colourRangeIsFixedAndClamped() {
        val l = PredictionLayer.MEDIAN_RSSI
        assertEquals(PredictionColors.color(l, l.min), PredictionColors.color(l, -200.0))
        assertEquals(PredictionColors.color(l, l.max), PredictionColors.color(l, 0.0))
        assertNotEquals(PredictionColors.color(l, l.min), PredictionColors.color(l, l.max))
        assertTrue(PredictionColors.legend(l).all { it ushr 24 == 0xFF })
    }

    @Test
    fun divergingLayersAreNeutralAtZero() {
        val (r, g, b) = rgb(PredictionColors.color(PredictionLayer.RESIDUAL, 0.0))
        assertTrue(r > 0xE0 && g > 0xE0 && b > 0xE0, "near white at 0")
        val (rn, _, bn) = rgb(PredictionColors.color(PredictionLayer.RESIDUAL, -20.0))
        val (rp, _, bp) = rgb(PredictionColors.color(PredictionLayer.RESIDUAL, 20.0))
        assertTrue(bn > rn && rp > bp, "negative blue, positive red/orange")
    }

    @Test
    fun labels() {
        assertEquals("0 %" to "100 %", PredictionLayer.RECEPTION.rangeLabels())
        assertEquals("−20 dB" to "+20 dB", PredictionLayer.MARGIN.rangeLabels())
        assertNull(PredictionLayer.RESIDUAL.raster)
    }

    @Test
    fun residualPointsAreColouredByMeasuredMinusPredicted() {
        val pts =
            PredictionRender.residualPoints(listOf(ObservationResidual("a", LatLon(-6.2, 106.8), -90.0, -100.0, null)))
        assertEquals(PredictionColors.color(PredictionLayer.RESIDUAL, 10.0), pts.single().argb)
    }
}
