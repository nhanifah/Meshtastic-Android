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

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import org.meshtastic.core.model.Message
import org.meshtastic.core.model.MessageStatus
import org.meshtastic.core.model.Reaction
import org.meshtastic.core.ui.component.preview.NodePreviewParameterProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Swipe-to-reply moves the bubble every frame of the drag. That motion belongs in the draw phase: a bubble that
 * recomposed per frame re-ran its whole body (status strings, a11y text, shape, the reaction row) at 60-120 Hz.
 */
@OptIn(ExperimentalTestApi::class)
class MessageItemSwipeRecompositionTest {

    /**
     * Reaction list handed to the bubble. A sent bubble reverses it in its body, which reads [size]: the count of those
     * reads is a count of body executions, without instrumenting the production composable.
     */
    private class CountingReactions(private val reactions: List<Reaction> = emptyList()) : List<Reaction> by reactions {
        var sizeReads = 0

        override val size: Int
            get() {
                sizeReads++
                return reactions.size
            }
    }

    @Test
    fun draggingTheBubbleDoesNotRecomposeIt() = runComposeUiTest {
        val node = NodePreviewParameterProvider().minnieMouse
        val reactions = CountingReactions()
        val message =
            Message(
                text = BODY,
                time = "10:00",
                fromLocal = true,
                status = MessageStatus.RECEIVED,
                snr = 2.5f,
                rssi = 90,
                hopsAway = 0,
                uuid = 1L,
                receivedTime = 0L,
                node = node,
                read = true,
                routingError = 0,
                packetId = 1,
                emojis = listOf(),
                replyId = null,
                viaMqtt = false,
            )
        var replies = 0
        setContent {
            MaterialTheme {
                MessageItem(
                    node = node,
                    ourNode = node,
                    message = message,
                    selected = false,
                    emojis = reactions,
                    onReply = { replies++ },
                )
            }
        }
        waitForIdle()
        assertTrue(reactions.sizeReads > 0, "the bubble body should read its reactions while composing")

        val bubble = onNodeWithText(BODY, useUnmergedTree = true)
        bubble.performTouchInput { down(center) }
        reactions.sizeReads = 0
        repeat(DRAG_FRAMES) {
            bubble.performTouchInput { moveBy(Offset(DRAG_STEP_PX, 0f)) }
            waitForIdle()
        }
        val readsDuringDrag = reactions.sizeReads
        bubble.performTouchInput { up() }
        waitForIdle()

        println("MessageItemSwipeRecompositionTest: $DRAG_FRAMES drag frames -> reaction size reads $readsDuringDrag")
        assertEquals(1, replies, "the drag should have crossed the reply threshold")
        // Crossing the threshold flips one piece of state (the haptic latch) — that may recompose once, nothing more.
        assertTrue(readsDuringDrag <= READS_PER_BODY, "bubble body ran ${readsDuringDrag / READS_PER_BODY}x in a drag")
    }

    private companion object {
        const val BODY = "swipe me"
        const val DRAG_FRAMES = 20
        const val DRAG_STEP_PX = 12f

        /** `emptyList().reversed()` reads size twice. */
        const val READS_PER_BODY = 2
    }
}
