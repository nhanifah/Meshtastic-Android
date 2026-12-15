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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The glow animates for roughly a second after every packet. On a busy mesh several rows glow at once, so the animation
 * must run in the draw phase only: a row that recomposed on every animation frame re-ran its whole body (a11y
 * description, telemetry formatting) dozens of times per packet.
 */
@OptIn(ExperimentalTestApi::class)
class NodeCardGlowRecompositionTest {

    private class Counter {
        var compositions = 0
    }

    @Composable
    private fun GlowHost(lastHeard: Int, counter: Counter) {
        SideEffect { counter.compositions++ }
        Box(Modifier.nodeCardGlow(lastHeard = lastHeard, nodeColor = Color.Red).size(48.dp))
    }

    @Test
    fun glowAnimation_doesNotRecomposeTheHost() = runComposeUiTest {
        val counter = Counter()
        var lastHeard by mutableIntStateOf(100)
        setContent { MaterialTheme { GlowHost(lastHeard = lastHeard, counter = counter) } }
        waitForIdle()

        mainClock.autoAdvance = false
        val before = counter.compositions
        lastHeard = 200
        // Run the whole bloom-and-decay animation frame by frame.
        repeat(ANIMATION_FRAMES) { mainClock.advanceTimeByFrame() }
        mainClock.autoAdvance = true
        waitForIdle()

        // One recomposition for the lastHeard change itself; anything beyond that is per-frame work.
        val recompositions = counter.compositions - before
        assertTrue(recompositions <= 1, "host recomposed $recompositions times during the glow animation")
    }

    private companion object {
        const val ANIMATION_FRAMES = 120
    }
}
