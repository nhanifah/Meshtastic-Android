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
package org.meshtastic.feature.rangetest.ui.survey

import androidx.compose.ui.graphics.Color
import org.meshtastic.feature.rangetest.SignalBand
import org.meshtastic.feature.rangetest.survey.MarginBand

/** Gauge and status colours, shared with the Range Test heatmap bands. */
internal object SurveyColors {
    val Good = Color(SignalBand.STRONG.argb)
    val Marginal = Color(SignalBand.FAIR.argb)
    val Poor = Color(SignalBand.VERY_WEAK.argb)
    val Noise = Color(SignalBand.WEAK.argb)

    fun forBand(band: MarginBand): Color = when (band) {
        MarginBand.GOOD -> Good
        MarginBand.MARGINAL -> Marginal
        MarginBand.POOR -> Poor
    }
}
