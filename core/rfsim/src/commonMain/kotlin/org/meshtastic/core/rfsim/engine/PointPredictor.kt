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
import org.meshtastic.core.rfsim.lora.LinkBudget
import org.meshtastic.core.rfsim.lora.LinkNode
import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.lora.SensitivityBasis
import org.meshtastic.core.rfsim.model.Scene

/**
 * Predicts the link from the configured transmitter to one receiver point with the mode's physics, the link budget and
 * an optional calibration. Thread-safe (no per-call state); the coverage simulation uses the same two stages
 * ([LinkTracer] physics, then [LinkEvaluator]) per grid sample, so a point and the raster cell at that point agree.
 */
class PointPredictor(val scene: Scene, val config: SimulationConfig, val calibration: EngineCalibration? = null) {
    private val tracer = LinkTracer(scene, config)
    val evaluator = LinkEvaluator(config, calibration)

    /** The transmitter as resolved on the scene's terrain; null when the DEM has no data under it. */
    val transmitter: ResolvedTransmitter?
        get() = tracer.tx

    private val staticAssumptions: List<String> = Assumptions.of(scene, config, evaluator, tracer.tx)
    private val staticWarnings: List<String> =
        config.configWarnings() +
            tracer.tx?.warnings.orEmpty() +
            listOfNotNull(
                "uncalibrated: uncertainty excludes model-structure error".takeIf { calibration == null },
                "sensitivity is modelled (no datasheet or measurement)"
                    .takeIf { evaluator.sensitivity.basis == SensitivityBasis.MODEL },
            )

    /** Null when the terrain has no elevation at the transmitter or the receiver. */
    fun predict(rx: LatLon, rxHeightAglM: Double = config.receiver.heightAglM): PointPrediction? {
        val link = tracer.trace(rx, rxHeightAglM) ?: return null
        val physics = PhysicsSummary.of(link)
        val layers = evaluator.evaluate(physics, rx, CellSeeds.point(config.seed, rx))
        val warnings =
            staticWarnings +
                link.direct.warnings +
                listOfNotNull("reflections skipped: severe terrain shadow".takeIf { link.reflectionsPruned })
        val provenance =
            PredictionProvenance(
                datasets = scene.datasets,
                assumptions = staticAssumptions,
                engineVersion = Engine.VERSION,
                mode = config.mode,
                calibrationVersion = calibration?.model?.version,
            )
        return PointPrediction(
            rx,
            rxHeightAglM,
            physics,
            layers,
            link.direct,
            link.specular + link.diffuse,
            provenance,
            warnings,
        )
    }

    /**
     * Both directions through [LinkBudget]: the path gain (median, patterns included, calibration applied) is
     * reciprocal, so it is passed as the propagation loss with 0 dBi node gains. The reverse direction needs the
     * receiver's own TX power ([ReceiverTemplate.txPowerDbm]); the transmitter's receiver noise figure is the receiver
     * template's (an assumption, reported). Null without a receiver TX power or terrain data.
     */
    @Suppress("ReturnCount")
    fun predictBidirectional(
        rx: LatLon,
        rxHeightAglM: Double = config.receiver.heightAglM,
        attempts: Int = 1,
    ): BidirectionalPrediction? {
        val rxTx = config.receiver.txPowerDbm ?: return null
        val p = predict(rx, rxHeightAglM) ?: return null
        val tx = config.transmitter
        val nf = config.receiver.noiseFigureDb.value ?: LoraPhy.DEFAULT_NOISE_FIGURE_DB.value ?: DEFAULT_NF_DB
        val a = LinkNode(tx.id, tx.txPowerDbm, 0.0, tx.cableLossDb, nf)
        val b =
            LinkNode(
                name = "rx",
                txPowerDbm = rxTx,
                antennaGainDbi = 0.0,
                cableLossDb = config.receiver.cableLossDb,
                noiseFigureDb = nf,
                localInterferenceDbm = listOfNotNull(config.interferenceDbm),
                chipset = config.receiver.chipset,
                measuredSensitivityDbm = config.receiver.measuredSensitivityDbm,
            )
        val gain = p.link.medianRssiDbm - (tx.txPowerDbm - tx.cableLossDb - config.receiver.cableLossDb)
        val budget = LinkBudget(evaluator.modulation, config.modem.reception)
        val link = budget.evaluate(a, b, propagationLossDb = -gain, attempts = attempts)
        val note = "transmitter receive noise figure assumed equal to the receiver template's; no interference at TX"
        return BidirectionalPrediction(p, link.copy(warnings = link.warnings + note))
    }

    /** Terrain/surface profile, LOS line, Fresnel radius, interaction points, edges and per-path losses. */
    fun inspect(rx: LatLon, rxHeightAglM: Double = config.receiver.heightAglM): PathInspection? =
        predict(rx, rxHeightAglM)?.let { p ->
            val tx = config.transmitter
            PathInspection.of(p, tx.txPowerDbm - tx.cableLossDb - config.receiver.cableLossDb)
        }

    /** Physics only (for the coverage raster and the calibration bridge). */
    internal fun physics(rx: LatLon, rxHeightAglM: Double = config.receiver.heightAglM): PhysicsSummary? =
        tracer.trace(rx, rxHeightAglM)?.let(PhysicsSummary::of)

    private companion object {
        const val DEFAULT_NF_DB = 6.0
    }
}
