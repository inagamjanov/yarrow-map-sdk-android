// Imperative API over the MapLibre map: camera, compass, fitting and padding, markers, marker groups,
// shapes, zones, overlays, routes, user location, style, events and tap dispatch. Port of the iOS
// SDK's Map/YarrowMapController.swift. No MapLibre type appears in the public interface.
// Annotations live in registries and get re-rendered after every base style change, since a style
// swap drops all runtime layers.
//
// Extension plumbing (internal). Features that live in their own files
// (`YarrowMapController+<Feature>.kt`, mirroring the iOS SDK's Swift extensions) are extension
// functions in this package. They keep per-controller state in a holder from `feature(Key::class) {
// State() }` and plug into the controller through the hook lists below instead of editing the
// dispatch code. Hooks run on the main thread, in registration order; a failing hook is logged and
// skipped.
//
//   Style       styleLoadingHooks      first on every style load, before the SDK restores its own
//                                      annotations: layers that go under everything (imagery names)
//               styleLoadedHooks       after the restore (markers on top), before onStyleLoaded
//               lateStyleLoadedHooks   after styleLoadedHooks: layers that end on top of everything
//                                      the SDK draws (the navigation route and puck)
//   Taps        tapInterceptors        consulted first on every tap; `true` consumes it
//               labelTapInterceptors   after the cluster, group-item and marker steps, before
//                                      GeoJSON overlays and base-map POIs (admin-area names)
//               placeTapExclusions     a tapped point feature for which one returns `true` is never
//                                      a POI (admin-area labels)
//   Gestures    longPressInterceptors  every long press that did not pick up a marker; `true` consumes
//   Camera      cameraCommandHooks     first in every controller call that moves the camera (zoom,
//                                      animate, fly, fit, padding, tracking, cluster zoom, pan-bounds
//                                      clamp), e.g. to stop a camera animation a feature runs itself
//               cameraMoveHooks        every camera frame; the flag says whether a gesture moved it
//               cameraIdleHooks        whenever the camera comes to rest
//               idleActions            one-shot actions for the next time the map settles: camera
//                                      still, tiles loaded (MapLibre's did-become-idle)
//   Annotations markerAddedHooks       after addMarker / addMarkerGroup drew new layers on top
//               clearAllHooks          at the end of clearAll()
//               routeMarkerStyleHooks  after routeMarkerStyle changed
//   Lifecycle   destroyHooks           first when the map view is torn down
//
// Internal accessors for those files: `map`, `mapView`, `style`, `scope`, `context`, `mainHandler`,
// `density`, `options`, the registries `markers` / `markerGroups`, the drawn route (`currentRoute`,
// `routePointIds`), `cameraFitting`, the content inset (`cameraPadding`, `usesAutomaticContentInset`,
// `automaticContentInset`, `restoreAutomaticContentInset`), the user-location state
// (`showsUserLocation`, `userTrackingMode`, `setUserTrackingMode`), `markerScale`, `buildingHit`,
// `geoJsonOverlayHit`, `hasBuildingTapHandler` and `popInMarker` (annotations/Marker.kt).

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
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnCancel
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponent
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.engine.LocationEngine
import org.maplibre.android.location.engine.LocationEngineDefault
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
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
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.PlaceAttributes
import uz.yarrow.map_sdk.model.PlacePoint
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.service.StyleProvider
import uz.yarrow.map_sdk.support.YarrowResult
import uz.yarrow.map_sdk.support.getOrNullAt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import org.maplibre.android.camera.CameraPosition as MlCameraPosition

class YarrowMapController internal constructor(
    internal val mapView: MapView,
    internal val map: MapLibreMap,
    styleMode: StyleMode,
    theme: MapTheme,
    internal val options: MapViewOptions,
    internal val iconLoader: IconLoader,
    /** The style URL the map launched with (YarrowMapView loads it before the controller exists). */
    launchStyleUrl: String = StyleProvider.styleUrl(styleMode, theme),
) {

    internal val context: Context = mapView.context
    private val logTag = "YarrowSDK-Controller"
    private val gson = Gson()
    internal val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    internal val mainHandler = Handler(Looper.getMainLooper())

    /** Screen density: dp (iOS points) to pixels. */
    internal val density: Float = context.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f

    /** Screen scale for marker images drawn in code (iOS `markerScale`). */
    internal val markerScale: Float
        get() = density

    // --- Extension plumbing (internal; see the file header) ---

    private val featureStates = HashMap<kotlin.reflect.KClass<*>, Any>()

    /** The per-controller state object of a feature, created on first use. */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> feature(key: kotlin.reflect.KClass<T>, create: () -> T): T =
        featureStates.getOrPut(key) { create() } as T

    /** The per-controller state object of a feature, or `null` if it was never created. */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> featureOrNull(key: kotlin.reflect.KClass<T>): T? = featureStates[key] as T?

    /** Run first on every style load, before the SDK restores its annotations (layers under everything). */
    internal val styleLoadingHooks = mutableListOf<(Style) -> Unit>()

    /** Run after every style load (initial and each style / theme switch), after the built-in annotations are restored, before `onStyleLoaded`. */
    internal val styleLoadedHooks = mutableListOf<(Style) -> Unit>()

    /** Run after [styleLoadedHooks]: layers that must end on top of everything the SDK draws (navigation). */
    internal val lateStyleLoadedHooks = mutableListOf<(Style) -> Unit>()

    /** Consulted first on every map tap; the first interceptor that returns `true` consumes the tap. */
    internal val tapInterceptors = mutableListOf<(coordinate: Coordinate, point: PointF) -> Boolean>()

    /**
     * Consulted after the cluster, group-item and marker steps of a tap, before GeoJSON overlays and
     * base-map POIs, with every rendered feature under the tap; `true` consumes the tap.
     */
    internal val labelTapInterceptors =
        mutableListOf<(coordinate: Coordinate, point: PointF, features: List<Feature>) -> Boolean>()

    /** A tapped point feature for which any of these returns `true` is never offered to `onPlaceTap`. */
    internal val placeTapExclusions = mutableListOf<(Feature) -> Boolean>()

    /** Consulted on every long-press that did not pick up a draggable marker; `true` consumes it. */
    internal val longPressInterceptors = mutableListOf<(coordinate: Coordinate, point: PointF) -> Boolean>()

    /** Run first by every controller call that moves the camera. */
    internal val cameraCommandHooks = mutableListOf<() -> Unit>()

    /** Run on every camera move; the flag says whether a user gesture moved it. */
    internal val cameraMoveHooks = mutableListOf<(byGesture: Boolean) -> Unit>()

    /** Run whenever the camera comes to rest. */
    internal val cameraIdleHooks = mutableListOf<() -> Unit>()

    /** One-shot actions for the next time the map settles: camera still, tiles loaded. */
    internal val idleActions = mutableListOf<() -> Unit>()

    /** Run after `addMarker` / `addMarkerGroup` drew new layers on top of the style. */
    internal val markerAddedHooks = mutableListOf<() -> Unit>()

    /** Run at the end of `clearAll()`, after the built-in annotations are gone. */
    internal val clearAllHooks = mutableListOf<() -> Unit>()

    /** Run after `routeMarkerStyle` changed (and the drawn route was redrawn with it). */
    internal val routeMarkerStyleHooks = mutableListOf<() -> Unit>()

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

    /** Whether any interceptor consumes the event (failures count as "not consumed"). */
    private inline fun <H> intercepted(hooks: List<H>, consume: (H) -> Boolean): Boolean {
        for (hook in hooks.toList()) {
            val consumed = try {
                consume(hook)
            } catch (e: Exception) {
                Log.e(logTag, "interceptor failed: ${e.message}", e)
                false
            }
            if (consumed) return true
        }
        return false
    }

    private fun runCameraCommandHooks() = runHooks(cameraCommandHooks) { it() }

    /** Palette for the non-highlighted legs of a multi-route result. */
    private val routeColors = listOf("#C68EFD", "#9FB3DF", "#B2A5FF")
    private val highlightColor = "#FE6D00"

    // Annotation registries: the source of truth. A style swap removes all runtime layers;
    // handleStyleLoaded re-renders everything from these. Markers and groups are internal so a drag
    // can move an entry (YarrowMapController+MarkerDrag.kt).
    internal val markers = LinkedHashMap<String, Marker>()
    private val polylines = LinkedHashMap<String, Polyline>()
    private val polygons = LinkedHashMap<String, Polygon>()
    private val circles = LinkedHashMap<String, Circle>()
    internal val markerGroups = LinkedHashMap<String, MarkerGroup>()

    /** The groups' ids in the order they were (last) added: the order their layers are stacked in. */
    private val markerGroupOrder = mutableListOf<String>()
    private val zonesById = LinkedHashMap<String, Zone>()
    private val geoJsonOverlays = LinkedHashMap<String, GeoJsonOverlay>()
    private val heatmaps = LinkedHashMap<String, Heatmap>()
    private val imageOverlays = LinkedHashMap<String, ImageOverlay>()
    private val rasterTileSpecs = LinkedHashMap<String, RasterTileSpec>()

    /** Draggable markers and the drag in progress (YarrowMapController+MarkerDrag.kt). */
    internal val markerDrag = MarkerDragState()
    private val markerDragTouch = MarkerDragTouchHandler(this)

    // Marker dynamics: glide animators and track playback.
    private val markerAnimators = HashMap<String, ValueAnimator>()
    private var trackAnimator: ValueAnimator? = null
    private var buildingsVisible = true

    // Route state (drawn route + its highlight), kept for restore and leg-tap resolution.
    /** The route drawn with `drawRoute` / `addRoute`, or `null`. */
    internal var currentRoute: Route? = null
        private set
    private var currentHighlightLegId: Int? = null
    private val routeLineIds = mutableSetOf<String>()
    private val routePointIdSet = mutableSetOf<String>()

    /** The ids of the markers `drawRoute` put on the drawn route (origin, stops, destination). */
    internal val routePointIds: Set<String>
        get() = routePointIdSet

    private var baseMapPOIsVisible = true
    private var panBounds: BBox? = null
    private val activeSnapshotters = mutableSetOf<MapSnapshotter>()

    // User location.
    private var userLocationRequested = false

    /** A tracking mode asked for before the puck could show (no style or permission yet), and its zoom. */
    private var pendingTracking: PendingTracking? = null

    private data class PendingTracking(val mode: UserTrackingMode, val zoom: Double?)

    /**
     * The location source behind the puck instead of the device's (`setSimulatedUserLocation`);
     * `null` uses MapLibre's own.
     */
    internal var locationEngineOverride: LocationEngine? = null
        private set

    // Camera padding (the content inset) and the logo.
    /** The camera padding last set through `setCameraPadding`. */
    internal var cameraPadding: MapPadding = MapPadding.ZERO
        private set

    /**
     * Whether the camera still uses the automatic inset (the part of the map under the system bars):
     * nothing has called `setCameraPadding`, or navigation handed the inset back.
     */
    internal var usesAutomaticContentInset = true
        private set

    /** The part of the map view under the system bars and display cutout, in pixels (iOS `safeAreaInsets`). */
    internal var automaticContentInset: MapPadding = MapPadding.ZERO
        private set

    /** The inset the camera centers in: the camera padding, or the automatic inset. */
    internal val contentInset: MapPadding
        get() = if (usesAutomaticContentInset) automaticContentInset else cameraPadding

    private var logoPlacement: LogoPlacement = LogoPlacement.Standard
    private val logoLayoutState = MutableStateFlow(LogoLayout(0, 0))

    /** Where YarrowMapView draws the Yarrow logo. */
    internal val logoLayout: StateFlow<LogoLayout> = logoLayoutState.asStateFlow()

    private var destroyed = false
    private val insetListener = ViewTreeObserver.OnGlobalLayoutListener { refreshAutomaticContentInset() }

    /** Keeps [insetListener] on the window the map view is attached to (Compose may re-attach it). */
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            view.viewTreeObserver.addOnGlobalLayoutListener(insetListener)
            refreshAutomaticContentInset()
        }

        override fun onViewDetachedFromWindow(view: View) {
            view.viewTreeObserver.removeOnGlobalLayoutListener(insetListener)
        }
    }
    private val didBecomeIdleListener = MapView.OnDidBecomeIdleListener { runIdleActions() }

    var styleMode: StyleMode = styleMode
        private set

    /** The active light/dark theme. Change it with [setTheme]. */
    var theme: MapTheme = theme
        private set

    /** The style URL last requested; the same URL is never reloaded by a style or theme change. */
    internal var currentStyleUrl: String = launchStyleUrl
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
    private var onBearingChangeHandler: ((CameraOrientation) -> Unit)? = null

    /** The orientation last delivered to `onBearingChange`, to deliver only real changes. */
    private var lastOrientation: CameraOrientation? = null
    private var onMapIdleHandler: ((CameraPosition) -> Unit)? = null
    private var onStyleLoadedHandler: (() -> Unit)? = null

    // The 2.0 drag callbacks of `Marker.draggable` markers (YarrowMapController+MarkerDrag.kt).
    internal var onMarkerDragStartHandler: ((String, Coordinate) -> Unit)? = null
        private set
    internal var onMarkerDragMoveHandler: ((String, Coordinate) -> Unit)? = null
        private set
    internal var onMarkerDragEndHandler: ((String, Coordinate) -> Unit)? = null
        private set

    init {
        attachListeners()
        refreshAutomaticContentInset()
        updateLogoLayout()
        Log.i(logTag, "initialized")
    }

    init {
        // Admin-area names, label taps and the area highlight (YarrowMapController+AdminAreaLabels.kt).
        installAdminAreas()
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

    /**
     * The map's rotation, in degrees clockwise from north (0 = north up), whatever turned it: a
     * gesture, a camera move, follow-with-heading or navigation. Rotate a compass needle by
     * `-bearing`; [onBearingChange] reports changes.
     */
    val bearing: Double
        get() = map.cameraPosition.bearing

    /** The camera tilt, in degrees (0 = looking straight down). */
    val pitch: Double
        get() = map.cameraPosition.tilt

    /** The current bearing and pitch. */
    val orientation: CameraOrientation
        get() = map.cameraPosition.let { CameraOrientation(it.bearing, it.tilt) }

    /** The coordinate bounds of the currently visible map region. */
    val visibleBounds: BBox
        get() {
            val bounds = map.projection.visibleRegion.latLngBounds
            return BBox(
                minLatitude = bounds.latitudeSouth, minLongitude = bounds.longitudeWest,
                maxLatitude = bounds.latitudeNorth, maxLongitude = bounds.longitudeEast,
            )
        }

    /** Animates one zoom level in. Keeps following the user while tracking. */
    fun zoomIn() {
        zoomTo(map.cameraPosition.zoom + 1)
    }

    /** Animates one zoom level out. Keeps following the user while tracking. */
    fun zoomOut() {
        zoomTo(map.cameraPosition.zoom - 1)
    }

    /** Animates to a zoom level, keeping the center. Keeps following the user while tracking. */
    fun setZoom(level: Double) {
        zoomTo(level)
    }

    private fun zoomTo(level: Double) {
        runCameraCommandHooks()
        val tracking = trackingLocationComponent()
        if (tracking != null) {
            tracking.zoomWhileTracking(level, ANIMATION_MS.toLong())
        } else {
            map.easeCamera(CameraUpdateFactory.zoomTo(level), ANIMATION_MS)
        }
    }

    /** Animates the center and zoom (0.3 s). */
    fun animateCamera(to: Coordinate, zoom: Double) {
        runCameraCommandHooks()
        map.easeCamera(CameraUpdateFactory.newLatLngZoom(to.toLatLng(), zoom), ANIMATION_MS)
    }

    /**
     * Eases to a full camera position (center, zoom, pitch, heading) over [durationMs], then calls
     * [completion], also when another move or a gesture cuts the animation short. `0` jumps.
     */
    fun animateCamera(to: CameraPosition, durationMs: Int = 800, completion: (() -> Unit)? = null) {
        runCameraCommandHooks()
        moveOrEase(CameraUpdateFactory.newCameraPosition(mlCamera(to)), durationMs, completion)
    }

    /** Animates to a camera position along a flight arc (zooming out mid-way on long moves). */
    fun flyTo(to: CameraPosition, durationMs: Int = 1400, completion: (() -> Unit)? = null) {
        runCameraCommandHooks()
        val update = CameraUpdateFactory.newCameraPosition(mlCamera(to))
        if (durationMs > 0) map.animateCamera(update, durationMs, callback(completion))
        else map.moveCamera(update, callback(completion))
    }

    fun setCamera(position: CameraPosition, animated: Boolean = true) {
        runCameraCommandHooks()
        moveOrEase(CameraUpdateFactory.newCameraPosition(mlCamera(position)), if (animated) ANIMATION_MS else 0, null)
    }

    /**
     * Turns the map north-up and flat again (bearing 0, pitch 0), keeping the center and zoom: the
     * compass button's action.
     *
     * Follow-with-heading would turn the map straight back, so it drops to plain following: the
     * camera keeps tracking the user's position, north-up (update a button that shows the tracking
     * mode). Plain following survives the reset.
     */
    @SuppressLint("MissingPermission")
    @JvmOverloads
    fun resetNorth(animated: Boolean = true) {
        runCameraCommandHooks()
        val tracking = trackingLocationComponent()
        if (tracking != null && tracking.lastKnownLocation != null) {
            // Re-enter plain tracking with a transition to bearing 0 and pitch 0: it keeps following
            // where a camera animation would end tracking.
            tracking.cameraMode = CameraMode.NONE
            tracking.setCameraMode(CameraMode.TRACKING, if (animated) RESET_TILT_MS.toLong() else 0L, null, 0.0, 0.0, null)
            return
        }
        val current = map.cameraPosition
        val level = MlCameraPosition.Builder()
            .target(current.target).zoom(current.zoom).bearing(0.0).tilt(0.0)
            .build()
        val duration = if (!animated) 0 else if (current.tilt >= 0.5) RESET_TILT_MS else ANIMATION_MS
        moveOrEase(CameraUpdateFactory.newCameraPosition(level), duration, null)
    }

    /** Sets the camera pitch (tilt), in degrees, keeping the center, zoom and bearing. */
    fun setPitch(degrees: Double, animated: Boolean = true) {
        runCameraCommandHooks()
        val current = map.cameraPosition
        val position = MlCameraPosition.Builder()
            .target(current.target).zoom(current.zoom).bearing(current.bearing).tilt(degrees)
            .build()
        moveOrEase(CameraUpdateFactory.newCameraPosition(position), if (animated) ANIMATION_MS else 0, null)
    }

    // --- Camera fitting ---

    /**
     * Moves the camera to fit a bounding box on screen, inset by [padding] (pixels). An uneven
     * padding (a sheet at the bottom, controls at the top) frames the box in the middle of the part
     * of the screen the padding leaves clear, not in the middle of the screen. The padding is
     * transient: the next zoom or recenter keeps using only the persistent camera padding.
     */
    fun fitBounds(bounds: BBox, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null) {
        runCameraCommandHooks()
        val camera = cameraFitting(bounds, padding)
        moveOrEase(CameraUpdateFactory.newCameraPosition(camera), if (animated) FIT_MS else 0, completion)
    }

    /** Moves the camera to fit the given coordinates. Does nothing when the list is empty. */
    fun fitCoordinates(coordinates: List<Coordinate>, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null) {
        val box = BBox.containing(coordinates) ?: return
        fitBounds(box, padding, animated, completion)
    }

    /** Moves the camera to fit every leg of a route. */
    fun fitRoute(route: Route, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null) {
        fitCoordinates(route.legs.flatMap { it.coordinates }, padding, animated, completion)
    }

    /**
     * The camera that fits [bounds] inside the viewport inset by [padding] and the content inset,
     * centered in that inset viewport. MapLibre sizes the zoom for the padding but returns the
     * bounds' center, which the camera then puts in the middle of the content-inset screen; the
     * center is moved by half the padding's imbalance (Web Mercator at the fitted zoom, turned by the
     * bearing). The fit padding is not put in the camera: it would stay in MapLibre's camera state,
     * so the next zoom or recenter would jump by it.
     */
    internal fun cameraFitting(bounds: BBox, padding: MapPadding): MlCameraPosition {
        val inset = contentInset
        val total = intArrayOf(
            padding.leading + inset.leading, padding.top + inset.top,
            padding.trailing + inset.trailing, padding.bottom + inset.bottom,
        )
        val now = map.cameraPosition
        val latLngBounds = LatLngBounds.from(bounds.maxLatitude, bounds.maxLongitude, bounds.minLatitude, bounds.minLongitude)
        val fitted = map.getCameraForLatLngBounds(latLngBounds, total, now.bearing, now.tilt) ?: return now
        val target = fitted.target ?: return now
        val center = center(
            target.toCoordinate(),
            offsetX = (padding.leading - padding.trailing) / 2.0 / density,
            offsetY = (padding.top - padding.bottom) / 2.0 / density,
            zoom = fitted.zoom,
            heading = now.bearing,
        )
        return MlCameraPosition.Builder()
            .target(center.toLatLng()).zoom(fitted.zoom).bearing(now.bearing).tilt(now.tilt)
            .build()
    }

    /**
     * Sets persistent camera padding, in pixels. Shifts the visual center so camera framing lands in
     * the uncovered part of the screen, e.g. above a bottom sheet; the map moves with it right away
     * (eased over 0.3 s with [animated]). Replaces the automatic inset of the system bars. Only the
     * camera shifts: the Yarrow logo stays pinned to the bottom corner.
     */
    fun setCameraPadding(padding: MapPadding, animated: Boolean = false) {
        runCameraCommandHooks()
        cameraPadding = padding
        usesAutomaticContentInset = false
        applyContentInset(padding, animated)
        updateLogoLayout()
    }

    /**
     * Gives the content inset back to the automatic one (the part of the map under the system bars),
     * the state of a map whose host never called `setCameraPadding`. Used when navigation ends.
     */
    internal fun restoreAutomaticContentInset(animated: Boolean) {
        runCameraCommandHooks()
        cameraPadding = MapPadding.ZERO
        usesAutomaticContentInset = true
        applyContentInset(automaticContentInset, animated)
        updateLogoLayout()
    }

    /** Puts [inset] in the camera: following the user keeps following, else the map shifts to it. */
    private fun applyContentInset(inset: MapPadding, animated: Boolean) {
        val pixels = doubleArrayOf(inset.leading.toDouble(), inset.top.toDouble(), inset.trailing.toDouble(), inset.bottom.toDouble())
        val tracking = trackingLocationComponent()
        when {
            tracking != null -> tracking.paddingWhileTracking(pixels, if (animated) ANIMATION_MS.toLong() else 0L)
            animated -> map.easeCamera(CameraUpdateFactory.paddingTo(pixels), ANIMATION_MS)
            else -> map.moveCamera(CameraUpdateFactory.paddingTo(pixels))
        }
    }

    /**
     * The automatic inset: the part of the map view under the system bars and the display cutout
     * (never the keyboard), as UIKit's safe area. Re-read on every layout pass of the window.
     */
    private fun refreshAutomaticContentInset() {
        if (destroyed) return
        val insets = ViewCompat.getRootWindowInsets(mapView) ?: return
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val root = mapView.rootView ?: return
        if (mapView.width <= 0 || mapView.height <= 0) return
        val location = IntArray(2)
        mapView.getLocationInWindow(location)
        val left = (bars.left - location[0]).coerceIn(0, mapView.width)
        val top = (bars.top - location[1]).coerceIn(0, mapView.height)
        val right = (location[0] + mapView.width - (root.width - bars.right)).coerceIn(0, mapView.width)
        val bottom = (location[1] + mapView.height - (root.height - bars.bottom)).coerceIn(0, mapView.height)
        val inset = MapPadding(top = top, leading = left, bottom = bottom, trailing = right)
        if (inset == automaticContentInset) return
        automaticContentInset = inset
        if (usesAutomaticContentInset) applyContentInset(inset, animated = false)
        updateLogoLayout()
    }

    /**
     * Places the Yarrow logo in the map's bottom-left corner, e.g. [LogoPlacement.BelowFloatingCard]
     * to keep it in plain sight in the strip a floating bottom card leaves above the screen bottom.
     * Kept through camera padding changes, like the default placement.
     */
    fun setLogoPlacement(placement: LogoPlacement) {
        logoPlacement = placement
        updateLogoLayout()
    }

    private fun updateLogoLayout() {
        logoLayoutState.value = logoLayout(logoPlacement, contentInset, automaticContentInset, usesAutomaticContentInset, density)
    }

    // --- Camera constraints ---

    /** Restricts the zoom level to a range. The SDK default is 4..19. */
    fun setZoomLimits(min: Double, max: Double) {
        options.minZoom = min
        options.maxZoom = max
        map.setMinZoomPreference(min)
        map.setMaxZoomPreference(max)
    }

    /**
     * Constrains the camera center to a bounding box; pass `null` to remove the constraint. Enforced
     * when the camera comes to rest: dragged (or moved) out, it glides back inside.
     */
    fun setPanBounds(bounds: BBox?) {
        panBounds = bounds
    }

    private fun enforcePanBounds() {
        val bounds = panBounds ?: return
        val center = map.cameraPosition.target?.toCoordinate() ?: return
        if (bounds.contains(center)) return
        val clamped = Coordinate(
            latitude = min(max(center.latitude, bounds.minLatitude), bounds.maxLatitude),
            longitude = min(max(center.longitude, bounds.minLongitude), bounds.maxLongitude),
        )
        runCameraCommandHooks()
        map.easeCamera(CameraUpdateFactory.newLatLng(clamped.toLatLng()), ANIMATION_MS)
    }

    // --- Gestures ---

    /** Enables or disables user gestures by kind (zoom, scroll, rotate, pitch). */
    fun setGestures(gestures: GestureOptions) {
        options.gestures = gestures
        options.apply(map)
    }

    // --- Projection ---

    /** The screen point (in the map view's coordinate space, pixels) for a coordinate. */
    fun screenPoint(for_: Coordinate): PointF = map.projection.toScreenLocation(for_.toLatLng())

    /** The coordinate under a screen point (in pixels). */
    fun coordinate(x: Float, y: Float): Coordinate = map.projection.fromScreenLocation(PointF(x, y)).toCoordinate()

    /** The coordinate under a screen point (in the map view's coordinate space, pixels). */
    fun coordinate(at: PointF): Coordinate = map.projection.fromScreenLocation(at).toCoordinate()

    internal fun coordinateAt(point: ScreenPoint): Coordinate =
        map.projection.fromScreenLocation(PointF(point.x, point.y)).toCoordinate()

    internal fun screenPointOf(coordinate: Coordinate): ScreenPoint =
        map.projection.toScreenLocation(coordinate.toLatLng()).let { ScreenPoint(it.x, it.y) }

    // --- Markers ---

    /** Adds a marker. Reusing an existing id updates that marker in place. */
    fun addMarker(marker: Marker) {
        // A running glide for this id would keep overriding the new position frame-by-frame.
        markerAnimators.remove(marker.id)?.cancel()
        markers[marker.id] = marker
        renderMarker(style, marker)
        runHooks(markerAddedHooks) { it() }
    }

    fun addMarkers(markers: List<Marker>) {
        markers.forEach { addMarker(it) }
    }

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
    internal fun moveMarkerGeometry(id: String, coordinate: Coordinate, rotation: Float?) {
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

    // --- Marker groups (batched pins, clustering, POI display) ---

    /**
     * Adds a marker group, replacing any existing group with the same id. Groups render many items
     * through one shared layer set, with per-item icons and titles and optional clustering. A group
     * added (or replaced) later draws above the ones added before it, across style switches too.
     */
    fun addMarkerGroup(group: MarkerGroup) {
        markerGroupOrder.remove(group.id)
        markerGroupOrder.add(group.id)
        // Remove the outgoing group using its own icon set: the new group may register fewer icon
        // variants, and the leftovers would otherwise remain in the style.
        markerGroups[group.id]?.let { removeMarkerGroupArtifacts(style, it) }
        markerGroups[group.id] = group
        renderMarkerGroup(style, group)
        runHooks(markerAddedHooks) { it() }
    }

    fun removeMarkerGroup(id: String) {
        val group = markerGroups.remove(id) ?: return
        markerGroupOrder.remove(id)
        removeMarkerGroupArtifacts(style, group)
    }

    fun removeAllMarkerGroups() {
        markerGroups.values.forEach { removeMarkerGroupArtifacts(style, it) }
        markerGroups.clear()
        markerGroupOrder.clear()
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

    /** Removes a marker group added by [showPlaces]. */
    fun clearPlaces(groupId: String = "yarrow-places") {
        removeMarkerGroup(groupId)
    }

    // --- Polylines / polygons / circles ---

    fun addPolyline(polyline: Polyline) {
        polylines[polyline.id] = polyline
        // Insert below the single-marker layers so markers remain tappable above the line.
        val anchor = lowestLayer(markers.keys.mapTo(HashSet()) { AnnotationId.markerLayer(it) })
        renderPolyline(style, polyline, belowLayerIds = listOfNotNull(anchor))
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

    /** The lowest of [layerIds] in the current style, or `null` when none of them is in it. */
    private fun lowestLayer(layerIds: Set<String>): String? {
        if (layerIds.isEmpty()) return null
        return style?.layers?.firstOrNull { it.id in layerIds }?.id
    }

    // --- Zones (named areas) ---

    /** Adds a named, styled area. Reusing an existing id replaces the zone in place. */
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

    /**
     * Renders a GeoJSON document (geometry, Feature or FeatureCollection) as a single overlay. Throws
     * [YarrowError.Decoding] if the GeoJSON is invalid (checked once the style has loaded).
     */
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

    fun hideCallout() {
        removeMarker(AnnotationId.CALLOUT_MARKER)
    }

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

    /**
     * Removes every SDK-added annotation: markers, groups, shapes, zones, heatmaps, image and GeoJSON
     * overlays, routes, the measurement and the area highlight; stops track playback. Raster tile
     * layers stay.
     */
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
        clearMeasurement()
        runHooks(clearAllHooks) { it() }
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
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
     * the highlight color over a white casing, with a start ring, a finish pin and a numbered marker
     * where it reaches each intermediate stop of a multi-stop route ([routeMarkerStyle]); the
     * remaining legs use the alternate palette underneath.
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

        var stopCount = 0
        selected?.let { leg ->
            val line = Polyline(
                id = AnnotationId.ROUTE_LINE_PREFIX + leg.id,
                coordinates = leg.coordinates,
                color = highlightColor,
                casing = Polyline.Casing(color = "#FFFFFF", extraWidth = 1.5),
            )
            renderPolyline(style, line)
            routeLineIds.add(line.id)
            val markerStyle = routeMarkerStyle
            if (markerStyle.showsOrigin) {
                leg.coordinates.firstOrNull()?.let {
                    addRouteEndpoint(AnnotationId.ROUTE_ORIGIN_MARKER, it, MarkerAnchor.CENTER, markerStyle.resolvedOrigin(markerScale))
                }
            }
            // Between the ends, so the start ring and the finish pin stay on top where they meet.
            if (markerStyle.showsStops) {
                routeStopPoints(route, leg).forEachIndexed { index, point ->
                    stopCount++
                    addRouteEndpoint(
                        AnnotationId.routeStopMarker(index + 1), point, MarkerAnchor.CENTER,
                        markerStyle.resolvedStop(index + 1, markerScale, markerNumberTypeface),
                    )
                }
            }
            if (markerStyle.showsDestination) {
                leg.coordinates.lastOrNull()?.let {
                    addRouteEndpoint(AnnotationId.ROUTE_DESTINATION_MARKER, it, MarkerAnchor.BOTTOM, markerStyle.resolvedDestination(markerScale))
                }
            }
        }
        Log.i(logTag, "route drawn (${route.legs.size} legs, $stopCount stops)")
    }

    fun clearRoutes() {
        currentRoute = null
        currentHighlightLegId = null
        routeLineIds.forEach { removePolylineArtifacts(style, it) }
        routeLineIds.clear()
        routePointIdSet.forEach { removeMarkerArtifacts(style, it) }
        routePointIdSet.clear()
    }

    /**
     * How the ends and stops of drawn routes are marked. Changing it redraws the current route (with
     * the same highlighted leg).
     */
    var routeMarkerStyle: RouteMarkerStyle = RouteMarkerStyle()
        set(value) {
            field = value
            currentRoute?.let { route -> drawRoute(route, route.legs.firstOrNull { it.id == currentHighlightLegId }) }
            runHooks(routeMarkerStyleHooks) { it() }
        }

    /** The heavy rounded face of the stop numbers (the iOS SF Rounded heavy), or the bold default. */
    internal val markerNumberTypeface: Typeface? by lazy {
        runCatching { ResourcesCompat.getFont(context, R.font.ios_rounded_heavy) }.getOrNull()
    }

    /** Renders a route marker; it is not in [markers] (not tappable through `onMarkerTap`). */
    private fun addRouteEndpoint(id: String, at: Coordinate, anchor: MarkerAnchor, image: Bitmap) {
        val marker = Marker(id = id, image = image, coordinate = at, anchor = anchor)
        renderMarker(style, marker)
        routePointIdSet.add(marker.id)
    }

    // --- User location ---

    /**
     * Shows the user-location puck. With [animated], recenters on the user once, shortly after (when
     * a fix exists). Needs a location permission granted by the host, unless a simulated location is
     * set (`setSimulatedUserLocation`); the SDK never prompts for it.
     */
    @SuppressLint("MissingPermission")
    fun showUserLocation(animated: Boolean = true) {
        userLocationRequested = true
        val engine = locationEngineOverride
        if (engine == null && !hasLocationPermission()) {
            Log.w(logTag, "showUserLocation called without location permission; puck not shown")
            return
        }
        // Without a style yet, the puck is switched on by the next style load.
        val style = this.style ?: return
        val component = map.locationComponent
        if (!component.isLocationComponentActivated) {
            val activation = LocationComponentActivationOptions.builder(context, style)
                .locationComponentOptions(locationComponentOptions())
            if (engine != null) activation.locationEngine(engine)
            component.activateLocationComponent(activation.build())
        }
        if (!component.isLocationComponentEnabled) component.isLocationComponentEnabled = true
        component.renderMode = RenderMode.COMPASS
        pendingTracking?.let { pending ->
            pendingTracking = null
            component.setCameraMode(pending.mode.cameraMode, ANIMATION_MS.toLong(), pending.zoom, null, null, null)
        }
        if (animated) mainHandler.postDelayed({ recenterOnUser() }, 500)
    }

    /**
     * Follows the user's location with the camera, zooming to 17 ([UserTrackingMode.FOLLOW_WITH_HEADING]
     * also turns the map with the compass). Shows the puck if it isn't shown. Before the puck can
     * show (no style or permission yet), the mode is applied as soon as it does.
     */
    fun setUserTracking(mode: UserTrackingMode) {
        runCameraCommandHooks()
        if (mode == UserTrackingMode.NONE) {
            pendingTracking = null
            activatedLocationComponent()?.cameraMode = CameraMode.NONE
            return
        }
        val existing = activatedLocationComponent()
        if (existing == null || !existing.isLocationComponentEnabled) {
            pendingTracking = PendingTracking(mode, TRACKING_ZOOM)
            showUserLocation(animated = false)   // applies the pending mode once the puck shows
            return
        }
        if (existing.cameraMode == mode.cameraMode) {
            existing.zoomWhileTracking(TRACKING_ZOOM, ANIMATION_MS.toLong())
        } else {
            existing.setCameraMode(mode.cameraMode, ANIMATION_MS.toLong(), TRACKING_ZOOM, null, null, null)
        }
    }

    fun stopUserTracking() {
        runCameraCommandHooks()
        pendingTracking = null
        activatedLocationComponent()?.cameraMode = CameraMode.NONE
    }

    /** The most recent user location, or `null` before the first fix and while the puck is off. */
    val userLocation: Coordinate?
        @SuppressLint("MissingPermission")
        get() {
            val component = activatedLocationComponent() ?: return null
            if (!component.isLocationComponentEnabled) return null
            val location = component.lastKnownLocation ?: return null
            return Coordinate(location.latitude, location.longitude).takeIf { it.isValid }
        }

    /** Animates the camera to the user's location. Does nothing until a location fix exists. */
    fun recenterOnUser(zoom: Double = 17.0) {
        val location = userLocation ?: return
        runCameraCommandHooks()
        map.easeCamera(CameraUpdateFactory.newLatLngZoom(location.toLatLng(), zoom), ANIMATION_MS)
    }

    /** Whether the user-location puck is on (iOS `mapView.showsUserLocation`). Turning it off ends tracking. */
    internal var showsUserLocation: Boolean
        get() = userLocationRequested
        // Only switches the puck off; turning it on goes through showUserLocation, which checks the permission.
        @SuppressLint("MissingPermission")
        set(value) {
            if (value == userLocationRequested) return
            if (value) {
                showUserLocation(animated = false)
                return
            }
            setUserTrackingMode(UserTrackingMode.NONE, animated = false)
            userLocationRequested = false
            pendingTracking = null
            activatedLocationComponent()?.isLocationComponentEnabled = false
        }

    /** The camera's tracking mode (iOS `mapView.userTrackingMode`); setting it keeps the zoom. */
    internal var userTrackingMode: UserTrackingMode
        get() = pendingTracking?.mode
            ?: activatedLocationComponent()?.let { trackingMode(it.cameraMode) }
            ?: UserTrackingMode.NONE
        set(value) = setUserTrackingMode(value, animated = false)

    /**
     * iOS `setUserTrackingMode(_:animated:)`: changes the tracking mode without the zoom of
     * [setUserTracking], except that a camera zoomed out below 10.5 comes in to 14.
     */
    internal fun setUserTrackingMode(mode: UserTrackingMode, animated: Boolean) {
        if (mode == userTrackingMode) return
        runCameraCommandHooks()
        val component = activatedLocationComponent()?.takeIf { it.isLocationComponentEnabled }
        if (component == null) {
            pendingTracking = if (mode == UserTrackingMode.NONE) null else PendingTracking(mode, zoom = null)
            return
        }
        if (mode == UserTrackingMode.NONE) {
            component.cameraMode = CameraMode.NONE
            return
        }
        val zoom = if (map.cameraPosition.zoom < 10.5) 14.0 else null
        component.setCameraMode(mode.cameraMode, if (animated) ANIMATION_MS.toLong() else 0L, zoom, null, null, null)
    }

    /**
     * Swaps the source of the puck's fixes (YarrowMapController+SimulatedLocation.kt): [engine], or
     * MapLibre's own device source with `null`. A puck already showing jumps to the new source's
     * first fix; the tracking mode is kept.
     */
    @SuppressLint("MissingPermission")
    internal fun installLocationEngine(engine: LocationEngine?) {
        locationEngineOverride = engine
        val component = map.locationComponent
        if (!component.isLocationComponentActivated) {
            if (userLocationRequested) showUserLocation(animated = false)
            return
        }
        // Restyled for the new source (a simulated fix never goes stale); a style that is still
        // loading gets the options when MapLibre re-adds the puck layers to it.
        runCatching { component.applyStyle(locationComponentOptions()) }
        when {
            engine != null -> {
                component.locationEngine = engine
                if (userLocationRequested && !component.isLocationComponentEnabled) {
                    component.isLocationComponentEnabled = true
                }
            }
            hasLocationPermission() -> component.locationEngine = LocationEngineDefault.getDefaultLocationEngine(context)
            else -> {
                // Back to the device without a location permission: nothing to show until it's granted
                // and showUserLocation is called again.
                component.locationEngine = null
                component.isLocationComponentEnabled = false
            }
        }
    }

    /** The puck: brand orange, as on iOS; a simulated fix never goes stale. */
    private fun locationComponentOptions(): LocationComponentOptions =
        LocationComponentOptions.builder(context)
            .foregroundTintColor(BRAND_ORANGE)
            .foregroundStaleTintColor(BRAND_ORANGE)
            .bearingTintColor(BRAND_ORANGE)
            .accuracyColor(BRAND_ORANGE)
            .accuracyAlpha(0.15f)
            .enableStaleState(locationEngineOverride == null)
            .build()

    /** The location component once activated, else `null`. */
    private fun activatedLocationComponent(): LocationComponent? =
        map.locationComponent.takeIf { it.isLocationComponentActivated }

    /** The location component while its camera follows the user, else `null`. */
    private fun trackingLocationComponent(): LocationComponent? =
        activatedLocationComponent()?.takeIf { it.isLocationComponentEnabled && trackingMode(it.cameraMode) != UserTrackingMode.NONE }

    // --- Base style ---

    /**
     * Switches the base style. Everything the SDK draws is re-rendered once the new style arrives;
     * [onStyleLoaded] fires after that. Does nothing when the style is already the one shown.
     */
    fun setStyleMode(mode: StyleMode) {
        styleMode = mode
        applyStyleUrl()
    }

    /**
     * Switches between the light and the dark base map, restoring everything drawn on it like
     * [setStyleMode]. Only the standard style has a dark variant, so on satellite / hybrid the theme
     * is remembered and applies when the standard style returns.
     */
    fun setTheme(theme: MapTheme) {
        this.theme = theme
        applyStyleUrl()
    }

    /** Reloads the current style even if nothing changed (e.g. after connectivity returns). */
    fun reloadStyle() {
        loadStyle(currentStyleUrl)
    }

    /** Loads the style for the current mode and theme; the same URL is not reloaded (a reload blanks the map). */
    private fun applyStyleUrl() {
        val url = StyleProvider.styleUrl(styleMode, theme)
        if (url == currentStyleUrl) return
        loadStyle(url)
    }

    private fun loadStyle(url: String) {
        currentStyleUrl = url
        // Annotations are restored by handleStyleLoaded once the new style arrives.
        map.setStyle(Style.Builder().fromUri(url)) { style -> handleStyleLoaded(style) }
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
        runHooks(styleLoadingHooks) { it(style) }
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
        // The ruler over the shapes and routes, under every marker (as setMeasurement puts it).
        renderMeasurement(style)
        // Groups render before single markers so individual markers stay on top, in the order they
        // were added, so each is stacked where it was.
        markerGroupOrder.mapNotNull { markerGroups[it] }.forEach { renderMarkerGroup(style, it) }
        // Restores render at full size; the pop-in belongs to the marker's first appearance.
        markers.values.forEach { renderMarker(style, it.copy(popIn = false)) }
        if (!baseMapPOIsVisible) applyBaseMapPOIVisibility()
        if (!buildingsVisible) applyBuildingsVisibility()

        iconLoader.load(style)
        if (userLocationRequested) showUserLocation(animated = false)

        runHooks(styleLoadedHooks) { it(style) }
        runHooks(lateStyleLoadedHooks) { it(style) }

        onStyleLoadedHandler?.invoke()
        Log.i(logTag, "style loaded, annotations restored")
    }

    // --- Viewport ---

    /** Whether a coordinate is on screen (inside the map view). */
    fun isVisible(coordinate: Coordinate): Boolean {
        val point = map.projection.toScreenLocation(coordinate.toLatLng())
        return point.x >= 0f && point.y >= 0f && point.x < mapView.width && point.y < mapView.height
    }

    // --- Snapshot ---

    /**
     * Renders the current viewport (style, camera, zoom) to a Bitmap of [width] x [height] pixels
     * (default: the map view's size) at the screen density. Uses MapLibre's snapshotter, which
     * re-fetches tiles and draws the base style only, so completion may take a moment.
     */
    fun snapshot(width: Int? = null, height: Int? = null, callback: (Bitmap?) -> Unit) {
        val w = width ?: mapView.width
        val h = height ?: mapView.height
        if (w <= 0 || h <= 0) {
            callback(null)
            return
        }
        val current = map.cameraPosition
        val camera = MlCameraPosition.Builder()
            .target(current.target).zoom(current.zoom).tilt(current.tilt).bearing(current.bearing)
            .build()
        val options = MapSnapshotter.Options((w / density).roundToInt().coerceAtLeast(1), (h / density).roundToInt().coerceAtLeast(1))
            .withPixelRatio(density)
            .withCameraPosition(camera)
            .withStyleBuilder(Style.Builder().fromUri(style?.uri ?: currentStyleUrl))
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

    /** A tap on the bare map (or on anything whose handler isn't set). */
    fun onTap(action: (Coordinate) -> Unit) { onTapHandler = action }

    /** Called once when a long press begins, with the pressed coordinate. */
    fun onLongPress(action: (Coordinate) -> Unit) { onLongPressHandler = action }

    /** A tap on a marker added with `addMarker`. */
    fun onMarkerTap(action: (Marker) -> Unit) { onMarkerTapHandler = action }

    /** A tap on a marker-group item (group id, item). Cluster taps zoom to expand instead. */
    fun onGroupItemTap(action: (String, MarkerGroup.Item) -> Unit) { onGroupItemTapHandler = action }

    /** A tap on one of the base map's own POI symbols (never a house number or an area name). */
    fun onPlaceTap(action: (Coordinate, PlacePoint?) -> Unit) { onPlaceTapHandler = action }

    /** A tap on a drawn route leg. Change the highlighted leg with `drawRoute(route, highlighted)`. */
    fun onRouteTap(action: (Coordinate, Route.Leg) -> Unit) { onRouteTapHandler = action }
    fun onPolylineTap(action: (Polyline) -> Unit) { onPolylineTapHandler = action }
    fun onPolygonTap(action: (Polygon) -> Unit) { onPolygonTapHandler = action }
    fun onCircleTap(action: (Circle) -> Unit) { onCircleTapHandler = action }

    /** A tap inside a zone (the zone and the tapped coordinate). */
    fun onZoneTap(action: (Zone, Coordinate) -> Unit) { onZoneTapHandler = action }

    /** A tap on a GeoJSON overlay's rendered features. */
    fun onGeoJsonTap(action: (GeoJsonOverlay, Coordinate) -> Unit) { onGeoJsonTapHandler = action }

    /**
     * A tap on a building of the base map, with what the tiles carry for it ([BuildingFeature]: id,
     * type, house number, name, street, levels, outline). Fires only when nothing more specific (a
     * pin, a POI, a route, a shape) was tapped. Without a handler a building tap reaches `onTap`.
     */
    fun onBuildingTap(action: (Coordinate, BuildingFeature?) -> Unit) { onBuildingTapHandler = action }

    /** User gestures only (pan, zoom, rotate, tilt), during the movement; never programmatic moves. */
    fun onCameraChange(action: (CameraChange) -> Unit) { onCameraChangeHandler = action }

    /**
     * Called whenever the map's bearing or pitch changes, from a gesture, a camera animation,
     * follow-with-heading, navigation or [resetNorth], to drive a compass. Unlike [onCameraChange]
     * (gestures only) it covers every source: it fires once right away with the current orientation,
     * then on changes of about a degree or more while the camera moves, with the exact value once it
     * settles, and always when the map enters or leaves north-up.
     */
    fun onBearingChange(action: (CameraOrientation) -> Unit) {
        onBearingChangeHandler = action
        val current = orientation
        lastOrientation = current
        action(current)
    }

    /** Called when the camera comes to rest, after both gestures and programmatic moves. */
    fun onMapIdle(action: (CameraPosition) -> Unit) { onMapIdleHandler = action }

    /** Called after each style load (initial and every style / theme switch) once annotations are restored. */
    fun onStyleLoaded(action: () -> Unit) { onStyleLoadedHandler = action }

    /** A `Marker.draggable` marker was picked up (marker id, position). */
    fun onMarkerDragStart(action: (String, Coordinate) -> Unit) { onMarkerDragStartHandler = action }

    /** A `Marker.draggable` marker moved (fires continuously while dragged). */
    fun onMarkerDrag(action: (String, Coordinate) -> Unit) { onMarkerDragMoveHandler = action }

    /** A `Marker.draggable` marker was dropped at its final position (where it stood if it didn't move). */
    fun onMarkerDragEnd(action: (String, Coordinate) -> Unit) { onMarkerDragEndHandler = action }

    /**
     * Called for every step of a drag of a single marker (see `setMarkerDraggable` and
     * `Marker.draggable`), with the marker's id, the phase and its coordinate. The marker already
     * follows the finger; on [MarkerDragPhase.ENDED] it stays where it was dropped, on
     * [MarkerDragPhase.CANCELLED] it is back where it stood.
     */
    fun onMarkerDrag(handler: (markerId: String, phase: MarkerDragPhase, coordinate: Coordinate) -> Unit) {
        markerDrag.markerHandler = handler
    }

    /**
     * Called for every step of a drag of an item of group [groupId] (see `setMarkerGroupDraggable`),
     * with the item's id, the phase and its coordinate. The item already follows the finger; on
     * [MarkerDragPhase.ENDED] it stays where it was dropped (re-add the group to put it elsewhere),
     * on [MarkerDragPhase.CANCELLED] it is back.
     *
     * ```
     * controller.setMarkerGroupDraggable("stops", true)
     * controller.onMarkerDrag(groupId = "stops") { itemId, phase, coordinate ->
     *     if (phase == MarkerDragPhase.ENDED) plan.move(itemId, coordinate)   // re-route
     * }
     * ```
     */
    fun onMarkerDrag(groupId: String, handler: (itemId: String, phase: MarkerDragPhase, coordinate: Coordinate) -> Unit) {
        markerDrag.groupHandlers[groupId] = handler
    }

    // --- Listeners ---

    @SuppressLint("ClickableViewAccessibility")
    private fun attachListeners() {
        map.addOnMapClickListener { latLng ->
            dispatchMapTap(latLng)
            true
        }
        map.addOnMapLongClickListener { latLng ->
            dispatchLongPress(latLng)
            true
        }
        // A long press on a draggable marker picks it up; while it is dragged, touches move it
        // instead of panning the map (YarrowMapController+MarkerDrag.kt).
        mapView.setOnTouchListener { _, event -> markerDragTouch.onTouch(event) }
        map.addOnCameraMoveStartedListener { reason -> lastCameraMoveReason = reason }
        map.addOnCameraMoveListener {
            val byGesture = lastCameraMoveReason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE
            runHooks(cameraMoveHooks) { it(byGesture) }
            dispatchOrientation(settled = false)
            if (byGesture) dispatchCameraChange()
        }
        map.addOnCameraIdleListener { dispatchMapIdle() }
        mapView.addOnDidBecomeIdleListener(didBecomeIdleListener)
        mapView.addOnAttachStateChangeListener(attachListener)
        if (mapView.isAttachedToWindow) mapView.viewTreeObserver.addOnGlobalLayoutListener(insetListener)
    }

    private fun dispatchCameraChange() {
        val handler = onCameraChangeHandler ?: return
        val position = map.cameraPosition
        handler(
            CameraChange(
                center = (position.target ?: LatLng(0.0, 0.0)).toCoordinate(),
                zoom = position.zoom,
                heading = position.bearing,
                pitch = position.tilt,
            )
        )
    }

    /**
     * Delivers the orientation to `onBearingChange` when it changed: by a degree while moving, by any
     * amount once settled, and always when it enters or leaves north-up, so a compass that hides at
     * north never misses the moment.
     */
    private fun dispatchOrientation(settled: Boolean) {
        val handler = onBearingChangeHandler ?: return
        val current = orientation
        val last = lastOrientation
        if (last != null) {
            val threshold = if (settled) 0.05 else 1.0
            val turned = angleDifference(last.bearing, current.bearing)
            val tilted = abs(last.pitch - current.pitch)
            if (turned < threshold && tilted < threshold && last.isNorthUp == current.isNorthUp) return
        }
        lastOrientation = current
        handler(current)
    }

    /** The camera came to rest, after a gesture or a programmatic move. */
    private fun dispatchMapIdle() {
        enforcePanBounds()
        dispatchOrientation(settled = true)
        runHooks(cameraIdleHooks) { it() }
        onMapIdleHandler?.invoke(camera)
    }

    /** The map settled (camera still, tiles loaded): runs the pending one-shot [idleActions]. */
    private fun runIdleActions() {
        if (idleActions.isEmpty()) return
        val actions = idleActions.toList()
        idleActions.clear()
        runHooks(actions) { it() }
    }

    private fun dispatchLongPress(latLng: LatLng) {
        // A press that picked up a marker is a drag, not a dropped pin.
        if (markerDrag.active != null) return
        val coordinate = latLng.toCoordinate()
        val point = map.projection.toScreenLocation(latLng)
        if (intercepted(longPressInterceptors) { it(coordinate, point) }) return
        onLongPressHandler?.invoke(coordinate)
    }

    // --- Tap dispatch ---

    /**
     * Routes a tap to exactly one handler, most specific first: extension interceptors (the area
     * highlight's name pill) -> cluster -> group item -> marker -> extension label steps (admin-area
     * names) -> GeoJSON overlay -> base-map POI -> route leg -> polyline -> zone -> circle -> polygon
     * -> building -> zone containing the point -> bare map.
     */
    private fun dispatchMapTap(latLng: LatLng) {
        val coord = latLng.toCoordinate()
        val point = map.projection.toScreenLocation(latLng)

        // 1. Extension features get first refusal (the highlighted area's name pill is drawn over the
        // markers, so it takes the tap before them).
        if (intercepted(tapInterceptors) { it(coord, point) }) return

        // 2. Cluster: zoom to expand; no host handler involved.
        if (expandClusterIfTapped(point)) return

        // 3. Marker-group item.
        onGroupItemTapHandler?.let { handler ->
            for (feature in query(point, markerGroups.keys.map { AnnotationId.groupSymbols(it) })) {
                val groupId = feature.stringProperty(GroupAttribute.GROUP) ?: continue
                val itemId = feature.stringProperty(GroupAttribute.ITEM) ?: continue
                val item = markerGroups[groupId]?.items?.firstOrNull { it.id == itemId } ?: continue
                handler(groupId, item)
                return
            }
        }

        // 4. Single marker.
        onMarkerTapHandler?.let { handler ->
            for (feature in query(point, markers.keys.map { AnnotationId.markerLayer(it) })) {
                val marker = feature.stringProperty(FeatureProp.ID)?.let { markers[it] } ?: continue
                handler(marker)
                return
            }
        }

        // Every rendered feature under the tap, for the steps that read the base map.
        val features by lazy { map.queryRenderedFeatures(point) }

        // 5. Extension label steps (admin-area names), before overlays and POIs.
        if (labelTapInterceptors.isNotEmpty() && intercepted(labelTapInterceptors) { it(coord, point, features) }) return

        // 6. GeoJSON overlay, resolved by layer hit-test before the POI and building steps: overlay
        // features carry arbitrary attributes that could otherwise decode as POIs or buildings. An
        // overlay always consumes the tap.
        if (geoJsonOverlays.isNotEmpty()) {
            val overlayId = geoJsonOverlayHit(point)
            if (overlayId != null) {
                val handler = onGeoJsonTapHandler
                val overlay = geoJsonOverlays[overlayId]
                if (handler != null && overlay != null) handler(overlay, coord) else onTapHandler?.invoke(coord)
                return
            }
        }

        // 7. Base-map POI (the style's own symbols carry decodable place attributes). A house number
        // drawn on a building is not a POI: it belongs to the building below; nor is an area name.
        onPlaceTapHandler?.let { handler ->
            for (feature in features) {
                if (feature.geometry() !is Point || feature.isSdkFeature()) continue
                if (placeTapExclusions.any { exclusion -> runCatching { exclusion(feature) }.getOrDefault(false) }) continue
                val place = decodePlacePoint(feature) ?: continue
                if (isHouseNumberLabel(feature, place)) continue
                handler(coord, place)
                return
            }
        }

        // 8. Route leg.
        onRouteTapHandler?.let { handler ->
            val route = currentRoute
            if (route != null) {
                for (feature in query(point, routeLineIds.map { AnnotationId.lineLayer(it) })) {
                    val id = feature.stringProperty(FeatureProp.ID) ?: continue
                    val leg = route.legs.firstOrNull { AnnotationId.ROUTE_LINE_PREFIX + it.id == id } ?: continue
                    handler(coord, leg)
                    return
                }
            }
        }

        // 9. Custom polyline.
        onPolylineTapHandler?.let { handler ->
            for (feature in query(point, polylines.keys.map { AnnotationId.lineLayer(it) })) {
                val polyline = feature.stringProperty(FeatureProp.ID)?.let { polylines[it] } ?: continue
                handler(polyline)
                return
            }
        }

        // 10. Zone, matched by the tapped feature (fill or label), so a large zone doesn't capture taps
        // meant for shapes stacked above it. A geometric fallback runs last, before the bare map.
        onZoneTapHandler?.let { handler ->
            val layers = zonesById.keys.flatMap { listOf(AnnotationId.zoneFill(it), AnnotationId.zoneLabel(it)) }
            for (feature in query(point, layers)) {
                val zone = feature.stringProperty(FeatureProp.ZONE)?.let { zonesById[it] } ?: continue
                handler(zone, coord)
                return
            }
        }

        // 11. Circle (renders through the polygon pipeline under a prefixed id).
        onCircleTapHandler?.let { handler ->
            for (feature in query(point, circles.keys.map { AnnotationId.polygonFill(AnnotationId.CIRCLE_PREFIX + it) })) {
                val id = feature.stringProperty(FeatureProp.ID)?.removePrefix(AnnotationId.CIRCLE_PREFIX) ?: continue
                val circle = circles[id] ?: continue
                handler(circle)
                return
            }
        }

        // 12. Custom polygon.
        onPolygonTapHandler?.let { handler ->
            for (feature in query(point, polygons.keys.map { AnnotationId.polygonFill(it) })) {
                val polygon = feature.stringProperty(FeatureProp.ID)?.let { polygons[it] } ?: continue
                handler(polygon)
                return
            }
        }

        // 13. Base-map building.
        onBuildingTapHandler?.let { handler ->
            val building = buildingHit(point, features)
            if (building != null) {
                handler(coord, building)
                return
            }
        }

        // 14. Geometric zone fallback (the tap missed every rendered feature but still landed inside
        // a zone), then the bare map.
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
    internal fun geoJsonOverlayHit(point: PointF): String? {
        for (id in geoJsonOverlays.keys) {
            val layerIds = listOf(
                AnnotationId.geoJsonFill(id), AnnotationId.geoJsonLine(id), AnnotationId.geoJsonCircle(id),
            ).filter { style?.getLayer(it) != null }
            if (layerIds.isEmpty()) continue
            if (query(point, layerIds).isNotEmpty()) return id
        }
        return null
    }

    /** Whether any GeoJSON overlay is on the map. */
    internal val hasGeoJsonOverlays: Boolean
        get() = geoJsonOverlays.isNotEmpty()

    /** Whether a building tap has a handler (else a building tap reaches `onTap`). */
    internal val hasBuildingTapHandler: Boolean
        get() = onBuildingTapHandler != null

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
            val currentZoom = map.cameraPosition.zoom
            val expansion = runCatching { source.getClusterExpansionZoom(cluster).toDouble() }.getOrNull()
            val zoom = max(expansion ?: (currentZoom + 1), currentZoom + 1)
            runCameraCommandHooks()
            map.easeCamera(
                CameraUpdateFactory.newLatLngZoom(LatLng(target.latitude(), target.longitude()), zoom + 0.3),
                ANIMATION_MS,
            )
            return true
        }
        return false
    }

    private fun decodePlacePoint(feature: Feature): PlacePoint? {
        if (feature.geometry() !is Point) return null
        val props = feature.properties() ?: return null
        if (!props.has("id")) return null
        return runCatching { gson.fromJson(props, PlacePoint::class.java) }.getOrNull()
    }

    /**
     * A building's number label (the style's `building_number_tile` symbols: a `number` and nothing a
     * POI has): it may carry a numeric id, which would otherwise pass for a POI.
     */
    private fun isHouseNumberLabel(feature: Feature, place: PlacePoint): Boolean =
        place.name == null && place.nodeType == null && feature.hasProperty("number")

    // --- Buildings ---

    /**
     * The base-map building under a tap, with its house number. Looked up in the style's building
     * layers when it has any (the Yarrow style's `buildings_tile_layer`): the generic tap features
     * also hold landuse, parks and water; otherwise the first tapped polygon that doesn't say it is
     * something else. SDK shapes never count.
     *
     * @param resolvingHouseNumber read the number label drawn on the building when its own
     *   attributes have none; `false` when only whether a building is there matters.
     */
    internal fun buildingHit(point: PointF, features: List<Feature>, resolvingHouseNumber: Boolean = true): BuildingFeature? {
        val layers = styleLayerIds { layer ->
            (layer is FillLayer || layer is FillExtrusionLayer) && layer.id.lowercase().contains("building")
        }
        val candidates = if (layers.isEmpty()) features else query(point, layers)
        for (feature in candidates) {
            if (feature.isSdkFeature()) continue
            val building = BuildingFeature.from(feature) { outline ->
                if (resolvingHouseNumber) houseNumberLabel(point, outline) else null
            }
            if (building != null) return building
        }
        return null
    }

    /**
     * The number label drawn on a building ([outline]), nearest the tap; with no outline, the nearest
     * label within a finger's width.
     */
    private fun houseNumberLabel(point: PointF, outline: List<Coordinate>): String? {
        val layers = styleLayerIds { layer ->
            if (layer !is SymbolLayer) return@styleLayerIds false
            val names = (layer.id + " " + (layer.sourceLayer ?: "")).lowercase()
            names.contains("building_number") || names.contains("housenumber")
        }
        if (layers.isEmpty()) return null
        val finger = 22f * density
        var area = RectF(point.x - finger, point.y - finger, point.x + finger, point.y + finger)
        if (outline.isNotEmpty()) {
            // The label sits near the footprint's center, which can be far from the tap.
            val corners = outline.map { map.projection.toScreenLocation(it.toLatLng()) }
            val box = RectF(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
            if (!box.intersect(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat())) return null
            area = box
        }
        if (area.isEmpty) return null
        val labels = map.queryRenderedFeatures(area, *layers.toTypedArray())
            .filter { it.geometry() is Point }
            .filter { outline.isEmpty() || BuildingFeature.contains((it.geometry() as Point).toCoordinate(), outline) }
        val nearest = labels.minByOrNull { label ->
            val anchor = map.projection.toScreenLocation((label.geometry() as Point).toCoordinate().toLatLng())
            hypot(anchor.x - point.x, anchor.y - point.y)
        } ?: return null
        return PlaceAttributes.string(
            BuildingFeature.jsonAttributes(nearest.properties()), "number", "housenumber", "addr:housenumber",
        )
    }

    /** Identifiers of the current style's layers that pass [include]. */
    private fun styleLayerIds(include: (Layer) -> Boolean): List<String> =
        style?.layers?.filter(include)?.map { it.id } ?: emptyList()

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

    /** Eases over [durationMs] (MapLibre's default ease), or jumps when it is 0; [completion] runs either way. */
    private fun moveOrEase(update: CameraUpdate, durationMs: Int, completion: (() -> Unit)?) {
        if (durationMs > 0) map.easeCamera(update, durationMs, true, callback(completion))
        else map.moveCamera(update, callback(completion))
    }

    /** MapLibre reports an interrupted animation through `onCancel`; the completion runs either way. */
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
        destroyed = true
        markerDrag.active = null
        cancelAllMarkerAnimators()
        stopTrackPlayback()
        // Kill in-flight addRoute coroutines so their callbacks can't touch the torn-down map.
        scope.cancel()
        activeSnapshotters.forEach { runCatching { it.cancel() } }
        activeSnapshotters.clear()
        mainHandler.removeCallbacksAndMessages(null)
        idleActions.clear()
        mapView.removeOnDidBecomeIdleListener(didBecomeIdleListener)
        mapView.removeOnAttachStateChangeListener(attachListener)
        mapView.viewTreeObserver.removeOnGlobalLayoutListener(insetListener)
        (locationEngineOverride as? SimulatedLocationEngine)?.stop()
    }

    /** A registered custom raster tile layer (kept for style-switch restore). */
    private data class RasterTileSpec(
        val id: String,
        val urlTemplate: String,
        val opacity: Double,
        val tileSize: Int,
    )

    companion object {

        /** Default camera animation, as MapLibre iOS's 0.3 s. */
        internal const val ANIMATION_MS = 300

        /** Camera fits (`fitBounds`, `fitCoordinates`, `fitRoute`). */
        internal const val FIT_MS = 800

        /** `resetNorth` from a tilted camera. */
        private const val RESET_TILT_MS = 400

        /** The zoom `setUserTracking` comes in to. */
        private const val TRACKING_ZOOM = 17.0

        private const val BRAND_ORANGE = 0xFFFE6D00.toInt()

        /**
         * The camera center that shows [target] ([offsetX], [offsetY]) dp from the viewport's center
         * (screen axes: x right, y down) at [zoom] and [heading]. Web Mercator, 512-dp tiles
         * (MapLibre's). Exact on a flat map, close on a tilted one.
         */
        internal fun center(target: Coordinate, offsetX: Double, offsetY: Double, zoom: Double, heading: Double): Coordinate {
            if ((offsetX == 0.0 && offsetY == 0.0) || !zoom.isFinite() || !target.isValid) return target
            val world = 512.0 * 2.0.pow(zoom)
            val angle = heading * PI / 180
            // The screen offset in world units: the map is turned by the heading under the screen.
            val dx = offsetX * cos(angle) - offsetY * sin(angle)
            val dy = offsetX * sin(angle) + offsetY * cos(angle)
            val sinLat = sin(min(max(target.latitude, -85.05), 85.05) * PI / 180)
            val x = (target.longitude + 180) / 360 * world - dx
            val y = (0.5 - ln((1 + sinLat) / (1 - sinLat)) / (4 * PI)) * world - dy
            val longitude = x / world * 360 - 180
            val latitude = atan(sinh(PI - 2 * PI * y / world)) * 180 / PI
            return Coordinate(latitude = latitude, longitude = longitude)
        }

        /**
         * Where the logo goes, in pixels from the map view's bottom-left corner: 8 dp in from the
         * content inset's left edge and, with the automatic inset, 8 dp above the bottom safe area;
         * with camera padding the inset is compensated away so the logo stays pinned to the bottom
         * corner and sheets slide over it. A [LogoPlacement.BelowFloatingCard] logo is centered in the
         * strip under the card, unless that strip is too short for it.
         */
        internal fun logoLayout(
            placement: LogoPlacement,
            inset: MapPadding,
            safeArea: MapPadding,
            automatic: Boolean,
            density: Float,
        ): LogoLayout {
            val margin = (8 * density).roundToInt()
            val standard = LogoLayout(
                start = inset.leading + margin,
                bottom = if (automatic) inset.bottom + margin else margin,
            )
            val card = placement as? LogoPlacement.BelowFloatingCard ?: return standard
            // The strip under the card: the bottom safe area (the gesture bar's) plus the card's gap.
            val strip = safeArea.bottom + card.cardGap
            val logoHeight = LOGO_HEIGHT_DP * density
            if (strip < logoHeight + 4 * density) return standard
            return LogoLayout(start = inset.leading + card.leading, bottom = ((strip - logoHeight) / 2).roundToInt())
        }

        /** The camera mode the location component follows [mode] with. */
        private val UserTrackingMode.cameraMode: Int
            get() = when (this) {
                UserTrackingMode.NONE -> CameraMode.NONE
                UserTrackingMode.FOLLOW -> CameraMode.TRACKING
                UserTrackingMode.FOLLOW_WITH_HEADING -> CameraMode.TRACKING_COMPASS
            }

        private fun trackingMode(cameraMode: Int): UserTrackingMode = when (cameraMode) {
            CameraMode.TRACKING, CameraMode.TRACKING_GPS_NORTH -> UserTrackingMode.FOLLOW
            CameraMode.TRACKING_COMPASS, CameraMode.TRACKING_GPS -> UserTrackingMode.FOLLOW_WITH_HEADING
            else -> UserTrackingMode.NONE
        }
    }
}

/** Where the Yarrow logo is drawn, in pixels from the map view's bottom-left corner. */
internal data class LogoLayout(val start: Int, val bottom: Int)

/** The logo's box: 23 dp tall, its width from the image's 1519:406 aspect. */
internal const val LOGO_HEIGHT_DP = 23f
internal const val LOGO_WIDTH_DP = 86f
