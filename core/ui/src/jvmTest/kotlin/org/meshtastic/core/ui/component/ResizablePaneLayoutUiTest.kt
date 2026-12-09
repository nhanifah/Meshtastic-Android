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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import org.meshtastic.core.ui.theme.AppTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3AdaptiveApi::class)
class ResizablePaneLayoutUiTest {
    private val shots = File("build/resizable-pane-shots").apply { mkdirs() }

    @Test
    fun sidePanesResizeCollapseAndComeBack() = runDesktopComposeUiTest(width = 1600, height = 900) {
        val state = ResizablePaneState()
        setContent {
            AppTheme {
                NavDisplay(
                    backStack = listOf("Nodes", "Details", "Metrics"),
                    onBack = {},
                    sceneStrategies = listOf(ResizablePaneSceneStrategy<String>(enabled = true, state = state)),
                    entryProvider = { key ->
                        val metadata =
                            when (key) {
                                "Nodes" -> ListDetailSceneStrategy.listPane()
                                "Details" -> ListDetailSceneStrategy.detailPane()
                                else -> ListDetailSceneStrategy.extraPane()
                            }
                        NavEntry(key, metadata = metadata) {
                            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                                Text("$key pane", Modifier.align(Alignment.Center))
                            }
                        }
                    },
                )
            }
        }
        waitForIdle()
        shot("1-three-panes")
        onNodeWithText("Nodes pane").assertIsDisplayed()
        onNodeWithText("Details pane").assertIsDisplayed()
        onNodeWithText("Metrics pane").assertIsDisplayed()

        val dividers = onAllNodesWithContentDescription("Resize panel", substring = true)
        // Widen the list by 120 px.
        dividers[0].dragBy(120f)
        waitForIdle()
        assertEquals(480f, state.listWidth, SLOP)
        shot("2-list-widened")
        val widened = state.listWidth

        // Drag the list divider far left: past the collapse point, the list sinks into a rail.
        dividers[0].dragBy(-450f)
        waitForIdle()
        mainClock.advanceTimeBy(1000)
        assertTrue(state.listCollapsed)
        assertEquals(0, onAllNodesWithText("Nodes pane").fetchSemanticsNodes().size)
        shot("3-list-collapsed")

        // Drag the extra divider far right: the metrics pane collapses too.
        onAllNodesWithContentDescription("Resize panel", substring = true)[1].dragBy(450f)
        waitForIdle()
        mainClock.advanceTimeBy(1000)
        assertTrue(state.extraCollapsed)
        shot("4-both-collapsed")

        // The rail buttons bring each pane back at its previous width.
        onAllNodesWithContentDescription("Show panel")[0].performClick()
        onAllNodesWithContentDescription("Show panel")[0].performClick()
        waitForIdle()
        mainClock.advanceTimeBy(1000)
        onNodeWithText("Nodes pane").assertIsDisplayed()
        onNodeWithText("Metrics pane").assertIsDisplayed()
        assertEquals(widened, state.listWidth, 1f)
        shot("5-restored")
    }

    // A real mouse, as on desktop. Some of the first pixels go to the drag slop, hence the tolerances below.
    private fun SemanticsNodeInteraction.dragBy(dx: Float) = performMouseInput {
        moveTo(center)
        press()
        repeat(DRAG_STEPS) {
            advanceEventTime(16)
            moveBy(Offset(dx / DRAG_STEPS, 0f))
        }
        release()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.shot(name: String) {
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(shots, "$name.png"))
    }

    private companion object {
        const val DRAG_STEPS = 20
        const val SLOP = 24f
    }
}
