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

import org.meshtastic.core.rfsim.geo.LatLon
import org.meshtastic.core.rfsim.geodata.AssembledScene
import org.meshtastic.core.rfsim.geodata.BoundingBox
import org.meshtastic.core.rfsim.geodata.BuildingHeightEstimator
import org.meshtastic.core.rfsim.geodata.DatasetResult
import org.meshtastic.core.rfsim.geodata.DecodedTile
import org.meshtastic.core.rfsim.geodata.OverpassParser
import org.meshtastic.core.rfsim.geodata.OverpassResult
import org.meshtastic.core.rfsim.geodata.SceneAssembler
import org.meshtastic.core.rfsim.geodata.SceneInputs
import org.meshtastic.core.rfsim.geodata.TerrariumDecoder
import org.meshtastic.core.rfsim.geodata.TileTerrain
import org.meshtastic.core.rfsim.model.DatasetInfo
import org.meshtastic.core.rfsim.model.EnvironmentType
import org.meshtastic.core.rfsim.model.TerrainModel
import org.meshtastic.core.rfsim.model.TerrainSurfaceKind
import org.meshtastic.core.rfsim.model.VerticalDatum
import java.io.ByteArrayInputStream
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** The assembled scene plus what the report needs about its inputs. */
internal class EvalScene(
    val assembled: AssembledScene,
    val box: BoundingBox,
    val osmRetrievedAt: String?,
    val osmVersion: String?,
    val terrainTiles: Int,
    val terrainRetrievedAt: String?,
    val failures: List<String>,
    val buildMs: Long,
) {
    /** Physics assertions need both real datasets; otherwise the evaluation is PENDING (degraded inputs). */
    val complete: Boolean
        get() = failures.isEmpty()
}

/**
 * Builds the Jakarta scene from Overpass OSM and Mapterhorn z[ZOOM] Terrarium tiles. Mapterhorn's docs state the
 * encoding (Terrarium WebP, 512 px) but no vertical datum; its pipeline applies no geoid conversion and the only
 * catalogue source over Jakarta is Copernicus GLO-30, whose heights are EGM2008 orthometric, so the terrain is declared
 * [VerticalDatum.EGM2008]. GLO-30 is a radar surface model (it partly contains buildings and trees).
 */
internal object EvalSceneBuilder {
    /** The zoom the app's coverage uses by default (`MapterhornElevation.DEFAULT_ZOOM`), ~19 m pixels. */
    const val ZOOM = 12
    const val TILE_PX = 512

    fun build(box: BoundingBox, origin: LatLon, fetcher: GeoFetcher): EvalScene {
        val t0 = System.nanoTime()
        val failures = mutableListOf<String>()
        val osmFetch = fetcher.overpass(box)
        val osm: DatasetResult<OverpassResult> =
            when (osmFetch) {
                is Fetched.Ok -> {
                    val parsed =
                        OverpassParser(
                            BuildingHeightEstimator(EnvironmentType.DENSE_URBAN),
                            osmFetch.entry.retrievedAtMs,
                        )
                            .parse(osmFetch.bytes.decodeToString())
                    DatasetResult.Loaded(parsed, parsed.dataset)
                }

                else -> DatasetResult.Failed("openstreetmap", reason(osmFetch)).also { failures += "OSM: ${it.reason}" }
            }
        val (terrain, tiles, terrainAt) = terrain(box, fetcher, failures)
        val inputs =
            SceneInputs(
                origin = origin,
                terrainPrimary = terrain,
                osm = osm,
                parameters =
                mapOf("bbox" to box.overpassString(), "terrainZoom" to "$ZOOM", "environment" to "DENSE_URBAN"),
            )
        val assembled = SceneAssembler().assemble(inputs)
        val osmAt = (osmFetch as? Fetched.Ok)?.entry?.retrievedAtMs?.let { Instant.ofEpochMilli(it).toString() }
        val version = (osm as? DatasetResult.Loaded)?.value?.dataset?.version
        return EvalScene(
            assembled,
            box,
            osmAt,
            version,
            tiles,
            terrainAt,
            failures,
            (System.nanoTime() - t0) / NS_PER_MS,
        )
    }

    private fun terrain(
        box: BoundingBox,
        fetcher: GeoFetcher,
        failures: MutableList<String>,
    ): Triple<DatasetResult<TerrainModel>, Int, String?> {
        val (x0, y0) = tileOf(box.north, box.west)
        val (x1, y1) = tileOf(box.south, box.east)
        val tiles = HashMap<Pair<Int, Int>, DecodedTile?>()
        var latest = 0L
        for (x in x0..x1) {
            for (y in y0..y1) {
                when (val f = fetcher.mapterhornTile(ZOOM, x, y)) {
                    is Fetched.Ok -> {
                        tiles[x to y] = decode(f.bytes)
                        latest = maxOf(latest, f.entry.retrievedAtMs)
                    }

                    Fetched.Absent -> tiles[x to y] = null

                    is Fetched.Failed -> failures += "Mapterhorn $ZOOM/$x/$y: ${f.reason}"
                }
            }
        }
        if (failures.any { it.startsWith("Mapterhorn") } || tiles.values.all { it == null }) {
            return Triple(DatasetResult.Failed("mapterhorn", "tile fetch failed"), tiles.size, null)
        }
        val at = Instant.ofEpochMilli(latest).toString()
        // Mapterhorn serves Copernicus GLO-30 over Jakarta: a radar surface model (buildings and canopy included).
        val info =
            DatasetInfo(
                GeoFetcher.MAPTERHORN,
                "z$ZOOM retrieved $at",
                GeoFetcher.MAPTERHORN_LICENSE,
                PX_M_Z12,
                latest,
                surfaceKind = TerrainSurfaceKind.DSM,
            )
        val model = TileTerrain({ _, x, y -> tiles[x to y] }, ZOOM, VerticalDatum.EGM2008, info, TILE_PX)
        return Triple(DatasetResult.Loaded(model, info), tiles.size, at)
    }

    /** WebP → ARGB via javax.imageio (TwelveMonkeys WebP plugin) → Terrarium heights. */
    fun decode(webp: ByteArray): DecodedTile {
        val img = requireNotNull(ImageIO.read(ByteArrayInputStream(webp))) { "no ImageIO WebP reader on classpath" }
        val argb = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
        return TerrariumDecoder.decode(argb, img.width, img.height)
    }

    /** Web-Mercator XYZ tile index of a point at [ZOOM]. */
    fun tileOf(lat: Double, lon: Double): Pair<Int, Int> {
        val n = 1 shl ZOOM
        val phi = lat * PI / 180
        val x = floor((lon + 180) / 360 * n).toInt()
        val y = floor((1 - ln(tan(phi) + 1 / cos(phi)) / PI) / 2 * n).toInt()
        return x to y
    }

    private fun reason(f: Fetched) = (f as? Fetched.Failed)?.reason ?: "absent (HTTP 404)"

    private const val NS_PER_MS = 1_000_000L

    /** Web-Mercator pixel at z12 (Mapterhorn pipeline README table), metres. */
    private const val PX_M_Z12 = 19.1
}
