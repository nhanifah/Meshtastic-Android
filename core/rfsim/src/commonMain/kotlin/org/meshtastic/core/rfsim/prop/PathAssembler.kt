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

package org.meshtastic.core.rfsim.prop

import org.meshtastic.core.rfsim.antenna.AntennaOrientation
import org.meshtastic.core.rfsim.geo.RayPoint
import org.meshtastic.core.rfsim.geo.Vec2
import org.meshtastic.core.rfsim.geo.normalizeDeg
import org.meshtastic.core.rfsim.model.PathType
import org.meshtastic.core.rfsim.model.PropagationPath
import org.meshtastic.core.rfsim.model.RadiationPattern
import org.meshtastic.core.rfsim.model.SPEED_OF_LIGHT
import org.meshtastic.core.rfsim.model.Vec3Dto
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.sqrt

/** Everything fixed for one TX→RX evaluation. */
internal data class PathContext(
    val frequencyMHz: Double,
    val geometry: PathGeometry,
    val a: RayPoint,
    val b: RayPoint,
    val txPattern: RadiationPattern,
    val rxPattern: RadiationPattern,
    val txPowerDbm: Double,
    /** Tilt of each terminal's local horizontal against the chord, D/(2kR), radians (0 for flat earth). */
    val curvatureRad: Double,
    /** Median P.2109 building-entry loss of indoor terminals, dB (0 when both are outdoors). */
    val buildingEntryDb: Double,
)

/**
 * Turns mechanism losses into [PropagationPath]s with departure/arrival angles and the pattern gains in those
 * directions. Arrival angles point from the receiver toward where the wave comes from (what the RX pattern is looked up
 * with). Free-space loss uses the direct 3D distance (diffraction losses of P.526 are excess over free space on the
 * direct path); [PropagationPath.distanceM] and the delay use the actual bent length.
 */
internal class PathAssembler(private val ctx: PathContext) {
    private val g = ctx.geometry
    private val fsplDb = P525.fsplDb(g.distance3dM, ctx.frequencyMHz)

    fun direct(type: PathType, diffractionDb: Double, penetrationDb: Double, vegetationDb: Double, confidence: Double) =
        make(
            Angles(g.bearingDeg, losElevation(true), g.reverseBearingDeg, losElevation(false)),
            type,
            g.distance3dM,
            Losses(diffractionDb, penetrationDb, vegetationDb),
            confidence,
            emptyList(),
        )

    /** A path that leaves along the TX horizon ray and arrives along the RX horizon ray (Bullington geometry). */
    fun overEdge(
        type: PathType,
        bull: BullingtonResult,
        diffractionDb: Double,
        vegDb: Double,
        confidence: Double,
    ): PropagationPath {
        if (bull.lineOfSight) return direct(type, diffractionDb, 0.0, vegDb, confidence)
        val total = g.geodesicDistanceM
        val dbp = bull.breakpointM
        val hb = g.txAntennaM + bull.txSlope * dbp
        val length = hyp(dbp, hb - g.txAntennaM) + hyp(total - dbp, hb - g.rxAntennaM)
        val xy = ctx.a.xy + (ctx.b.xy - ctx.a.xy) * (dbp / total)
        return make(
            Angles(g.bearingDeg, slopeElevation(bull.txSlope), g.reverseBearingDeg, slopeElevation(bull.rxSlope)),
            type,
            length,
            Losses(diffractionDb, 0.0, vegDb),
            confidence,
            listOf(Vec3Dto(xy.x, xy.y, bull.breakpointHeightM)),
        )
    }

    /** Lateral path around a vertical building edge; azimuths rotate by the plan angle between corner and ray. */
    fun corner(c: CornerPath, confidence: Double): PropagationPath {
        val ab = ctx.b.xy - ctx.a.xy
        val depAz = normalizeDeg(g.bearingDeg + planAz(c.corner - ctx.a.xy) - planAz(ab))
        val arrAz = normalizeDeg(g.reverseBearingDeg + planAz(c.corner - ctx.b.xy) - planAz(ab * -1.0))
        return make(
            Angles(depAz, losElevation(true), arrAz, losElevation(false)),
            PathType.DIFFRACTED,
            c.lengthM,
            Losses(c.lossDb, 0.0, 0.0),
            confidence,
            listOf(Vec3Dto(c.corner.x, c.corner.y, c.cornerHeightM)),
        )
    }

    /** A path whose loss is (partly) a statistical allowance rather than a traced interaction. */
    fun statistical(type: PathType, diffractionDb: Double, confidence: Double): PropagationPath =
        direct(type, diffractionDb, 0.0, 0.0, confidence).copy(statistical = true)

    private data class Angles(val depAz: Double, val depEl: Double, val arrAz: Double, val arrEl: Double)

    private data class Losses(val diffractionDb: Double, val penetrationDb: Double, val vegetationDb: Double)

    private fun make(
        an: Angles,
        type: PathType,
        lengthM: Double,
        l: Losses,
        confidence: Double,
        points: List<Vec3Dto>,
    ): PropagationPath {
        val gt = ctx.txPattern.gainDbi(AntennaOrientation.direction(an.depAz, an.depEl))
        val gr = ctx.rxPattern.gainDbi(AntennaOrientation.direction(an.arrAz, an.arrEl))
        val pen = l.penetrationDb + ctx.buildingEntryDb
        val rx = ctx.txPowerDbm + gt + gr - fsplDb - l.diffractionDb - pen - l.vegetationDb
        return PropagationPath(
            type = type,
            distanceM = lengthM,
            departureAzimuthDeg = an.depAz,
            departureElevationDeg = an.depEl,
            arrivalAzimuthDeg = an.arrAz,
            arrivalElevationDeg = an.arrEl,
            txGainDbi = gt,
            rxGainDbi = gr,
            freeSpaceLossDb = fsplDb,
            diffractionLossDb = l.diffractionDb,
            penetrationLossDb = pen,
            vegetationLossDb = l.vegetationDb,
            receivedPowerDbm = rx,
            propagationDelayNs = lengthM / SPEED_OF_LIGHT * 1e9,
            confidence = confidence,
            interactionPoints = points,
        )
    }

    /** Direct-ray elevation at TX ([fromTx]) or RX above the local horizontal, degrees. */
    private fun losElevation(fromTx: Boolean): Double {
        val dh = if (fromTx) g.rxAntennaM - g.txAntennaM else g.txAntennaM - g.rxAntennaM
        return deg(atan(dh / g.geodesicDistanceM) - ctx.curvatureRad)
    }

    /** Elevation of a ray with chord-relative slope [s] (m/m, P.452 curvature-compensated frame), degrees. */
    private fun slopeElevation(s: Double): Double = deg(atan(s) - ctx.curvatureRad)

    private fun planAz(v: Vec2): Double = deg(atan2(v.x, v.y))

    private fun hyp(x: Double, y: Double) = sqrt(x * x + y * y)

    private fun deg(rad: Double) = rad * 180.0 / PI
}
