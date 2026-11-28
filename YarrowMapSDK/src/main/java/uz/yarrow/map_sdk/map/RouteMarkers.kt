// The markers at the ends and the intermediate stops of a route, drawn by drawRoute / addRoute
// (and by turn-by-turn navigation). Port of the iOS SDK's Map/RouteMarkers.swift. Drawn in code at
// screen density (crisp at any size, any color) instead of stretched bitmaps:
//
//  - origin: a hollow ring (white rim, thick colored ring, white center), "the route starts here".
//    Hollow on purpose: the user-location dot next to it is a solid disc;
//  - stops: small colored discs with a white rim and the stop's number (1, 2, ...) in white;
//  - destination: a colored drop pin with a white rim, a checkered finish flag and a soft shadow,
//    its tip on the route's last point.

package uz.yarrow.map_sdk.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.support.colorFromHex
import kotlin.math.ceil

/**
 * How the ends and the intermediate stops of a route are marked. Set
 * `YarrowMapController.routeMarkerStyle`; it applies to routes drawn with `drawRoute` / `addRoute`.
 *
 * ```
 * controller.routeMarkerStyle = RouteMarkerStyle(color = "#0A84FF")                     // re-tint
 * controller.routeMarkerStyle = controller.routeMarkerStyle.copy(destinationImage = finish)  // own artwork
 * controller.routeMarkerStyle = controller.routeMarkerStyle.copy(showsDestination = false)   // host draws its own
 * ```
 */
data class RouteMarkerStyle(
    /** Fill color of the default markers (hex). */
    val color: String = "#FE6D00",
    /** Custom origin artwork, centered on the route's first point. `null` draws the default ring. */
    val originImage: Bitmap? = null,
    /**
     * Custom destination artwork; its bottom center (the tip) sits on the route's last point. `null`
     * draws the default flag pin.
     */
    val destinationImage: Bitmap? = null,
    /** Mark the route's first point. */
    val showsOrigin: Boolean = true,
    /** Mark the route's last point (e.g. `false` when the host already shows its own place pin). */
    val showsDestination: Boolean = true,
    /** Mark each intermediate stop of a multi-stop route with its number, 1, 2, ... in route order. */
    val showsStops: Boolean = true,
) {
    /** The origin image to render (custom or default). Anchor it at the center. */
    internal fun resolvedOrigin(density: Float): Bitmap =
        originImage ?: RouteMarkerImages.origin(colorFromHex(color), density)

    /** The destination image to render (custom or default). Anchor it at the bottom. */
    internal fun resolvedDestination(density: Float): Bitmap =
        destinationImage ?: RouteMarkerImages.destination(colorFromHex(color), density)

    /** The marker of stop [number] (1-based). Anchor it at the center. */
    internal fun resolvedStop(number: Int, density: Float, typeface: Typeface?): Bitmap =
        RouteMarkerImages.stop(number, colorFromHex(color), density, typeface)
}

/**
 * Where `drawRoute` puts the numbered stop markers of [route] on [leg]: the route's intermediate stops
 * snapped onto the leg (iOS `NavigationRoute.stopPoints(of:leg:)`).
 *
 * The 2.0 `Route` model carries no stops yet, so there are none to draw. Once the navigation engine
 * adds `Route.stops` and `NavigationRoute`, this returns `NavigationRoute.stopPoints(route, leg)`.
 */
internal fun routeStopPoints(route: Route, leg: Route.Leg): List<Coordinate> = emptyList()

/** The default route markers, drawn at the screen density. */
internal object RouteMarkerImages {

    /** Soft drop shadow shared by every marker: black at 28 %, 3 dp blur. */
    private const val SHADOW_COLOR = 0x47000000
    private const val SHADOW_BLUR = 3f

    /** The origin: a 24 dp hollow ring (white rim, 4 dp colored ring, white center). Anchor at the center. */
    fun origin(color: Int, density: Float): Bitmap {
        val diameter = 24f
        val margin = SHADOW_BLUR + 1
        val side = diameter + margin * 2
        return render(side, side, density) { canvas, d ->
            val outer = RectF(margin * d, margin * d, (margin + diameter) * d, (margin + diameter) * d)
            canvas.drawOval(outer, fill(Color.WHITE).withShadow(d, dy = 1f))
            canvas.drawOval(outer.inset(2.5f * d), fill(color))
            canvas.drawOval(outer.inset(6.5f * d), fill(Color.WHITE))
        }
    }

    /**
     * An intermediate stop: a 22 dp disc (white rim, colored fill) with the stop's number in heavy
     * white, one size smaller for two digits. Smaller than the pins at the ends, so the route's start
     * and finish stay the landmarks. Anchor at the center.
     */
    fun stop(number: Int, color: Int, density: Float, typeface: Typeface?): Bitmap {
        val diameter = 22f
        val margin = SHADOW_BLUR + 1
        val side = diameter + margin * 2
        return render(side, side, density) { canvas, d ->
            val outer = RectF(margin * d, margin * d, (margin + diameter) * d, (margin + diameter) * d)
            canvas.drawOval(outer, fill(Color.WHITE).withShadow(d, dy = 1f))
            canvas.drawOval(outer.inset(2f * d), fill(color))
            val text = number.toString()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = Color.WHITE
                textSize = (if (text.length > 1) 10.5f else 12.5f) * d
                textAlign = Paint.Align.CENTER
                this.typeface = typeface ?: Typeface.DEFAULT_BOLD
            }
            val baseline = outer.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(text, outer.centerX(), baseline, paint)
        }
    }

    /**
     * The destination: a 30 x 41 dp drop pin (round head, pointed tip) with a white rim and a white
     * checkered flag in the head. The tip is at the image's bottom center: anchor it at the bottom.
     */
    fun destination(color: Int, density: Float): Bitmap {
        val radius = 15f                 // head
        val tipDrop = radius * 1.75f     // head center to tip
        val rim = 2.5f
        val side = SHADOW_BLUR + rim     // room for the rim and the shadow left / right / top
        val width = radius * 2 + side * 2
        val height = radius + tipDrop + side + rim / 2
        return render(width, height, density) { canvas, d ->
            val cx = width / 2 * d
            val cy = (side + radius) * d
            val r = radius * d
            val tipY = cy + tipDrop * d
            // Teardrop: the head's upper half, closed by two curves that leave the circle vertically
            // (control points straight below its sides) and meet at the tip.
            val pin = Path().apply {
                moveTo(cx, tipY)
                quadTo(cx - r, cy + r * 0.95f, cx - r, cy)
                arcTo(RectF(cx - r, cy - r, cx + r, cy + r), 180f, 180f, false)
                quadTo(cx + r, cy + r * 0.95f, cx, tipY)
                close()
            }
            // The shadow is cast once by the whole pin, rim included.
            val silhouette = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL_AND_STROKE
                strokeWidth = rim * d
                strokeJoin = Paint.Join.ROUND
                this.color = Color.WHITE
            }.withShadow(d, dy = 1.5f)
            canvas.drawPath(pin, silhouette)
            canvas.drawPath(pin, fill(color))
            canvas.drawPath(pin, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = rim * d
                strokeJoin = Paint.Join.ROUND
                this.color = Color.WHITE
            })
            // The finish flag, white, centered in the head (optically nudged right: the pole is on
            // the glyph's left edge).
            drawCheckeredFlag(canvas, cx + 0.5f * d, cy, d)
        }
    }

    /** A 12 x 13 dp checkered flag on a pole, centered on ([centerX], [centerY]). */
    private fun drawCheckeredFlag(canvas: Canvas, centerX: Float, centerY: Float, d: Float) {
        val left = centerX - 6f * d
        val top = centerY - 6.5f * d
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val pole = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * d
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(left + 1.2f * d, top + 0.8f * d, left + 1.2f * d, top + 12.4f * d, pole)
        val flag = RectF(left + 2.4f * d, top + 0.8f * d, left + 11.6f * d, top + 8f * d)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1f * d
        }
        canvas.drawRect(flag, outline)
        val columns = 4
        val rows = 3
        val cellWidth = flag.width() / columns
        val cellHeight = flag.height() / rows
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                if ((row + column) % 2 != 0) continue
                val x = flag.left + column * cellWidth
                val y = flag.top + row * cellHeight
                canvas.drawRect(x, y, x + cellWidth, y + cellHeight, white)
            }
        }
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun Paint.withShadow(density: Float, dy: Float): Paint = apply {
        setShadowLayer(SHADOW_BLUR * density, 0f, dy * density, SHADOW_COLOR)
    }

    private fun RectF.inset(by: Float) = RectF(left + by, top + by, right - by, bottom - by)

    /**
     * A transparent bitmap of [widthDp] x [heightDp] at [density], drawn in pixels by [draw] (which
     * gets the density to scale its dp values). Its density is set so MapLibre shows it at its dp size.
     */
    private fun render(widthDp: Float, heightDp: Float, density: Float, draw: (Canvas, Float) -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(
            ceil(widthDp * density).toInt().coerceAtLeast(1),
            ceil(heightDp * density).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        bitmap.density = (density * 160).toInt()
        draw(Canvas(bitmap), density)
        return bitmap
    }
}
