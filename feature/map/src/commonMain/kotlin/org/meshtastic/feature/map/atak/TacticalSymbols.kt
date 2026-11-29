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
package org.meshtastic.feature.map.atak

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.meshtastic.core.takserver.TacticalUnit
import org.meshtastic.proto.MemberRole
import org.meshtastic.proto.Team

/** A drawn unit icon of [width] by [height] pixels; [draw] paints it into a scope of that size. */
class UnitIcon(val width: Float, val height: Float, val draw: DrawScope.() -> Unit)

/**
 * How ATAK mode draws a TAK unit: a dot in the unit's team colour with a dark outline and its role code inside, the way
 * ATAK draws team members. Shared by both map engines.
 */
object TacticalSymbols {
    /** Width and height of a unit's symbol. */
    val SIZE: Dp = 26.dp

    /** ATAK's team colours, as ARGB. An unset team is drawn in ATAK's default, cyan. */
    @Suppress("MagicNumber", "CyclomaticComplexMethod")
    fun teamArgb(team: Team): Int = when (team) {
        Team.White -> 0xFFFFFFFF

        Team.Yellow -> 0xFFFFFF00

        Team.Orange -> 0xFFFF7700

        Team.Magenta -> 0xFFFF00FF

        Team.Red -> 0xFFFF0000

        Team.Maroon -> 0xFF7F0000

        Team.Purple -> 0xFF7F007F

        Team.Dark_Blue -> 0xFF00007F

        Team.Blue -> 0xFF0000FF

        Team.Cyan,
        Team.Unspecifed_Color,
        -> 0xFF00FFFF

        Team.Teal -> 0xFF007F7F

        Team.Green -> 0xFF00FF00

        Team.Dark_Green -> 0xFF007F00

        Team.Brown -> 0xFFA0714F
    }.toInt()

    /** The short code ATAK prints on a member's dot; a plain team member gets none. */
    fun roleCode(role: MemberRole): String = when (role) {
        MemberRole.TeamLead -> "TL"

        MemberRole.HQ -> "HQ"

        MemberRole.Sniper -> "S"

        MemberRole.Medic -> "+"

        MemberRole.ForwardObserver -> "FO"

        MemberRole.RTO -> "R"

        MemberRole.K9 -> "K9"

        MemberRole.TeamMember,
        MemberRole.Unspecifed,
        -> ""
    }

    /**
     * A unit's map icon: its dot with the callsign under it, laid out with as much space above the dot as the label
     * takes below, so the dot sits at the icon's centre and both engines can anchor the icon there.
     */
    fun unitIcon(unit: TacticalUnit, measurer: TextMeasurer, density: Density): UnitIcon {
        val dot = with(density) { SIZE.toPx() }
        val gap = with(density) { LABEL_GAP.toPx() }
        val code = measurer.measure(roleCode(unit.role), CODE_STYLE)
        val label = measurer.measure(unit.callsign.take(MAX_LABEL_CHARS), LABEL_STYLE)
        val width = maxOf(dot, label.size.width.toFloat())
        val below = gap + label.size.height
        val height = dot + below * 2
        val fill = Color(teamArgb(unit.team))
        val ink = if (fill.luminance() > INK_LUMINANCE_THRESHOLD) Color.Black else Color.White
        return UnitIcon(width = width, height = height) {
            val center = Offset(width / 2, height / 2)
            val outline = OUTLINE.toPx()
            val radius = dot / 2 - outline / 2
            drawCircle(color = fill, radius = radius, center = center)
            drawCircle(color = OUTLINE_COLOR, radius = radius, center = center, style = Stroke(width = outline))
            if (code.size.width > 0) {
                drawText(
                    code,
                    color = ink,
                    topLeft = Offset(center.x - code.size.width / 2, center.y - code.size.height / 2),
                )
            }
            val labelTop = Offset((width - label.size.width) / 2, center.y + dot / 2 + gap)
            // A dark halo, so the callsign reads over a light or a dark basemap.
            HALO_OFFSETS.forEach { (dx, dy) ->
                drawText(label, color = LABEL_HALO, topLeft = labelTop + Offset(dx * outline / 2, dy * outline / 2))
            }
            drawText(label, color = Color.White, topLeft = labelTop)
        }
    }

    private val OUTLINE = 2.dp
    private val LABEL_GAP = 2.dp
    private const val MAX_LABEL_CHARS = 16
    private val LABEL_HALO = Color(0xE6000000)
    private val HALO_OFFSETS = listOf(-1f to 0f, 1f to 0f, 0f to -1f, 0f to 1f)
    private val LABEL_STYLE = TextStyle(fontWeight = FontWeight.Bold, fontSize = 11.sp)
    private val OUTLINE_COLOR = Color(0xFF101010)
    private const val INK_LUMINANCE_THRESHOLD = 0.45f
    private val CODE_STYLE =
        TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
}
