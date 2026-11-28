// Administrative areas read from the base map itself, for the ones the backend has no border for.
// `search/boundary/{id}` serves mahallas and districts only (a region's id answers 404), but every
// Yarrow style carries each level's boundaries as vector tiles (`mahallah_tile`, `district_tile`,
// `region_tile`, `country_tile`: polygons with the same `id` as the level's name labels). The
// standard style draws the region and mahalla borders from them; satellite and hybrid carry the
// sources without drawing them. So every name can show its border. Port of the iOS SDK's
// Map/YarrowMapController+BaseMapAreas.swift.
//
//  - `baseMapArea(label)` / `baseMapArea(id, level, name, centroid)` read the area from the tiles
//    loaded now, with no request. Tiles clip what they hold, so its `polygons` are pieces, all of the
//    area only when all of it has loaded (and a source no layer draws loads nothing until the
//    highlight draws it), kept for `bounds` and `contains`.
//  - `highlightArea` draws such an area (`boundarySource == BASE_MAP`) from the tile source itself,
//    filtered to its id: whole and seamless at every zoom, wherever the camera goes
//    (YarrowMapController+AreaHighlight.kt).
//  - `fitArea` frames what has loaded, then each time the map settles reads the area again and
//    widens the frame until all of it is in view: a region tapped close in is bigger than the
//    screen, and its far tiles load only as the camera pulls out. A frame the area is cut off at is
//    overshot (three times the size) so the rest loads in a step or two; the last frame is exact.
//    It stops as soon as anything else moves the camera, the highlight changes, or another `fitArea`
//    starts.
@file:JvmName("YarrowMapControllerBaseMapAreas")

package uz.yarrow.map_sdk.map

import android.util.Log
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiPolygon
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.AdminAreaLabel
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.maplibre.android.camera.CameraPosition as MlCameraPosition
import org.maplibre.geojson.Polygon as GeoPolygon

// --- Boundary tiles ---

/**
 * The base map's boundary tile sources, per level. In the Yarrow styles each source's only source
 * layer is named like the source.
 */
internal object AdminAreaBoundaryTiles {

    private val sources = mapOf(
        AdminArea.Level.MAHALLA to "mahallah_tile",
        AdminArea.Level.DISTRICT to "district_tile",
        AdminArea.Level.REGION to "region_tile",
        AdminArea.Level.COUNTRY to "country_tile",
    )

    /** The source (and source layer) holding a level's boundaries; `null` for [AdminArea.Level.OTHER]. */
    fun source(level: AdminArea.Level): String? = sources[level]

    /**
     * Keeps one area of a level's source: the polygon whose `id` attribute is [id] (the id its name
     * label carries). The style expression `["==", ["get", "id"], id]`.
     */
    fun filter(id: Int): Expression = Expression.eq(Expression.get("id"), Expression.literal(id))

    /**
     * The polygons of tile features (per polygon the outer ring, then its holes) without the same
     * piece twice (a tile is kept at two zooms while the map settles).
     */
    fun polygons(features: List<Feature>): List<List<List<Coordinate>>> {
        val parts = mutableListOf<List<List<Coordinate>>>()
        for (feature in features) {
            when (val geometry = feature.geometry()) {
                is MultiPolygon -> geometry.polygons().forEach { parts += rings(it) }
                is GeoPolygon -> parts += rings(geometry)
                else -> Unit
            }
        }
        val seen = HashSet<List<List<Coordinate>>>()
        return parts.filter { it.isNotEmpty() && seen.add(it) }
    }

    /** Where to look for an area nothing of which has loaded: its name's zoom band in the standard style. */
    fun overviewZoom(level: AdminArea.Level): Double = when (level) {
        AdminArea.Level.MAHALLA -> 13.5
        AdminArea.Level.DISTRICT, AdminArea.Level.OTHER -> 10.0
        AdminArea.Level.REGION -> 7.5
        AdminArea.Level.COUNTRY -> 5.0
    }

    private fun rings(polygon: GeoPolygon): List<List<Coordinate>> =
        polygon.coordinates().map { ring -> ring.map { it.toCoordinate() } }
}

// --- Public API ---

/**
 * The area a name label stands for, read from the base map's own boundary tiles, with no request.
 * For the areas `SearchManager.adminArea(id)` has no border for (regions, the country), or to show
 * any border at once. [highlightArea] draws it from the tiles, whole; [fitArea] frames it.
 *
 * ```
 * controller.onAdminAreaLabelTap { label, _ ->
 *     val area = controller.baseMapArea(label) ?: return@onAdminAreaLabelTap
 *     controller.highlightArea(area, displayName = label.name)
 *     controller.fitArea(area, padding = sheetPadding)
 * }
 * ```
 *
 * @return an area with `boundarySource == BASE_MAP`, the label's name, and the label's anchor as its
 *   centroid (where the name pill goes); `polygons` are the pieces loaded now, possibly none yet.
 *   `null` when the current style carries no boundary tiles for the label's level.
 */
fun YarrowMapController.baseMapArea(label: AdminAreaLabel): AdminArea? =
    baseMapArea(label.id, label.level, label.name, label.coordinate)

/**
 * The area [id] of a [level], read from the base map's boundary tiles: [baseMapArea] without a
 * tapped label.
 *
 * @param name the area's name; `null` takes it from the tiles, in `YarrowMaps.language` (empty while
 *   none of the area has loaded: highlighted with no name, the pill appears once [fitArea] has found
 *   the area).
 * @param centroid where the name pill goes; `null` centres it on what has loaded of the area (moving
 *   it as more loads while [fitArea] frames it).
 */
fun YarrowMapController.baseMapArea(
    id: Int,
    level: AdminArea.Level,
    name: String? = null,
    centroid: Coordinate? = null,
): AdminArea? {
    val sourceId = AdminAreaBoundaryTiles.source(level) ?: return null
    if (style?.getSource(sourceId) !is VectorSource) return null
    val loaded = loadedBoundary(id, level)
    return AdminArea(
        id = id, name = name ?: loaded.name ?: "", level = level, centroid = centroid,
        polygons = loaded.pieces, boundarySource = AdminArea.BoundarySource.BASE_MAP,
    )
}

// --- Reading and framing ---

/** How many times a base-map area's frame may change: a region tapped at its name's closest zoom needs two or three (cut off, overshot, exact). */
private const val BASE_MAP_FIT_PASSES = 6

/** How far past the area a frame that cut it off pulls out, so the rest of it loads. */
private const val OVERSHOOT = 3.0

/**
 * How long to wait for the map to settle (tiles loaded) before reading again anyway: an idle that
 * came before the wait began isn't sent again.
 */
private const val SETTLE_TIMEOUT_MS = 1_500L

/** iOS compares the camera altitude within 2 %: log2(1.02) zoom levels. */
private const val ZOOM_TOLERANCE = 0.0286

private const val AREA_LOG_TAG = "YarrowSDK-Area"

/** What the boundary tiles loaded now hold of an area: its pieces, and its name there. */
internal class LoadedBoundary(val pieces: List<List<List<Coordinate>>>, val name: String?)

/**
 * The pieces of area [id] in the boundary tiles loaded now, and its name there (in
 * `YarrowMaps.language`); no pieces and no name when none has loaded (or the style lacks the
 * level's tiles).
 */
internal fun YarrowMapController.loadedBoundary(id: Int, level: AdminArea.Level): LoadedBoundary {
    val sourceId = AdminAreaBoundaryTiles.source(level) ?: return LoadedBoundary(emptyList(), null)
    val source = style?.getSource(sourceId) as? VectorSource ?: return LoadedBoundary(emptyList(), null)
    val features = source.querySourceFeatures(arrayOf(sourceId), AdminAreaBoundaryTiles.filter(id))
    val name = features.firstNotNullOfOrNull { AdminAreaLabel.localizedName(BuildingFeature.jsonAttributes(it.properties())) }
    return LoadedBoundary(AdminAreaBoundaryTiles.polygons(features), name)
}

/**
 * Runs [action] once, the next time the map comes to rest with its tiles loaded, or after
 * [SETTLE_TIMEOUT_MS], whichever is first.
 */
internal fun YarrowMapController.whenMapSettles(action: () -> Unit) {
    val once = OneShot(action)
    idleActions += { once.run() }
    mainHandler.postDelayed({ once.run() }, SETTLE_TIMEOUT_MS)
}

/** `fitArea` for a base-map area (see the file header). */
internal fun YarrowMapController.fitBaseMapArea(area: AdminArea, padding: MapPadding, animated: Boolean, completion: (() -> Unit)?) {
    val state = adminAreas
    state.fitGeneration += 1
    val fit = BaseMapAreaFit(
        area, padding, animated, generation = state.fitGeneration, tracksHighlight = isHighlighting(area),
        completion = completion,
    )
    fit.expectedCamera = map.cameraPosition
    if (area.bounds != null) {
        frameBaseMapArea(fit, area.polygons)
    } else {
        // Nothing loaded yet, e.g. the highlight just added the only layer using the tiles.
        whenMapSettles { continueBaseMapAreaFit(fit) }
    }
}

private fun YarrowMapController.continueBaseMapAreaFit(fit: BaseMapAreaFit) {
    if (fit.generation != adminAreas.fitGeneration) return
    if (fit.tracksHighlight && !isHighlighting(fit.area)) return
    if (!isCamera(fit.expectedCamera)) return
    val loaded = loadedBoundary(fit.area.id, fit.area.level)
    if (fit.tracksHighlight) refreshHighlightedArea(fit.area, loaded.pieces, loaded.name)
    frameBaseMapArea(fit, loaded.pieces)
}

/**
 * One pass: frame what has loaded of the area (exactly once all of it is in, else past its cut-off
 * edge so the rest loads) and look again when the map settles.
 */
private fun YarrowMapController.frameBaseMapArea(fit: BaseMapAreaFit, pieces: List<List<List<Coordinate>>>) {
    fit.passes += 1
    val bounds = BBox.containing(pieces.flatMap { it.firstOrNull() ?: emptyList() })
    if (bounds == null) {
        // Nothing of it here: go where its name is, at its level's zoom, and look there.
        val centroid = fit.area.centroid
        if (fit.wentToCentroid || centroid == null || fit.passes >= BASE_MAP_FIT_PASSES) {
            Log.i(AREA_LOG_TAG, "${fit.area.level.rawValue} ${fit.area.id} has no loaded tiles")
            fit.finish()
            return
        }
        fit.wentToCentroid = true
        val now = map.cameraPosition
        val target = MlCameraPosition.Builder()
            .target(centroid.toLatLng())
            .zoom(AdminAreaBoundaryTiles.overviewZoom(fit.area.level).coerceIn(map.minZoomLevel, map.maxZoomLevel))
            .tilt(now.tilt)
            .bearing(now.bearing)
            .build()
        moveForAreaFit(target, fit) { whenMapSettles { continueBaseMapAreaFit(fit) } }
        return
    }
    // All of it lies inside the view (tiles cover at least the view, so none cut it off), or nothing
    // new loaded since the last frame (which overshot it; the slack absorbs coarser tiles drawing the
    // same edge a little differently), or out of passes: final.
    val inView = visibleBounds.scaled(by = 0.96).contains(bounds)
    val settled = fit.framed?.contains(bounds, slack = 0.03) ?: false
    if (inView || settled || fit.passes >= BASE_MAP_FIT_PASSES) {
        val framed = fit.framed
        if (framed != null && !fit.overshot && framed.contains(bounds, slack = 0.001) && bounds.contains(framed, slack = 0.001)) {
            fit.finish()   // already framed exactly
            return
        }
        fit.framed = bounds
        fit.overshot = false
        moveForAreaFit(cameraFitting(bounds, fit.padding), fit) { fit.finish() }
        return
    }
    fit.framed = bounds
    fit.overshot = true
    moveForAreaFit(cameraFitting(bounds.scaled(by = OVERSHOOT).clampedToTheWorld(), fit.padding), fit) {
        whenMapSettles { continueBaseMapAreaFit(fit) }
    }
}

/** Moves the camera for a pass and remembers where it goes: any other move stops the fit. */
private fun YarrowMapController.moveForAreaFit(target: MlCameraPosition, fit: BaseMapAreaFit, next: () -> Unit) {
    fit.expectedCamera = target
    runHooks(cameraCommandHooks) { it() }
    val callback = object : MapLibreMap.CancelableCallback {
        override fun onCancel() = landed()
        override fun onFinish() = landed()

        fun landed() {
            if (fit.generation != adminAreas.fitGeneration) return
            // Where it actually came to rest, unless something else took the camera on the way.
            if (!isCamera(target)) return
            fit.expectedCamera = map.cameraPosition
            next()
        }
    }
    val update = CameraUpdateFactory.newCameraPosition(target)
    if (fit.animated) map.easeCamera(update, YarrowMapController.FIT_MS, true, callback) else map.moveCamera(update, callback)
}

/**
 * Whether the camera is (about) [camera]: within ~10 m and 2 % of altitude. It rests where a pass
 * left it, not moved by a gesture or the host.
 */
private fun YarrowMapController.isCamera(camera: MlCameraPosition?): Boolean {
    val expected = camera?.target ?: return false
    val now = map.cameraPosition
    val center = now.target ?: return false
    return abs(center.latitude - expected.latitude) < 1e-4 &&
        abs(center.longitude - expected.longitude) < 1e-4 &&
        abs(now.zoom - camera.zoom) <= ZOOM_TOLERANCE
}

private fun YarrowMapController.isHighlighting(area: AdminArea): Boolean {
    val shown = adminAreas.highlight?.area ?: return false
    return shown.boundarySource == area.boundarySource && shown.id == area.id && shown.level == area.level
}

/**
 * The highlighted base-map area learns what has loaded of it (`highlightedArea`'s `polygons`,
 * `bounds`, and its name if it had none). The name pill is redrawn when that moves it (no centroid:
 * it sits at the centre of what has loaded) or gives it its first name.
 */
private fun YarrowMapController.refreshHighlightedArea(area: AdminArea, pieces: List<List<List<Coordinate>>>, name: String?) {
    val state = adminAreas
    val highlight = state.highlight ?: return
    if (!isHighlighting(area) || pieces.isEmpty()) return
    val shown = highlight.area
    val refreshed = AdminArea(
        id = shown.id, name = shown.name.ifEmpty { name ?: "" }, level = shown.level,
        parentName = shown.parentName, centroid = shown.centroid, polygons = pieces,
        boundarySource = AdminArea.BoundarySource.BASE_MAP,
    )
    if (refreshed == shown) return
    val pillMoves = shown.centroid == null && refreshed.labelCoordinate != shown.labelCoordinate
    val named = highlight.title.isEmpty() && refreshed.name.isNotEmpty()
    state.highlight = highlight.copy(area = refreshed, title = if (named) refreshed.name else highlight.title)
    if (pillMoves || named) renderAreaHighlight(style, animated = false)
}

// --- Fit state ---

/** One `fitArea` of a base-map area, carried from pass to pass. */
private class BaseMapAreaFit(
    val area: AdminArea,
    val padding: MapPadding,
    val animated: Boolean,
    /** `fitGeneration` when it started: a newer `fitArea` stops it. */
    val generation: Int,
    /** The area was highlighted when the fit started: it stops once it no longer is. */
    val tracksHighlight: Boolean,
    private var completion: (() -> Unit)?,
) {
    var passes = 0

    /** The area's bounds when the camera last framed it. */
    var framed: BBox? = null

    /** That frame overshot the area (it was cut off at the edge of what had loaded). */
    var overshot = false
    var wentToCentroid = false

    /** Where the camera should be now: anywhere else, something else moved it. */
    var expectedCamera: MlCameraPosition? = null

    fun finish() {
        val done = completion
        completion = null
        done?.invoke()
    }
}

/** An action that runs at most once, whichever of its triggers fires first. */
private class OneShot(private var action: (() -> Unit)?) {
    fun run() {
        val pending = action
        action = null
        pending?.invoke()
    }
}

// --- BBox containment ---

/** Whether [other] lies within this box widened by [slack] of its own span on every side. */
private fun BBox.contains(other: BBox, slack: Double = 0.0): Boolean {
    val dLat = (maxLatitude - minLatitude) * slack
    val dLng = (maxLongitude - minLongitude) * slack
    return other.minLatitude >= minLatitude - dLat && other.maxLatitude <= maxLatitude + dLat &&
        other.minLongitude >= minLongitude - dLng && other.maxLongitude <= maxLongitude + dLng
}

/** The box within the latitudes and longitudes a camera fit accepts (an overshot frame may pass them). */
private fun BBox.clampedToTheWorld(): BBox = BBox(
    minLatitude = max(minLatitude, -85.0), minLongitude = max(minLongitude, -180.0),
    maxLatitude = min(maxLatitude, 85.0), maxLongitude = min(maxLongitude, 180.0),
)
