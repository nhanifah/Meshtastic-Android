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
@file:Suppress("MagicNumber")

package org.meshtastic.core.rfsim.antenna

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Gain in the antenna's own frame (azimuth from boresight, elevation already corrected for electrical tilt), dBi. */
fun interface LocalPattern {
    fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double
}

/**
 * Parabolic main-lobe model of 3GPP TR 36.814 Table A.2.1.1-2 (also ITU-R M.2412 §8.5): AH = 12(φ/φ3dB)², AV =
 * 12(θ/θ3dB)², A = min(AH + AV, Am), G = Gpeak − A. There is no cutoff at ±HPBW/2 (−3 dB there by construction); the
 * floor Am is the front-to-back ratio when known. Valid as a main-lobe approximation; real side lobes are only
 * represented by a measured pattern.
 */
class MainLobePattern(
    private val peakDbi: Double,
    private val horizontalHpbwDeg: Double,
    private val verticalHpbwDeg: Double,
    private val maxAttenuationDb: Double,
) : LocalPattern {
    override fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double {
        val ah = 12.0 * sq(wrap180(azimuthDeg) / horizontalHpbwDeg)
        val av = 12.0 * sq(clampEl(elevationDeg) / verticalHpbwDeg)
        return peakDbi - min(ah + av, maxAttenuationDb)
    }
}

/** Horizontally omnidirectional, AV = 12(θ/θ3dB)² capped at Am (same 3GPP form, vertical part only). */
class OmniPattern(
    private val peakDbi: Double,
    private val verticalHpbwDeg: Double,
    private val maxAttenuationDb: Double,
) : LocalPattern {
    override fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double =
        peakDbi - min(12.0 * sq(clampEl(elevationDeg) / verticalHpbwDeg), maxAttenuationDb)
}

/**
 * Exact far-field pattern of a thin half-wave dipole along the local up axis (Balanis, Antenna Theory, 4th ed., §4.6):
 * E(ψ) ∝ cos(π/2·cos ψ)/sin ψ, ψ from the axis (= 90° − elevation). Peak 2.15 dBi, HPBW 78°. The exact nulls on the
 * axis are floored at [nullDepthDb] below the peak only to keep the value finite.
 */
class HalfWaveDipolePattern(private val peakDbi: Double, private val nullDepthDb: Double) : LocalPattern {
    override fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double {
        val psi = (90.0 - clampEl(elevationDeg)) * PI / 180.0
        val s = sin(psi)
        val e = if (abs(s) < 1e-9) 0.0 else abs(cos(PI / 2 * cos(psi)) / s)
        val rel = if (e <= 0.0) -nullDepthDb else max(20.0 * log10(e), -nullDepthDb)
        return peakDbi + rel
    }
}

/** A pattern with no angular information at all: used only when nothing about the shape is known (noted). */
class ConstantPattern(private val gainDbi: Double) : LocalPattern {
    override fun gainDbi(azimuthDeg: Double, elevationDeg: Double): Double = gainDbi
}

internal fun sq(x: Double) = x * x

/** Wrap to [-180, 180). */
internal fun wrap180(deg: Double): Double = ((deg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

internal fun clampEl(deg: Double): Double = deg.coerceIn(-90.0, 90.0)
