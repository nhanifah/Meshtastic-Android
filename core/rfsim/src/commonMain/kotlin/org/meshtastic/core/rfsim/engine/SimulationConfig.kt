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

import kotlinx.serialization.Serializable
import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.SceneRay
import org.meshtastic.core.rfsim.lora.Chipset
import org.meshtastic.core.rfsim.lora.LoraModulation
import org.meshtastic.core.rfsim.lora.LoraPhy
import org.meshtastic.core.rfsim.lora.LoraPreset
import org.meshtastic.core.rfsim.lora.LoraPresets
import org.meshtastic.core.rfsim.lora.ReceptionModel
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.Sourced
import org.meshtastic.core.rfsim.model.UrbanMorphology
import org.meshtastic.core.rfsim.prop.TerminalPlacement

/**
 * The transmitter. [heightAglM] is the antenna height above the terrain under it; when [heightAmslM] (orthometric, the
 * DEM datum) is given it wins and the AGL height is derived from the terrain, with a warning when the two disagree.
 * [aimAt] turns the antenna's boresight azimuth toward that point (the profile's tilt is kept). [assumptions] names the
 * parameters the user did not measure; they are reported in every prediction's provenance.
 */
@Serializable
data class TransmitterConfig(
    val id: String = "tx",
    val position: LatLon,
    val heightAglM: Double,
    val heightAmslM: Double? = null,
    val antenna: AntennaProfile,
    val txPowerDbm: Double,
    val cableLossDb: Double,
    val aimAt: LatLon? = null,
    val assumptions: List<String> = emptyList(),
)

/**
 * Every receiver point of a simulation uses this template. [txPowerDbm] is the receiver's own transmit power, needed
 * only for the reverse direction of a bidirectional link (null = not known, no reverse link is computed).
 * [aimAtTransmitter] turns a directional receiver antenna toward the transmitter at each point. [bodyLoss] is the loss
 * of a body-worn receiver (mean and σ, dB, positive = loss; null = not body-worn or not modelled). It is always a prior
 * ([BodyLoss.DEFAULT] is an assumption), subtracted from the RSSI with its σ added to the uncertainty, and refined by
 * calibration through the constant offset term. [placement] OUTDOOR declares the receiver outside any building (a
 * rider, a vehicle): a fix inside a footprint is then treated as a position error, not as an indoor receiver.
 */
@Serializable
data class ReceiverTemplate(
    val heightAglM: Double,
    val antenna: AntennaProfile,
    val cableLossDb: Double,
    val noiseFigureDb: Sourced<Double> = LoraPhy.DEFAULT_NOISE_FIGURE_DB,
    val chipset: Chipset = Chipset.UNKNOWN,
    val measuredSensitivityDbm: Double? = null,
    val txPowerDbm: Double? = null,
    val aimAtTransmitter: Boolean = false,
    val bodyLoss: BodyLossPrior? = null,
    val placement: TerminalPlacement = TerminalPlacement.AUTO,
)

/**
 * The LoRa modem. Explicit [spreadingFactor] + [bandwidthHz] + [codingRateDenominator] (all three) override [preset].
 * [reception] maps SINR to packet delivery; its defaults are the lora package's documented assumptions.
 */
@Serializable
data class ModemConfig(
    val frequencyMHz: Double,
    val preset: LoraPreset? = LoraPreset.LONG_FAST,
    val spreadingFactor: Int? = null,
    val bandwidthHz: Double? = null,
    val codingRateDenominator: Int? = null,
    val wideLora: Boolean = false,
    val reception: ReceptionModel = ReceptionModel(),
) {
    fun modulation(): LoraModulation {
        val sf = spreadingFactor
        val bw = bandwidthHz
        val cr = codingRateDenominator
        return if (sf != null && bw != null && cr != null) {
            LoraModulation(sf, bw, cr)
        } else {
            LoraPresets.modulation(requireNotNull(preset) { "modem needs a preset or explicit SF/BW/CR" }, wideLora)
        }
    }

    /** Human-readable label for provenance. */
    val label: String
        get() =
            if (spreadingFactor != null && bandwidthHz != null) {
                "SF$spreadingFactor/${bandwidthHz / 1_000} kHz/4:$codingRateDenominator"
            } else {
                preset?.name ?: "unset"
            }
}

/**
 * Work limits of a coverage run. [maxCells] caps the number of evaluated sample points (refinement stops when it is
 * reached and the raster says so); [maxReflectionFacades] caps the facades the image-source tracer considers per link
 * (nearest first inside the [maxExcessPathM] ellipse); [chunkSize] is the number of points per parallel work item.
 * [pruneReflectionsInSevereTerrainShadow] skips reflection tracing where the terrain alone puts the receiver in severe
 * NLOS (Bullington v ≥ 3): a heuristic that can drop a valid reflection off a tall building on the far side of a hill,
 * so it is counted in the run statistics.
 */
@Serializable
data class ResourceBudget(
    val maxCells: Int = 250_000,
    val maxReflectionFacades: Int = 200,
    val maxExcessPathM: Double = 500.0,
    val maxSecondOrderFacades: Int = 8,
    val chunkSize: Int = 128,
    val pruneReflectionsInSevereTerrainShadow: Boolean = true,
)

/**
 * A complete, serializable simulation setup. [interferenceDbm] is the total in-band interference power at the receiver
 * (dBm; it is added to the noise in mW), null = not modelled. [shadowingSigmaDb] overrides the environment default
 * (always flagged as an assumption) when a measured value exists. [refinementLevels] is the number of coarse-to-fine
 * halvings (0 = uniform grid at the final cell size). [monteCarloSamples] is used by HIGH_ACCURACY only.
 */
@Serializable
data class SimulationConfig(
    val transmitter: TransmitterConfig,
    val receiver: ReceiverTemplate,
    val modem: ModemConfig,
    val radiusM: Double,
    val mode: SimulationMode = SimulationMode.BALANCED,
    val cellSizeM: Double? = null,
    val kFactor: Double = SceneRay.K_STANDARD,
    val reflectionOrder: Int = 1,
    val environment: EnvironmentType = EnvironmentType.UNKNOWN,
    val seed: Long = 1L,
    val interferenceDbm: Double? = null,
    val shadowingSigmaDb: Sourced<Double>? = null,
    val refinementLevels: Int = 2,
    val budget: ResourceBudget = ResourceBudget(),
    val monteCarloSamples: Int = 2_000,
    /**
     * FAST only: the P.2108 terminal clutter height and street width at each end come from the scene's buildings (their
     * height and plan-area statistics within [clutterRadiusM]), not from the [environment]'s table values. The
     * buildings are never traced. No effect without buildings in the scene.
     */
    val clutterFromBuildings: Boolean = false,
    val clutterRadiusM: Double = UrbanMorphology.DEFAULT_RADIUS_M,
) {
    init {
        require(radiusM > 0) { "radius must be > 0" }
        require(reflectionOrder in 0..2) { "reflection order 0..2" }
        require(refinementLevels in 0..MAX_REFINEMENT_LEVELS) { "refinement levels 0..$MAX_REFINEMENT_LEVELS" }
        require(cellSizeM == null || cellSizeM > 0) { "cell size must be > 0" }
    }

    /** Final (finest) cell size, meters. */
    val effectiveCellSizeM: Double
        get() = cellSizeM ?: mode.defaultCellM

    /** The reflection order actually traced: the requested one, capped by the mode. */
    val effectiveReflectionOrder: Int
        get() = minOf(reflectionOrder, mode.maxReflectionOrder)

    /** Warnings about the configuration itself (cell size outside the mode's range, capped reflection order). */
    fun configWarnings(): List<String> = buildList {
        val c = effectiveCellSizeM
        if (c < mode.minCellM || c > mode.maxCellM) {
            add("cell size $c m is outside the ${mode.name} range ${mode.minCellM}–${mode.maxCellM} m")
        }
        if (reflectionOrder > mode.maxReflectionOrder) {
            add("reflection order $reflectionOrder capped to ${mode.maxReflectionOrder} by ${mode.name}")
        }
    }

    companion object {
        const val MAX_REFINEMENT_LEVELS = 6
    }
}
