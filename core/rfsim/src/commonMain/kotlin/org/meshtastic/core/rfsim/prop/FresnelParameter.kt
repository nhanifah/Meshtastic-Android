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
package org.meshtastic.core.rfsim.prop

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Fresnel–Kirchhoff diffraction parameter from the exact excess path length. ITU-R P.526-15 §4.1 writes v in four
 * equivalent forms (eqs. 26–29), all derived for small angles with the edge height measured perpendicular to the direct
 * ray; P.526-15 §2 defines the n-th Fresnel ellipsoid by the excess path Δ = n·λ/2, and on its boundary v² = 2n. Hence
 * v² = 4Δ/λ, with Δ = r1 + r2 − d the extra length of the ray bent over the edge.
 *
 * This form is used by [Bullington] because it keeps the geometry exact on steep paths (a 100 m rooftop antenna and a
 * street-level receiver 100 m away: −45° and steeper). There the vertical-height form h·√(2d/(λ·d1·d2)) — vertical h,
 * horizontal d — over-states v: by ≥ 1/cos^1.5(θ) for an edge mid-path, by ×4 for a wall just in front of a receiver
 * seen at 28°, i.e. 10–15 dB of spurious loss. For small elevation angles the two forms agree to O(θ²) (unit-tested
 * against the P.526 hand calculation).
 */
object FresnelParameter {
    /** The factor in v² = 4·Δ/λ. */
    private const val FOUR = 4.0

    /**
     * v for an edge at horizontal distance [d1M] from the transmitter on a path of horizontal length [totalM], at
     * height [edgeM] above the datum (Earth bulge already added), terminals at [htsM]/[hrsM]; positive when the edge is
     * above the direct ray, negative (clearance) below it.
     */
    fun exact(d1M: Double, totalM: Double, edgeM: Double, htsM: Double, hrsM: Double, wavelengthM: Double): Double {
        val d2M = totalM - d1M
        val ray = (htsM * d2M + hrsM * d1M) / totalM
        val excess = hypot(d1M, edgeM - htsM) + hypot(d2M, edgeM - hrsM) - hypot(totalM, hrsM - htsM)
        val v = sqrt(FOUR * excess.coerceAtLeast(0.0) / wavelengthM)
        return if (edgeM >= ray) v else -v
    }

    /** The recommendation's vertical-height form, P.526-15 eq. 26: v = h·√(2·d/(λ·d1·d2)), h above the chord. */
    fun paraxial(d1M: Double, totalM: Double, edgeM: Double, htsM: Double, hrsM: Double, wavelengthM: Double): Double {
        val d2M = totalM - d1M
        val ray = (htsM * d2M + hrsM * d1M) / totalM
        return (edgeM - ray) * sqrt(2.0 * totalM / (wavelengthM * d1M * d2M))
    }
}
