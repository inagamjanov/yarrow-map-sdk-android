// Imperative API over the MapLibre map: camera, markers, shapes, zones, overlays, routes, user
// location, style, events. No MapLibre type appears in the public interface. Annotations live in
// registries and get re-rendered after every base style change, since a style swap drops all
// runtime layers.

package uz.yarrow.map_sdk.map

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.MotionEvent
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnCancel
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import uz.yarrow.map_sdk.R
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.annotations.AnnotationId
import uz.yarrow.map_sdk.map.annotations.Circle
import uz.yarrow.map_sdk.map.annotations.FeatureProp
import uz.yarrow.map_sdk.map.annotations.GeoJsonOverlay
import uz.yarrow.map_sdk.map.annotations.GroupAttribute
import uz.yarrow.map_sdk.map.annotations.Heatmap
import uz.yarrow.map_sdk.map.annotations.ImageOverlay
import uz.yarrow.map_sdk.map.annotations.Marker
import uz.yarrow.map_sdk.map.annotations.MarkerAnchor
import uz.yarrow.map_sdk.map.annotations.MarkerGroup
import uz.yarrow.map_sdk.map.annotations.MarkerLabel
import uz.yarrow.map_sdk.map.annotations.Polygon
import uz.yarrow.map_sdk.map.annotations.Polyline
import uz.yarrow.map_sdk.map.annotations.Zone
import uz.yarrow.map_sdk.map.annotations.defaultPoiPinBitmap
import uz.yarrow.map_sdk.map.annotations.removeGeoJsonOverlayArtifacts
import uz.yarrow.map_sdk.map.annotations.removeHeatmapArtifacts
import uz.yarrow.map_sdk.map.annotations.removeImageOverlayArtifacts
import uz.yarrow.map_sdk.map.annotations.removeMarkerArtifacts
import uz.yarrow.map_sdk.map.annotations.removeMarkerGroupArtifacts
import uz.yarrow.map_sdk.map.annotations.removePolygonArtifacts
import uz.yarrow.map_sdk.map.annotations.removePolylineArtifacts
import uz.yarrow.map_sdk.map.annotations.removeZoneArtifacts
import uz.yarrow.map_sdk.map.annotations.renderGeoJsonOverlay
import uz.yarrow.map_sdk.map.annotations.renderHeatmap
import uz.yarrow.map_sdk.map.annotations.renderImageOverlay
import uz.yarrow.map_sdk.map.annotations.renderMarker
import uz.yarrow.map_sdk.map.annotations.renderMarkerGroup
import uz.yarrow.map_sdk.map.annotations.renderPolygon
import uz.yarrow.map_sdk.map.annotations.renderPolyline
import uz.yarrow.map_sdk.map.annotations.renderZone
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.PlacePoint
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.service.StyleProvider
import uz.yarrow.map_sdk.support.YarrowResult
import uz.yarrow.map_sdk.support.getOrNullAt
import com.google.gson.Gson
import org.maplibre.android.camera.CameraPosition as MlCameraPosition

class YarrowMapController internal constructor(
    internal val mapView: MapView,
    internal val map: MapLibreMap,
    styleMode: StyleMode,
    theme: MapTheme,
    internal val options: MapViewOptions,
    internal val iconLoader: IconLoader,
) {

    internal val context: Context = mapView.context
    private val logTag = "YarrowSDK-Controller"
    private val gson = Gson()
    internal val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    internal val mainHandler = Handler(Looper.getMainLooper())

    // --- Extension plumbing (internal) ---
    //
    // Features that live in their own files (`YarrowMapController+<Feature>.kt`, mirroring the
    // iOS SDK's Swift extensions) keep their state in a per-controller holder obtained through
    // [feature], and plug into the controller's lifecycle through these hook lists instead of
    // editing the dispatch code. Hooks run on the main thread, in registration order.

    private val featureStates = HashMap<kotlin.reflect.KClass<*>, Any>()

    /** The per-controller state object of a feature, created on first use. */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> feature(key: kotlin.reflect.KClass<T>, create: () -> T): T =
        featureStates.getOrPut(key) { create() } as T

    /** The per-controller state object of a feature, or `null` if it was never created. */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> featureOrNull(key: kotlin.reflect.KClass<T>): T? = featureStates[key] as T?

    /** Run after every style load (initial and each style / theme switch), after the built-in annotations are restored, before `onStyleLoaded`. */
    internal val styleLoadedHooks = mutableListOf<(Style) -> Unit>()

    /** Consulted first on every map tap; the first interceptor that returns `true` consumes the tap. */
    internal val tapInterceptors = mutableListOf<(coordinate: Coordinate, point: PointF) -> Boolean>()

    /** Consulted on every long-press that did not pick up a draggable marker; `true` consumes it. */
    internal val longPressInterceptors = mutableListOf<(coordinate: Coordinate, point: PointF) -> Boolean>()

    /** Run on every camera move; the flag says whether a user gesture moved it. */
    internal val cameraMoveHooks = mutableListOf<(byGesture: Boolean) -> Unit>()

    /** Run whenever the camera comes to rest. */
    internal val cameraIdleHooks = mutableListOf<() -> Unit>()

    /** Run first when the map view is torn down. */
    internal val destroyHooks = mutableListOf<() -> Unit>()

    /** Runs each hook, logging (not propagating) a failure so one feature cannot break the others. */
    internal inline fun <H> runHooks(hooks: List<H>, invoke: (H) -> Unit) {
        for (hook in hooks.toList()) {
            try {
                invoke(hook)
            } catch (e: Exception) {
                Log.e("YarrowSDK-Controller", "extension hook failed: ${e.message}", e)
            }
        }
    }

    /** Palette for the non-highlighted legs of a multi-route result. */
    private val routeColors = listOf("#C68EFD", "#9FB3DF", "#B2A5FF")
    private val highlightColor = "#FE6D00"

    // Annotation registries: the source of truth. A style swap removes all runtime layers;
    // handleStyleLoaded re-renders everything from these.
    private val markers = LinkedHashMap<String, Marker>()
    private val polylines = LinkedHashMap<String, Polyline>()
    private val polygons = LinkedHashMap<String, Polygon>()
    private val circles = LinkedHashMap<String, Circle>()
    private val markerGroups = LinkedHashMap<String, MarkerGroup>()
    private val zonesById = LinkedHashMap<String, Zone>()
    private val geoJsonOverlays = LinkedHashMap<String, GeoJsonOverlay>()
    private val heatmaps = LinkedHashMap<String, Heatmap>()
    private val imageOverlays = LinkedHashMap<String, ImageOverlay>()
    private val rasterTileSpecs = LinkedHashMap<String, RasterTileSpec>()

    // Marker dynamics: glide animators, track playback, and the marker currently being dragged.
    private val markerAnimators = HashMap<String, ValueAnimator>()
    private var trackAnimator: ValueAnimator? = null
    private var draggingMarkerId: String? = null
    private var buildingsVisible = true

    // Route state (drawn route + its highlight), kept for restore and leg-tap resolution.
    private var currentRoute: Route? = null
    private var currentHighlightLegId: Int? = null
    private val routeLineIds = mutableSetOf<String>()
    private val routePointIds = mutableSetOf<String>()

    private var baseMapPOIsVisible = true
    private var userLocationRequested = false
    private var userTrackingMode = UserTrackingMode.NONE
    private val activeSnapshotters = mutableSetOf<MapSnapshotter>()

    var styleMode: StyleMode = styleMode
        private set

    /** The active light/dark theme. Change it with [setTheme]. */
    var theme: MapTheme = theme
        private set

    private var lastCameraMoveReason = 0

    // Event handlers (set by the host after onReady).
    private var onTapHandler: ((Coordinate) -> Unit)? = null
    private var onLongPressHandler: ((Coordinate) -> Unit)? = null
    private var onMarkerTapHandler: ((Marker) -> Unit)? = null
    private var onGroupItemTapHandler: ((String, MarkerGroup.Item) -> Unit)? = null
    private var onPlaceTapHandler: ((Coordinate, PlacePoint?) -> Unit)? = null
    private var onRouteTapHandler: ((Coordinate, Route.Leg) -> Unit)? = null
    private var onPolylineTapHandler: ((Polyline) -> Unit)? = null
    private var onPolygonTapHandler: ((Polygon) -> Unit)? = null
    private var onCircleTapHandler: ((Circle) -> Unit)? = null
    private var onZoneTapHandler: ((Zone, Coordinate) -> Unit)? = null
    private var onGeoJsonTapHandler: ((GeoJsonOverlay, Coordinate) -> Unit)? = null
    private var onBuildingTapHandler: ((Coordinate, BuildingFeature?) -> Unit)? = null
    private var onCameraChangeHandler: ((CameraChange) -> Unit)? = null
    private var onMapIdleHandler: ((CameraPosition) -> Unit)? = null
    private var onStyleLoadedHandler: (() -> Unit)? = null
    private var onMarkerDragStartHandler: ((String, Coordinate) -> Unit)? = null
    private var onMarkerDragHandler: ((String, Coordinate) -> Unit)? = null
    private var onMarkerDragEndHandler: ((String, Coordinate) -> Unit)? = null

    init {
        attachListeners()
        Log.i(logTag, "initialized")
    }

    internal val style: Style?
        get() = map.style

    // --- Camera ---

    val camera: CameraPosition
        get() = map.cameraPosition.let {
            CameraPosition(
                center = (it.target ?: LatLng(0.0, 0.0)).toCoordinate(),
                zoom = it.zoom,
                pitch = it.tilt,
                heading = it.bearing,
            )
        }

    /** The coordinate bounds of the currently visible map region. */
    val visibleBounds: BBox
        get() {
            val bounds = map.projection.visibleRegion.latLngBounds
            return BBox(
                minLatitude = bounds.latitudeSouth, minLongitude = bounds.longitudeWest,
                maxLatitude = bounds.latitudeNorth, maxLongitude = bounds.longitudeEast,
            )
        }

    fun zoomIn() = map.animateCamera(CameraUpdateFactory.zoomIn())

    fun zoomOut() = map.animateCamera(CameraUpdateFactory.zoomOut())

    fun setZoom(level: Double) = map.animateCamera(CameraUpdateFactory.zoomTo(level))

    fun animateCamera(to: Coordinate, zoom: Double) =
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(to.toLatLng(), zoom))

    /** Animates to a full camera position (center, zoom, pitch, heading) with a completion callback. */
    fun animateCamera(to: CameraPosition, durationMs: Int = 800, completion: (() -> Unit)? = null) {
        map.animateCamera(CameraUpdateFactory.newCameraPosition(mlCamera(to)), durationMs, callback(completion))
    }

    /** Animates to a camera position (MapLibre's animateCamera performs a smooth arc). */
    fun flyTo(to: CameraPosition, durationMs: Int = 1400, completion: (() -> Unit)? = null) {
        map.animateCamera(CameraUpdateFactory.newCameraPosition(mlCamera(to)), durationMs, callback(completion))
    }

    fun setCamera(position: CameraPosition, animated: Boolean = true) {
        val update = CameraUpdateFactory.newCameraPosition(mlCamera(position))
        if (animated) map.animateCamera(update) else map.moveCamera(update)
    }

    fun resetNorth() = map.resetNorth()

    /** Sets the camera pitch (tilt), in degrees. */
    fun setPitch(degrees: Double, animated: Boolean = true) {
        val current = map.cameraPosition
        val position = MlCameraPosition.Builder(current).tilt(degrees).build()
        val update = CameraUpdateFactory.newCameraPosition(position)
        if (animated) map.animateCamera(update) else map.moveCamera(update)
    }

    // --- Camera fitting ---

    fun fitBounds(bounds: BBox, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null) {
        val latLngBounds = LatLngBounds.Builder()
            .include(LatLng(bounds.maxLatitude, bounds.maxLongitude))
            .include(LatLng(bounds.minLatitude, bounds.minLongitude))
            .build()
        val update = CameraUpdateFactory.newLatLngBounds(
            latLngBounds, padding.leading, padding.top, padding.trailing, padding.bottom,
        )
        if (animated) map.animateCamera(update, 800, callback(completion))
        else { map.moveCamera(update); completion?.invoke() }
    }

    fun fitCoordinates(coordinates: List<Coordinate>, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null) {
        val box = BBox.containing(coordinates) ?: return
        fitBounds(box, padding, animated, completion)
    }

    fun fitRoute(route: Route, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null) {
        fitCoordinates(route.legs.flatMap { it.coordinates }, padding, animated, completion)
    }

    /**
     * Sets persistent camera padding, in pixels, shifting the visual center (e.g. above a bottom
     * sheet) for this and subsequent camera moves. [animated] re-frames the current camera with the
     * new padding.
     */
    fun setCameraPadding(padding: MapPadding, animated: Boolean = false) {
        map.setPadding(padding.leading, padding.top, padding.trailing, padding.bottom)
        if (animated) {
            map.animateCamera(CameraUpdateFactory.newCameraPosition(map.cameraPosition))
        }
    }

    // --- Camera constraints ---

    /** Restricts the zoom level to a range. The SDK default is 4..19. */
    fun setZoomLimits(min: Double, max: Double) {
        options.minZoom = min
        options.maxZoom = max
        map.setMinZoomPreference(min)
        map.setMaxZoomPreference(max)
    }

    /** Constrains the camera center to a bounding box; pass `null` to remove the constraint. */
    fun setPanBounds(bounds: BBox?) {
        val latLngBounds = bounds?.let {
            LatLngBounds.Builder()
                .include(LatLng(it.maxLatitude, it.maxLongitude))
                .include(LatLng(it.minLatitude, it.minLongitude))
                .build()
        }
        map.setLatLngBoundsForCameraTarget(latLngBounds)
    }

    // --- Gestures ---

    fun setGestures(gestures: GestureOptions) {
        options.gestures = gestures
        options.apply(map)
    }

    // --- Projection ---

    /** The screen point (in the map view's coordinate space, pixels) for a coordinate. */
    fun screenPoint(for_: Coordinate): PointF = map.projection.toScreenLocation(for_.toLatLng())

    /** The coordinate under a screen point (in pixels). */
    fun coordinate(x: Float, y: Float): Coordinate = map.projection.fromScreenLocation(PointF(x, y)).toCoordinate()

    // --- Markers ---

    fun addMarker(marker: Marker) {
        // A running glide for this id would keep overriding the new position frame-by-frame.
        markerAnimators.remove(marker.id)?.cancel()
        markers[marker.id] = marker
        renderMarker(style, marker)
    }

    fun addMarkers(markers: List<Marker>) = markers.forEach { addMarker(it) }

    fun removeMarker(id: String) {
        // Remove the animator entry before cancelling: cancel() synchronously fires doOnEnd, whose
        // own markerAnimators.remove(id) is then a harmless no-op.
        markerAnimators.remove(id)?.cancel()
        markers.remove(id)
        removeMarkerArtifacts(style, id)
    }

    fun removeAllMarkers() {
        cancelAllMarkerAnimators()
        markers.keys.forEach { removeMarkerArtifacts(style, it) }
        markers.clear()
    }

    // --- Marker animation ---

    /**
     * Smoothly glides a marker to [to] (vehicle tracking). With [rotateAlongPath] the icon also
     * rotates to the direction of travel; pair it with `rotatesWithMap = true` on the marker.
     * Repeated calls supersede the running animation and continue from the current position.
     */
    fun animateMarker(
        id: String,
        to: Coordinate,
        durationMs: Long = 1_000,
        rotateAlongPath: Boolean = false,
        completion: (() -> Unit)? = null,
    ) {
        val marker = markers[id] ?: return
        markerAnimators.remove(id)?.cancel()
        val from = marker.coordinate
        val bearing = bearingDegrees(from, to).toFloat()
        var cancelled = false
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                val f = (animation.animatedValue as Float).toDouble()
                val position = Coordinate(
                    from.latitude + (to.latitude - from.latitude) * f,
                    from.longitude + (to.longitude - from.longitude) * f,
                )
                // Keep the registry in sync each frame so successive calls chain smoothly and a
                // style switch mid-animation restores at the current position.
                markers[id]?.let {
                    markers[id] = it.copy(
                        coordinate = position,
                        rotation = if (rotateAlongPath) bearing else it.rotation,
                    )
                }
                moveMarkerGeometry(id, position, if (rotateAlongPath) bearing else null)
            }
            doOnCancel { cancelled = true }
            doOnEnd {
                markerAnimators.remove(id)
                if (!cancelled) completion?.invoke()
            }
        }
        markerAnimators[id] = animator
        animator.start()
    }

    // --- Track playback ---

    /**
     * Replays a recorded track by gliding a puck marker along it at uniform speed (fleet history,
     * trip review). The puck rotates to the direction of travel; [onProgress] receives 0..1.
     */
    fun playTrack(
        track: List<Coordinate>,
        durationMs: Long = 10_000,
        image: Bitmap? = null,
        markerId: String = AnnotationId.TRACK_MARKER,
        onProgress: ((Double) -> Unit)? = null,
        completion: (() -> Unit)? = null,
    ) {
        if (track.size < 2) return
        stopTrackPlayback()

        // Cumulative distances so playback speed is uniform in meters, not per-vertex. Computed
        // before any rendering so a degenerate (zero-length) track adds nothing to the map.
        val cumulative = DoubleArray(track.size)
        for (i in 1 until track.size) cumulative[i] = cumulative[i - 1] + track[i - 1].distance(track[i])
        val total = cumulative.last()
        if (total <= 0.0) return

        val puck = image
            ?: runCatching { BitmapFactory.decodeResource(context.resources, R.drawable.on_way) }.getOrNull()
                ?.let { Bitmap.createScaledBitmap(it, 56, 56, true) }
            ?: return
        addMarker(Marker(id = markerId, image = puck, coordinate = track.first(), rotatesWithMap = true))

        var cancelled = false
        trackAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                val f = (animation.animatedValue as Float).toDouble()
                val target = f * total
                val i = cumulative.indexOfLast { it <= target }.coerceIn(0, track.size - 2)
                val segment = cumulative[i + 1] - cumulative[i]
                val t = if (segment <= 0.0) 0.0 else ((target - cumulative[i]) / segment).coerceIn(0.0, 1.0)
                val position = Coordinate(
                    track[i].latitude + (track[i + 1].latitude - track[i].latitude) * t,
                    track[i].longitude + (track[i + 1].longitude - track[i].longitude) * t,
                )
                val bearing = bearingDegrees(track[i], track[i + 1]).toFloat()
                markers[markerId]?.let { markers[markerId] = it.copy(coordinate = position, rotation = bearing) }
                moveMarkerGeometry(markerId, position, bearing)
                onProgress?.invoke(f)
            }
            doOnCancel { cancelled = true }
            doOnEnd {
                trackAnimator = null
                if (!cancelled) completion?.invoke()
            }
        }
        trackAnimator?.start()
    }

    fun stopTrackPlayback() {
        trackAnimator?.cancel()
        trackAnimator = null
    }

    /**
     * Cancels every glide animator. Snapshot + clear first: `cancel()` synchronously fires each
     * animator's doOnEnd, which removes entries from the same map, and iterating the live view
     * while that happens throws ConcurrentModificationException.
     */
    private fun cancelAllMarkerAnimators() {
        val animators = markerAnimators.values.toList()
        markerAnimators.clear()
        animators.forEach { runCatching { it.cancel() } }
    }

    /** Lightweight position/rotation update on a marker's existing source/layer (animation, drag). */
    private fun moveMarkerGeometry(id: String, coordinate: Coordinate, rotation: Float?) {
        val s = style ?: return
        val source = s.getSourceAs<GeoJsonSource>(AnnotationId.markerSource(id)) ?: return
        source.setGeoJson(
            Feature.fromGeometry(coordinate.toPoint()).apply { addStringProperty(FeatureProp.ID, id) }
        )
        if (rotation != null) {
            (s.getLayer(AnnotationId.markerLayer(id)) as? SymbolLayer)
                ?.setProperties(PropertyFactory.iconRotate(rotation))
        }
    }

    /** Initial bearing from [from] to [to], in degrees clockwise from north (0..360). */
    private fun bearingDegrees(from: Coordinate, to: Coordinate): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLng = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    // --- Marker groups ---

    fun addMarkerGroup(group: MarkerGroup) {
        markerGroups[group.id]?.let { removeMarkerGroupArtifacts(style, it) }
        markerGroups[group.id] = group
        renderMarkerGroup(style, group)
    }

    fun removeMarkerGroup(id: String) {
        markerGroups.remove(id)?.let { removeMarkerGroupArtifacts(style, it) }
    }

    fun removeAllMarkerGroups() {
        markerGroups.values.forEach { removeMarkerGroupArtifacts(style, it) }
        markerGroups.clear()
    }

    /**
     * Displays places as a clustered marker group. Items carry the place id in `userInfo["placeID"]`;
     * places without a coordinate are skipped. Reusing the same [groupId] replaces the previous set.
     */
    fun showPlaces(
        places: List<YPlace>,
        groupId: String = "yarrow-places",
        icon: Bitmap? = null,
        showTitles: Boolean = true,
        clustering: MarkerGroup.Clustering? = MarkerGroup.Clustering.STANDARD,
    ) {
        val items = places.mapNotNull { place ->
            val coordinate = place.coordinate ?: return@mapNotNull null
            MarkerGroup.Item(
                id = "$groupId-${place.id}",
                coordinate = coordinate,
                title = place.name,
                userInfo = mapOf("placeID" to place.id.toString()),
            )
        }
        val group = MarkerGroup(
            id = groupId,
            items = items,
            icon = icon ?: defaultPoiPinBitmap(),
            anchor = if (icon == null) MarkerAnchor.CENTER else MarkerAnchor.BOTTOM,
            titleStyle = if (showTitles) MarkerLabel("") else null,
            clustering = clustering,
        )
        addMarkerGroup(group)
    }

    fun clearPlaces(groupId: String = "yarrow-places") = removeMarkerGroup(groupId)

    // --- Polylines / polygons / circles ---

    fun addPolyline(polyline: Polyline) {
        polylines[polyline.id] = polyline
        // Insert below single-marker layers so markers remain tappable above the line.
        renderPolyline(style, polyline, belowLayerIds = markers.keys.map { AnnotationId.markerLayer(it) })
    }

    fun removePolyline(id: String) {
        polylines.remove(id)
        removePolylineArtifacts(style, id)
    }

    fun removeAllPolylines() {
        polylines.keys.forEach { removePolylineArtifacts(style, it) }
        polylines.clear()
    }

    fun addPolygon(polygon: Polygon) {
        polygons[polygon.id] = polygon
        renderPolygon(style, polygon)
    }

    fun removePolygon(id: String) {
        polygons.remove(id)
        removePolygonArtifacts(style, id)
    }

    fun removeAllPolygons() {
        polygons.keys.forEach { removePolygonArtifacts(style, it) }
        polygons.clear()
    }

    /** Adds a circle with a radius in meters. */
    fun addCircle(circle: Circle) {
        circles[circle.id] = circle
        renderPolygon(style, circle.polygon)
    }

    fun removeCircle(id: String) {
        circles.remove(id)
        removePolygonArtifacts(style, AnnotationId.CIRCLE_PREFIX + id)
    }

    fun removeAllCircles() {
        circles.keys.forEach { removePolygonArtifacts(style, AnnotationId.CIRCLE_PREFIX + it) }
        circles.clear()
    }

    // --- Zones ---

    fun addZone(zone: Zone) {
        zonesById[zone.id] = zone
        renderZone(style, zone)
    }

    fun removeZone(id: String) {
        zonesById.remove(id)
        removeZoneArtifacts(style, id)
    }

    fun removeAllZones() {
        zonesById.keys.forEach { removeZoneArtifacts(style, it) }
        zonesById.clear()
    }

    /** All zones currently on the map. */
    val zones: List<Zone>
        get() = zonesById.values.toList()

    /** The first zone that contains the coordinate, or `null` when none does. */
    fun zone(containing: Coordinate): Zone? = zonesById.values.firstOrNull { it.contains(containing) }

    /** The zones the route intersects. */
    fun zones(crossing: Route): List<Zone> = zonesById.values.filter { it.intersects(crossing) }

    // --- GeoJSON overlays ---

    /** Renders a GeoJSON document as a single overlay. Throws [YarrowError.Decoding] if invalid. */
    fun addGeoJson(overlay: GeoJsonOverlay) {
        renderGeoJsonOverlay(style, overlay)
        geoJsonOverlays[overlay.id] = overlay
    }

    fun removeGeoJson(id: String) {
        geoJsonOverlays.remove(id)
        removeGeoJsonOverlayArtifacts(style, id)
    }

    // --- Heatmaps ---

    /** Adds a density heatmap. Reusing an existing id replaces it. */
    fun addHeatmap(heatmap: Heatmap) {
        heatmaps[heatmap.id] = heatmap
        renderHeatmap(style, heatmap)
    }

    fun removeHeatmap(id: String) {
        heatmaps.remove(id)
        removeHeatmapArtifacts(style, id)
    }

    fun removeAllHeatmaps() {
        heatmaps.keys.forEach { removeHeatmapArtifacts(style, it) }
        heatmaps.clear()
    }

    // --- Image (ground) overlays ---

    /** Pins a bitmap to geographic corners (parking-lot scheme, floor plan). */
    fun addImageOverlay(overlay: ImageOverlay) {
        imageOverlays[overlay.id] = overlay
        renderImageOverlay(style, overlay)
    }

    fun removeImageOverlay(id: String) {
        imageOverlays.remove(id)
        removeImageOverlayArtifacts(style, id)
    }

    fun removeAllImageOverlays() {
        imageOverlays.keys.forEach { removeImageOverlayArtifacts(style, it) }
        imageOverlays.clear()
    }

    // --- Custom raster tile layers ---

    /**
     * Renders your own raster tiles over the base map, from a template like
     * `"https://tiles.example.com/{z}/{x}/{y}.png"`. Survives style switches. Not part of
     * [clearAll]; treat it as base imagery, removed via [removeRasterTileLayer].
     */
    fun addRasterTileLayer(id: String, tileUrlTemplate: String, opacity: Double = 1.0, tileSize: Int = 256) {
        val spec = RasterTileSpec(id, tileUrlTemplate, opacity, tileSize)
        rasterTileSpecs[id] = spec
        renderRasterTiles(style, spec)
    }

    fun removeRasterTileLayer(id: String) {
        rasterTileSpecs.remove(id)
        removeLayersAndSource(style, AnnotationId.rasterSource(id), listOf(AnnotationId.rasterLayer(id)))
    }

    private fun renderRasterTiles(style: Style?, spec: RasterTileSpec) {
        val s = style ?: return
        removeLayersAndSource(s, AnnotationId.rasterSource(spec.id), listOf(AnnotationId.rasterLayer(spec.id)))
        s.addSource(RasterSource(AnnotationId.rasterSource(spec.id), TileSet("2.1.0", spec.urlTemplate), spec.tileSize))
        s.addLayer(
            RasterLayer(AnnotationId.rasterLayer(spec.id), AnnotationId.rasterSource(spec.id))
                .withProperties(PropertyFactory.rasterOpacity(spec.opacity.toFloat()))
        )
    }

    // --- 3D buildings ---

    /** Shows or hides the base style's 3D building extrusions (best effort; persists across styles). */
    fun setBuildingsVisible(visible: Boolean) {
        buildingsVisible = visible
        applyBuildingsVisibility()
    }

    private fun applyBuildingsVisibility() {
        val s = style ?: return
        for (layer in s.layers) {
            if (layer is FillExtrusionLayer) {
                layer.setProperties(
                    PropertyFactory.visibility(if (buildingsVisible) Property.VISIBLE else Property.NONE)
                )
            }
        }
    }

    // --- Callout ---

    /** Shows a single text bubble anchored at a coordinate. Replaces any previous callout. */
    fun showCallout(at: Coordinate, text: String) {
        addMarker(
            Marker(id = AnnotationId.CALLOUT_MARKER, image = calloutBitmap(text), coordinate = at, anchor = MarkerAnchor.BOTTOM)
        )
    }

    fun hideCallout() = removeMarker(AnnotationId.CALLOUT_MARKER)

    /** White rounded bubble with a bottom pointer, sized to the text. */
    private fun calloutBitmap(text: String): Bitmap {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1A1A1A.toInt()
            textSize = 34f
        }
        val paddingH = 28f
        val paddingV = 20f
        val pointer = 18f
        val corner = 16f
        val textBounds = Rect()
        textPaint.getTextBounds(text, 0, text.length, textBounds)
        val width = (textPaint.measureText(text) + paddingH * 2).toInt().coerceAtLeast(56)
        val height = (textBounds.height() + paddingV * 2 + pointer).toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height - pointer), corner, corner, bubblePaint)
        val pointerPath = Path().apply {
            moveTo(width / 2f - pointer, height - pointer)
            lineTo(width / 2f, height.toFloat())
            lineTo(width / 2f + pointer, height - pointer)
            close()
        }
        canvas.drawPath(pointerPath, bubblePaint)
        val textY = (height - pointer) / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(text, paddingH, textY, textPaint)
        return bitmap
    }

    // --- Clear everything ---

    fun clearAll() {
        stopTrackPlayback()
        removeAllMarkers()
        removeAllMarkerGroups()
        removeAllPolylines()
        removeAllPolygons()
        removeAllCircles()
        removeAllZones()
        removeAllHeatmaps()
        removeAllImageOverlays()
        geoJsonOverlays.keys.forEach { removeGeoJsonOverlayArtifacts(style, it) }
        geoJsonOverlays.clear()
        clearRoutes()
    }

    // --- Routes ---

    /** Fetches a route via RoutingManager and draws it. The callback is delivered on the main thread. */
    fun addRoute(
        from: Coordinate,
        to: Coordinate,
        profile: RouteProfile = RouteProfile.CAR,
        callback: (YarrowResult<Route>) -> Unit,
    ) {
        scope.launch {
            try {
                val route = RoutingManager().route(from, to, profile)
                drawRoute(route)
                callback(YarrowResult.Success(route))
            } catch (e: YarrowError) {
                callback(YarrowResult.Failure(e))
            } catch (e: Exception) {
                callback(YarrowResult.Failure(YarrowError.Network(e.message ?: "network error")))
            }
        }
    }

    /** Suspend variant: fetches a route, draws it, and returns it. */
    suspend fun addRoute(from: Coordinate, to: Coordinate, profile: RouteProfile = RouteProfile.CAR): Route {
        val route = RoutingManager().route(from, to, profile)
        drawRoute(route)
        return route
    }

    /**
     * Draws an already-fetched Route. The highlighted leg (the primary by default) is drawn last, in
     * the highlight color over a white casing, with start/end markers; other legs use the palette.
     */
    fun drawRoute(route: Route, highlighted: Route.Leg? = null) {
        clearRoutes()
        val selected = highlighted ?: route.primary
        currentRoute = route
        currentHighlightLegId = selected?.id

        route.legs.forEachIndexed { index, leg ->
            if (leg.id == selected?.id) return@forEachIndexed
            val line = Polyline(
                id = AnnotationId.ROUTE_LINE_PREFIX + leg.id,
                coordinates = leg.coordinates,
                color = routeColors.getOrNullAt(index) ?: "#B2A5FF",
            )
            renderPolyline(style, line)
            routeLineIds.add(line.id)
        }

        selected?.let { leg ->
            val line = Polyline(
                id = AnnotationId.ROUTE_LINE_PREFIX + leg.id,
                coordinates = leg.coordinates,
                color = highlightColor,
                casing = Polyline.Casing(color = "#FFFFFF", extraWidth = 1.5),
            )
            renderPolyline(style, line)
            routeLineIds.add(line.id)
            leg.coordinates.firstOrNull()?.let { addRoutePointMarker(1, it) }
            leg.coordinates.lastOrNull()?.let { addRoutePointMarker(2, it) }
        }
        Log.i(logTag, "route drawn (${route.legs.size} legs)")
    }

    fun clearRoutes() {
        currentRoute = null
        currentHighlightLegId = null
        routeLineIds.forEach { removePolylineArtifacts(style, it) }
        routeLineIds.clear()
        routePointIds.forEach { removeMarkerArtifacts(style, it) }
        routePointIds.clear()
    }

    private fun addRoutePointMarker(index: Int, at: Coordinate) {
        val resId = if (index == 1) R.drawable.a else R.drawable.b
        val bitmap = runCatching { BitmapFactory.decodeResource(context.resources, resId) }.getOrNull() ?: return
        val scaled = Bitmap.createScaledBitmap(bitmap, 60, 60, true)
        val marker = Marker(id = "yarrow-route-point-$index", image = scaled, coordinate = at, anchor = MarkerAnchor.BOTTOM)
        renderMarker(style, marker)
        routePointIds.add(marker.id)
    }

    // --- User location ---

    @SuppressLint("MissingPermission")
    fun showUserLocation(animated: Boolean = true) {
        userLocationRequested = true
        if (!hasLocationPermission()) {
            Log.w(logTag, "showUserLocation called without location permission; puck not shown")
            return
        }
        val style = this.style ?: return
        val component = map.locationComponent
        if (!component.isLocationComponentActivated) {
            component.activateLocationComponent(
                LocationComponentActivationOptions.builder(context, style).build()
            )
        }
        component.isLocationComponentEnabled = true
        component.renderMode = RenderMode.COMPASS
        component.cameraMode = CameraMode.NONE
        if (animated) mainHandler.postDelayed({ recenterOnUser() }, 500)
    }

    fun setUserTracking(mode: UserTrackingMode) {
        userTrackingMode = mode
        if (!map.locationComponent.isLocationComponentActivated) showUserLocation(animated = false)
        // showUserLocation is a no-op when permission is missing or the style is null, leaving the
        // component un-activated; setting cameraMode then throws. The stored userTrackingMode is
        // re-applied by handleStyleLoaded once activation can succeed.
        if (!map.locationComponent.isLocationComponentActivated) return
        applyTrackingMode(mode)
        // Zoom in only on the user-initiated call; style-switch restores keep the current zoom.
        if (mode != UserTrackingMode.NONE) map.animateCamera(CameraUpdateFactory.zoomTo(17.0))
    }

    /** Applies the camera mode without touching zoom (also used to restore after style switches). */
    private fun applyTrackingMode(mode: UserTrackingMode) {
        val component = map.locationComponent
        if (!component.isLocationComponentActivated) return
        component.cameraMode = when (mode) {
            UserTrackingMode.NONE -> CameraMode.NONE
            UserTrackingMode.FOLLOW -> CameraMode.TRACKING
            UserTrackingMode.FOLLOW_WITH_HEADING -> CameraMode.TRACKING_COMPASS
        }
    }

    fun stopUserTracking() {
        userTrackingMode = UserTrackingMode.NONE
        if (map.locationComponent.isLocationComponentActivated) {
            map.locationComponent.cameraMode = CameraMode.NONE
        }
    }

    /** The most recent user location, or `null` before the first fix. */
    val userLocation: Coordinate?
        @SuppressLint("MissingPermission")
        get() {
            if (!map.locationComponent.isLocationComponentActivated) return null
            val location = map.locationComponent.lastKnownLocation ?: return null
            return Coordinate(location.latitude, location.longitude)
        }

    /** Animates the camera to the user's location. Does nothing until a location fix exists. */
    @SuppressLint("MissingPermission")
    fun recenterOnUser(zoom: Double = 17.0) {
        if (!map.locationComponent.isLocationComponentActivated) return
        val location = map.locationComponent.lastKnownLocation ?: return
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), zoom))
    }

    // --- Base style ---

    fun setStyleMode(mode: StyleMode) {
        styleMode = mode
        loadStyle()
    }

    fun setTheme(theme: MapTheme) {
        this.theme = theme
        loadStyle()
    }

    fun reloadStyle() = loadStyle()

    private fun loadStyle() {
        map.setStyle(Style.Builder().fromUri(StyleProvider.styleUrl(styleMode, theme))) { style ->
            handleStyleLoaded(style)
        }
    }

    /** An image registered in the current style, or `null`. `PlacePoint.nodeType` is the style icon name. */
    fun styleImage(named: String): Bitmap? = style?.getImage(named)

    /** Shows or hides the base map's own POI symbols and labels (best effort). */
    fun setBaseMapPOIsVisible(visible: Boolean) {
        baseMapPOIsVisible = visible
        applyBaseMapPOIVisibility()
    }

    private fun applyBaseMapPOIVisibility() {
        val style = this.style ?: return
        for (layer in style.layers) {
            if (layer !is SymbolLayer) continue
            val haystack = (layer.id + " " + (layer.sourceLayer ?: "")).lowercase()
            if (haystack.contains("poi")) {
                layer.setProperties(
                    PropertyFactory.visibility(if (baseMapPOIsVisible) Property.VISIBLE else Property.NONE)
                )
            }
        }
    }

    // --- Style-reload restore (internal) ---

    /**
     * Called whenever a style finishes loading: the initial load and every setStyleMode/setTheme
     * change. Re-renders all registered annotations into the new style, bottom-up so markers end up
     * on top, then re-applies the POI icons and user puck.
     */
    internal fun handleStyleLoaded(style: Style) {
        rasterTileSpecs.values.forEach { renderRasterTiles(style, it) }
        geoJsonOverlays.values.forEach { runCatching { renderGeoJsonOverlay(style, it) } }
        imageOverlays.values.forEach { renderImageOverlay(style, it) }
        polygons.values.forEach { renderPolygon(style, it) }
        circles.values.forEach { renderPolygon(style, it.polygon) }
        zonesById.values.forEach { renderZone(style, it) }
        heatmaps.values.forEach { renderHeatmap(style, it) }
        polylines.values.forEach { renderPolyline(style, it) }
        currentRoute?.let { route ->
            val highlighted = route.legs.firstOrNull { it.id == currentHighlightLegId }
            drawRoute(route, highlighted)
        }
        // Groups render before single markers so individual markers stay on top.
        markerGroups.values.forEach { renderMarkerGroup(style, it) }
        // Restores render at full size; the pop-in belongs to the marker's first appearance.
        markers.values.forEach { renderMarker(style, it.copy(popIn = false)) }
        if (!baseMapPOIsVisible) applyBaseMapPOIVisibility()
        if (!buildingsVisible) applyBuildingsVisibility()

        iconLoader.load(style)
        if (userLocationRequested) showUserLocation(animated = false)
        if (userTrackingMode != UserTrackingMode.NONE) applyTrackingMode(userTrackingMode)

        runHooks(styleLoadedHooks) { it(style) }

        onStyleLoadedHandler?.invoke()
        Log.i(logTag, "style loaded, annotations restored")
    }

    // --- Viewport ---

    fun isVisible(coordinate: Coordinate): Boolean =
        map.projection.visibleRegion.latLngBounds.contains(coordinate.toLatLng())

    // --- Snapshot ---

    /** Renders the current viewport to a Bitmap. Uses MapLibre's snapshotter, which re-fetches tiles. */
    fun snapshot(width: Int? = null, height: Int? = null, callback: (Bitmap?) -> Unit) {
        val w = width ?: mapView.width
        val h = height ?: mapView.height
        if (w <= 0 || h <= 0) {
            callback(null)
            return
        }
        val options = MapSnapshotter.Options(w, h)
            .withCameraPosition(map.cameraPosition)
        style?.uri?.let { options.withStyle(it) }
        val snapshotter = MapSnapshotter(context, options)
        activeSnapshotters.add(snapshotter)
        snapshotter.start(
            { snapshot ->
                activeSnapshotters.remove(snapshotter)
                callback(snapshot.bitmap)
            },
            { error ->
                activeSnapshotters.remove(snapshotter)
                Log.e(logTag, "snapshot failed: $error")
                callback(null)
            },
        )
    }

    // --- Events ---

    fun onTap(action: (Coordinate) -> Unit) { onTapHandler = action }
    fun onLongPress(action: (Coordinate) -> Unit) { onLongPressHandler = action }
    fun onMarkerTap(action: (Marker) -> Unit) { onMarkerTapHandler = action }
    fun onGroupItemTap(action: (String, MarkerGroup.Item) -> Unit) { onGroupItemTapHandler = action }
    fun onPlaceTap(action: (Coordinate, PlacePoint?) -> Unit) { onPlaceTapHandler = action }
    fun onRouteTap(action: (Coordinate, Route.Leg) -> Unit) { onRouteTapHandler = action }
    fun onPolylineTap(action: (Polyline) -> Unit) { onPolylineTapHandler = action }
    fun onPolygonTap(action: (Polygon) -> Unit) { onPolygonTapHandler = action }
    fun onCircleTap(action: (Circle) -> Unit) { onCircleTapHandler = action }
    fun onZoneTap(action: (Zone, Coordinate) -> Unit) { onZoneTapHandler = action }
    fun onGeoJsonTap(action: (GeoJsonOverlay, Coordinate) -> Unit) { onGeoJsonTapHandler = action }
    fun onBuildingTap(action: (Coordinate, BuildingFeature?) -> Unit) { onBuildingTapHandler = action }
    fun onCameraChange(action: (CameraChange) -> Unit) { onCameraChangeHandler = action }
    fun onMapIdle(action: (CameraPosition) -> Unit) { onMapIdleHandler = action }
    fun onStyleLoaded(action: () -> Unit) { onStyleLoadedHandler = action }

    /** A draggable marker was picked up (marker id, position). */
    fun onMarkerDragStart(action: (String, Coordinate) -> Unit) { onMarkerDragStartHandler = action }

    /** A dragged marker moved (fires continuously). */
    fun onMarkerDrag(action: (String, Coordinate) -> Unit) { onMarkerDragHandler = action }

    /** A dragged marker was dropped at its final position. */
    fun onMarkerDragEnd(action: (String, Coordinate) -> Unit) { onMarkerDragEndHandler = action }

    // --- Listeners ---

    @SuppressLint("ClickableViewAccessibility")
    private fun attachListeners() {
        map.addOnMapClickListener { latLng ->
            dispatchMapTap(latLng)
            true
        }
        map.addOnMapLongClickListener { latLng ->
            // A long-press on a draggable marker picks it up; otherwise extension features get
            // first refusal, then it is a plain long-press.
            if (!startMarkerDragIfHit(latLng)) {
                val coordinate = latLng.toCoordinate()
                val point = map.projection.toScreenLocation(latLng)
                val consumed = longPressInterceptors.toList().any { interceptor ->
                    try {
                        interceptor(coordinate, point)
                    } catch (e: Exception) {
                        Log.e(logTag, "long-press interceptor failed: ${e.message}", e)
                        false
                    }
                }
                if (!consumed) onLongPressHandler?.invoke(coordinate)
            }
            true
        }
        // While a marker is being dragged, touch events move it instead of panning the map.
        mapView.setOnTouchListener { _, event -> handleDragTouch(event) }
        map.addOnCameraMoveStartedListener { reason -> lastCameraMoveReason = reason }
        map.addOnCameraMoveListener {
            val byGesture = lastCameraMoveReason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE
            runHooks(cameraMoveHooks) { it(byGesture) }
            if (byGesture) {
                onCameraChangeHandler?.invoke(
                    CameraChange(
                        center = camera.center, zoom = camera.zoom,
                        heading = camera.heading, pitch = camera.pitch,
                    )
                )
            }
        }
        map.addOnCameraIdleListener {
            runHooks(cameraIdleHooks) { it() }
            onMapIdleHandler?.invoke(camera)
        }
    }

    // --- Marker dragging ---

    /** Starts a drag when the long-press landed on a draggable marker. Returns whether it did. */
    private fun startMarkerDragIfHit(latLng: LatLng): Boolean {
        val draggableLayerIds = markers.values.filter { it.draggable }.map { AnnotationId.markerLayer(it.id) }
        if (draggableLayerIds.isEmpty()) return false
        val point = map.projection.toScreenLocation(latLng)
        for (feature in query(point, draggableLayerIds)) {
            val id = feature.getStringPropertyOrNull(FeatureProp.ID) ?: continue
            if (!markers.containsKey(id)) continue
            markerAnimators.remove(id)?.cancel()
            draggingMarkerId = id
            map.uiSettings.isScrollGesturesEnabled = false
            // End MapLibre's in-progress gesture cleanly: its detector started tracking the touch
            // stream that produced this long-press and would otherwise never see an UP/CANCEL.
            // onTouchEvent (not dispatchTouchEvent) deliberately bypasses our own OnTouchListener.
            val now = SystemClock.uptimeMillis()
            val cancelEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            mapView.onTouchEvent(cancelEvent)
            cancelEvent.recycle()
            onMarkerDragStartHandler?.invoke(id, latLng.toCoordinate())
            return true
        }
        return false
    }

    /** Consumes touches while a marker is being dragged; otherwise lets the map handle them. */
    private fun handleDragTouch(event: MotionEvent): Boolean {
        val id = draggingMarkerId ?: return false
        val coordinate = map.projection.fromScreenLocation(PointF(event.x, event.y)).toCoordinate()
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                moveMarkerGeometry(id, coordinate, null)
                markers[id]?.let { markers[id] = it.copy(coordinate = coordinate) }
                onMarkerDragHandler?.invoke(id, coordinate)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                moveMarkerGeometry(id, coordinate, null)
                markers[id]?.let { markers[id] = it.copy(coordinate = coordinate) }
                draggingMarkerId = null
                map.uiSettings.isScrollGesturesEnabled = options.gestures.scroll
                onMarkerDragEndHandler?.invoke(id, coordinate)
            }
        }
        return true
    }

    // --- Tap dispatch ---

    /**
     * Routes a tap to exactly one handler, most specific first: cluster -> group item -> marker ->
     * GeoJSON overlay -> base-map POI -> route leg -> polyline -> zone -> circle -> polygon ->
     * building -> bare map.
     */
    private fun dispatchMapTap(latLng: LatLng) {
        val coord = latLng.toCoordinate()
        val point = map.projection.toScreenLocation(latLng)

        // 0. Extension features (measurement, area highlight, navigation, ...) get first refusal.
        for (interceptor in tapInterceptors.toList()) {
            val consumed = try {
                interceptor(coord, point)
            } catch (e: Exception) {
                Log.e(logTag, "tap interceptor failed: ${e.message}", e)
                false
            }
            if (consumed) return
        }

        // 1. Cluster: zoom to expand.
        if (expandClusterIfTapped(point)) return

        // 2. Marker-group item.
        onGroupItemTapHandler?.let { handler ->
            for (feature in query(point, markerGroups.keys.map { AnnotationId.groupSymbols(it) })) {
                val groupId = feature.getStringPropertyOrNull(GroupAttribute.GROUP)
                val itemId = feature.getStringPropertyOrNull(GroupAttribute.ITEM)
                val item = markerGroups[groupId]?.items?.firstOrNull { it.id == itemId }
                if (groupId != null && item != null) {
                    handler(groupId, item)
                    return
                }
            }
        }

        // 3. Single marker.
        onMarkerTapHandler?.let { handler ->
            for (feature in query(point, markers.keys.map { AnnotationId.markerLayer(it) })) {
                val marker = markers[feature.getStringPropertyOrNull(FeatureProp.ID)]
                if (marker != null) {
                    handler(marker)
                    return
                }
            }
        }

        // 4. GeoJSON overlay.
        if (geoJsonOverlays.isNotEmpty()) {
            val overlayId = geoJsonOverlayHit(point)
            if (overlayId != null) {
                val overlay = geoJsonOverlays[overlayId]
                if (onGeoJsonTapHandler != null && overlay != null) onGeoJsonTapHandler?.invoke(overlay, coord)
                else onTapHandler?.invoke(coord)
                return
            }
        }

        // 5. Base-map POI (the style's own symbols carry decodable place attributes).
        onPlaceTapHandler?.let { handler ->
            for (feature in map.queryRenderedFeatures(point)) {
                val place = decodePlacePoint(feature) ?: continue
                handler(coord, place)
                return
            }
        }

        // 6. Route leg.
        onRouteTapHandler?.let { handler ->
            val route = currentRoute
            if (route != null) {
                for (feature in query(point, routeLineIds.map { AnnotationId.lineLayer(it) })) {
                    val id = feature.getStringPropertyOrNull(FeatureProp.ID) ?: continue
                    val leg = route.legs.firstOrNull { AnnotationId.ROUTE_LINE_PREFIX + it.id == id }
                    if (leg != null) {
                        handler(coord, leg)
                        return
                    }
                }
            }
        }

        // 7. Custom polyline.
        onPolylineTapHandler?.let { handler ->
            for (feature in query(point, polylines.keys.map { AnnotationId.lineLayer(it) })) {
                val polyline = polylines[feature.getStringPropertyOrNull(FeatureProp.ID)]
                if (polyline != null) {
                    handler(polyline)
                    return
                }
            }
        }

        // 8. Zone (matched by the tapped fill feature).
        onZoneTapHandler?.let { handler ->
            for (feature in query(point, zonesById.keys.map { AnnotationId.zoneFill(it) })) {
                val zone = zonesById[feature.getStringPropertyOrNull(FeatureProp.ZONE)]
                if (zone != null) {
                    handler(zone, coord)
                    return
                }
            }
        }

        // 9. Circle (renders through the polygon pipeline under a prefixed id).
        onCircleTapHandler?.let { handler ->
            for (feature in query(point, circles.keys.map { AnnotationId.polygonFill(AnnotationId.CIRCLE_PREFIX + it) })) {
                val id = feature.getStringPropertyOrNull(FeatureProp.ID)?.removePrefix(AnnotationId.CIRCLE_PREFIX)
                val circle = circles[id]
                if (circle != null) {
                    handler(circle)
                    return
                }
            }
        }

        // 10. Custom polygon.
        onPolygonTapHandler?.let { handler ->
            for (feature in query(point, polygons.keys.map { AnnotationId.polygonFill(it) })) {
                val polygon = polygons[feature.getStringPropertyOrNull(FeatureProp.ID)]
                if (polygon != null) {
                    handler(polygon)
                    return
                }
            }
        }

        // 11. Base-map building polygon.
        onBuildingTapHandler?.let { handler ->
            val buildingLayerIds = style?.layers?.filterIsInstance<FillExtrusionLayer>()?.map { it.id } ?: emptyList()
            val features = query(point, buildingLayerIds)
            val feature = features.firstOrNull()
            if (feature != null) {
                handler(coord, BuildingFeature(feature.id()))
                return
            }
        }

        // 12. Geometric zone fallback, then the bare map.
        onZoneTapHandler?.let { handler ->
            val zone = zonesById.values.firstOrNull { it.contains(coord) }
            if (zone != null) {
                handler(zone, coord)
                return
            }
        }
        onTapHandler?.invoke(coord)
    }

    private fun query(point: PointF, layerIds: List<String>): List<Feature> {
        if (layerIds.isEmpty()) return emptyList()
        return map.queryRenderedFeatures(point, *layerIds.toTypedArray())
    }

    /** Returns the id of a GeoJSON overlay with a rendered feature at the tapped point, if any. */
    private fun geoJsonOverlayHit(point: PointF): String? {
        for (id in geoJsonOverlays.keys) {
            val layerIds = listOf(
                AnnotationId.geoJsonFill(id), AnnotationId.geoJsonLine(id), AnnotationId.geoJsonCircle(id),
            ).filter { style?.getLayer(it) != null }
            if (layerIds.isEmpty()) continue
            if (query(point, layerIds).isNotEmpty()) return id
        }
        return null
    }

    /** If the tap hit a cluster, animates to the cluster's expansion zoom. Returns whether consumed. */
    private fun expandClusterIfTapped(point: PointF): Boolean {
        if (markerGroups.isEmpty()) return false
        for (groupId in markerGroups.keys) {
            val clusterLayer = AnnotationId.groupClusters(groupId)
            if (style?.getLayer(clusterLayer) == null) continue
            val hits = query(point, listOf(clusterLayer))
            val cluster = hits.firstOrNull { it.hasProperty("point_count") } ?: continue
            val source = style?.getSourceAs<GeoJsonSource>(AnnotationId.groupSource(groupId)) ?: continue
            val target = cluster.geometry() as? Point ?: continue
            val expansion = runCatching { source.getClusterExpansionZoom(cluster).toDouble() }.getOrNull()
            val zoom = maxOf(expansion ?: (camera.zoom + 1), camera.zoom + 1)
            map.animateCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(target.latitude(), target.longitude()), zoom + 0.3)
            )
            return true
        }
        return false
    }

    private fun decodePlacePoint(feature: Feature): PlacePoint? {
        if (feature.geometry()?.type() != "Point") return null
        val props = feature.properties() ?: return null
        if (!props.has("id")) return null
        return runCatching { gson.fromJson(props, PlacePoint::class.java) }.getOrNull()
    }

    // --- Debug ---

    fun logLayers() {
        val layers = style?.layers ?: emptyList()
        Log.d(logTag, "${layers.size} layers")
        layers.forEach { Log.d(logTag, "layer ${it.id}") }
    }

    // --- Private helpers ---

    private fun mlCamera(position: CameraPosition): MlCameraPosition =
        MlCameraPosition.Builder()
            .target(position.center.toLatLng())
            .zoom(position.zoom)
            .tilt(position.pitch)
            .bearing(position.heading)
            .build()

    private fun callback(completion: (() -> Unit)?): MapLibreMap.CancelableCallback? {
        completion ?: return null
        return object : MapLibreMap.CancelableCallback {
            override fun onCancel() = completion()
            override fun onFinish() = completion()
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    internal fun onDestroy() {
        runHooks(destroyHooks) { it() }
        cancelAllMarkerAnimators()
        stopTrackPlayback()
        // Kill in-flight addRoute coroutines so their callbacks can't touch the torn-down map.
        scope.cancel()
        activeSnapshotters.forEach { runCatching { it.cancel() } }
        activeSnapshotters.clear()
        mainHandler.removeCallbacksAndMessages(null)
    }

    /** A registered custom raster tile layer (kept for style-switch restore). */
    private data class RasterTileSpec(
        val id: String,
        val urlTemplate: String,
        val opacity: Double,
        val tileSize: Int,
    )
}

/** Reads a string property from a queried feature, or `null` if absent. */
private fun Feature.getStringPropertyOrNull(key: String): String? =
    if (hasProperty(key)) getStringProperty(key) else null
