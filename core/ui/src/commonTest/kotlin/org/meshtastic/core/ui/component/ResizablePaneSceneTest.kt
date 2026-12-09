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

import androidx.navigation3.runtime.NavEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResizablePaneSceneTest {
    private val roles = mutableMapOf<String, PaneRole?>()

    private fun entry(name: String, role: PaneRole?): NavEntry<String> {
        roles[name] = role
        return NavEntry(name, contentKey = name) {}
    }

    private fun select(vararg entries: NavEntry<String>) =
        selectResizablePanes(entries.toList()) { roles[it.contentKey] }

    @Test
    fun listAloneShowsOnlyTheList() {
        val panes = select(entry("nodes", PaneRole.List))!!
        assertEquals("nodes", panes.list.contentKey)
        assertNull(panes.detail)
        assertNull(panes.extra)
    }

    @Test
    fun extraTakesTheDetailAndListBeforeIt() {
        val panes =
            select(
                entry("nodes", PaneRole.List),
                entry("node-1", PaneRole.Detail),
                entry("node-2", PaneRole.Detail),
                entry("metrics", PaneRole.Extra),
            )!!
        assertEquals("nodes", panes.list.contentKey)
        assertEquals("node-2", panes.detail?.contentKey)
        assertEquals("metrics", panes.extra?.contentKey)
    }

    @Test
    fun nonPaneTopFallsThrough() {
        assertNull(select(entry("nodes", PaneRole.List), entry("settings", null)))
    }

    @Test
    fun paneRunStopsAtANonPaneEntry() {
        // The list sits behind a non-pane screen, so it is not part of the trailing run.
        assertNull(select(entry("nodes", PaneRole.List), entry("settings", null), entry("node-1", PaneRole.Detail)))
    }

    @Test
    fun extraWithoutDetailFallsThrough() {
        assertNull(select(entry("nodes", PaneRole.List), entry("share", PaneRole.Extra)))
    }

    @Test
    fun dragBelowCollapseFractionCollapses() {
        val (collapsed, _) = ResizablePaneState.resolveDrag(raw = 100f, minWidth = 280f, maxWidth = 600f)
        assertTrue(collapsed)
    }

    @Test
    fun dragBetweenCollapseFractionAndMinimumStopsAtMinimum() {
        assertEquals(false to 280f, ResizablePaneState.resolveDrag(raw = 200f, minWidth = 280f, maxWidth = 600f))
    }

    @Test
    fun dragIsClampedToTheMaximum() {
        assertEquals(false to 600f, ResizablePaneState.resolveDrag(raw = 900f, minWidth = 280f, maxWidth = 600f))
    }

    @Test
    fun draggingACollapsedPaneOutBringsItBack() {
        val state = ResizablePaneState(listCollapsed = true)
        state.startListDrag(0f)
        state.dragList(delta = 300f, minWidth = 280f, maxWidth = 600f)
        assertFalse(state.listCollapsed)
        assertEquals(300f, state.listWidth)
    }

    @Test
    fun draggingIntoTheCollapseZoneKeepsTheLastWidth() {
        val state = ResizablePaneState(listWidth = 400f)
        state.startListDrag(400f)
        state.dragList(delta = -350f, minWidth = 280f, maxWidth = 600f)
        assertTrue(state.listCollapsed)
        assertEquals(400f, state.listWidth)
    }
}
