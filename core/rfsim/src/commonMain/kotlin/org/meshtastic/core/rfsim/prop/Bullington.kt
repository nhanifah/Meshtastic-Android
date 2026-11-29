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

import org.meshtastic.core.rfsim.geo.SceneRay
import kotlin.math.max

/**
 * Bullington result. [lossDb] = Lb (with the edge-count correction), [knifeEdgeDb] = Luc, [v] the Fresnel–Kirchhoff
 * parameter used (vmax for a LOS path, vb at the Bullington point otherwise). For a trans-horizon path the equivalent
 * single edge sits at [breakpointM] from the transmitter at height [breakpointHeightM] above the datum (Earth bulge
 * removed); [txEdgeIndex]/[rxEdgeIndex] are the profile points that set the two horizon slopes, [txSlope]/[rxSlope]
 * those slopes (m/m, in the curvature-compensated frame of P.452).
 */
data class BullingtonResult(
    val lossDb: Double,
    val knifeEdgeDb: Double,
    val v: Double,
    val lineOfSight: Boolean,
    val txEdgeIndex: Int,
    val rxEdgeIndex: Int,
    val breakpointM: Double,
    val breakpointHeightM: Double,
    val txSlope: Double,
    val rxSlope: Double,
)

/**
 * Bullington diffraction over a general profile, ITU-R P.526-15 §4.5.1 (identical to P.452-17 §4.2.1), evaluated in
 * meters. The profile is ([d], [h]) for points 0 until [n], d from the transmitter (d[0] = 0, d[n−1] = path length), h
 * the surface height above the datum (terrain + buildings). [hts]/[hrs] are antenna heights above the same datum. Earth
 * curvature enters through the bulge d1·d2/(2·k·R) ([SceneRay.bulgeM]). All intermediate points are used; the method
 * replaces the profile by ONE equivalent knife edge, so obstacles are never summed. The diffraction parameter of the
 * edge (vmax on a LOS path, vb otherwise) is the exact path-difference form of [FresnelParameter.exact], which equals
 * the recommendation's vertical-height form (P.526-15 eq. 26 / P.452-17 eqs. 14 and 18) on the low-elevation paths
 * those were written for and stays valid on the steep paths near a high transmitter.
 */
object Bullington {
    fun compute(
        d: DoubleArray,
        h: DoubleArray,
        n: Int,
        hts: Double,
        hrs: Double,
        wavelengthM: Double,
        kFactor: Double,
        zeroHeights: Boolean = false,
    ): BullingtonResult {
        val total = d[n - 1]
        var stim = Double.NEGATIVE_INFINITY
        var txEdge = -1
        for (i in 1 until n - 1) {
            val di = d[i]
            if (di <= 0.0 || di >= total) continue
            val s = (surface(h, i, zeroHeights) + SceneRay.bulgeM(di, total - di, kFactor) - hts) / di
            if (s > stim) {
                stim = s
                txEdge = i
            }
        }
        val str = (hrs - hts) / total
        return if (txEdge < 0 || stim < str) {
            lineOfSight(d, h, n, hts, hrs, wavelengthM, kFactor, zeroHeights)
        } else {
            transHorizon(d, h, n, hts, hrs, wavelengthM, kFactor, zeroHeights, stim, txEdge)
        }
    }

    private fun surface(h: DoubleArray, i: Int, zero: Boolean) = if (zero) 0.0 else h[i]

    /** LOS case: the highest diffraction parameter of any point, Luc = J(vmax). */
    private fun lineOfSight(
        d: DoubleArray,
        h: DoubleArray,
        n: Int,
        hts: Double,
        hrs: Double,
        lambda: Double,
        k: Double,
        zero: Boolean,
    ): BullingtonResult {
        val total = d[n - 1]
        var vmax = Double.NEGATIVE_INFINITY
        var at = -1
        for (i in 1 until n - 1) {
            val di = d[i]
            if (di <= 0.0 || di >= total) continue
            val edge = surface(h, i, zero) + SceneRay.bulgeM(di, total - di, k)
            val v = FresnelParameter.exact(di, total, edge, hts, hrs, lambda)
            if (v > vmax) {
                vmax = v
                at = i
            }
        }
        val luc = if (at < 0) 0.0 else P526.knifeEdgeDb(vmax)
        val bpM = if (at < 0) total / 2 else d[at]
        val bpH = if (at < 0) (hts + hrs) / 2 else surface(h, at, zero)
        return BullingtonResult(
            lossDb = P526.bullingtonCorrectionDb(luc, total / 1000.0),
            knifeEdgeDb = luc,
            v = if (at < 0) Double.NEGATIVE_INFINITY else vmax,
            lineOfSight = true,
            txEdgeIndex = at,
            rxEdgeIndex = at,
            breakpointM = bpM,
            breakpointHeightM = bpH,
            txSlope = (hrs - hts) / total,
            rxSlope = (hts - hrs) / total,
        )
    }

    /** Trans-horizon case: intersection of the two horizon rays, Luc = J(vb). */
    private fun transHorizon(
        d: DoubleArray,
        h: DoubleArray,
        n: Int,
        hts: Double,
        hrs: Double,
        lambda: Double,
        k: Double,
        zero: Boolean,
        stim: Double,
        txEdge: Int,
    ): BullingtonResult {
        val total = d[n - 1]
        var srim = Double.NEGATIVE_INFINITY
        var rxEdge = txEdge
        for (i in 1 until n - 1) {
            val di = d[i]
            if (di <= 0.0 || di >= total) continue
            val s = (surface(h, i, zero) + SceneRay.bulgeM(di, total - di, k) - hrs) / (total - di)
            if (s > srim) {
                srim = s
                rxEdge = i
            }
        }
        val dbp = ((hrs - hts + srim * total) / (stim + srim)).coerceIn(1e-3, total - 1e-3)
        val hbFlat = hts + stim * dbp
        val vb = FresnelParameter.exact(dbp, total, hbFlat, hts, hrs, lambda)
        val luc = P526.knifeEdgeDb(vb)
        return BullingtonResult(
            lossDb = P526.bullingtonCorrectionDb(luc, total / 1000.0),
            knifeEdgeDb = luc,
            v = vb,
            lineOfSight = false,
            txEdgeIndex = txEdge,
            rxEdgeIndex = rxEdge,
            breakpointM = dbp,
            breakpointHeightM = hbFlat - SceneRay.bulgeM(dbp, total - dbp, k),
            txSlope = stim,
            rxSlope = srim,
        )
    }
}

/** Delta-Bullington loss with its parts (P.526-15 §4.5 / P.452-17 §4.2.3). */
data class DeltaBullingtonResult(
    val lossDb: Double,
    val actual: BullingtonResult,
    val smoothBullingtonDb: Double,
    val sphericalEarthDb: Double,
    /** Terminal heights above the smooth-earth surface used for the spherical part, meters. */
    val effectiveTxHeightM: Double,
    val effectiveRxHeightM: Double,
)

/**
 * Delta-Bullington (ITU-R P.526-15 §4.5; identical in P.452-17 §4.2.3 and P.1812-6 §4.3.3): Ld = Lbulla + max(Ldsph −
 * Lbulls, 0), where Lbulla is Bullington over the actual profile, Lbulls Bullington over a zero-height profile with the
 * terminals at their heights above the least-squares smooth surface (P.452-17 §5.1.6.2–3), and Ldsph the
 * spherical-earth loss for those heights ([SphericalEarth]). This restores the smooth-earth diffraction that plain
 * Bullington underestimates on long paths.
 */
object DeltaBullington {
    /** Effective heights are floored here so the spherical-earth geometry stays defined (numerical guard, meters). */
    const val MIN_EFFECTIVE_HEIGHT_M = 1.0

    fun compute(
        d: DoubleArray,
        h: DoubleArray,
        n: Int,
        hts: Double,
        hrs: Double,
        frequencyMHz: Double,
        config: DiffractionConfig,
    ): DeltaBullingtonResult {
        val lambda = P525.wavelengthM(frequencyMHz)
        val actual = Bullington.compute(d, h, n, hts, hrs, lambda, config.kFactor)
        val (hstd, hsrd) = smoothSurfaceForDiffraction(d, h, n)
        val htsE = max(hts - hstd, MIN_EFFECTIVE_HEIGHT_M)
        val hrsE = max(hrs - hsrd, MIN_EFFECTIVE_HEIGHT_M)
        val smooth = Bullington.compute(d, h, n, htsE, hrsE, lambda, config.kFactor, zeroHeights = true)
        val sph =
            SphericalEarth.lossDb(
                d[n - 1],
                htsE,
                hrsE,
                frequencyMHz / 1000.0,
                config.kFactor,
                config.verticalPolarization,
                config.seaFraction,
            )
        val loss = actual.lossDb + max(sph - smooth.lossDb, 0.0)
        return DeltaBullingtonResult(loss, actual, smooth.lossDb, sph, htsE, hrsE)
    }

    /**
     * Smooth-surface heights at the two ends for the diffraction model: least-squares line (P.452-17 §5.1.6.2) lowered
     * by the highest obstruction above it, split by the horizon angles (§5.1.6.3), and never above the ground at either
     * end.
     */
    fun smoothSurfaceForDiffraction(d: DoubleArray, h: DoubleArray, n: Int): Pair<Double, Double> {
        val total = d[n - 1]
        var v1 = 0.0
        var v2 = 0.0
        for (i in 1 until n) {
            val dd = d[i] - d[i - 1]
            v1 += dd * (h[i] + h[i - 1])
            v2 += dd * (h[i] * (2 * d[i] + d[i - 1]) + h[i - 1] * (d[i] + 2 * d[i - 1]))
        }
        val hst = (2 * v1 * total - v2) / (total * total)
        val hsr = (v2 - v1 * total) / (total * total)
        var hobs = Double.NEGATIVE_INFINITY
        var aobt = Double.NEGATIVE_INFINITY
        var aobr = Double.NEGATIVE_INFINITY
        for (i in 1 until n - 1) {
            val di = d[i]
            if (di <= 0.0 || di >= total) continue
            val hi = h[i] - (hst * (total - di) + hsr * di) / total
            hobs = max(hobs, hi)
            aobt = max(aobt, hi / di)
            aobr = max(aobr, hi / (total - di))
        }
        var hstp = hst
        var hsrp = hsr
        if (hobs > 0.0) {
            val gt = aobt / (aobt + aobr)
            hstp = hst - hobs * gt
            hsrp = hsr - hobs * (1 - gt)
        }
        return minOf(hstp, h[0]) to minOf(hsrp, h[n - 1])
    }
}

/** Parameters shared by the diffraction models. */
data class DiffractionConfig(
    /** Effective Earth-radius factor; [Double.POSITIVE_INFINITY] = flat earth (no bulge, no spherical term). */
    val kFactor: Double = SceneRay.K_STANDARD,
    val verticalPolarization: Boolean = true,
    /** Fraction of the path over sea, 0–1 (P.452 ω). */
    val seaFraction: Double = 0.0,
)
