// The icons of the drop-in navigation UI. The iOS components use SF Symbols; Android draws the
// closest Material icons (24-unit outlines), sized the way an SF Symbol of a given point size is.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

/** A navigation UI icon: its SF Symbol on iOS, the Material outline drawn here. */
internal enum class NavigationSymbol(val sfSymbol: String, val pathData: String) {
    /** `exclamationmark.triangle.fill`: off route, a reroute that failed. */
    WARNING(
        "exclamationmark.triangle.fill",
        "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z",
    ),

    /** `wifi.slash`: a reroute that failed offline. */
    WIFI_OFF(
        "wifi.slash",
        "M23.64 7c-.45-.34-4.93-4-11.64-4-1.5 0-2.89.19-4.15.48L18.18 13.8 23.64 7zm-6.6 8.22L3.27 1.44 2 2.72l2.05 " +
            "2.06C1.91 5.76.59 6.82.36 7l11.63 14.49.01.01.01-.01 3.9-4.86 3.32 3.32 1.27-1.27-3.46-3.46z",
    ),

    /** `scope`: precise location is off. */
    SCOPE(
        "scope",
        "M20.94 11c-.46-4.17-3.77-7.48-7.94-7.94V1h-2v2.06C6.83 3.52 3.52 6.83 3.06 11H1v2h2.06c.46 4.17 3.77 7.48 " +
            "7.94 7.94V23h2v-2.06c4.17-.46 7.48-3.77 7.94-7.94H23v-2h-2.06zM12 19c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 " +
            "3.13 7 7-3.13 7-7 7z",
    ),

    /** `location.slash.fill`: no location access. */
    LOCATION_SLASH(
        "location.slash.fill",
        "M12 6.34L21 3l-3.34 9L12 6.34zM22.61 19.78L4.22 1.39 2.81 2.81l5.07 5.07L3 9.69v1.41l7.07 2.83L12.9 " +
            "21h1.41l1.81-4.88 5.07 5.07 1.42-1.41z",
    ),

    /** `flag.checkered`: the arrival. */
    FLAG_CHECKERED(
        "flag.checkered",
        "M11 6H9V4h2v2zm4-2h-2v2h2V4zM9 14h2v-2H9v2zm10-4V8h-2v2h2zm0 4v-2h-2v2h2zm-6 0h2v-2h-2v2zm6-10h-2v2h2V4zm-6 " +
            "4V6h-2v2h2zM7 10V8h2V6H7V4H5v16h2v-8h2v-2H7zm8 2h2v-2h-2v2zm-4-2v2h2v-2h-2zM9 8v2h2V8H9zm4 2h2V8h-2v2zm2-4v2h2V6h-2z",
    ),

    /** `mappin.and.ellipse`: an intermediate stop. */
    MAP_PIN(
        "mappin.and.ellipse",
        "M18 8c0-3.31-2.69-6-6-6S6 4.69 6 8c0 4.5 6 11 6 11s6-6.5 6-11zm-8 0c0-1.1.9-2 2-2s2 .9 2 2-.89 2-2 2c-1.1 " +
            "0-2-.9-2-2zM5 20v2h14v-2H5z",
    ),

    /** `speaker.wave.2.fill`: voice guidance on. */
    SPEAKER(
        "speaker.wave.2.fill",
        "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 " +
            "5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z",
    ),

    /** `speaker.slash.fill`: voice guidance muted. */
    SPEAKER_SLASH(
        "speaker.slash.fill",
        "M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 " +
            "1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 " +
            "9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 " +
            "19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z",
    ),

    /** `point.topleft.down.curvedto.point.bottomright.up`: the route overview. */
    ROUTE(
        "point.topleft.down.curvedto.point.bottomright.up",
        "M19 15.18V7c0-2.21-1.79-4-4-4s-4 1.79-4 4v10c0 1.1-.9 2-2 2s-2-.9-2-2V8.82C8.16 8.4 9 7.3 9 6c0-1.66-1.34-3-3-3S3 " +
            "4.34 3 6c0 1.3.84 2.4 2 2.82V17c0 2.21 1.79 4 4 4s4-1.79 4-4V7c0-1.1.9-2 2-2s2 .9 2 2v8.18c-1.16.41-2 1.51-2 " +
            "2.82 0 1.66 1.34 3 3 3s3-1.34 3-3c0-1.3-.84-2.4-2-2.82zM6 7c-.55 0-1-.45-1-1s.45-1 1-1 1 .45 1 1-.45 1-1 " +
            "1zm12 12c-.55 0-1-.45-1-1s.45-1 1-1 1 .45 1 1-.45 1-1 1z",
    ),

    /** `location.north.fill`: Recenter. */
    LOCATION_NORTH(
        "location.north.fill",
        "M12 2L4.5 20.29l.71.71L12 18l6.79 3 .71-.71z",
    ),

    /** `xmark`: close. */
    XMARK(
        "xmark",
        "M19 6.41L17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z",
    ),
}

/**
 * [symbol] the size an SF Symbol of point size [pointSize] is: the 24-unit outline at 1.4 x the
 * point size, centred in a 1.2 x box (unclipped). Decorative: the caller labels the control.
 */
@Composable
internal fun NavigationSymbolIcon(symbol: NavigationSymbol, pointSize: Dp, tint: Color, modifier: Modifier = Modifier) {
    val path = remember(symbol) { PathParser().parsePathString(symbol.pathData).toPath() }
    Box(modifier.size(pointSize * 1.2f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(pointSize * 1.2f)) {
            val em = pointSize.toPx() * 1.4f
            val scale = em / 24f
            translate(left = (size.width - em) / 2, top = (size.height - em) / 2) {
                withTransform({ scale(scale, scale, pivot = Offset.Zero) }) {
                    drawPath(path, tint)
                }
            }
        }
    }
}
