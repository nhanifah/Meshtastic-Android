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
package org.meshtastic.core.rfsim.engine

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.lora.Chipset
import org.meshtastic.core.rfsim.model.Sourced

/**
 * One evaluated sample: the block of 2^[level] × 2^[level] fine cells starting at fine cell ([level] shifted) [bi],
 * [bj], evaluated at the block centre [position]. [physics] and [layers] are null when the DEM has no data there.
 */
data class CellSample(
    val level: Int,
    val bi: Int,
    val bj: Int,
    val position: LatLon,
    val physics: PhysicsSummary?,
    val layers: LinkLayers?,
) {
    val key: Long
        get() = key(level, bi, bj)

    companion object {
        private const val LEVEL_SHIFT = 56
        private const val ROW_SHIFT = 28

        /** Unique key: level in the top byte, block column and row in 28 bits each. */
        fun key(level: Int, bi: Int, bj: Int): Long =
            (level.toLong() shl LEVEL_SHIFT) or (bi.toLong() shl ROW_SHIFT) or bj.toLong()
    }
}

/**
 * When a coarse block is split into 4 children. A block is refined when its margin is within [edgeBandDb] of the
 * sensitivity edge, when its median RSSI differs from a same-size neighbour by ≥ [gradientDb], when its LOS or
 * building-shadow flag differs from a neighbour's, when it has buildings inside it (modes that trace buildings) or when
 * it borders a no-data block. The criteria are heuristics on top of a uniform coarse pass: `refinementLevels = 0` gives
 * the uniform fine grid that every refinement only approximates. Nothing is ever smoothed: unrefined fine cells take
 * the value of the sample that covers them, so a building shadow is never blurred into its surroundings.
 */
data class RefinementPolicy(
    val edgeBandDb: Double = 6.0,
    val gradientDb: Double = 6.0,
    val refineBlocksWithBuildings: Boolean = true,
)

/** What a configuration change invalidates, from cheapest to most expensive. */
enum class ChangeImpact {
    /** Nothing changed. */
    NONE,

    /** Only link-budget inputs or the calibration changed: every sample is re-evaluated, nothing is re-traced. */
    LINK_ONLY,

    /** Physics inputs changed (TX/RX geometry, antennas, frequency, mode, k, reflections, environment, grid). */
    FULL,

    ;

    companion object {
        fun between(old: SimulationConfig, new: SimulationConfig, calibrationChanged: Boolean): ChangeImpact = when {
            physicsKey(old) != physicsKey(new) -> FULL
            old != new || calibrationChanged -> LINK_ONLY
            else -> NONE
        }

        /** [config] with every link-budget-only field set to a constant: equal keys ⇒ identical physics. */
        internal fun physicsKey(config: SimulationConfig): SimulationConfig = config.copy(
            transmitter =
            config.transmitter.copy(id = "", txPowerDbm = 0.0, cableLossDb = 0.0, assumptions = emptyList()),
            receiver =
            config.receiver.copy(
                cableLossDb = 0.0,
                noiseFigureDb = Sourced.unknown(),
                chipset = Chipset.UNKNOWN,
                measuredSensitivityDbm = null,
                txPowerDbm = null,
                bodyLoss = null,
            ),
            modem = ModemConfig(frequencyMHz = config.modem.frequencyMHz, preset = null),
            seed = 0L,
            interferenceDbm = null,
            shadowingSigmaDb = null,
            monteCarloSamples = 0,
            budget = config.budget.copy(maxCells = 0, chunkSize = 0),
        )
    }
}

/** Counters of a run. [retraced] samples ran the physics; [reevaluated] reused stored physics. */
data class CoverageStats(
    val samples: Int,
    val samplesPerLevel: Map<Int, Int>,
    val retraced: Int,
    val reevaluated: Int,
    val noDataSamples: Int,
    val reflectionPrunedSamples: Int,
    val budgetExhausted: Boolean,
    val impact: ChangeImpact,
)

/** A finished (or incrementally updated) coverage run. */
@Suppress("LongParameterList") // a result holder: one field per output
class CoverageResult(
    val config: SimulationConfig,
    val calibration: EngineCalibration?,
    val grid: CoverageGrid,
    val samples: List<CellSample>,
    val raster: CoverageRaster,
    val stats: CoverageStats,
    val snapshot: SimulationSnapshot,
    val warnings: List<String>,
)

/** Events of [CoverageSimulation.run]: progress, progressive tiles (finished chunks), then the result. */
sealed interface CoverageEvent {
    /** [completed] of [planned] samples of the current [level] are done; [totalSamples] so far over all levels. */
    data class Progress(val level: Int, val completed: Int, val planned: Int, val totalSamples: Int) : CoverageEvent

    /** A finished chunk of samples, for progressive display. */
    class Tile(val level: Int, val samples: List<CellSample>) : CoverageEvent

    class Completed(val result: CoverageResult) : CoverageEvent
}
