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

/**
 * A decoded square elevation tile, row-major from the north-west corner; NaN marks no data. Pixel (x, y) covers the
 * cell [x, x+1) × [y, y+1) of the XYZ tile (pixel-is-area, as raster map tiles are).
 */
class DecodedTile(val width: Int, val height: Int, val elevationsM: FloatArray) {
    init {
        require(width > 0 && height > 0 && elevationsM.size.toLong() == width.toLong() * height) { "bad tile size" }
    }

    fun at(x: Int, y: Int): Float = elevationsM[y * width + x]
}

/** How a tile packs elevation into RGB. */
enum class TileEncoding {
    /** Mapzen/Tilezen Terrarium, used by Mapterhorn and AWS Terrain Tiles. */
    TERRARIUM,

    /** Mapbox Terrain-RGB v1. */
    MAPBOX_TERRAIN_RGB,

    ;

    fun elevationM(r: Int, g: Int, b: Int): Double = when (this) {
        TERRARIUM -> TerrariumDecoder.elevationM(r, g, b)
        MAPBOX_TERRAIN_RGB -> TerrariumDecoder.mapboxElevationM(r, g, b)
    }
}

/**
 * Decodes elevation tiles from ARGB pixels (`0xAARRGGBB`, as Android `Bitmap.getPixels` and Skia N32 return them once
 * read unpremultiplied). Image decoding (WebP/PNG) is platform work and stays in the feature layer.
 *
 * - Terrarium (Tilezen joerd "terrarium" format): h = R·256 + G + B/256 − 32768 m, resolution 1/256 m.
 * - Mapbox Terrain-RGB: h = −10000 + (R·256² + G·256 + B)·0.1 m (Mapbox "Access elevation data" docs).
 *
 * A pixel with alpha 0 is no data (NaN). The vertical datum is the source DEM's (Mapterhorn merges Copernicus GLO-30
 * and national DEMs, orthometric), and is declared by whoever wraps the tiles.
 */
object TerrariumDecoder {
    fun elevationM(r: Int, g: Int, b: Int): Double = r * 256.0 + g + b / 256.0 - 32768.0

    fun mapboxElevationM(r: Int, g: Int, b: Int): Double = -10000.0 + (r * 65536.0 + g * 256.0 + b) * 0.1

    fun decode(argb: IntArray, width: Int, height: Int, encoding: TileEncoding = TileEncoding.TERRARIUM): DecodedTile {
        require(argb.size.toLong() == width.toLong() * height) { "argb.size ${argb.size} != $width×$height" }
        val out =
            FloatArray(argb.size) { i ->
                val c = argb[i]
                if (c ushr 24 == 0) {
                    Float.NaN
                } else {
                    encoding.elevationM((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF).toFloat()
                }
            }
        return DecodedTile(width, height, out)
    }
}
