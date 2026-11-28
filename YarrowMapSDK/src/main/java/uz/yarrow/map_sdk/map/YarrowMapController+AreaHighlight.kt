// An administrative area highlighted on the map, as the Yarrow web app shows a tapped mahalla or
// district: a light brand-orange fill, an orange outline, and the area's name in a dark pill with an
// orange border at its centre. One area at a time: `highlightArea` replaces the previous one. Port of
// the iOS SDK's Map/YarrowMapController+AreaHighlight.swift.
//
// The fill and the outline sit under the base map's labels and under everything the SDK draws
// (routes, shapes, markers), so street names, POIs and pins stay readable above the area; and they
// are never hit-tested: a tap inside the area still reaches the POI, building or label under the
// finger. Only the name pill is interactive (`onAreaHighlightTap`); it is drawn above the markers
// (and kept there when a marker or group is (re)drawn later), takes the tap before them, and hides
// the base-map labels it covers, the area's own name label included.
//
// An area from the backend (or the host) is drawn from its polygons; an area read from the base
// map's boundary tiles (`boundarySource == BASE_MAP`, YarrowMapController+BaseMapAreas.kt: the
// regions, which the backend has no border for) is drawn from the tile source itself, filtered to its
// id: whole and seamless at every zoom, with no geometry to fetch.
//
// It fades in (the pill springs out of the centroid) and fades out when cleared. Like every
// annotation it lives in a registry on the controller and is redrawn after every style load, so it
// survives a style or theme switch; `clearAll()` removes it at once.
@file:JvmName("YarrowMapControllerAreaHighlight")

package uz.yarrow.map_sdk.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import com.google.gson.JsonObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiPolygon
import uz.yarrow.map_sdk.map.annotations.popInMarker
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.support.colorFromHex
import uz.yarrow.map_sdk.support.swiftTrim
import kotlin.math.ceil
import kotlin.math.min
import org.maplibre.geojson.Polygon as GeoPolygon

private const val AREA_LOG_TAG = "YarrowSDK-Area"

// --- AreaHighlightStyle ---

/**
 * How `YarrowMapController.highlightArea` draws an area. The name pill's border follows [lineColor].
 */
data class AreaHighlightStyle(
    /** Fill colour (hex). */
    val fillColor: String = "#FE6D00",
    /** Fill opacity, 0..1: keep it light, the map shows through. */
    val fillOpacity: Double = 0.12,
    /** Outline colour (hex); also the name pill's border. */
    val lineColor: String = "#FE6D00",
    /** Outline width, in dp. */
    val lineWidth: Double = 2.5,
) {
    companion object {
        /** The Yarrow web app's look: a 12 % brand-orange fill under a 2.5 dp orange outline. */
        val STANDARD = AreaHighlightStyle()
    }
}

/** The highlighted area, kept for style reloads. */
internal data class AreaHighlightState(
    val area: AdminArea,
    /** The name in the pill (`displayName`, else the area's own); empty draws no pill. */
    val title: String,
    val style: AreaHighlightStyle,
)

// --- Public API ---

/**
 * Highlights an administrative area (fill, outline and its name in a pill at the centroid),
 * replacing the previous highlight. It doesn't move the camera; frame the area with [fitArea].
 * Survives style and theme switches.
 *
 * ```
 * controller.onAdminAreaLabelTap { label, _ ->
 *     scope.launch {
 *         val area = SearchManager().adminArea(id = label.id)
 *         controller.highlightArea(area, displayName = label.name)
 *         controller.fitArea(area, padding = sheetPadding)   // pixels, clear of the bottom sheet
 *     }
 * }
 * controller.onAreaHighlightTap { controller.clearAreaHighlight() }
 * ```
 *
 * @param displayName the name in the pill, e.g. the tapped label's `name`, which is in the UI
 *   language; `null` uses `area.name` (the backend's, Uzbek). An empty name draws no pill.
 * @param style fill and outline colours; the pill's border follows `style.lineColor`.
 */
fun YarrowMapController.highlightArea(
    area: AdminArea,
    displayName: String? = null,
    style: AreaHighlightStyle = AreaHighlightStyle.STANDARD,
) {
    val title = (displayName ?: area.name).swiftTrim()
    val highlight = AreaHighlightState(area, title, style)
    val state = adminAreas
    // The same highlight again: already drawn, redrawing would only flash it.
    if (highlight == state.highlight && isAreaHighlightDrawn) return
    state.highlight = highlight
    renderAreaHighlight(this.style, animated = true)
    Log.i(AREA_LOG_TAG, "highlighted ${area.level.rawValue} ${area.id} (${area.polygons.size} polygons)")
}

/**
 * Removes the area highlight (fill, outline and name pill). Does nothing when there is none.
 *
 * @param animated fade it out (~0.2 s) rather than drop it in one frame. A highlight drawn meanwhile
 *   is left alone.
 */
fun YarrowMapController.clearAreaHighlight(animated: Boolean = true) {
    val state = adminAreas
    if (state.highlight == null) return
    state.highlight = null
    if (animated && fadeOutAreaHighlight()) return
    removeAreaHighlightArtifacts(style)
}

/** The area [highlightArea] is showing, or `null`. */
val YarrowMapController.highlightedArea: AdminArea?
    get() = adminAreas.highlight?.area

/**
 * A tap on the highlighted area's name pill, e.g. to clear the highlight, as the web app does. Taps
 * elsewhere inside the area are not reported here: they reach the POI, building, label or bare-map
 * handlers as if the area weren't drawn. Without a handler the pill is decoration and taps on it
 * carry on to whatever lies beneath.
 */
fun YarrowMapController.onAreaHighlightTap(action: (AdminArea) -> Unit) {
    adminAreas.highlightTapHandler = action
}

/**
 * Moves the camera to fit the area's bounds, inset by [padding] (pixels: keep floating controls and
 * sheets out of it). Does nothing for an area without geometry.
 *
 * A base-map area (`boundarySource == BASE_MAP`) is framed as far as its tiles have loaded, waiting
 * for them first when none has, and the frame then widens each time the map settles until the whole
 * area is in it (a region tapped close in is bigger than the screen, and its far tiles load only as
 * the camera pulls out). That goes on while the area is the highlighted one (if it was when
 * `fitArea` was called) and nothing else moves the camera; [completion] is called once the frame is
 * final.
 */
fun YarrowMapController.fitArea(
    area: AdminArea,
    padding: MapPadding = MapPadding.STANDARD,
    animated: Boolean = true,
    completion: (() -> Unit)? = null,
) {
    if (area.boundarySource == AdminArea.BoundarySource.BASE_MAP) {
        fitBaseMapArea(area, padding, animated, completion)
        return
    }
    val bounds = area.bounds ?: return
    fitBounds(bounds, padding, animated, completion)
}

// --- Rendering ---

private object AreaHighlightId {
    const val SOURCE = "yarrow-area-src"
    const val FILL = "yarrow-area-fill"
    const val LINE = "yarrow-area-line"
    const val PILL_SOURCE = "yarrow-area-pill-src"
    const val PILL = "yarrow-area-pill"
    const val PILL_IMAGE = "yarrow-area-pill-img"

    /** Feature identifiers (iOS tells the SDK's features by their `yarrow-` ids). */
    const val SHAPE_FEATURE = "yarrow-area-shape"
    const val PILL_FEATURE = "yarrow-area-pill-point"

    /**
     * A property on the shape and the pill: tap dispatch never reads a feature with a `yarrow-`
     * property as a base-map building or POI.
     */
    const val KIND = "yarrow-area"

    val LAYERS = listOf(FILL, LINE, PILL)
}

/**
 * Draws the registered highlight (called by [highlightArea] and after every style load).
 *
 * @param animated the first appearance: the fill and outline fade in and the pill springs out of the
 *   centroid. Style-reload restores draw at once.
 */
internal fun YarrowMapController.renderAreaHighlight(style: Style?, animated: Boolean) {
    val s = style ?: return
    val highlight = adminAreas.highlight ?: return
    removeAreaHighlightArtifacts(s)
    val look = highlight.style

    // Fill and outline: under the base labels and every SDK layer, in that order: the last inserted
    // ends up just below the anchor, so the outline draws over the fill.
    val shape = areaShape(highlight.area, s)
    if (shape != null) {
        val fill = FillLayer(AreaHighlightId.FILL, shape.sourceId).withProperties(
            PropertyFactory.fillColor(colorFromHex(look.fillColor)),
            PropertyFactory.fillOpacity(if (animated) 0f else look.fillOpacity.toFloat()),
        )
        val line = LineLayer(AreaHighlightId.LINE, shape.sourceId).withProperties(
            PropertyFactory.lineColor(colorFromHex(look.lineColor)),
            PropertyFactory.lineWidth(look.lineWidth.toFloat()),
            PropertyFactory.lineOpacity(if (animated) 0f else 1f),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        )
        shape.filter?.let { filter ->
            fill.sourceLayer = shape.sourceId
            fill.setFilter(filter)
            line.sourceLayer = shape.sourceId
            line.setFilter(filter)
        }
        val anchor = areaHighlightAnchor(s)
        if (anchor != null) {
            s.addLayerBelow(fill, anchor)
            s.addLayerBelow(line, anchor)
        } else {
            s.addLayer(fill)
            s.addLayer(line)
        }
        if (animated) fadeInAreaHighlight()
    }

    // The name pill, on top of everything drawn so far (markers included).
    val center = highlight.area.labelCoordinate
    if (highlight.title.isNotEmpty() && center != null) {
        s.addImage(AreaHighlightId.PILL_IMAGE, AreaNamePill.image(highlight.title, colorFromHex(look.lineColor), markerScale))
        val point = Feature.fromGeometry(
            center.toPoint(), JsonObject().apply { addProperty(AreaHighlightId.KIND, "pill") }, AreaHighlightId.PILL_FEATURE,
        )
        s.addSource(GeoJsonSource(AreaHighlightId.PILL_SOURCE, point))
        s.addLayer(pillLayer(iconSize = if (animated) 0.01f else 1f, iconOpacity = 1f))
        if (animated) popInMarker(s, AreaHighlightId.PILL)
    }
}

/**
 * The name pill's layer. Always shown, and it takes its place: base labels under it (the area's
 * own name label among them) are hidden instead of drawing through it.
 */
private fun pillLayer(iconSize: Float, iconOpacity: Float): SymbolLayer =
    SymbolLayer(AreaHighlightId.PILL, AreaHighlightId.PILL_SOURCE).withProperties(
        PropertyFactory.iconImage(AreaHighlightId.PILL_IMAGE),
        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
        PropertyFactory.iconSize(iconSize),
        PropertyFactory.iconOpacity(iconOpacity),
    )

/** What the fill and outline draw from: a source, and the tile filter for a base-map area. */
private class AreaShape(val sourceId: String, val filter: Expression?)

/**
 * What the fill and outline draw: a base-map area straight from its boundary tiles, filtered to its
 * id (the style's own source, never removed with the highlight); any other area (or a base-map one
 * on a style without those tiles) from its polygons, in a source of its own. `null` when there is
 * nothing to draw.
 */
private fun areaShape(area: AdminArea, style: Style): AreaShape? {
    if (area.boundarySource == AdminArea.BoundarySource.BASE_MAP) {
        val sourceId = AdminAreaBoundaryTiles.source(area.level)
        if (sourceId != null && style.getSource(sourceId) is VectorSource) {
            return AreaShape(sourceId, AdminAreaBoundaryTiles.filter(area.id))
        }
    }
    val polygons = area.polygons.map { rings -> GeoPolygon.fromLngLats(rings.map { closedRing(it) }) }
    if (polygons.isEmpty()) return null
    val shape = Feature.fromGeometry(
        MultiPolygon.fromPolygons(polygons),
        JsonObject().apply { addProperty(AreaHighlightId.KIND, "shape") },
        AreaHighlightId.SHAPE_FEATURE,
    )
    style.addSource(GeoJsonSource(AreaHighlightId.SOURCE, shape))
    return AreaShape(AreaHighlightId.SOURCE, null)
}

internal fun removeAreaHighlightArtifacts(style: Style?) {
    val s = style ?: return
    for (id in AreaHighlightId.LAYERS) runCatching { s.removeLayer(id) }
    for (id in listOf(AreaHighlightId.SOURCE, AreaHighlightId.PILL_SOURCE)) runCatching { s.removeSource(id) }
    runCatching { s.removeImage(AreaHighlightId.PILL_IMAGE) }
}

/**
 * Puts the name pill back on top after `addMarker` / `addMarkerGroup` added layers over it (a group
 * re-adds its layers on every update: transit stops, moving buses): what the pill hides must not
 * draw through it, as it takes the tap before them. A no-op without a pill, or with the pill already
 * on top. The pill is rebuilt with its current size and opacity (a pop-in or a fade may be under
 * way: the pop-in steps look the layer up by id and carry on).
 */
internal fun YarrowMapController.keepAreaHighlightPillOnTop() {
    if (adminAreas.highlight == null) return
    val s = style ?: return
    val pill = s.getLayer(AreaHighlightId.PILL) as? SymbolLayer ?: return
    if (s.layers.lastOrNull()?.id == AreaHighlightId.PILL) return
    val size = runCatching { pill.iconSize.value }.getOrNull() ?: 1f
    val opacity = runCatching { pill.iconOpacity.value }.getOrNull() ?: 1f
    val transition = runCatching { pill.iconOpacityTransition }.getOrNull()
    s.removeLayer(pill)
    val fresh = pillLayer(size, opacity)
    transition?.let { fresh.iconOpacityTransition = it }
    s.addLayer(fresh)
}

/** Whether the current style holds the highlight's layers (it may not have loaded yet). */
internal val YarrowMapController.isAreaHighlightDrawn: Boolean
    get() {
        val s = style ?: return false
        return AreaHighlightId.LAYERS.any { s.getLayer(it) != null }
    }

/**
 * Whether a tapped feature is the highlight's fill / outline shape: part of every tap's features
 * inside the area, and never a tap target. (A base-map area's fill and outline return the boundary
 * tile's own feature, which no tap step takes either.)
 */
internal fun isAreaHighlightShape(feature: Feature): Boolean =
    feature.id() == AreaHighlightId.SHAPE_FEATURE || feature.stringProperty(AreaHighlightId.KIND) == "shape"

/** The highlighted area when the tap landed on its name pill. */
internal fun YarrowMapController.areaHighlightPillHit(point: PointF): AdminArea? {
    val area = adminAreas.highlight?.area ?: return null
    if (style?.getLayer(AreaHighlightId.PILL) == null) return null
    return if (map.queryRenderedFeatures(point, AreaHighlightId.PILL).isEmpty()) null else area
}

/**
 * The first tap step: the highlighted area's name pill, drawn over the markers, takes the tap before
 * them (a pin hidden under it can't open its card instead). The area's fill and outline are never
 * hit: taps inside the area carry on as if it weren't drawn.
 */
internal fun YarrowMapController.areaHighlightPillTap(point: PointF): Boolean {
    val handler = adminAreas.highlightTapHandler ?: return false
    val area = areaHighlightPillHit(point) ?: return false
    handler(area)
    return true
}

/**
 * The layer the fill and outline go under: the lowest of the base map's symbol layers (labels,
 * POIs, one-way arrows) and the SDK's own layers (the navigation route, shapes, markers). `null`:
 * neither is in the style, so they go on top.
 */
private fun areaHighlightAnchor(style: Style): String? =
    style.layers.firstOrNull { layer ->
        layer.id !in AreaHighlightId.LAYERS && (layer.id.startsWith("yarrow-") || layer is SymbolLayer)
    }?.id

/**
 * Fades the drawn highlight out, then removes it, unless another was drawn by then (it re-added the
 * layers under the same ids). `false` when nothing is drawn to fade.
 */
private fun YarrowMapController.fadeOutAreaHighlight(): Boolean {
    val s = style ?: return false
    val fill = s.getLayer(AreaHighlightId.FILL) as? FillLayer ?: return false
    val line = s.getLayer(AreaHighlightId.LINE) as? LineLayer ?: return false
    val durationMs = 200L
    val transition = TransitionOptions(durationMs, 0)
    fill.fillOpacityTransition = transition
    line.lineOpacityTransition = transition
    fill.setProperties(PropertyFactory.fillOpacity(0f))
    line.setProperties(PropertyFactory.lineOpacity(0f))
    (s.getLayer(AreaHighlightId.PILL) as? SymbolLayer)?.let { pill ->
        pill.iconOpacityTransition = transition
        pill.setProperties(PropertyFactory.iconOpacity(0f))
    }
    mainHandler.postDelayed({
        if (adminAreas.highlight == null) removeAreaHighlightArtifacts(style)
    }, durationMs + 50)
    return true
}

/**
 * Fades the just-added, transparent fill and outline in. The final opacity is set a moment after the
 * layers are added (a change in the frame that adds them has nothing to animate from) and taken from
 * the highlight current by then: one replaced meanwhile gets its own opacity (and its own fade, which
 * then has nothing left to do); one cleared is left alone.
 */
private fun YarrowMapController.fadeInAreaHighlight() {
    val s = style ?: return
    val fill = s.getLayer(AreaHighlightId.FILL) as? FillLayer ?: return
    val line = s.getLayer(AreaHighlightId.LINE) as? LineLayer ?: return
    val transition = TransitionOptions(350, 0)
    fill.fillOpacityTransition = transition
    line.lineOpacityTransition = transition
    mainHandler.postDelayed({
        val look = adminAreas.highlight?.style ?: return@postDelayed
        val current = style ?: return@postDelayed
        (current.getLayer(AreaHighlightId.FILL) as? FillLayer)?.setProperties(PropertyFactory.fillOpacity(look.fillOpacity.toFloat()))
        (current.getLayer(AreaHighlightId.LINE) as? LineLayer)?.setProperties(PropertyFactory.lineOpacity(1f))
    }, 50)
}

// --- Name pill ---

/**
 * The image of the highlighted area's name: white bold text in a near-black capsule with a 2 dp
 * coloured border and a soft shadow, drawn at screen scale. Fixed colours on purpose: it sits on the
 * map, light or dark, like the web app's label.
 */
internal object AreaNamePill {

    /** `#16171B` at 94 %. */
    private const val FILL = 0xF016171B.toInt()

    /** Black at 28 %. */
    private const val SHADOW_COLOR = 0x47000000

    private const val FONT_SIZE = 17f
    private const val HORIZONTAL_PADDING = 16f
    private const val VERTICAL_PADDING = 8f
    private const val BORDER = 2f

    /** Longer names are cut with "…". */
    private const val MAX_TEXT_WIDTH = 240f

    /** The text box's height: the iOS bold 17 pt system font's line height (20.3), rounded up. */
    private const val TEXT_HEIGHT = 21f
    private const val SHADOW_BLUR = 10f
    private const val SHADOW_OFFSET = 3f

    /**
     * Equal room on every side for the shadow, so the capsule's centre is the image's: the point the
     * layer anchors on the centroid.
     */
    private const val MARGIN = SHADOW_BLUR + SHADOW_OFFSET

    /** An image's size in dp, the [scale] it is drawn at, and the width its text gets. */
    internal data class Size(val width: Float, val height: Float, val scale: Float, val textWidth: Float)

    /**
     * The size of the image for [title], whose text [measure] gives the width of (in dp, at the
     * pill's 17 dp bold font). One line: a name wider than 240 dp is cut.
     */
    fun size(title: String, scale: Float, measure: (String) -> Float): Size {
        val textWidth = min(ceil(measure(title)), MAX_TEXT_WIDTH)
        return Size(
            width = textWidth + HORIZONTAL_PADDING * 2 + MARGIN * 2,
            height = TEXT_HEIGHT + VERTICAL_PADDING * 2 + MARGIN * 2,
            scale = scale,
            textWidth = textWidth,
        )
    }

    fun image(title: String, borderColor: Int, scale: Float): Bitmap {
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = FONT_SIZE * scale
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val size = size(title, scale) { text.measureText(it) / scale }
        val bitmap = Bitmap.createBitmap(
            ceil(size.width * scale).toInt().coerceAtLeast(1),
            ceil(size.height * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        bitmap.density = (scale * 160).toInt()
        val canvas = Canvas(bitmap)
        val d = scale
        val pillHeight = size.height - MARGIN * 2
        val capsule = RectF(MARGIN * d, MARGIN * d, (size.width - MARGIN) * d, (size.height - MARGIN) * d)

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FILL
            setShadowLayer(SHADOW_BLUR * d, 0f, SHADOW_OFFSET * d, SHADOW_COLOR)
        }
        canvas.drawRoundRect(capsule, pillHeight / 2 * d, pillHeight / 2 * d, fill)

        val inset = BORDER / 2 * d
        val outline = RectF(capsule.left + inset, capsule.top + inset, capsule.right - inset, capsule.bottom - inset)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = BORDER * d
            color = borderColor
        }
        canvas.drawRoundRect(outline, (pillHeight - BORDER) / 2 * d, (pillHeight - BORDER) / 2 * d, stroke)

        val line = TextUtils.ellipsize(title, text, size.textWidth * d, TextUtils.TruncateAt.END).toString()
        val boxCenter = capsule.top + (VERTICAL_PADDING + TEXT_HEIGHT / 2) * d
        canvas.drawText(line, capsule.centerX(), boxCenter - (text.ascent() + text.descent()) / 2, text)
        return bitmap
    }
}
