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

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.floor

/** One series of points for a plot. */
internal class Series(val name: String, val color: Color, val x: DoubleArray, val y: DoubleArray)

/** Minimal java.awt scatter plots (PNG). Written outside the repository; they show no positions. */
internal object EvalPlots {
    private const val W = 900
    private const val H = 700
    private const val M = 70
    private const val DOT = 4
    private const val TICKS = 6
    private const val FONT_PT = 14

    fun scatter(file: File, title: String, xLabel: String, yLabel: String, series: List<Series>, identity: Boolean) {
        val xs = series.flatMap { it.x.toList() }.filter { it.isFinite() }
        val ys = series.flatMap { it.y.toList() }.filter { it.isFinite() }
        if (xs.isEmpty() || ys.isEmpty()) return
        var x0 = floor(xs.min())
        var x1 = ceil(xs.max())
        var y0 = floor(ys.min())
        var y1 = ceil(ys.max())
        if (identity) {
            x0 = minOf(x0, y0).also { y0 = it }
            x1 = maxOf(x1, y1).also { y1 = it }
        }
        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, W, H)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, FONT_PT)
        val px = { v: Double -> (M + (v - x0) / (x1 - x0) * (W - 2 * M)).toInt() }
        val py = { v: Double -> (H - M - (v - y0) / (y1 - y0) * (H - 2 * M)).toInt() }
        axes(g, x0, x1, y0, y1, px, py)
        g.color = Color.GRAY
        g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, floatArrayOf(6f, 6f), 0f)
        if (identity) g.drawLine(px(x0), py(x0), px(x1), py(x1)) else g.drawLine(px(x0), py(0.0), px(x1), py(0.0))
        g.stroke = BasicStroke(1f)
        series.forEachIndexed { k, s ->
            g.color = Color(s.color.red, s.color.green, s.color.blue, ALPHA)
            for (i in s.x.indices) {
                if (s.x[i].isFinite() && s.y[i].isFinite()) {
                    g.fillOval(px(s.x[i]) - DOT / 2, py(s.y[i]) - DOT / 2, DOT, DOT)
                }
            }
            g.color = s.color
            g.drawString("● ${s.name} (n=${s.x.size})", W - M - LEGEND_W, M + FONT_PT + k * (FONT_PT + 4))
        }
        g.color = Color.BLACK
        g.drawString(title, M, M / 2)
        g.drawString(xLabel, W / 2 - xLabel.length * 3, H - M / 4)
        g.rotate(-Math.PI / 2)
        g.drawString(yLabel, -H / 2 - yLabel.length * 3, M / 4 + FONT_PT / 2)
        g.dispose()
        file.parentFile.mkdirs()
        ImageIO.write(img, "png", file)
    }

    private fun axes(
        g: Graphics2D,
        x0: Double,
        x1: Double,
        y0: Double,
        y1: Double,
        px: (Double) -> Int,
        py: (Double) -> Int,
    ) {
        g.color = Color.BLACK
        g.drawRect(M, M, W - 2 * M, H - 2 * M)
        for (k in 0..TICKS) {
            val xv = x0 + (x1 - x0) * k / TICKS
            val yv = y0 + (y1 - y0) * k / TICKS
            g.drawString("%.1f".format(xv), px(xv) - TICK_DX, H - M + FONT_PT + 4)
            g.drawString("%.1f".format(yv), M - TICK_LABEL_W, py(yv) + FONT_PT / 3)
        }
    }

    private const val ALPHA = 110
    private const val LEGEND_W = 330
    private const val TICK_DX = 14
    private const val TICK_LABEL_W = 55
}
