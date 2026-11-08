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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A chat row recomposes whenever anything about its sender changes, and the mention resolver it hands down is a new
 * lambda each time. Parsing markdown and running three link regexes again for every visible row on each node update is
 * the cost this guards: the parse must follow what is displayed, not the identity of the resolver.
 */
@OptIn(ExperimentalTestApi::class)
class AutoLinkTextRebuildTest {

    private val linkStyles = TextLinkStyles(style = SpanStyle())

    /** How many distinct strings were handed out, i.e. how many times the text was parsed. */
    private fun List<AnnotatedString>.parses(): Int = 1 + zipWithNext().count { (a, b) -> a !== b }

    @Test
    fun aFreshResolverWithTheSameNamesDoesNotReparse() = runComposeUiTest {
        val built = mutableListOf<AnnotatedString>()
        var tick by mutableIntStateOf(0)
        var name by mutableStateOf("Alice")
        setContent {
            val currentTick = tick
            val currentName = name
            // A new lambda instance on every recomposition, like the row's resolver after a node update.
            val resolver: (String) -> String? = { _ -> currentName.takeIf { currentTick >= 0 } }
            built += rememberAutoLinkAnnotatedString(TEXT, linkStyles, resolver, onMentionClick = null)
        }
        waitForIdle()

        repeat(UPDATES) {
            tick++
            waitForIdle()
        }
        val parses = built.parses()
        assertEquals(1, parses, "parsed $parses times for $UPDATES updates that changed nothing displayed")

        name = "Bob"
        waitForIdle()
        assertEquals(2, built.parses())
        assertEquals("hi @Bob see https://e.com", built.last().text)
    }

    private companion object {
        const val TEXT = "hi @!0000abcd see https://e.com"
        const val UPDATES = 10
    }
}
