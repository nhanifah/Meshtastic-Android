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
package org.meshtastic.feature.messaging.ui.contact

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.stringResource
import org.meshtastic.core.common.util.DateFormatter
import org.meshtastic.core.model.Contact
import org.meshtastic.core.model.ContactKey
import org.meshtastic.core.resources.Res
import org.meshtastic.core.resources.archived_channel
import org.meshtastic.core.resources.contact_draft_prefix
import org.meshtastic.core.resources.contact_pinned
import org.meshtastic.core.ui.component.SecurityIcon
import org.meshtastic.core.ui.icon.Check
import org.meshtastic.core.ui.icon.Groups
import org.meshtastic.core.ui.icon.History
import org.meshtastic.core.ui.icon.Keep
import org.meshtastic.core.ui.icon.MeshtasticIcons
import org.meshtastic.core.ui.icon.VolumeOff
import org.meshtastic.core.ui.theme.AppTheme
import org.meshtastic.core.ui.theme.LocalWhatsappColors
import org.meshtastic.core.ui.theme.WhatsappColors
import org.meshtastic.feature.messaging.component.WhatsappTickIcon
import org.meshtastic.feature.messaging.component.whatsappTickFor
import org.meshtastic.proto.ChannelSet

@Suppress("LongMethod")
@Composable
fun ContactItem(
    contact: Contact,
    selected: Boolean,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    onNodeChipClick: () -> Unit = {},
    channels: ChannelSet? = null,
) = with(contact) {
    val whatsapp = LocalWhatsappColors.current
    if (whatsapp != null) {
        WhatsappContactRow(
            contact = contact,
            colors = whatsapp,
            selected = selected,
            isActive = isActive,
            onClick = onClick,
            onLongClick = onLongClick,
            onNodeChipClick = onNodeChipClick,
            channels = channels,
            modifier = modifier,
        )
        return@with
    }
    val isOutlined = !selected && !isActive

    val colors =
        if (isOutlined) {
            CardDefaults.outlinedCardColors(containerColor = Color.Transparent)
        } else {
            val containerColor = if (selected) Color.Gray else MaterialTheme.colorScheme.surfaceVariant
            CardDefaults.cardColors(containerColor = containerColor)
        }

    val border =
        if (isOutlined) {
            CardDefaults.outlinedCardBorder()
        } else {
            null
        }

    Card(
        modifier =
        modifier
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .semantics { contentDescription = shortName },
        shape = RoundedCornerShape(12.dp),
        colors = colors,
        border = border,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            ContactHeader(contact = contact, channels = channels, onNodeChipClick = onNodeChipClick)

            ChatMetadata(modifier = Modifier.padding(top = 4.dp), contact = contact)
        }
    }
}

@Composable
private fun ContactHeader(
    contact: Contact,
    channels: ChannelSet?,
    modifier: Modifier = Modifier,
    onNodeChipClick: () -> Unit = {},
) {
    val colors =
        contact.nodeColors?.let {
            AssistChipDefaults.assistChipColors(labelColor = Color(it.first), containerColor = Color(it.second))
        } ?: AssistChipDefaults.assistChipColors()

    Row(modifier = modifier.padding(0.dp), verticalAlignment = Alignment.CenterVertically) {
        AssistChip(
            onClick = onNodeChipClick,
            modifier =
            Modifier.width(IntrinsicSize.Min).heightIn(min = 32.dp).semantics {
                contentDescription = contact.shortName
            },
            label = {
                Text(
                    text = contact.shortName,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                )
            },
            colors = colors,
        )

        // Show unlock icon for broadcast with default PSK
        val isBroadcast = with(contact.contactKey) { getOrNull(1) == '^' || endsWith("^all") || endsWith("^broadcast") }

        if (contact.isRetired) {
            // The channel is gone, so there is no key state left to report; say the conversation is archived instead.
            Icon(
                imageVector = MeshtasticIcons.History,
                contentDescription = stringResource(Res.string.archived_channel),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        } else if (isBroadcast && channels != null) {
            ContactKey(contact.contactKey).channelOrNull?.let { index -> SecurityIcon(channels, index) }
        }

        Text(
            modifier = Modifier.padding(start = 8.dp).weight(1f),
            style = MaterialTheme.typography.bodyLargeEmphasized,
            fontWeight = FontWeight.Medium,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            text = contact.longName,
        )
        Text(
            text = contact.lastMessageTime?.let { DateFormatter.formatShortDate(it) }.orEmpty(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier,
        )
    }
}

private const val UNREAD_MESSAGE_LIMIT = 99

/** A WhatsApp-style conversation row: round avatar, name and time, then ticks, preview, pin, mute and unread badge. */
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
private fun WhatsappContactRow(
    contact: Contact,
    colors: WhatsappColors,
    selected: Boolean,
    isActive: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onNodeChipClick: () -> Unit,
    channels: ChannelSet?,
    modifier: Modifier = Modifier,
) {
    val hasUnread = contact.unreadCount > 0
    val rowBackground =
        when {
            selected -> colors.selectedOverlay
            isActive -> MaterialTheme.colorScheme.surfaceVariant
            else -> Color.Transparent
        }
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .background(rowBackground)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { contentDescription = contact.shortName },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val isChannel = contact.nodeColors == null
        val avatarBackground = contact.nodeColors?.let { Color(it.second) } ?: colors.avatarDefault
        val avatarText = contact.nodeColors?.let { Color(it.first) } ?: colors.onAvatarDefault
        Box(
            modifier =
            Modifier.size(48.dp)
                .clip(CircleShape)
                .background(avatarBackground)
                .combinedClickable(onClick = onNodeChipClick, onLongClick = onLongClick),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    MeshtasticIcons.Check,
                    contentDescription = null,
                    tint = avatarText,
                    modifier = Modifier.size(24.dp),
                )
            } else if (isChannel) {
                Icon(
                    MeshtasticIcons.Groups,
                    contentDescription = null,
                    tint = avatarText,
                    modifier = Modifier.size(30.dp),
                )
            } else {
                Text(
                    text = contact.shortName,
                    color = avatarText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = contact.longName,
                    modifier = Modifier.weight(1f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
                val isBroadcast =
                    with(contact.contactKey) { getOrNull(1) == '^' || endsWith("^all") || endsWith("^broadcast") }
                if (contact.isRetired) {
                    Icon(
                        imageVector = MeshtasticIcons.History,
                        contentDescription = stringResource(Res.string.archived_channel),
                        tint = colors.metaText,
                        modifier = Modifier.padding(start = 4.dp).size(14.dp),
                    )
                } else if (isBroadcast && channels != null) {
                    ContactKey(contact.contactKey).channelOrNull?.let { index ->
                        Box(Modifier.padding(start = 4.dp).size(18.dp)) { SecurityIcon(channels, index) }
                    }
                }
                Text(
                    text = contact.lastMessageTime?.let { DateFormatter.formatShortDate(it) }.orEmpty(),
                    modifier = Modifier.padding(start = 8.dp),
                    color = if (hasUnread) colors.unreadTime else colors.metaText,
                    fontSize = 12.sp,
                    fontWeight = if (hasUnread) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                )
            }
            Row(modifier = Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                val hasDraft = contact.draft.isNotBlank()
                if (!hasDraft && contact.lastMessageFromLocal) {
                    WhatsappTickIcon(
                        tick = whatsappTickFor(contact.lastMessageStatus),
                        colors = colors,
                        warning = false,
                        modifier = Modifier.padding(end = 3.dp),
                    )
                }
                Text(
                    text =
                    if (hasDraft) {
                        stringResource(Res.string.contact_draft_prefix, contact.draft)
                    } else {
                        contact.lastMessageText.orEmpty()
                    },
                    modifier = Modifier.weight(1f).semantics { isSensitiveData = true },
                    fontSize = 14.sp,
                    color = if (hasDraft) colors.unreadTime else colors.metaText,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
                if (contact.isMuted) {
                    Icon(
                        imageVector = MeshtasticIcons.VolumeOff,
                        contentDescription = null,
                        tint = colors.metaText,
                        modifier = Modifier.padding(start = 4.dp).size(18.dp),
                    )
                }
                if (contact.isPinned) {
                    Icon(
                        imageVector = MeshtasticIcons.Keep,
                        contentDescription = stringResource(Res.string.contact_pinned),
                        tint = colors.metaText,
                        modifier = Modifier.padding(start = 4.dp).size(18.dp),
                    )
                }
                if (hasUnread) {
                    Text(
                        text =
                        if (contact.unreadCount > UNREAD_MESSAGE_LIMIT) {
                            "$UNREAD_MESSAGE_LIMIT+"
                        } else {
                            contact.unreadCount.toString()
                        },
                        modifier =
                        Modifier.padding(start = 6.dp)
                            .background(colors.unreadBadge, shape = CircleShape)
                            .defaultMinSize(minWidth = 20.dp)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        textAlign = TextAlign.Center,
                        color = colors.onUnreadBadge,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatMetadata(contact: Contact, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // An unsent draft outranks the last message: it is the thing this row is waiting on the user for.
        val hasDraft = contact.draft.isNotBlank()
        Text(
            text =
            if (hasDraft) {
                stringResource(Res.string.contact_draft_prefix, contact.draft)
            } else {
                contact.lastMessageText.orEmpty()
            },
            modifier = Modifier.weight(1f).semantics { isSensitiveData = true },
            style = MaterialTheme.typography.bodyMedium,
            color = if (hasDraft) MaterialTheme.colorScheme.tertiary else Color.Unspecified,
            overflow = TextOverflow.Ellipsis,
            maxLines = 2,
        )
        AnimatedVisibility(visible = contact.isPinned) {
            Icon(
                modifier = Modifier.padding(start = 4.dp).size(18.dp),
                imageVector = MeshtasticIcons.Keep,
                contentDescription = stringResource(Res.string.contact_pinned),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        AnimatedVisibility(visible = contact.isMuted) {
            Icon(
                modifier = Modifier.padding(start = 4.dp).size(20.dp),
                imageVector = MeshtasticIcons.VolumeOff,
                contentDescription = null,
            )
        }
        AnimatedVisibility(modifier = Modifier.padding(start = 4.dp), visible = contact.unreadCount > 0) {
            val text =
                if (contact.unreadCount > UNREAD_MESSAGE_LIMIT) {
                    "$UNREAD_MESSAGE_LIMIT+"
                } else {
                    contact.unreadCount.toString()
                }

            Text(
                text = text,
                modifier =
                Modifier.background(MaterialTheme.colorScheme.primary, shape = CircleShape)
                    .defaultMinSize(minWidth = 20.dp)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

/**
 * A live channel row above the same conversation once its channel has left the radio.
 *
 * The archived row is the point: it keeps the name the channel had (its slot now belongs to someone else), swaps the
 * key-state lock for a history icon, and is flagged unmessageable.
 */
@PreviewLightDark
@Composable
fun ContactItemArchivedPreview() {
    AppTheme {
        Surface {
            Column {
                ContactItem(
                    contact =
                    Contact(
                        contactKey = ContactKey.broadcast(0).value,
                        shortName = "0",
                        longName = "LongFast",
                        lastMessageTime = null,
                        lastMessageText = "On the air",
                        unreadCount = 0,
                        messageCount = 1,
                        isMuted = false,
                        isUnmessageable = false,
                    ),
                    selected = false,
                )
                ContactItem(
                    contact =
                    Contact(
                        contactKey = ContactKey.retiredBroadcast("a1b2c3d4").value,
                        shortName = "VCFM",
                        longName = "VCFMW",
                        lastMessageTime = null,
                        lastMessageText = "See you next year",
                        unreadCount = 0,
                        messageCount = 42,
                        isMuted = false,
                        isUnmessageable = true,
                        isRetired = true,
                    ),
                    selected = false,
                )
            }
        }
    }
}
