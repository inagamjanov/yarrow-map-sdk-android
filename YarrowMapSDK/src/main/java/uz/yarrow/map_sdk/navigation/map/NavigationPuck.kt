// The default navigation arrow (the "puck") drawn by the navigation map renderer. The destination
// pin is the route's RouteMarkerStyle (map/RouteMarkers.kt). Port of the iOS SDK's
// Navigation/Map/NavigationPuck.swift.
//
// The bundled arrow is the brand orange, the same colour as the route line it rides on, so on its
// own it disappears into the route. The default puck therefore gets a white outline (the
// silhouette dilated by stamping white copies around it) and a soft shadow to lift it off light
// base maps. The shadow is centred rather than offset: the puck rotates with the map, and an
// offset shadow would swing around it.

package uz.yarrow.map_sdk.navigation.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import uz.yarrow.map_sdk.R
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

internal object NavigationPuck {

    /** Width of the white outline around the default arrow, in dp. */
    const val OUTLINE_WIDTH = 2.5

    /** Blur radius of the shadow under the default arrow, in dp. */
    const val SHADOW_BLUR = 5.0

    /** The bundled arrow's aspect (469 x 521 px). */
    private const val ARROW_ASPECT = 469.0 / 521.0

    /**
     * The default navigation arrow, pointing up (north).
     *
     * @param sizeDp the arrow's longer side, in dp. The image is larger by the outline and shadow
     *   margins; its centre is the centre of the arrow's bounding box, the rotation pivot on the map.
     * @param density the screen density to render at, so the puck stays crisp. The bitmap's
     *   density is set to it, so MapLibre shows the image at its dp size.
     */
    fun defaultArrow(context: Context, sizeDp: Double, density: Float): Bitmap {
        val arrow = runCatching {
            BitmapFactory.decodeResource(context.resources, R.drawable.on_way, BitmapFactory.Options().apply { inScaled = false })
        }.getOrNull() ?: fallbackArrow(density)
        val longer = max(sizeDp, 8.0)
        val aspect = if (arrow.height > 0) arrow.width.toDouble() / arrow.height else ARROW_ASPECT
        val arrowWidth = if (aspect <= 1) longer * aspect else longer
        val arrowHeight = if (aspect <= 1) longer else longer / aspect

        val margin = ceil(OUTLINE_WIDTH + SHADOW_BLUR)
        val width = ((arrowWidth + margin * 2) * density).roundToInt().coerceAtLeast(1)
        val height = ((arrowHeight + margin * 2) * density).roundToInt().coerceAtLeast(1)
        val rect = RectF(
            (margin * density).toFloat(), (margin * density).toFloat(),
            ((margin + arrowWidth) * density).toFloat(), ((margin + arrowHeight) * density).toFloat(),
        )
        val filter = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        // The white silhouette: 16 copies on a circle of the outline width, and one centred.
        val silhouette = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(silhouette).apply {
            val white = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            }
            val outline = (OUTLINE_WIDTH * density).toFloat()
            for (step in 0 until 16) {
                val angle = step * PI / 8
                val stamp = RectF(rect).apply { offset((cos(angle) * outline).toFloat(), (sin(angle) * outline).toFloat()) }
                drawBitmap(arrow, null, stamp, white)
            }
            drawBitmap(arrow, null, rect, white)
        }

        // One shadow for the combined silhouette (not once per stamp, which would darken it):
        // its blurred alpha in black at 35 %, centred.
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(output).apply {
            val blur = Paint().apply {
                maskFilter = BlurMaskFilter((SHADOW_BLUR * density).toFloat(), BlurMaskFilter.Blur.NORMAL)
            }
            val offset = IntArray(2)
            val shadow = silhouette.extractAlpha(blur, offset)
            drawBitmap(shadow, offset[0].toFloat(), offset[1].toFloat(), Paint().apply { color = SHADOW_COLOR })
            shadow.recycle()
            drawBitmap(silhouette, 0f, 0f, null)
            drawBitmap(arrow, null, rect, filter)
        }
        silhouette.recycle()
        output.density = (density * 160).roundToInt()
        return output
    }

    /** Black at 35 %. */
    private const val SHADOW_COLOR = 0x59000000

    /**
     * A plain vector arrow in the brand colour, used only if the bundled image is missing (e.g. a
     * packaging mistake strips the resource) so the puck never silently disappears.
     */
    private fun fallbackArrow(density: Float): Bitmap {
        val width = (47 * density).roundToInt().coerceAtLeast(1)
        val height = (52 * density).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val path = Path().apply {
            moveTo(width / 2f, 0f)
            lineTo(width.toFloat(), height.toFloat())
            lineTo(width / 2f, height * 0.8f)
            lineTo(0f, height.toFloat())
            close()
        }
        Canvas(bitmap).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFE6D00.toInt() })
        return bitmap
    }
}
