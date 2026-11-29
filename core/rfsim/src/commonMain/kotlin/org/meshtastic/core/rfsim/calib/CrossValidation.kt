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
package org.meshtastic.core.rfsim.calib

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.LocalFrame
import kotlin.math.floor
import kotlin.random.Random

/** Square ENU grid cells, used for CV blocks, spatial-bin counts and the block bootstrap. */
object SpatialBlocks {
    /** Local ENU frame at the mean position (adequate for session-scale extents of tens of km). */
    fun frame(positions: List<LatLon>): LocalFrame = LocalFrame(
        LatLon(positions.sumOf { it.latitude } / positions.size, positions.sumOf { it.longitude } / positions.size),
    )

    /** Cell key "ix:iy" of each position on a [cellM] grid. */
    fun keys(positions: List<LatLon>, cellM: Double): List<String> {
        if (positions.isEmpty()) return emptyList()
        require(cellM > 0) { "cell size must be > 0" }
        val f = frame(positions)
        return positions.map {
            val v = f.toLocal(it)
            "${floor(v.x / cellM).toLong()}:${floor(v.y / cellM).toLong()}"
        }
    }
}

/** How to split samples into train/test. */
@Serializable
sealed interface FoldScheme {
    val label: String

    /** Square blocks of [blockSizeM] assigned at random (seeded) to [k] folds: test points are spatially separated. */
    @Serializable
    data class SpatialBlock(val blockSizeM: Double, val k: Int = 5, val seed: Long = 1L) : FoldScheme {
        override val label: String
            get() = "spatial-block(${blockSizeM}m,k=$k)"
    }

    /** Leave one session out. */
    @Serializable
    data object BySession : FoldScheme {
        override val label: String
            get() = "leave-one-session-out"
    }

    /** Leave one route out; samples without a route id are always in training. */
    @Serializable
    data object HoldoutRoute : FoldScheme {
        override val label: String
            get() = "leave-one-route-out"
    }

    /** Leave one transmitter out; samples without a tx id are always in training. */
    @Serializable
    data object HoldoutTransmitter : FoldScheme {
        override val label: String
            get() = "leave-one-transmitter-out"
    }

    /** Train on the earliest (1 − [testFraction]), test on the latest — a single fold. */
    @Serializable
    data class Temporal(val testFraction: Double = 0.2) : FoldScheme {
        override val label: String
            get() = "temporal(test=$testFraction)"
    }

    /** Random row split. Optimistic on spatially correlated data; included to show exactly that. */
    @Serializable
    data class RandomRow(val k: Int = 5, val seed: Long = 1L) : FoldScheme {
        override val label: String
            get() = "random-row(k=$k)"
    }
}

/** One train/test split; ids refer to [CalibrationSample.id]. */
@Serializable data class Fold(val index: Int, val label: String, val trainIds: List<String>, val testIds: List<String>)

/**
 * Fold construction. Spatial-block and group splits follow Roberts et al. 2017, "Cross-validation strategies for data
 * with temporal, spatial, hierarchical, or phylogenetic structure", Ecography 40:913–929: when residuals are spatially
 * autocorrelated, random-row CV leaks information between neighbours and underestimates prediction error.
 */
object CrossValidation {
    fun folds(samples: List<CalibrationSample>, scheme: FoldScheme): List<Fold> = when (scheme) {
        is FoldScheme.SpatialBlock -> spatial(samples, scheme)
        FoldScheme.BySession -> byGroup(samples, scheme.label) { it.sessionId }
        FoldScheme.HoldoutRoute -> byGroup(samples, scheme.label) { it.routeId }
        FoldScheme.HoldoutTransmitter -> byGroup(samples, scheme.label) { it.txId }
        is FoldScheme.Temporal -> temporal(samples, scheme)
        is FoldScheme.RandomRow -> randomRow(samples, scheme)
    }.filter { it.testIds.isNotEmpty() && it.trainIds.isNotEmpty() }

    /** Fold index (0 until k) per sample id for k-fold schemes, test-membership-based for the others. */
    fun foldOf(folds: List<Fold>): Map<String, Int> = folds.flatMap { f -> f.testIds.map { it to f.index } }.toMap()

    private fun spatial(samples: List<CalibrationSample>, s: FoldScheme.SpatialBlock): List<Fold> {
        val keys = SpatialBlocks.keys(samples.map { it.position }, s.blockSizeM)
        val distinct = keys.distinct().shuffled(Random(s.seed))
        val blockFold = distinct.withIndex().associate { (i, key) -> key to i % s.k }
        val assign = samples.indices.map { blockFold.getValue(keys[it]) }
        return kFolds(samples, assign, s.k, s.label)
    }

    private fun randomRow(samples: List<CalibrationSample>, s: FoldScheme.RandomRow): List<Fold> {
        val order = samples.indices.shuffled(Random(s.seed))
        val assign = IntArray(samples.size)
        order.forEachIndexed { rank, i -> assign[i] = rank % s.k }
        return kFolds(samples, assign.toList(), s.k, s.label)
    }

    private fun kFolds(samples: List<CalibrationSample>, assign: List<Int>, k: Int, label: String): List<Fold> =
        (0 until k).map { f ->
            Fold(
                index = f,
                label = label,
                trainIds = samples.indices.filter { assign[it] != f }.map { samples[it].id },
                testIds = samples.indices.filter { assign[it] == f }.map { samples[it].id },
            )
        }

    private fun byGroup(samples: List<CalibrationSample>, label: String, key: (CalibrationSample) -> String?) =
        samples.mapNotNull(key).distinct().sorted().mapIndexed { i, g ->
            Fold(
                index = i,
                label = "$label:$g",
                trainIds = samples.filter { key(it) != g }.map { it.id },
                testIds = samples.filter { key(it) == g }.map { it.id },
            )
        }

    private fun temporal(samples: List<CalibrationSample>, s: FoldScheme.Temporal): List<Fold> {
        require(s.testFraction in 0.0..1.0) { "testFraction must be in 0..1" }
        val sorted = samples.sortedWith(compareBy({ it.timestampMs }, { it.id }))
        val cut = (sorted.size * (1 - s.testFraction)).toInt()
        return listOf(Fold(0, s.label, sorted.take(cut).map { it.id }, sorted.drop(cut).map { it.id }))
    }
}
