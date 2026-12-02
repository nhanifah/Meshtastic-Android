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
package org.meshtastic.feature.messaging.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.model.MessageStatus
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.action_show_message_status
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.icon.MessageError
import org.meshtastic.core.ui.icon.TickDouble
import org.meshtastic.core.ui.icon.TickPending
import org.meshtastic.core.ui.icon.TickSingle
import org.meshtastic.core.ui.theme.StatusColors.StatusRed
import org.meshtastic.core.ui.theme.StatusColors.StatusYellow
import org.meshtastic.core.ui.theme.WhatsappColors

/**
 * WhatsApp Mode's delivery marks. Meshtastic has no read receipts, so [Acknowledged] (blue) means the DM recipient's
 * own node acknowledged the message, not that someone read it.
 */
internal enum class WhatsappTick {
    /** Waiting on this phone or the radio queue: a clock. */
    Pending,

    /** Handed to the radio, no acknowledgement yet: one grey tick. */
    Sent,

    /** A relay or the SFPP chain acknowledged it: two grey ticks. */
    Relayed,

    /** The DM recipient's node acknowledged it: two blue ticks. */
    Acknowledged,

    /** A NAK or routing failure. */
    Failed,
}

internal fun whatsappTickFor(status: MessageStatus?): WhatsappTick = when (status) {
    null,
    MessageStatus.UNKNOWN,
    MessageStatus.QUEUED,
    -> WhatsappTick.Pending

    MessageStatus.ENROUTE,
    MessageStatus.SFPP_ROUTING,
    -> WhatsappTick.Sent

    MessageStatus.DELIVERED,
    MessageStatus.SFPP_CONFIRMED,
    -> WhatsappTick.Relayed

    MessageStatus.RECEIVED -> WhatsappTick.Acknowledged

    MessageStatus.ERROR -> WhatsappTick.Failed
}

/**
 * Invisible tail appended to a message body so the in-bubble time and ticks always have room on its last line, the way
 * WhatsApp reserves it. Figure spaces do not break, so the run moves to a new line as one piece when the last line is
 * full; the leading normal space is the only break point.
 */
internal fun whatsappMetaSpacer(time: String, hasTick: Boolean): String {
    val figures = (time.length * SPACER_PER_TIME_CHAR).toInt() + if (hasTick) TICK_SPACER else 1
    return " " + " ".repeat(figures)
}

private const val SPACER_PER_TIME_CHAR = 0.8f
private const val TICK_SPACER = 3

/** Dark scrim behind the time when it sits over a jumbo emoji instead of a bubble. */
private val MetaScrim = Color.Black.copy(alpha = 0.4f)

/** The time and, for our own messages, the delivery tick, drawn in the bubble's bottom-end corner. */
@Composable
internal fun WhatsappMeta(
    time: String,
    tick: WhatsappTick?,
    colors: WhatsappColors,
    warning: Boolean,
    statusText: String?,
    onStatusClick: () -> Unit,
    modifier: Modifier = Modifier,
    onImage: Boolean = false,
) {
    val textColor = if (onImage) Color.White else colors.metaText
    val clickLabel = stringResource(Res.string.action_show_message_status)
    Row(
        modifier =
        modifier
            .then(
                if (onImage) {
                    Modifier.clip(RoundedCornerShape(10.dp)).background(MetaScrim).padding(horizontal = 6.dp)
                } else {
                    Modifier
                },
            )
            .then(
                if (tick != null) {
                    Modifier.testTag(MESSAGE_STATUS_LABEL_TEST_TAG)
                        .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onStatusClick)
                        .semantics(mergeDescendants = true) { statusText?.let { contentDescription = it } }
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(text = time, fontSize = 11.sp, lineHeight = 14.sp, color = textColor, maxLines = 1)
        if (tick != null) {
            WhatsappTickIcon(tick = tick, colors = colors, warning = warning, onImage = onImage)
        }
    }
}

@Composable
internal fun WhatsappTickIcon(
    tick: WhatsappTick,
    colors: WhatsappColors,
    warning: Boolean,
    modifier: Modifier = Modifier,
    onImage: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val grey = if (onImage) Color.White else colors.tickGrey
    val (icon: ImageVector, tint: Color) =
        when (tick) {
            WhatsappTick.Pending -> MeshtasticIcons.TickPending to grey
            WhatsappTick.Sent -> MeshtasticIcons.TickSingle to grey
            WhatsappTick.Relayed -> MeshtasticIcons.TickDouble to grey
            WhatsappTick.Acknowledged -> MeshtasticIcons.TickDouble to colors.tickBlue
            WhatsappTick.Failed -> MeshtasticIcons.MessageError to scheme.StatusRed
        }
    val size = if (tick == WhatsappTick.Failed) Modifier.size(14.dp) else Modifier.width(16.dp).height(12.dp)
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = modifier.then(size),
        tint = if (warning && tick != WhatsappTick.Failed) scheme.StatusYellow else tint,
    )
}

/** The quoted message at the top of a reply bubble: a tinted card with the sender's color bar and name. */
@Composable
internal fun WhatsappQuote(
    senderName: String,
    text: String,
    accent: Color,
    colors: WhatsappColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.quoteBackground)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(
                text = senderName,
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = text,
                color = colors.metaText,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
