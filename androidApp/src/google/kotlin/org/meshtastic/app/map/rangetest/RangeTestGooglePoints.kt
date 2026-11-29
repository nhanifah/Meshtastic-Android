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

package org.meshtastic.app.map.rangetest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMapComposable
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.rememberUpdatedMarkerState
import org.meshtastic.core.ui.util.RangeTestMapPoint
import org.meshtastic.core.ui.util.RangeTestPointClass

private const val RELAYED_RING = 0xFF212121.toInt()
private const val LIGHT_RING = 0xFFFFFFFF.toInt()
private val CENTER_ANCHOR = Offset(0.5f, 0.5f)

/** Same symbols as the MapLibre renderer: radius, ring width (dp), ring colour (null = own colour), filled. */
private data class GooglePointStyle(val radiusDp: Float, val ringDp: Float, val ring: Int?, val filled: Boolean)

private fun styleOf(pointClass: RangeTestPointClass): GooglePointStyle = when (pointClass) {
    RangeTestPointClass.DIRECT -> GooglePointStyle(5f, 1f, LIGHT_RING, filled = true)
    RangeTestPointClass.RELAYED -> GooglePointStyle(4f, 3f, RELAYED_RING, filled = true)
    RangeTestPointClass.UNKNOWN_HOPS -> GooglePointStyle(4f, 3f, LIGHT_RING, filled = true)
    RangeTestPointClass.MISSED -> GooglePointStyle(5f, 2.5f, null, filled = false)
}

private fun zIndexOf(pointClass: RangeTestPointClass): Float = when (pointClass) {
    RangeTestPointClass.MISSED -> 1f
    RangeTestPointClass.UNKNOWN_HOPS -> 2f
    RangeTestPointClass.RELAYED -> 3f
    RangeTestPointClass.DIRECT -> 4f
}

/** Draws one symbol (filled dot with a ring, or a hollow ring) as a small bitmap, at the screen's density. */
private fun symbol(pointClass: RangeTestPointClass, argb: Int, density: Float): BitmapDescriptor {
    val style = styleOf(pointClass)
    val radius = style.radiusDp * density
    val ring = style.ringDp * density
    val size = kotlin.math.ceil((radius + ring) * 2).toInt() + 2
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val c = size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (style.filled) {
        paint.style = Paint.Style.FILL
        paint.color = argb
        canvas.drawCircle(c, c, radius, paint)
    }
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = ring
    paint.color = style.ring ?: argb
    canvas.drawCircle(c, c, radius + ring / 2f, paint)
    return BitmapDescriptorFactory.fromBitmap(bitmap)
}

/** The measurement points as flat markers; icons are built once per (class, colour) pair. */
@Composable
@GoogleMapComposable
internal fun RangeTestGooglePoints(points: List<RangeTestMapPoint>) {
    if (points.isEmpty()) return
    val density = LocalDensity.current.density
    val icons = remember(density) { HashMap<Pair<RangeTestPointClass, Int>, BitmapDescriptor>() }
    points.forEachIndexed { index, point ->
        key(index, point) {
            val icon = icons.getOrPut(point.pointClass to point.argb) { symbol(point.pointClass, point.argb, density) }
            Marker(
                state = rememberUpdatedMarkerState(position = LatLng(point.latitude, point.longitude)),
                icon = icon,
                anchor = CENTER_ANCHOR,
                flat = true,
                zIndex = zIndexOf(point.pointClass),
            )
        }
    }
}
