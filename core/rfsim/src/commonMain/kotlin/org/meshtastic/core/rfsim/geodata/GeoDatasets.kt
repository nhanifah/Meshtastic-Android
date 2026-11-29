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

package org.meshtastic.core.rfsim.geodata

import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.TerrainSurfaceKind

/**
 * Names and licences of the datasets this package reads. The version is filled in by whoever fetched the data (the
 * Overpass `timestamp_osm_base`, a release tag, a tile archive date), never guessed here.
 */
object GeoDatasets {
    const val OSM = "openstreetmap"
    const val OSM_LICENSE = "ODbL-1.0 (© OpenStreetMap contributors, https://www.openstreetmap.org/copyright)"

    const val MS_FOOTPRINTS = "microsoft-global-ml-building-footprints"
    const val MS_LICENSE = "ODbL-1.0 (Microsoft, https://github.com/microsoft/GlobalMLBuildingFootprints)"

    const val COPERNICUS_GLO30 = "copernicus-dem-glo30"
    const val COPERNICUS_LICENSE =
        "Copernicus DEM licence: © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018, provided under " +
            "COPERNICUS by the European Union and ESA"

    const val SRTM_GL1 = "srtm-gl1"
    const val SRTM_LICENSE = "Public domain (NASA / USGS SRTM)"

    const val GHSL_BUILT_H = "ghs-built-h"
    const val GHSL_LICENSE = "CC-BY-4.0 (European Commission, Joint Research Centre GHSL)"

    fun osm(version: String, retrievedAtMs: Long? = null) = DatasetInfo(OSM, version, OSM_LICENSE, null, retrievedAtMs)

    fun msFootprints(version: String, retrievedAtMs: Long? = null) =
        DatasetInfo(MS_FOOTPRINTS, version, MS_LICENSE, null, retrievedAtMs)

    /**
     * Copernicus GLO-30: 1 arc-second (~30 m) posting, heights orthometric on EGM2008. An X-band radar DSM (Copernicus
     * DEM Product Handbook: "Digital Surface Model ... including buildings, infrastructure and vegetation").
     */
    fun copernicusGlo30(version: String, retrievedAtMs: Long? = null) = DatasetInfo(
        COPERNICUS_GLO30,
        version,
        COPERNICUS_LICENSE,
        30.0,
        retrievedAtMs,
        surfaceKind = TerrainSurfaceKind.DSM,
    )

    /** SRTM GL1: 1 arc-second (~30 m) posting, heights orthometric on EGM96. A C-band radar DSM. */
    fun srtmGl1(version: String, retrievedAtMs: Long? = null) =
        DatasetInfo(SRTM_GL1, version, SRTM_LICENSE, 30.0, retrievedAtMs, surfaceKind = TerrainSurfaceKind.DSM)
}

/** The `name@version` tag stored in [org.meshtastic.core.rfsim.model.Building.dataset]. */
val DatasetInfo.tag: String
    get() = "$name@$version"
