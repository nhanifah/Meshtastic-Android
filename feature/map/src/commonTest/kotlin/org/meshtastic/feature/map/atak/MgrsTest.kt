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
package org.meshtastic.feature.map.atak

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MgrsTest {

    @Test
    fun `the origin is in zone 31N square AA`() {
        assertEquals("31N AA 66021 00000", Mgrs.format(0.0, 0.0))
    }

    @Test
    fun `the Washington Monument matches its published grid reference`() {
        // Published as 18S UJ 23487 06483; the coordinate here is rounded, so compare to ten metres.
        assertEquals("18S UJ 2348 0648", Mgrs.format(38.8895, -77.0352, digits = 4))
    }

    @Test
    fun `a southern hemisphere point gets a southern band and false northing`() {
        val mgrs = Mgrs.format(-6.175392, 106.827153)!!
        assertEquals("48M", mgrs.substringBefore(' '))
    }

    @Test
    fun `fewer digits round down to the coarser square`() {
        assertEquals("18S UJ 234 064", Mgrs.format(38.8895, -77.0352, digits = 3))
    }

    @Test
    fun `outside the MGRS latitudes there is no grid reference`() {
        assertNull(Mgrs.format(85.0, 10.0))
        assertNull(Mgrs.format(-81.0, 10.0))
    }

    @Test
    fun `range and bearing read the way ATAK reads them`() {
        assertEquals("850 m", formatRange(850.0))
        assertEquals("12.3 km", formatRange(12_340.0))
        assertEquals("007", formatBearing(7.4))
        assertEquals("359", formatBearing(-1.0))
    }
}
