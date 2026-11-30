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

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import org.meshtastic.core.rfsim.geodata.SceneSnapshot
import org.meshtastic.core.rfsim.model.Scene

/**
 * Coarse-to-fine coverage around the configured transmitter.
 *
 * 1. **Coarse pass**: every block of 2^L × 2^L fine cells (L = `refinementLevels`) reaching into the radius is
 *    evaluated at its centre.
 * 2. **Refinement**, level by level: blocks flagged by the [RefinementPolicy] (sensitivity edge, strong gradient, LOS
 *    or building-shadow transitions, buildings inside the block) are split into 4 children, evaluated at their own
 *    centres. Refinement only adds samples. It stops at the [ResourceBudget.maxCells] budget, most urgent blocks first,
 *    and the result says when the budget ran out.
 * 3. **Parallelism**: samples are cut into chunks of [ResourceBudget.chunkSize], each evaluated in `async` on the
 *    caller-supplied dispatcher. Every sample checks `ensureActive()`, so cancelling the collector stops the work
 *    promptly. Chunks are merged in submission order and every Monte Carlo seed comes from the sample's identity
 *    ([CellSeeds]), so a run is deterministic whatever the thread count.
 * 4. **Progressive output**: a [CoverageEvent.Tile] per finished chunk and a [CoverageEvent.Progress] after it.
 * 5. **Incremental runs**: with a `previous` result whose physics inputs are unchanged ([ChangeImpact.LINK_ONLY]: TX
 *    power, cable losses, modem, NF, interference, seed, calibration...), every stored sample is only re-evaluated by
 *    the link stage, then refinement continues (the sensitivity edge may have moved), adding samples only where needed.
 *    Any physics change ([ChangeImpact.FULL]) re-traces everything.
 *
 * Reflection candidate pruning: the image-source tracer only considers facades inside the excess-path ellipse
 * ([ResourceBudget.maxExcessPathM], [ResourceBudget.maxReflectionFacades] nearest), and reflection tracing is skipped
 * in severe terrain shadow when [ResourceBudget.pruneReflectionsInSevereTerrainShadow] is on (counted in the stats).
 * Terrain profiles are built per link by the direct-path model (no radial cache: its profile builder is not
 * injectable).
 */
class CoverageSimulation(
    val scene: Scene,
    val config: SimulationConfig,
    val calibration: EngineCalibration? = null,
    val grid: CoverageGrid =
        CoverageGrid.around(
            config.transmitter.position,
            config.radiusM,
            config.effectiveCellSizeM,
            config.refinementLevels,
        ),
    val policy: RefinementPolicy = RefinementPolicy(),
    val sceneSnapshot: SceneSnapshot? = null,
) {
    private val tracer = LinkTracer(scene, config)
    private val evaluator = LinkEvaluator(config, calibration)
    private val txXY = grid.toXY(config.transmitter.position)

    init {
        require(grid.cols % (1 shl config.refinementLevels) == 0 && grid.rows % (1 shl config.refinementLevels) == 0) {
            "grid side must be divisible by 2^refinementLevels"
        }
    }

    /** The run as a cold flow; collecting starts it, cancelling the collector cancels it. */
    fun run(dispatcher: CoroutineDispatcher, previous: CoverageResult? = null): Flow<CoverageEvent> = channelFlow {
        val state = CoverageState(grid, txXY, config.radiusM)
        val impact = reuse(state, previous)
        var retraced = 0
        var budgetExhausted = false
        val top = config.refinementLevels
        val coarse = state.blocksInRadius(top).filter { !state.contains(it) }
        retraced += evaluate(coarse, state, dispatcher)
        for (level in top downTo 1) {
            val remaining = config.budget.maxCells - state.samples.size
            val wanted =
                state
                    .refinable(level, policy, scene, config.mode.buildingsTraced)
                    .flatMap { state.children(BlockRef(it.level, it.bi, it.bj)) }
                    .distinct()
            if (wanted.size > remaining) budgetExhausted = true
            retraced += evaluate(wanted.take(remaining.coerceAtLeast(0)), state, dispatcher)
        }
        val reevaluated = if (impact == ChangeImpact.FULL) 0 else previous?.samples?.size ?: 0
        send(CoverageEvent.Completed(result(state, impact, retraced, reevaluated, budgetExhausted)))
    }

    /** Runs to completion and returns the result. */
    suspend fun compute(dispatcher: CoroutineDispatcher, previous: CoverageResult? = null): CoverageResult =
        run(dispatcher, previous).filterIsInstance<CoverageEvent.Completed>().first().result

    /** Re-evaluates [previous]'s samples with this config/calibration when only link-budget inputs changed. */
    @Suppress("ReturnCount")
    private fun reuse(state: CoverageState, previous: CoverageResult?): ChangeImpact {
        if (previous == null) return ChangeImpact.FULL
        val sameGrid =
            previous.grid.origin == grid.origin &&
                previous.grid.cellSizeM == grid.cellSizeM &&
                previous.grid.cols == grid.cols &&
                previous.grid.rows == grid.rows
        val impact = ChangeImpact.between(previous.config, config, previous.calibration !== calibration)
        if (!sameGrid || impact == ChangeImpact.FULL) return ChangeImpact.FULL
        for (s in previous.samples) {
            val layers =
                s.physics?.let { evaluator.evaluate(it, s.position, CellSeeds.cell(config.seed, s.level, s.bi, s.bj)) }
            state.add(s.copy(layers = layers))
        }
        return impact
    }

    /** Evaluates [blocks] in parallel chunks, adds them to [state] in order, emits tiles and progress. */
    private suspend fun ProducerScope<CoverageEvent>.evaluate(
        blocks: List<BlockRef>,
        state: CoverageState,
        dispatcher: CoroutineDispatcher,
    ): Int {
        if (blocks.isEmpty()) return 0
        val chunkSize = config.budget.chunkSize.coerceAtLeast(1)
        val level = blocks.first().level
        var done = 0
        coroutineScope {
            val jobs =
                blocks.chunked(chunkSize).map { chunk ->
                    async(dispatcher) {
                        chunk.map { b ->
                            ensureActive()
                            sample(b)
                        }
                    }
                }
            for (job in jobs) {
                val chunk = job.await()
                chunk.forEach(state::add)
                done += chunk.size
                send(CoverageEvent.Tile(level, chunk))
                send(CoverageEvent.Progress(level, done, blocks.size, state.samples.size))
            }
        }
        return blocks.size
    }

    private fun sample(b: BlockRef): CellSample {
        val n = 1 shl b.level
        val pos = grid.toGeo(grid.blockCenterXY(b.bi * n, b.bj * n, (b.bi + 1) * n, (b.bj + 1) * n))
        val physics = tracer.trace(pos)?.let(PhysicsSummary::of)
        val layers = physics?.let { evaluator.evaluate(it, pos, CellSeeds.cell(config.seed, b.level, b.bi, b.bj)) }
        return CellSample(b.level, b.bi, b.bj, pos, physics, layers)
    }

    private fun result(
        state: CoverageState,
        impact: ChangeImpact,
        retraced: Int,
        reevaluated: Int,
        budgetExhausted: Boolean,
    ): CoverageResult {
        val samples = state.samples.toList()
        val raster = CoverageRaster.build(grid, samples, state.owners, txXY.x, txXY.y, config.radiusM)
        val stats =
            CoverageStats(
                samples = samples.size,
                samplesPerLevel = samples.groupingBy { it.level }.eachCount(),
                retraced = retraced,
                reevaluated = reevaluated,
                noDataSamples = samples.count { it.physics == null },
                reflectionPrunedSamples = samples.count { it.physics?.reflectionsPruned == true },
                budgetExhausted = budgetExhausted,
                impact = impact,
            )
        val warnings =
            config.configWarnings() +
                tracer.tx?.warnings.orEmpty() +
                listOfNotNull(
                    "transmitter is outside the terrain data".takeIf { tracer.tx == null },
                    "cell budget ${config.budget.maxCells} reached: refinement incomplete".takeIf { budgetExhausted },
                )
        val snapshot = SimulationSnapshot.of(config, scene, sceneSnapshot, calibration)
        return CoverageResult(config, calibration, grid, samples, raster, stats, snapshot, warnings)
    }
}
