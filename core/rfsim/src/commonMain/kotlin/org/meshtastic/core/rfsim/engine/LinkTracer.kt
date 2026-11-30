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
import org.meshtastic.core.rfsim.antenna.Polarization
import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.Vec3
import org.meshtastic.core.rfsim.geo.Wgs84
import org.meshtastic.core.rfsim.model.Scene
import org.meshtastic.core.rfsim.multipath.AggregateResult
import org.meshtastic.core.rfsim.multipath.DiffuseConfig
import org.meshtastic.core.rfsim.multipath.DiffuseScattering
import org.meshtastic.core.rfsim.multipath.ImageSourceReflector
import org.meshtastic.core.rfsim.multipath.LinkEndpoint
import org.meshtastic.core.rfsim.multipath.MultipathAggregator
import org.meshtastic.core.rfsim.multipath.ReflectorConfig
import org.meshtastic.core.rfsim.multipath.TracedPath
import org.meshtastic.core.rfsim.prop.DirectPathConfig
import org.meshtastic.core.rfsim.prop.DirectPathModel
import org.meshtastic.core.rfsim.prop.DirectPathResult
import org.meshtastic.core.rfsim.prop.Endpoint
import org.meshtastic.core.rfsim.prop.LosClass
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.meshtastic.core.rfsim.multipath.Polarization as WavePolarization

/**
 * The transmitter as the scene sees it: ground under it, the AGL height actually used, the (possibly auto-aimed)
 * antenna profile and its pattern.
 */
class ResolvedTransmitter(
    val config: TransmitterConfig,
    val groundM: Double,
    val heightAglM: Double,
    val antenna: AntennaProfile,
    val pattern: AntennaPattern,
    val warnings: List<String>,
) {
    val antennaAmslM: Double
        get() = groundM + heightAglM

    companion object {
        /** Tolerance between a given AGL height and AGL derived from AMSL before a warning is raised, meters. */
        const val HEIGHT_MISMATCH_TOLERANCE_M = 2.0

        /** Null when the terrain has no elevation under the transmitter. */
        fun resolve(scene: Scene, tx: TransmitterConfig): ResolvedTransmitter? {
            val ground = scene.groundM(tx.position) ?: return null
            val warnings = ArrayList<String>()
            val amsl = tx.heightAmslM
            var agl = tx.heightAglM
            if (amsl != null) {
                val derived = amsl - ground
                if (derived < 0) {
                    warnings += "transmitter AMSL $amsl m is below the terrain ($ground m); AGL ${tx.heightAglM} m used"
                } else {
                    if (abs(derived - tx.heightAglM) > HEIGHT_MISMATCH_TOLERANCE_M) {
                        warnings +=
                            "AMSL $amsl m − terrain $ground m = $derived m AGL, not ${tx.heightAglM} m; AMSL used"
                    }
                    agl = derived
                }
            }
            val antenna =
                tx.aimAt?.let { tx.antenna.copy(azimuthDeg = Wgs84.inverse(tx.position, it).initialBearingDeg) }
                    ?: tx.antenna
            return ResolvedTransmitter(tx, ground, agl, antenna, AntennaPattern.of(antenna), warnings)
        }
    }
}

/** Everything traced for one link at 0 dBm conducted power (so every power is a gain-inclusive path gain, dB). */
class TracedLink(
    val direct: DirectPathResult,
    val specular: List<TracedPath>,
    val diffuse: List<TracedPath>,
    val aggregate: AggregateResult,
    /** True when reflection tracing was skipped by the severe-terrain-shadow budget rule. */
    val reflectionsPruned: Boolean,
)

/**
 * Runs the mode's physics for one TX→RX link: [DirectPathModel] (fast or full), the image-source reflector (order from
 * the config, capped by the mode), diffuse scattering in HIGH_ACCURACY, and the incoherent aggregation. Holds no
 * per-call state, so one instance is shared by all coverage workers.
 */
internal class LinkTracer(val scene: Scene, val config: SimulationConfig) {
    val tx: ResolvedTransmitter? = ResolvedTransmitter.resolve(scene, config.transmitter)
    val frequencyMHz: Double = config.modem.frequencyMHz
    private val mode = config.mode
    private val budget = config.budget
    private val visibility = TerrainVisibility(scene, config.kFactor)
    private val diffuseConfig = DiffuseConfig(kFactor = config.kFactor, maxExcessPathM = budget.maxExcessPathM)
    private val directModel =
        DirectPathModel(
            scene,
            DirectPathConfig(
                kFactor = config.kFactor,
                polarization = config.transmitter.antenna.polarization,
                fastMode = !mode.buildingsTraced,
                fastClutterEnvironment = config.environment,
                rxPlacement = config.receiver.placement,
                fastClutterFromBuildings = config.clutterFromBuildings,
                clutterRadiusM = config.clutterRadiusM,
            ),
        )
    private val reflector =
        if (config.effectiveReflectionOrder >= 1) {
            ImageSourceReflector(
                scene,
                visibility::clear,
                ReflectorConfig(
                    maxExcessPathM = budget.maxExcessPathM,
                    maxFacades = budget.maxReflectionFacades,
                    highAccuracy = config.effectiveReflectionOrder >= 2,
                    secondOrderFacades = budget.maxSecondOrderFacades,
                    scatteringS = if (mode.diffuseScattering) diffuseConfig.scatteringS.value ?: 0.0 else 0.0,
                    kFactor = config.kFactor,
                ),
            )
        } else {
            null
        }
    private val diffuse =
        if (mode.diffuseScattering) DiffuseScattering(scene, visibility::clear, diffuseConfig) else null
    private val fixedRxPattern =
        if (config.receiver.aimAtTransmitter) null else AntennaPattern.of(config.receiver.antenna)

    /** Null when the DEM has no data at either end. */
    @Suppress("ReturnCount")
    fun trace(rx: LatLon, rxHeightAglM: Double = config.receiver.heightAglM): TracedLink? {
        val t = tx ?: return null
        val rxPattern = fixedRxPattern ?: aimedRxPattern(t, rx)
        val direct =
            directModel.analyzeOrNull(
                Endpoint(t.config.position, t.heightAglM),
                Endpoint(rx, rxHeightAglM),
                frequencyMHz,
                t.pattern,
                rxPattern,
            ) ?: return null
        val terrain = direct.losses.terrainDiffraction.actual
        val pruned =
            reflector != null &&
                budget.pruneReflectionsInSevereTerrainShadow &&
                !terrain.lineOfSight &&
                terrain.v >= LosClass.SEVERE_V
        val a = RayPoint(scene.frame.toLocal(t.config.position).xy, direct.geometry.txAntennaM)
        val b = RayPoint(scene.frame.toLocal(rx).xy, direct.geometry.rxAntennaM)
        val txEnd = LinkEndpoint(a, t.pattern, polarizationVector(t.antenna))
        val rxEnd = LinkEndpoint(b, rxPattern, polarizationVector(config.receiver.antenna))
        val fHz = frequencyMHz * 1e6
        val specular = if (pruned) emptyList() else reflector?.trace(txEnd, rxEnd, fHz, 0.0).orEmpty()
        val scattered = diffuse?.trace(txEnd, rxEnd, fHz, 0.0).orEmpty()
        val aggregate = MultipathAggregator.incoherent(direct.paths, specular + scattered)
        return TracedLink(direct, specular, scattered, aggregate, pruned)
    }

    private fun aimedRxPattern(t: ResolvedTransmitter, rx: LatLon): AntennaPattern = AntennaPattern.of(
        config.receiver.antenna.copy(azimuthDeg = Wgs84.inverse(rx, t.config.position).initialBearingDeg),
    )

    /** E-field unit vector: horizontal antennas radiate E along their right axis, everything else is vertical. */
    private fun polarizationVector(p: AntennaProfile): Vec3 = if (p.polarization == Polarization.HORIZONTAL) {
        val a = p.azimuthDeg * PI / 180.0
        Vec3(cos(a), -sin(a), 0.0)
    } else {
        WavePolarization.VERTICAL
    }
}
