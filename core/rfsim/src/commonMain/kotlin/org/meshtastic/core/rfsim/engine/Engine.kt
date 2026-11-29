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

package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.antenna.AntennaPattern
import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.model.ValueSource

/** Engine identity, recorded in every snapshot and prediction. Bump [VERSION] when results can change. */
object Engine {
    const val VERSION = "rfsim-engine/1.0.0"
}

/**
 * Per-sample Monte Carlo seeds derived from the run seed and the sample's identity (SplitMix64 finalizer, Steele et
 * al., OOPSLA 2014), so results do not depend on which worker computed a sample or in which order.
 */
internal object CellSeeds {
    private const val GOLDEN = -0x61c8864680b583ebL
    private const val M1 = -0x40a7b892e31b1a47L
    private const val M2 = -0x6b2fb644ecceee15L
    private const val COORD_SCALE = 1e7

    fun mix(x: Long): Long {
        var z = x + GOLDEN
        z = (z xor (z ushr 30)) * M1
        z = (z xor (z ushr 27)) * M2
        return z xor (z ushr 31)
    }

    fun cell(seed: Long, level: Int, i: Int, j: Int): Long =
        mix(mix(mix(seed) xor level.toLong()) xor ((i.toLong() shl 32) or (j.toLong() and 0xffffffffL)))

    fun point(seed: Long, p: LatLon): Long =
        mix(mix(seed) xor (p.latitude * COORD_SCALE).toLong()) xor mix((p.longitude * COORD_SCALE).toLong())
}

/** The parameters of a run that are assumptions, not measurements, for provenance. */
internal object Assumptions {
    fun of(scene: Scene, config: SimulationConfig, ev: LinkEvaluator, tx: ResolvedTransmitter?): List<String> =
        buildList {
            addAll(config.transmitter.assumptions)
            addAll(antenna("tx", tx?.antenna ?: config.transmitter.antenna, tx?.pattern?.notes.orEmpty()))
            val rxPattern = AntennaPattern.of(config.receiver.antenna)
            addAll(antenna("rx", config.receiver.antenna, rxPattern.notes))
            if (config.receiver.noiseFigureDb.source != ValueSource.MEASURED) {
                add(config.receiver.noiseFigureDb.let { "receiver noise figure ${it.value} dB (${it.source})" })
            }
            val shadow = ev.defaultShadowing
            add("shadowing σ ${shadow.value} dB (${shadow.source}) unless calibrated")
            val rm = config.modem.reception
            if (rm.perCurve == null) add("reception logistic width ${rm.widthDb.value} dB (${rm.widthDb.source})")
            add("implementation loss ${rm.implementationLossDb} dB (default assumption)")
            if (config.interferenceDbm == null) add("interference not modelled (noise only)")
            if (config.kFactor == SceneRay.K_STANDARD) add("k = 4/3 standard atmosphere (P.453 median)")
            if (config.environment == EnvironmentType.UNKNOWN) add("environment UNKNOWN (FAST: no clutter allowance)")
            if (scene.terrain.info.name == FLAT_TERRAIN) add("terrain is the flat assumption, not a DEM")
            if (config.transmitter.heightAmslM == null) add("transmitter height AGL only (AMSL not given)")
        }

    private fun antenna(end: String, p: AntennaProfile, notes: List<String>): List<String> = buildList {
        if (p.patternSource == PatternSource.DEFAULT_ASSUMPTION || p.patternSource == PatternSource.USER_PROVIDED) {
            add("$end antenna '${p.name}' pattern: ${p.patternSource}")
        }
        notes.forEach { add("$end antenna: $it") }
    }

    private const val FLAT_TERRAIN = "flat-assumption"
}
