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
package org.meshtastic.core.rfsim.eval

import org.meshtastic.core.rfsim.antenna.AntennaProfile
import org.meshtastic.core.rfsim.antenna.AntennaType
import org.meshtastic.core.rfsim.antenna.PatternSource
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.calib.CalibrationTerm
import org.meshtastic.core.rfsim.engine.BodyLoss
import org.meshtastic.core.rfsim.engine.CalibrationBridge
import org.meshtastic.core.rfsim.engine.CalibrationPriors
import org.meshtastic.core.rfsim.engine.ModemConfig
import org.meshtastic.core.rfsim.engine.ReceiverTemplate
import org.meshtastic.core.rfsim.engine.SimulationConfig
import org.meshtastic.core.rfsim.engine.SimulationMode
import org.meshtastic.core.rfsim.engine.TransmitterConfig
import org.meshtastic.core.rfsim.engine.YagiPrior
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.lora.Chipset
import org.meshtastic.core.rfsim.lora.LoraPreset
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.prop.TerminalPlacement

/**
 * The evaluation's link setup. Values the user gave are marked USER; everything else is a stated assumption.
 *
 * * TX: KML target position (node DB), 22 dBm (USER), 7-element Yagi prior [YagiPrior] (11 ± 2.5 dBi, assumption) at a
 *   parameter azimuth, antenna at [TX_HEIGHT_AMSL_M] m above mean sea level (USER, GPS altitude; taken as orthometric,
 *   the DEM datum: EGM96 and EGM2008 differ by well under a meter here), on floor 19 (USER) of CityLofts Sudirman (OSM
 *   way/155097883: 28 levels, 116.5 m), so ~35 m of the tower rises above the antenna. The TX fix lies just north of
 *   the tower's north facade, the side the Yagi looks out of. `RFSIM_TX_VARIANT=floor19` swaps the GPS altitude for a
 *   floor-count height ([floor19AglM]); window or balcony loss is unknown and absorbed by the constant offset, as is
 *   the cable loss (unknown, 0 dB here).
 * * RX: Heltec V3 (SX1262, USER) whip at [RX_HEIGHT_AGL_M] (assumption: bag beside a seated rider's stomach), omni
 *   [RX_WHIP_GAIN_DBI] dBi (assumption, ±[RX_GAIN_SIGMA_DB] dB in the offset prior), body loss [BodyLoss.DEFAULT].
 * * LONG_FAST at 922.875 MHz (USER), DENSE_URBAN (USER description), first-order reflections in BALANCED.
 */
internal object EvalConfig {
    const val F_MHZ = 922.875
    const val TX_POWER_DBM = 22.0
    const val TX_HEIGHT_AMSL_M = 96.0
    const val TX_FLOOR = 19
    const val TOWER_LEVELS = 28
    const val TOWER_HEIGHT_M = 116.5
    const val ANTENNA_ABOVE_FLOOR_M = 1.5

    /** Ground under the TX in the evaluation scene (bare-earth estimate), used only for the AGL fallback. */
    const val TX_GROUND_M = 13.1

    /**
     * Floor-count height: floor 19 counted from a ground floor 1 (the Indonesian convention) is 18 levels up, times the
     * tower's mean level height (OSM height / levels, which includes the crown, so an upper bound), plus the antenna.
     */
    val floor19AglM: Double = (TX_FLOOR - 1) * TOWER_HEIGHT_M / TOWER_LEVELS + ANTENNA_ABOVE_FLOOR_M

    val variant: String = System.getenv("RFSIM_TX_VARIANT") ?: "amsl96"

    /** The TX antenna height above ground the variant implies (also the AGL fallback when AMSL is used). */
    val txHeightAglM: Double = if (variant == "floor19") floor19AglM else TX_HEIGHT_AMSL_M - TX_GROUND_M
    const val RX_HEIGHT_AGL_M = 1.0
    const val RX_WHIP_GAIN_DBI = 2.15
    const val RX_GAIN_SIGMA_DB = 3.0
    const val RADIUS_M = 15_000.0
    const val SEED = 20_261_130L

    fun config(tx: LatLon, azimuthDeg: Double, txHeightAglM: Double = this.txHeightAglM) = SimulationConfig(
        transmitter =
        TransmitterConfig(
            id = "citylofts-yagi",
            position = tx,
            heightAglM = txHeightAglM,
            heightAmslM = TX_HEIGHT_AMSL_M.takeIf { variant != "floor19" },
            antenna = YagiPrior.sevenElement(F_MHZ, azimuthDeg),
            txPowerDbm = TX_POWER_DBM,
            cableLossDb = 0.0,
            assumptions =
            listOf(
                "TX variant $variant: user gave 96 m AMSL (GPS) and floor 19; AGL $txHeightAglM m",
                "TX cable loss 0 dB (unknown)",
                "Yagi azimuth $azimuthDeg° (parameter)",
            ),
        ),
        receiver =
        ReceiverTemplate(
            heightAglM = RX_HEIGHT_AGL_M,
            antenna = whip(),
            cableLossDb = 0.0,
            chipset = Chipset.SX1262,
            bodyLoss = BodyLoss.DEFAULT,
            // User metadata: whip in a sling bag on a motorcycle rider — outdoors; a fix inside a footprint is
            // GPS error.
            placement = TerminalPlacement.OUTDOOR,
        ),
        modem = ModemConfig(frequencyMHz = F_MHZ, preset = LoraPreset.LONG_FAST),
        radiusM = RADIUS_M,
        mode = SimulationMode.BALANCED,
        reflectionOrder = 1,
        environment = EnvironmentType.DENSE_URBAN,
        seed = SEED,
    )

    fun whip() = AntennaProfile(
        id = "heltec-v3-whip",
        name = "Heltec V3 stock whip (gain unmeasured; λ/2-dipole-like assumption)",
        type = AntennaType.OMNI,
        frequencyMHz = F_MHZ,
        gainDbi = RX_WHIP_GAIN_DBI,
        polarization = Polarization.VERTICAL,
        patternSource = PatternSource.DEFAULT_ASSUMPTION,
    )

    /** Hardware offset widened by body loss, the Yagi gain prior and the whip gain prior. */
    fun terms(): List<CalibrationTerm> =
        CalibrationPriors.terms(BodyLoss.DEFAULT, YagiPrior.GAIN_SIGMA_DB, RX_GAIN_SIGMA_DB)

    fun bridge(scene: Scene, config: SimulationConfig) = CalibrationBridge(scene, config, terms())
}
