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
package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.SceneWarning
import org.meshtastic.core.rfsim.model.VerticalDatum
import kotlin.math.sqrt

/**
 * A geoid: undulation N = h_ellipsoid − H_orthometric, meters, for the geoid [datum] (EGM96, EGM2008). Supplied by the
 * feature layer (e.g. the EGM2008 2.5′ grid); this package ships no undulation values.
 */
interface GeoidModel {
    val datum: VerticalDatum
    val info: DatasetInfo

    /** σ of [undulationM] itself (model commission + interpolation error), meters. */
    val sigmaM: Double

    fun undulationM(p: LatLon): Double?
}

/** A geoid from an undulation raster, sampled bilinearly. */
class GriddedGeoid(private val grid: GriddedTerrain, override val datum: VerticalDatum, override val sigmaM: Double) :
    GeoidModel {
    override val info: DatasetInfo = grid.info

    override fun undulationM(p: LatLon): Double? = grid.elevationM(p)
}

/** A height with its datum and uncertainty; [warning] is set when the conversion could not be done. */
data class DatumHeight(val heightM: Double, val sigmaM: Double, val datum: VerticalDatum, val warning: SceneWarning?)

object VerticalDatums {
    /**
     * Used as σ when an ellipsoidal height cannot be converted: the global extreme of |N| (EGM96/EGM2008 undulations
     * range from about −106 m south of India to about +85 m over New Guinea). A bound, deliberately not a typical
     * value, because without a geoid we do not know where on that range the site is.
     */
    const val UNCONVERTED_SIGMA_M = 107.0

    /**
     * GPS (WGS84 ellipsoidal) height → orthometric height H = h − N on [geoid]. Without a geoid model, or outside its
     * coverage, the value is kept unchanged in [VerticalDatum.WGS84_ELLIPSOID], σ grows by [UNCONVERTED_SIGMA_M] in
     * quadrature and a warning is attached. No undulation value is ever invented.
     */
    fun ellipsoidalToOrthometric(p: LatLon, ellipsoidalM: Double, sigmaM: Double, geoid: GeoidModel?): DatumHeight {
        val n = geoid?.undulationM(p)
        return if (geoid != null && n != null) {
            DatumHeight(ellipsoidalM - n, sqrt(sigmaM * sigmaM + geoid.sigmaM * geoid.sigmaM), geoid.datum, null)
        } else {
            DatumHeight(
                ellipsoidalM,
                sqrt(sigmaM * sigmaM + UNCONVERTED_SIGMA_M * UNCONVERTED_SIGMA_M),
                VerticalDatum.WGS84_ELLIPSOID,
                SceneWarning(
                    GeoWarnings.HEIGHT_DATUM_UNCONVERTED,
                    "Ellipsoidal height kept unconverted: no geoid model covers this point",
                ),
            )
        }
    }
}
