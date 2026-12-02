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
package org.meshtastic.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.meshtastic.core.ui.theme.WhatsappColors

/**
 * WhatsApp's unread counter: a true circle for one digit, a pill of the same height past that, with the number centred
 * on the glyph itself rather than on the font's line box (which sits it low and makes the circle look oval).
 */
@Composable
fun WhatsappCountBadge(count: Int, colors: WhatsappColors, modifier: Modifier = Modifier, diameter: Dp = 22.dp) {
    val text = if (count > MAX_SHOWN) "$MAX_SHOWN+" else count.toString()
    val fontSize = (diameter.value * FONT_TO_DIAMETER).sp
    val shape = if (text.length == 1) CircleShape else RoundedCornerShape(percent = 50)
    Box(
        modifier =
        modifier
            .then(
                if (text.length == 1) {
                    Modifier.size(diameter)
                } else {
                    Modifier.height(diameter).widthIn(min = diameter)
                },
            )
            .clip(shape)
            .background(colors.unreadBadge)
            .padding(horizontal = if (text.length == 1) 0.dp else diameter / PILL_PADDING_DIVISOR),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = colors.onUnreadBadge,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style =
            TextStyle(
                fontSize = fontSize,
                lineHeight = fontSize,
                fontWeight = FontWeight.Medium,
                lineHeightStyle =
                LineHeightStyle(alignment = LineHeightStyle.Alignment.Center, trim = LineHeightStyle.Trim.Both),
            ),
        )
    }
}

private const val MAX_SHOWN = 99
private const val FONT_TO_DIAMETER = 0.55f
private const val PILL_PADDING_DIVISOR = 4
