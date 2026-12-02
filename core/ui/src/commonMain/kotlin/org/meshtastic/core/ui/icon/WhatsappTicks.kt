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
package org.meshtastic.core.ui.icon

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// Small line icons for WhatsApp Mode's delivery ticks, drawn at 16 x 12 so they sit on the bubble's time baseline.

/** One tick: the message left this phone and reached the radio. */
val MeshtasticIcons.TickSingle: ImageVector
    get() = tickSingle

private val tickSingle: ImageVector by lazy {
    tickIcon("TickSingle") {
        moveTo(1.4f, 6.2f)
        lineTo(4.8f, 9.6f)
        lineTo(11.4f, 2.4f)
    }
}

/** Two ticks: a mesh acknowledgement came back. */
val MeshtasticIcons.TickDouble: ImageVector
    get() = tickDouble

private val tickDouble: ImageVector by lazy {
    tickIcon("TickDouble") {
        moveTo(1.4f, 6.2f)
        lineTo(4.8f, 9.6f)
        lineTo(11.4f, 2.4f)
        moveTo(7.6f, 9.2f)
        lineTo(8f, 9.6f)
        lineTo(14.6f, 2.4f)
    }
}

/** A small clock: waiting to go out. */
val MeshtasticIcons.TickPending: ImageVector
    get() = tickPending

private val tickPending: ImageVector by lazy {
    tickIcon("TickPending") {
        moveTo(8f, 1.5f)
        arcToRelative(4.5f, 4.5f, 0f, true, true, -0.01f, 0f)
        close()
        moveTo(8f, 3.6f)
        lineTo(8f, 6f)
        lineTo(9.8f, 7.1f)
    }
}

private fun tickIcon(name: String, block: PathBuilder.() -> Unit): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 16.dp,
    defaultHeight = 12.dp,
    viewportWidth = 16f,
    viewportHeight = 12f,
)
    .apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }
    .build()
