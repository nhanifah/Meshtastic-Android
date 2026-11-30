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
@file:Suppress("MagicNumber")

package org.meshtastic.feature.rangetest.prediction

import org.meshtastic.core.rfsim.engine.ObservationResidual
import org.meshtastic.core.rfsim.engine.RasterLayer
import org.meshtastic.core.rfsim.engine.SessionPredictionResult
import org.meshtastic.core.ui.util.RangeTestHeatRaster
import org.meshtastic.core.ui.util.RangeTestMapPoint
import org.meshtastic.core.ui.util.RangeTestPointClass
import kotlin.math.roundToInt

/**
 * One prediction layer on the map. Raster layers drape the coverage raster; [RESIDUAL] draws one point per measured
 * direct RSSI, coloured by measured − predicted. [min]..[max] is the fixed colour range (values outside are clamped),
 * fixed so two sessions or two layers read the same. [diverging] layers are centred on 0.
 */
enum class PredictionLayer(
    val raster: RasterLayer?,
    val min: Double,
    val max: Double,
    val diverging: Boolean,
    val unit: String,
) {
    MEDIAN_RSSI(RasterLayer.MEDIAN_RSSI_DBM, -135.0, -60.0, false, "dBm"),
    P10_RSSI(RasterLayer.P10_RSSI_DBM, -135.0, -60.0, false, "dBm"),
    SNR(RasterLayer.SNR_DB, -20.0, 10.0, false, "dB"),
    RECEPTION(RasterLayer.RECEPTION_PROBABILITY, 0.0, 1.0, false, "%"),
    MARGIN(RasterLayer.LINK_MARGIN_DB, -20.0, 20.0, true, "dB"),
    UNCERTAINTY(RasterLayer.UNCERTAINTY_DB, 0.0, 15.0, false, "dB"),
    RESIDUAL(null, -20.0, 20.0, true, "dB"),
    ;

    /** The legend's end labels, e.g. "−135 dBm" / "−60 dBm", or "0 %" / "100 %". */
    fun rangeLabels(): Pair<String, String> = label(min) to label(max)

    fun label(value: Double): String =
        if (this == RECEPTION) "${(value * 100).roundToInt()} %" else "${signed(value.roundToInt())} $unit"

    private fun signed(v: Int): String = if (diverging && v > 0) "+$v" else "$v".replace('-', '−')
}

/** Colour scales for the prediction layers: colour-blind-safe, never red-versus-green. */
object PredictionColors {
    private const val ALPHA = 0xB4
    private const val ALPHA_SHIFT = 24
    private const val RGB_MASK = 0xFFFFFF

    /** Viridis-like sequential stops (low → high). */
    private val SEQUENTIAL = intArrayOf(0x440154, 0x3B528B, 0x21918C, 0x5EC962, 0xFDE725)

    /** Blue → near-white → orange (negative → positive). */
    private val DIVERGING = intArrayOf(0x2166AC, 0x92C5DE, 0xF7F7F7, 0xF4A582, 0xB2182B)

    /** Opaque colour of [value] on [layer]'s scale. */
    fun color(layer: PredictionLayer, value: Double): Int {
        val t = ((value - layer.min) / (layer.max - layer.min)).coerceIn(0.0, 1.0).toFloat()
        return (0xFF shl ALPHA_SHIFT) or ramp(if (layer.diverging) DIVERGING else SEQUENTIAL, t)
    }

    /** The legend's gradient, [steps] + 1 opaque colours from low to high. */
    fun legend(layer: PredictionLayer, steps: Int = 10): List<Int> =
        List(steps + 1) { color(layer, layer.min + (layer.max - layer.min) * it / steps) }

    internal fun translucent(argb: Int): Int = (ALPHA shl ALPHA_SHIFT) or (argb and RGB_MASK)

    private fun ramp(stops: IntArray, t: Float): Int {
        val x = t * (stops.size - 1)
        val i = x.toInt().coerceAtMost(stops.size - 2)
        val f = x - i
        fun ch(shift: Int): Int {
            val a = stops[i] shr shift and 0xFF
            val b = stops[i + 1] shr shift and 0xFF
            return (a + (b - a) * f).roundToInt()
        }
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Turns a [SessionPredictionResult] into what the range-test map draws. */
object PredictionRender {
    private const val MAX_SIDE_PX = 480

    /**
     * [layer] of the coverage raster as a translucent latitude/longitude image over the raster's bounds (nearest cell,
     * no smoothing); transparent where nothing was computed. Null for point layers.
     */
    fun heat(result: SessionPredictionResult, layer: PredictionLayer, version: Long): RangeTestHeatRaster? {
        val raster = layer.raster ?: return null
        val coverage = result.coverage.raster
        val grid = coverage.grid
        val scale = maxOf(1, (maxOf(grid.cols, grid.rows) + MAX_SIDE_PX - 1) / MAX_SIDE_PX)
        val w = (grid.cols / scale).coerceAtLeast(1)
        val h = (grid.rows / scale).coerceAtLeast(1)
        val b = coverage.bounds
        val values = coverage.resample(raster, w, h, b)
        val pixels =
            IntArray(values.size) { k ->
                val v = values[k]
                if (v.isNaN()) 0 else PredictionColors.translucent(PredictionColors.color(layer, v.toDouble()))
            }
        return RangeTestHeatRaster(w, h, pixels, b.north, b.south, b.east, b.west, version)
    }

    /** One point per measured direct RSSI, coloured by its residual (measured − predicted). */
    fun residualPoints(residuals: List<ObservationResidual>): List<RangeTestMapPoint> = residuals.map {
        RangeTestMapPoint(
            latitude = it.position.latitude,
            longitude = it.position.longitude,
            pointClass = RangeTestPointClass.DIRECT,
            argb = PredictionColors.color(PredictionLayer.RESIDUAL, it.residualDb),
        )
    }
}
