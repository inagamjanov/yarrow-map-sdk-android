// Taps on the base map's administrative-area names (mahallas, districts and cities of district rank,
// regions, the country) for `onAdminAreaLabelTap`, the way the Yarrow web app opens an area's border
// when its name is clicked. Port of the iOS SDK's Map/YarrowMapController+AdminAreaLabels.swift.
//
// The Yarrow style draws each level from its own label layer (`mahallah_label_tile_layer`,
// `districts_label_tile_layer`, `regions_label_tile_layer`, `countries_label_tile_layer`), so a tap is
// hit-tested layer by layer: the layer answers which level was tapped, which the label's attributes
// alone don't say. Only the layers the current style has are queried. The satellite and hybrid
// styles load the label sources but draw no names, so the SDK adds the names there itself
// (`ImageryAreaNames`: the standard style's layers, white on a dark halo over the photo); they are
// hit-tested like the style's own, so a name can be tapped on every style.
//
// A name is hit through its collision box, which the style's `text-padding` already widens (by 20 dp
// for the mahalla and district names in the Yarrow style). A tap that lands just off a name still
// reaches it within `AdminAreaLabelLayer.TAP_TOLERANCE_DP` more (what the region names, with no
// padding, need), only when no POI, pin, shape or building lies under the finger: in the city a
// building there is the building's tap. The nearest label then wins.
//
// The label's attributes (a numeric `id` and a `name`) would also pass for a POI, which used to open
// a place card for a mahalla id; tap dispatch keeps every label hit here, and anything shaped like
// one (`AdminAreaLabel.looksLikeLabel`), out of the POI step, handler or not.
//
// The controller calls `installAdminAreas()` once, from its init: it plugs this file, the area
// highlight (YarrowMapController+AreaHighlight.kt) and the base-map areas
// (YarrowMapController+BaseMapAreas.kt) into the controller's hooks.
@file:JvmName("YarrowMapControllerAdminAreaLabels")

package uz.yarrow.map_sdk.map

import android.graphics.PointF
import android.graphics.RectF
import com.google.gson.JsonPrimitive
import org.maplibre.android.location.LocationComponentConstants
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.AdminAreaLabel
import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.hypot

// --- State and wiring ---

/**
 * The administrative-area features' state on one controller (iOS keeps it on the controller):
 * label taps, the imagery names, the area highlight and the base-map area fit.
 */
internal class AdminAreaState {
    /** Set by `onAdminAreaLabelTap`. */
    var labelTapHandler: ((AdminAreaLabel, Coordinate) -> Unit)? = null

    /** Whether imagery styles get the SDK's area names (`setImageryAreaNamesVisible`). */
    var imageryAreaNamesVisible = true

    /** The label hits of the tap being dispatched, for the POI step that follows the label step. */
    var tap: LabelTap? = null

    /** The area drawn by `highlightArea` (YarrowMapController+AreaHighlight.kt). */
    var highlight: AreaHighlightState? = null

    /** Set by `onAreaHighlightTap`. */
    var highlightTapHandler: ((AdminArea) -> Unit)? = null

    /**
     * Bumped by every `fitArea` of a base-map area (and when the map is torn down): a frame still
     * widening for an older one stops (YarrowMapController+BaseMapAreas.kt).
     */
    var fitGeneration = 0
}

internal val YarrowMapController.adminAreas: AdminAreaState
    get() = feature(AdminAreaState::class) { AdminAreaState() }

/**
 * Plugs the admin-area features into the controller; called once, from its init. In iOS terms:
 * `styleDidLoad` adds the imagery names first (under everything restored after them) and redraws
 * the area highlight after the markers; tap dispatch asks the highlight's name pill first, then the
 * label step after the markers, and keeps labels out of the POI step; `addMarker` /
 * `addMarkerGroup` keep the pill on top; `clearAll` removes the highlight.
 */
internal fun YarrowMapController.installAdminAreas() {
    val state = adminAreas
    styleLoadingHooks += { style -> ImageryAreaNames.apply(style, state.imageryAreaNamesVisible) }
    styleLoadedHooks += { style -> renderAreaHighlight(style, animated = false) }
    tapInterceptors += { _, point -> areaHighlightPillTap(point) }
    labelTapInterceptors += { coordinate, point, features -> adminAreaLabelTap(coordinate, point, features) }
    placeTapExclusions += { feature -> isTappedAdminAreaLabel(feature) }
    markerAddedHooks += { keepAreaHighlightPillOnTop() }
    clearAllHooks += { clearAreaHighlight(animated = false) }
    destroyHooks += {
        // Stops a base-map fit that is still widening: its next pass would read a dead map.
        state.fitGeneration += 1
        state.tap = null
    }
}

// --- Label layers ---

/** The style's admin-area label layers, most specific first. */
internal object AdminAreaLabelLayer {

    private class Entry(val sourceLayer: String, val layer: String, val level: AdminArea.Level)

    private val catalogue = listOf(
        Entry("mahallah_tile_label", "mahallah_label_tile_layer", AdminArea.Level.MAHALLA),
        Entry("district_tile_label", "districts_label_tile_layer", AdminArea.Level.DISTRICT),
        Entry("region_tile_label", "regions_label_tile_layer", AdminArea.Level.REGION),
        Entry("country_tile_label", "countries_label_tile_layer", AdminArea.Level.COUNTRY),
    )

    /**
     * How far (dp, each way) a tap may land from a name's box and still take it: about a fingertip,
     * on top of the box (which the style's `text-padding` already widens, by ~20 dp for the mahalla
     * and district names). Applied only when no POI, pin, shape or building lies under the finger.
     */
    const val TAP_TOLERANCE_DP = 12f

    /**
     * The level a symbol layer labels, matched by its source layer (the data) or, failing that, its
     * identifier in the Yarrow style. `null` for every other layer.
     */
    fun level(sourceLayer: String?, layerId: String): AdminArea.Level? =
        (catalogue.firstOrNull { it.sourceLayer == sourceLayer } ?: catalogue.firstOrNull { it.layer == layerId })?.level

    /** The level a style layer labels; `null` for every layer but the admin-area label symbols. */
    fun level(layer: Layer): AdminArea.Level? {
        val symbols = layer as? SymbolLayer ?: return null
        return level(runCatching { symbols.sourceLayer }.getOrNull(), symbols.id)
    }

    /** Orders hits most specific first: a mahalla before its district, region and country. */
    fun rank(level: AdminArea.Level): Int =
        catalogue.indexOfFirst { it.level == level }.let { if (it < 0) catalogue.size else it }
}

// --- Hit ---

/**
 * An admin-area label under a tap: the label, and the tile feature it was read from (to keep that
 * feature out of POI decoding).
 */
internal class AdminAreaLabelHit(val label: AdminAreaLabel, val feature: Feature) {

    /**
     * Whether [point] (a feature from the generic tap query) is this label's feature: the same
     * numeric tile `id` at the same spot. The two queries return distinct objects for one feature.
     */
    fun matches(point: Feature): Boolean {
        val id = feature.numericId() ?: return false
        val other = point.numericId() ?: return false
        if (id != other) return false
        val anchor = feature.geometry() as? Point ?: return false
        val tapped = point.geometry() as? Point ?: return false
        return tapped.latitude() == anchor.latitude() && tapped.longitude() == anchor.longitude()
    }

    private fun Feature.numericId(): JsonPrimitive? {
        val element = properties()?.get("id") ?: return null
        if (!element.isJsonPrimitive) return null
        return element.asJsonPrimitive.takeIf { it.isNumber }
    }
}

/**
 * Whether a tapped point feature is an admin-area label (one of [hits], or shaped like one) and so
 * never a POI.
 */
internal fun isAdminAreaLabel(point: Feature, hits: List<AdminAreaLabelHit>): Boolean {
    if (hits.any { it.matches(point) }) return true
    // Only the keys count (`looksLikeLabel` reads key presence).
    val keys = point.properties()?.keySet() ?: return false
    return AdminAreaLabel.looksLikeLabel(keys.associateWith { true })
}

/**
 * One tap's admin-area label hits, for the POI step: computed by the label step when its handler is
 * set, otherwise only when the POI step asks (iOS hit-tests the labels whenever a label or a place
 * handler is set).
 */
internal class LabelTap(private val point: PointF, private var hits: List<AdminAreaLabelHit>?) {
    fun hits(controller: YarrowMapController): List<AdminAreaLabelHit> =
        hits ?: controller.adminAreaLabelHits(point).also { hits = it }
}

// --- Hit-testing ---

/**
 * The admin-area labels drawn under the tapped point, most specific first; empty when the style has
 * no label layers (imagery with `setImageryAreaNamesVisible(false)`) or none was hit.
 *
 * @param toleranceDp also take names drawn within this many dp of the tap; then the one whose
 *   anchor is nearest comes first.
 */
internal fun YarrowMapController.adminAreaLabelHits(point: PointF, toleranceDp: Float = 0f): List<AdminAreaLabelHit> {
    val style = this.style ?: return emptyList()
    val layers = style.layers.mapNotNull { layer -> AdminAreaLabelLayer.level(layer)?.let { layer.id to it } }
    if (layers.isEmpty()) return emptyList()
    val reach = toleranceDp * density
    val box = RectF(point.x - reach, point.y - reach, point.x + reach, point.y + reach)
    val hits = mutableListOf<AdminAreaLabelHit>()
    for ((layerId, level) in layers.sortedBy { AdminAreaLabelLayer.rank(it.second) }) {
        val features = if (reach > 0f) map.queryRenderedFeatures(box, layerId) else map.queryRenderedFeatures(point, layerId)
        for (feature in features) {
            val anchor = feature.geometry() as? Point ?: continue
            val label = AdminAreaLabel.fromAttributes(
                BuildingFeature.jsonAttributes(feature.properties()), level, anchor.toCoordinate(),
            ) ?: continue
            hits += AdminAreaLabelHit(label, feature)
        }
    }
    if (reach <= 0f || hits.size < 2) return hits
    fun distance(hit: AdminAreaLabelHit): Float {
        val anchor = map.projection.toScreenLocation(hit.label.coordinate.toLatLng())
        return hypot(anchor.x - point.x, anchor.y - point.y)
    }
    return hits.sortedBy { distance(it) }
}

/**
 * The label step of tap dispatch (after the cluster, group-item and marker steps): an admin-area
 * name under the finger goes to `onAdminAreaLabelTap`. A tap just off a name still counts, only when
 * no POI, pin, shape or building is under the finger (a building there is the building's tap).
 * Without a handler the tap carries on; the hits are kept for the POI step either way.
 */
private fun YarrowMapController.adminAreaLabelTap(coordinate: Coordinate, point: PointF, features: List<Feature>): Boolean {
    val state = adminAreas
    val handler = state.labelTapHandler
    if (handler == null) {
        state.tap = LabelTap(point, hits = null)
        return false
    }
    var hits = adminAreaLabelHits(point)
    if (hits.isEmpty() && isLooseLabelTap(features, point)) {
        hits = adminAreaLabelHits(point, AdminAreaLabelLayer.TAP_TOLERANCE_DP)
    }
    state.tap = LabelTap(point, hits)
    val hit = hits.firstOrNull() ?: return false
    handler(hit.label, coordinate)
    return true
}

/** The POI step's exclusion: a tapped point feature that is an admin-area label is never a POI. */
private fun YarrowMapController.isTappedAdminAreaLabel(feature: Feature): Boolean {
    if (feature.geometry() !is Point) return false
    val hits = adminAreas.tap?.hits(this) ?: emptyList()
    return isAdminAreaLabel(feature, hits)
}

/**
 * Nothing more specific than the base map's land and roads lies under a tap (no symbol: a POI, a
 * house number; no SDK annotation, no GeoJSON overlay, no building), so an area name a few dp off is
 * what the finger was after (the label step's slack). The area highlight's fill and outline don't
 * count: they're never a tap target.
 */
private fun YarrowMapController.isLooseLabelTap(features: List<Feature>, point: PointF): Boolean {
    val busy = features.any { feature ->
        (feature.geometry() is Point || feature.isSdkFeature()) && !isAreaHighlightShape(feature)
    }
    if (busy) return false
    // A building under the finger is the building's tap: the mahalla and district names' own
    // `text-padding` (20 dp in the Yarrow style) already gives them a fingertip.
    if (hasBuildingTapHandler && buildingHit(point, features, resolvingHouseNumber = false) != null) return false
    return !hasGeoJsonOverlays || geoJsonOverlayHit(point) == null
}

// --- Area names on imagery ---

/**
 * The satellite and hybrid styles carry the area-name sources (`mahallah_tile_label`, ...) but draw
 * none of them: over the photo no name could be read, let alone tapped. The SDK adds them (the
 * standard style's label layers: the same zooms, sizes, spacing and padding), white on a dark halo
 * to read over imagery, under everything the SDK draws. A style with names of its own (the standard
 * one) is left alone. Applied on every style load and by `setImageryAreaNamesVisible`.
 */
internal object ImageryAreaNames {

    /** The added layers' identifier prefix (+ the level). */
    const val PREFIX = "yarrow-imagery-area-name-"

    /** Fixed colours on purpose: they sit on the satellite photo, whatever the app's theme. */
    const val TEXT_COLOR: Int = 0xFFFFFFFF.toInt()

    /** Black at 72 %. */
    const val HALO_COLOR = "rgba(0, 0, 0, 0.72)"

    /** One level's names, as the standard Yarrow style draws them: the layer the SDK adds. */
    internal class NameLayer(
        val level: AdminArea.Level,
        /** The source; also its source layer, the same name in the Yarrow styles. */
        val source: String,
        val minZoom: Float,
        val maxZoom: Float,
        /** `[zoom, size, zoom, size, ...]`, interpolated linearly. */
        val sizeStops: List<Double>,
        val letterSpacing: Double,
        val padding: Double?,
        val haloWidth: Double,
        val avoidsEdges: Boolean,
    ) {
        val id: String
            get() = PREFIX + level.rawValue

        val sourceLayer: String
            get() = source

        val textColor: Int
            get() = TEXT_COLOR

        /** The MapLibre layer (needs a live map: native code). */
        fun symbolLayer(): SymbolLayer {
            val layer = SymbolLayer(id, source).withSourceLayer(sourceLayer)
            layer.minZoom = minZoom
            layer.maxZoom = maxZoom
            val stops = sizeStops.chunked(2).map { (zoom, size) -> Expression.stop(zoom, size) }.toTypedArray()
            val properties = mutableListOf<PropertyValue<*>>(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textSize(Expression.interpolate(Expression.linear(), Expression.zoom(), *stops)),
                PropertyFactory.textColor(textColor),
                PropertyFactory.textHaloColor(HALO_COLOR),
                PropertyFactory.textHaloWidth(haloWidth.toFloat()),
                PropertyFactory.textHaloBlur(0.5f),
                PropertyFactory.textLetterSpacing(letterSpacing.toFloat()),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_CENTER),
            )
            padding?.let { properties += PropertyFactory.textPadding(it.toFloat()) }
            if (avoidsEdges) properties += PropertyFactory.symbolAvoidEdges(true)
            layer.setProperties(*properties.toTypedArray())
            return layer
        }
    }

    /** Most specific first, as the standard style stacks them (a country name on top). */
    private val specs = listOf(
        NameLayer(
            AdminArea.Level.MAHALLA, "mahallah_tile_label", minZoom = 9f, maxZoom = 16f,
            sizeStops = listOf(14.0, 10.0, 15.0, 11.0, 16.0, 12.0), letterSpacing = 0.04, padding = 20.0,
            haloWidth = 1.5, avoidsEdges = false,
        ),
        NameLayer(
            AdminArea.Level.DISTRICT, "district_tile_label", minZoom = 7f, maxZoom = 13f,
            sizeStops = listOf(10.0, 11.0, 12.0, 13.0, 14.0, 14.0), letterSpacing = 0.08, padding = 20.0,
            haloWidth = 1.5, avoidsEdges = false,
        ),
        NameLayer(
            AdminArea.Level.REGION, "region_tile_label", minZoom = 6f, maxZoom = 10f,
            sizeStops = listOf(6.0, 12.0, 8.0, 14.0, 10.0, 16.0), letterSpacing = 0.1, padding = null,
            haloWidth = 2.0, avoidsEdges = true,
        ),
        NameLayer(
            AdminArea.Level.COUNTRY, "country_tile_label", minZoom = 4f, maxZoom = 8f,
            sizeStops = listOf(4.0, 14.0, 6.0, 18.0, 8.0, 22.0), letterSpacing = 0.12, padding = 50.0,
            haloWidth = 2.0, avoidsEdges = true,
        ),
    )

    /** The location puck's layers: the names go under them too (iOS draws the puck above every layer). */
    private val puckLayers = setOf(
        LocationComponentConstants.ACCURACY_LAYER, LocationComponentConstants.BACKGROUND_LAYER,
        LocationComponentConstants.BEARING_LAYER, LocationComponentConstants.FOREGROUND_LAYER,
        LocationComponentConstants.PULSING_CIRCLE_LAYER, LocationComponentConstants.SHADOW_LAYER,
    )

    fun isOwn(layerId: String): Boolean = layerId.startsWith(PREFIX)

    /** The name layers for the label sources the style has ([hasSource]), most specific first. */
    fun makeLayers(hasSource: (String) -> Boolean): List<NameLayer> = specs.filter { hasSource(it.source) }

    /**
     * Adds the names to a style that has the sources but no names of its own, or takes them off
     * ([visible] `false`, or the style draws its own). Idempotent.
     */
    fun apply(style: Style, visible: Boolean) {
        val layers = style.layers
        val own = layers.filter { isOwn(it.id) }
        val native = layers.any { !isOwn(it.id) && AdminAreaLabelLayer.level(it) != null }
        if (!visible || native) {
            own.forEach { runCatching { style.removeLayer(it) } }
            return
        }
        if (own.isNotEmpty()) return
        // Over the base map, under everything the SDK draws (routes, shapes, markers, the puck).
        val anchor = layers.firstOrNull { it.id.startsWith("yarrow-") || it.id in puckLayers }?.id
        for (spec in makeLayers { style.getSource(it) != null }) {
            val layer = spec.symbolLayer()
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
    }
}

// --- Public API ---

/**
 * A tap on an administrative area's name on the base map (a mahalla, a district or city, a region
 * or the country: [AdminAreaLabel] with its id, its name in the SDK language and its level), with
 * the tapped coordinate (not the label's anchor). Fetch the area with `SearchManager().adminArea(id)`
 * (mahallas, districts) or read it from the base map with [baseMapArea] (any level), and draw it
 * with [highlightArea].
 *
 * Takes precedence over everything but area-pill, cluster, group-item and marker taps; a tap that
 * lands just off the name still counts when nothing else (a POI, a pin, a shape, a building) is
 * under the finger. Without a handler a label tap carries on down the chain, but never as a POI
 * (`onPlaceTap`). On satellite and hybrid the names are the SDK's own ([setImageryAreaNamesVisible]).
 *
 * ```
 * controller.onAdminAreaLabelTap { label, _ ->
 *     val area = controller.baseMapArea(label) ?: return@onAdminAreaLabelTap
 *     controller.highlightArea(area, displayName = label.name)
 *     controller.fitArea(area)
 * }
 * ```
 */
fun YarrowMapController.onAdminAreaLabelTap(action: (AdminAreaLabel, Coordinate) -> Unit) {
    adminAreas.labelTapHandler = action
}

/**
 * The satellite and hybrid styles draw no area names of their own, so the SDK adds the mahalla,
 * district, region and country names there (white on a dark halo, at the standard style's zooms) to
 * read over the photo and to be tapped ([onAdminAreaLabelTap]) as on the standard map. On by
 * default; pass `false` for bare imagery. The standard style, which has its own names, is never
 * touched. Kept across style switches.
 */
fun YarrowMapController.setImageryAreaNamesVisible(visible: Boolean) {
    adminAreas.imageryAreaNamesVisible = visible
    val style = this.style ?: return
    ImageryAreaNames.apply(style, visible)
}

/** Whether the SDK adds area names to imagery styles ([setImageryAreaNamesVisible]). */
val YarrowMapController.areImageryAreaNamesVisible: Boolean
    get() = adminAreas.imageryAreaNamesVisible
