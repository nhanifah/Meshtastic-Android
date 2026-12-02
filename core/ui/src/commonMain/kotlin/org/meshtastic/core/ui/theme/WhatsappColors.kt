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
package org.meshtastic.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Colors for WhatsApp Mode, the opt-in chat look (Settings → Appearance). Provided through [LocalWhatsappColors]; a
 * null value there means the mode is off and every chat surface keeps its Material 3 look.
 */
@Immutable
data class WhatsappColors(
    val isDark: Boolean,
    val chatBackground: Color,
    val incomingBubble: Color,
    val outgoingBubble: Color,
    val bubbleText: Color,
    val metaText: Color,
    val tickGrey: Color,
    val tickBlue: Color,
    val dateChip: Color,
    val dateChipText: Color,
    val accent: Color,
    val onAccent: Color,
    val unreadBadge: Color,
    val onUnreadBadge: Color,
    val unreadTime: Color,
    val composerField: Color,
    val quoteBackground: Color,
    val selectedOverlay: Color,
    val chip: Color,
    val chipSelected: Color,
    val onChipSelected: Color,
    val avatarDefault: Color,
    val onAvatarDefault: Color,
    val senderNames: List<Color>,
) {
    /** A stable per-sender name color, as in a group chat. */
    fun senderNameColor(nodeNum: Int): Color = senderNames[(nodeNum and Int.MAX_VALUE) % senderNames.size]

    companion object {
        val Light =
            WhatsappColors(
                isDark = false,
                chatBackground = Color(0xFFEFEAE2),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFD9FDD3),
                bubbleText = Color(0xFF111B21),
                metaText = Color(0xFF667781),
                tickGrey = Color(0xFF8696A0),
                tickBlue = Color(0xFF53BDEB),
                dateChip = Color(0xFFFFFFFF),
                dateChipText = Color(0xFF54656F),
                accent = Color(0xFF00A884),
                onAccent = Color(0xFFFFFFFF),
                unreadBadge = Color(0xFF25D366),
                onUnreadBadge = Color(0xFFFFFFFF),
                unreadTime = Color(0xFF1FA855),
                composerField = Color(0xFFFFFFFF),
                quoteBackground = Color(0x0D0B141A),
                selectedOverlay = Color(0x3353BDEB),
                chip = Color(0xFFF0F2F5),
                chipSelected = Color(0xFFD9FDD3),
                onChipSelected = Color(0xFF15603E),
                avatarDefault = Color(0xFFDFE5E7),
                onAvatarDefault = Color(0xFFFFFFFF),
                senderNames =
                listOf(
                    Color(0xFF1F7AEC),
                    Color(0xFFC4532D),
                    Color(0xFF009DE2),
                    Color(0xFF7F66FF),
                    Color(0xFF02A698),
                    Color(0xFFD3396D),
                    Color(0xFF1FA855),
                    Color(0xFFA62C71),
                ),
            )

        val Dark =
            WhatsappColors(
                isDark = true,
                chatBackground = Color(0xFF0B141A),
                incomingBubble = Color(0xFF202C33),
                outgoingBubble = Color(0xFF005C4B),
                bubbleText = Color(0xFFE9EDEF),
                metaText = Color(0xFF8696A0),
                tickGrey = Color(0xFF8696A0),
                tickBlue = Color(0xFF53BDEB),
                dateChip = Color(0xFF182229),
                dateChipText = Color(0xFF8696A0),
                accent = Color(0xFF00A884),
                onAccent = Color(0xFF111B21),
                unreadBadge = Color(0xFF21C063),
                onUnreadBadge = Color(0xFF111B21),
                unreadTime = Color(0xFF21C063),
                composerField = Color(0xFF202C33),
                quoteBackground = Color(0x33000000),
                selectedOverlay = Color(0x3353BDEB),
                chip = Color(0xFF202C33),
                chipSelected = Color(0xFF103529),
                onChipSelected = Color(0xFFD9FDD3),
                avatarDefault = Color(0xFF6A7175),
                onAvatarDefault = Color(0xFFCFD4D6),
                senderNames =
                listOf(
                    Color(0xFF53BDEB),
                    Color(0xFFFC9775),
                    Color(0xFF06CF9C),
                    Color(0xFFA791FF),
                    Color(0xFFFFD279),
                    Color(0xFFFF72A1),
                    Color(0xFF25D366),
                    Color(0xFF42C7B8),
                ),
            )
    }
}

/** Non-null while WhatsApp Mode is on; chat composables switch their look on it. */
@Suppress("CompositionLocalAllowlist")
val LocalWhatsappColors = staticCompositionLocalOf<WhatsappColors?> { null }

/** The palette matching the current app theme, or null when [enabled] is false. */
@Composable
@ReadOnlyComposable
fun whatsappColorsOrNull(enabled: Boolean): WhatsappColors? = when {
    !enabled -> null
    MaterialTheme.colorScheme.surface.luminance() < DARK_SURFACE_LUMINANCE -> WhatsappColors.Dark
    else -> WhatsappColors.Light
}

/** Width of the small tail a WhatsApp bubble carries on the first message of a run. */
val WhatsappBubbleTail: Dp = 8.dp

private val WhatsappBubbleRadius = 8.dp

/**
 * A WhatsApp-style bubble: an 8 dp rounded rectangle inset by [WhatsappBubbleTail] on the sender's side, with a small
 * tail in that gap on the first message of a run ([tail]). The inset is always reserved so a run's bubbles line up
 * whether or not they carry the tail; content padding must add the same width on that side.
 */
fun whatsappBubbleShape(isSender: Boolean, tail: Boolean): Shape = WhatsappBubbleShape(isSender, tail)

private data class WhatsappBubbleShape(val isSender: Boolean, val tail: Boolean) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val tailPx = with(density) { WhatsappBubbleTail.toPx() }
        val radius = with(density) { WhatsappBubbleRadius.toPx() }
        // Mirror under RTL so the tail stays on the reading-direction edge, like the bubble's alignment.
        val tailAtEnd = isSender != (layoutDirection == LayoutDirection.Rtl)
        val left = if (tailAtEnd) 0f else tailPx
        val right = if (tailAtEnd) size.width - tailPx else size.width
        val rounded = CornerRadius(radius, radius)
        val flat = CornerRadius.Zero
        val path = Path()
        path.addRoundRect(
            RoundRect(
                left = left,
                top = 0f,
                right = right,
                bottom = size.height,
                topLeftCornerRadius = if (tail && !tailAtEnd) flat else rounded,
                topRightCornerRadius = if (tail && tailAtEnd) flat else rounded,
                bottomRightCornerRadius = rounded,
                bottomLeftCornerRadius = rounded,
            ),
        )
        if (tail) {
            val tailHeight = tailPx * TAIL_HEIGHT_RATIO
            val tailPath = Path()
            if (tailAtEnd) {
                tailPath.moveTo(right - 1f, 0f)
                tailPath.lineTo(size.width, 0f)
                tailPath.lineTo(right - 1f, tailHeight)
            } else {
                tailPath.moveTo(left + 1f, 0f)
                tailPath.lineTo(0f, 0f)
                tailPath.lineTo(left + 1f, tailHeight)
            }
            tailPath.close()
            return Outline.Generic(Path().apply { op(path, tailPath, PathOperation.Union) })
        }
        return Outline.Generic(path)
    }
}

private const val DARK_SURFACE_LUMINANCE = 0.5f
private const val TAIL_HEIGHT_RATIO = 1.6f
