// Draws a NavigationManager session on a map and drives the navigation camera. Created by
// `YarrowMapController.startNavigation(navigator, options)`; see map/YarrowMapController+Navigation.kt
// for the public API. Port of the iOS SDK's Navigation/Map/NavigationMapRenderer.swift.
//
// Layers (all ids prefixed "yarrow-nav-"), bottom to top:
//  - route casing + route line: one line-metrics source; the traveled part is coloured with a
//    `line-gradient` step on `line-progress`, so progress never re-uploads the route geometry.
//    Both sit below the base style's first symbol layer so street labels stay readable;
//  - the trip's start: the route preview's start ring, greyed as passed, kept for the whole trip,
//    reroutes included (optional);
//  - numbered markers at the intermediate stops: the brand colour while ahead, grey once reached,
//    like the traveled line;
//  - the destination pin (optional);
//  - the puck: a symbol layer added last, flat on the map and rotated to the course.
//
// Motion: the engine publishes ~1 fix per second. A frame loop (Choreographer, ~30 fps) animates
// the puck from what is on screen to each new fix over about the interval between fixes, along
// the route geometry while both ends are on the route, so the puck follows curves instead of
// cutting corners. The following camera is re-derived from the animated puck every frame, so
// camera and puck move in lockstep. Any user gesture releases the camera (FREE); the puck keeps
// animating.
//
// Android notes. MapLibre Android 11.8 updates a GeoJSON source asynchronously (iOS uses a
// synchronous source for the puck), so the puck can trail the camera by a frame. The renderer
// reaches the map through a weak controller reference and is torn down with the map view.

package uz.yarrow.map_sdk.navigation.map

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import android.view.Choreographer
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.google.gson.JsonObject
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import uz.yarrow.map_sdk.map.MapPadding
import uz.yarrow.map_sdk.map.NavigationCamera
import uz.yarrow.map_sdk.map.NavigationCameraMode
import uz.yarrow.map_sdk.map.NavigationMapOptions
import uz.yarrow.map_sdk.map.RouteMarkerImages
import uz.yarrow.map_sdk.map.UserTrackingMode
import uz.yarrow.map_sdk.map.YarrowMapController
import uz.yarrow.map_sdk.map.navigationRendererOrNull
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationObserver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import uz.yarrow.map_sdk.navigation.models.RouteProgress
import uz.yarrow.map_sdk.support.colorFromHex
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal class NavigationMapRenderer(
    controller: YarrowMapController,
    private val navigator: NavigationManager,
    private var options: NavigationMapOptions,
    val camera: NavigationCamera,
    private val transitions: NavigationCameraTransitions,
) : NavigationObserver {

    // --- Identifiers ---

    private object LayerID {
        const val ROUTE_SOURCE = "yarrow-nav-route-src"
        const val ROUTE_CASING = "yarrow-nav-route-casing"
        const val ROUTE_LINE = "yarrow-nav-route-line"
        const val DESTINATION_SOURCE = "yarrow-nav-destination-src"
        const val DESTINATION_LAYER = "yarrow-nav-destination"
        const val DESTINATION_IMAGE = "yarrow-nav-destination-img"
        const val ORIGIN_SOURCE = "yarrow-nav-origin-src"
        const val ORIGIN_LAYER = "yarrow-nav-origin"
        const val ORIGIN_IMAGE = "yarrow-nav-origin-img"
        const val STOPS_SOURCE = "yarrow-nav-stops-src"
        const val STOPS_LAYER = "yarrow-nav-stops"

        /** Style image of stop marker [number]; each stop feature names its own. */
        fun stopImage(number: Int) = "yarrow-nav-stop-img-$number"

        /** Style image of stop [number] once reached (grey). */
        fun passedStopImage(number: Int) = "yarrow-nav-stop-passed-img-$number"

        /** Feature property carrying a stop's image name (`icon-image` reads it). */
        const val STOP_IMAGE_ATTRIBUTE = "image"
        const val PUCK_SOURCE = "yarrow-nav-puck-src"
        const val PUCK_LAYER = "yarrow-nav-puck"
        const val PUCK_IMAGE = "yarrow-nav-puck-img"

        /**
         * Feature property carrying the puck course; `icon-rotate` reads it, so position and
         * rotation land in the same source update.
         */
        const val COURSE_ATTRIBUTE = "course"
    }

    companion object {
        /** The session's point layers (start, stops, destination pin, puck): what the ruler is kept under. */
        val pointLayerIDs: List<String> =
            listOf(LayerID.ORIGIN_LAYER, LayerID.STOPS_LAYER, LayerID.DESTINATION_LAYER, LayerID.PUCK_LAYER)

        private const val LOG_TAG = "YarrowSDK-Navigation-Map"
    }

    // --- Types ---

    private enum class FollowPhase {
        /** Not following (overview / free). */
        OFF,

        /** The animated move into following is running; per-frame following waits for it. */
        TRANSITIONING,

        /** Per-frame following. */
        TRACKING,
    }

    /**
     * The host's map state from before navigation, given back by [stop]. A renderer that replaces
     * a running one inherits it (see [stopForReplacement]).
     */
    internal data class HostState(
        val showsUserLocation: Boolean = false,
        val trackingMode: UserTrackingMode = UserTrackingMode.NONE,
        /** The host's `setCameraPadding` value; ignored when [usesAutomaticInset]. */
        val padding: MapPadding = MapPadding.ZERO,
        /** The host never set padding: the automatic inset (the system bars) applied. */
        val usesAutomaticInset: Boolean = false,
    )

    /** The last camera written per frame, to skip identical writes while the puck is at rest. */
    private data class AppliedCamera(
        val center: Coordinate,
        val heading: Double,
        val pitch: Double,
        val zoom: Double,
        val width: Int,
        val height: Int,
    )

    private data class Handoff(val center: Coordinate, val heading: Double, val start: Double)

    // --- State ---

    private val controllerRef = WeakReference(controller)
    private var isRunning = false

    /** Host state restored by [stop]. While navigating the renderer owns the padding. */
    private var host = HostState()

    // Route.
    private var route: NavigationRoute? = null

    /** Displayed metres traveled along [route]. */
    private var traveledDistance = 0.0

    /** The gradient stop last written to the style (`null` forces the next write). */
    private var appliedTraveledStop: Double? = null
    private var isRerouting = false

    /** The navigator's `nextStopIndex`: stops from it on are ahead, the ones before reached. */
    private var nextStopIndex: Int? = null

    /** How many stop images (1..n, ahead and passed) are registered with the style. */
    private var stopImageCount = 0

    /** Where the trip began (`NavigationManager.tripOrigin`), marked grey for the whole trip. */
    private var tripOrigin: Coordinate? = null

    /**
     * Where each stop was last marked on a route it lay on, by index in the trip's stops: a route
     * from a reroute starts past the stops already reached (at its distance 0), so those keep the
     * point they had.
     */
    private val markedStops = HashMap<Int, Coordinate>()

    // Puck animation.
    private var displayed: PuckState? = null
    private val animation = PuckAnimation()
    private var lastProgressTime: Double? = null
    private var lastAppliedPuck: PuckState? = null
    private var speed = 0.0

    // Camera.
    private var followPhase = FollowPhase.OFF

    /** Bumped by every camera-mode change; a transition's completion acts only if it still matches. */
    private var transitionToken = 0
    private var transitionDeadline = 0.0
    private var handoff: Handoff? = null
    private var followZoom: Double? = null
    private var lastAppliedCamera: AppliedCamera? = null

    /** The camera has caught up with the puck, so while the puck rests the loop can pause. */
    private var isFollowCameraSettled = false
    private var lastFrameTime: Double? = null

    /** Set once [start] made its own camera move; before that a first progress must not start a second one. */
    private var hasEnteredCamera = false

    // Frame loop (iOS CADisplayLink).
    private val frameCallback = Choreographer.FrameCallback { onFrame(it) }
    private var framePosted = false
    private var paused = true
    private var lastRenderTime: Double? = null

    // Plumbing.
    private var defaultPuckImage: Triple<Bitmap, Double, Float>? = null
    private val gestureListener = MapLibreMap.OnCameraMoveStartedListener { reason ->
        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) userDidInteract()
    }
    private var observedLifecycle: Lifecycle? = null
    private val lifecycleObserver = LifecycleEventObserver { _: LifecycleOwner, event: Lifecycle.Event ->
        // Back on screen: draw the latest fix at once instead of waiting for the next one.
        if (event == Lifecycle.Event.ON_START) ensureDisplayLink()
    }

    // --- Plumbing accessors ---

    private val controller: YarrowMapController?
        get() = controllerRef.get()

    private fun style(): Style? = controller?.map?.style

    private fun now(): Double = System.nanoTime() / 1e9

    private val mapWidth: Int
        get() = controller?.mapView?.width ?: 0

    private val mapHeight: Int
        get() = controller?.mapView?.height ?: 0

    private val density: Float
        get() = controller?.density ?: 1f

    /** Whether the map is on screen: in the background nothing is drawn, so style and camera writes are skipped. */
    private val isVisible: Boolean
        get() {
            val view = controller?.mapView ?: return false
            val owner = view.findViewTreeLifecycleOwner()
            if (owner != null) return owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            return view.windowVisibility == View.VISIBLE
        }

    private val followingPadding: MapPadding
        get() = options.resolvedFollowingPadding(density)

    private val overviewPadding: MapPadding
        get() = options.resolvedOverviewPadding(density)

    // --- Lifecycle ---

    /**
     * Takes over the map: saves the host's user-location / tracking / padding state, subscribes to
     * the navigator, adds the layers (now, or in [styleDidLoad] once a style exists) and moves into
     * following.
     *
     * @param inherited the host state saved by a renderer this one replaces. The map then shows
     *   that session's state (no tracking, navigation padding, maybe no dot), not the host's, so
     *   it must not be read back from the map.
     */
    fun start(inherited: HostState? = null) {
        if (isRunning) return
        val controller = controller ?: return
        isRunning = true

        host = inherited ?: HostState(
            showsUserLocation = controller.showsUserLocation,
            trackingMode = controller.userTrackingMode,
            padding = controller.cameraPadding,
            usesAutomaticInset = controller.usesAutomaticContentInset,
        )
        // MapLibre's own tracking would fight the navigation camera.
        controller.setUserTrackingMode(UserTrackingMode.NONE, animated = false)
        val showsUserLocation = !options.hidesUserLocation && host.showsUserLocation
        if (controller.showsUserLocation != showsUserLocation) controller.showsUserLocation = showsUserLocation
        controller.map.addOnCameraMoveStartedListener(gestureListener)
        observedLifecycle = controller.mapView.findViewTreeLifecycleOwner()?.lifecycle?.also { it.addObserver(lifecycleObserver) }

        // Replays the current values (the trip's start first, as the navigator publishes it:
        // before its route), so a navigator that is already running is picked up here.
        navigator.addObserver(this)

        style()?.let { addLayers(it) }
        beginFollowing(animated = true)
        hasEnteredCamera = true
        Log.i(LOG_TAG, "started")
    }

    /**
     * Removes everything [start] added and gives the map back to the host: user-location dot,
     * camera padding (or the automatic inset, for a host that never set one), and a flat north-up
     * camera (the SDK map disables the tilt gesture, so a tilted / rotated camera would strand the
     * user), then the host's user-tracking mode.
     */
    fun stop() {
        if (!tearDown()) return
        val controller = controller ?: return
        val map = controller.map
        controller.showsUserLocation = host.showsUserLocation

        // Flatten around the current centre, read before the padding change moves the viewport.
        val position = map.cameraPosition
        val center = position.target?.let { Coordinate(it.latitude, it.longitude) }
        val zoom = position.zoom
        val padding = if (host.usesAutomaticInset) {
            // The inset of today's system bars, not the one saved at start (the device may have rotated).
            controller.restoreAutomaticContentInset(animated = true)
            controller.automaticContentInset
        } else {
            controller.setCameraPadding(host.padding, animated = true)
            host.padding
        }
        if (mapWidth > 0 && mapHeight > 0 && center != null && center.isValid) {
            val trackingMode = host.trackingMode
            val flat = CameraValues(center, zoom, bearing = 0.0, tilt = 0.0, padding = padding.cameraPadding())
            transitions.start(map, flat, NavigationTuning.STOP_FLATTEN_DURATION) {
                if (trackingMode == UserTrackingMode.NONE) return@start
                // Navigation restarted before the flattening ended: the new session saved the
                // NONE set by start() as the host's mode; hand it the real one to restore.
                val successor = controller.navigationRendererOrNull()
                if (successor != null) {
                    successor.adoptHostTrackingMode(trackingMode)
                    return@start
                }
                // Resume the host's user tracking, unless a gesture cancelled the flattening.
                val now = map.cameraPosition
                val target = now.target ?: return@start
                val landed = now.tilt < 1 && RouteGeometry.angleDifference(now.bearing, 0.0) < 1 &&
                    RouteGeometry.distance(Coordinate(target.latitude, target.longitude), center) < 10
                if (!landed || controller.userTrackingMode != UserTrackingMode.NONE) return@start
                controller.setUserTrackingMode(trackingMode, animated = true)
            }
        }
        Log.i(LOG_TAG, "stopped")
    }

    /**
     * Tears down like [stop] but leaves the map to the renderer replacing this one, and returns the
     * host state saved when this session started (`null` when not running).
     */
    fun stopForReplacement(): HostState? {
        if (!tearDown()) return null
        Log.i(LOG_TAG, "replaced")
        return host
    }

    /** The map view is being destroyed: unsubscribe, without touching the map. */
    fun detach() {
        if (!isRunning) return
        isRunning = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        framePosted = false
        paused = true
        navigator.removeObserver(this)
        transitionToken += 1
        followPhase = FollowPhase.OFF
        handoff = null
        runCatching { controller?.map?.removeOnCameraMoveStartedListener(gestureListener) }
        observedLifecycle?.removeObserver(lifecycleObserver)
        observedLifecycle = null
    }

    /**
     * A session stopped just before this one started finished flattening only now, and hands over
     * the host's tracking mode: this session saved the NONE that session had set.
     */
    fun adoptHostTrackingMode(mode: UserTrackingMode) {
        if (!isRunning || host.trackingMode != UserTrackingMode.NONE) return
        host = host.copy(trackingMode = mode)
    }

    /** Stops the plumbing and removes the layers; the host state is left to the caller. */
    private fun tearDown(): Boolean {
        if (!isRunning) return false
        detach()
        style()?.let { removeLayers(it) }
        return true
    }

    /**
     * Applies new appearance / camera options mid-session. Only what changed is touched, so a host
     * can call this whenever its overlays resize without re-uploading the route.
     */
    fun update(newOptions: NavigationMapOptions) {
        val old = options
        options = newOptions
        if (!isRunning) return
        val controller = controller ?: return

        if (newOptions.hidesUserLocation != old.hidesUserLocation) {
            controller.showsUserLocation = !newOptions.hidesUserLocation && host.showsUserLocation
        }

        style()?.let { style ->
            applyRouteStyle(style)
            if (newOptions.puckImage !== old.puckImage || newOptions.puckSize != old.puckSize) {
                puckImage()?.let { style.addImage(LayerID.PUCK_IMAGE, it) }
            }
            if (newOptions.showsDestinationMarker != old.showsDestinationMarker ||
                newOptions.showsOriginMarker != old.showsOriginMarker ||
                newOptions.traveledRouteColor != old.traveledRouteColor
            ) {
                rebuildMarkers(style)
            }
        }

        val followingChanged = newOptions.resolvedFollowingPadding(density) != old.resolvedFollowingPadding(density) ||
            newOptions.followingPitch != old.followingPitch ||
            newOptions.followingZoom != old.followingZoom ||
            newOptions.courseUp != old.courseUp
        val overviewChanged = newOptions.resolvedOverviewPadding(density) != old.resolvedOverviewPadding(density)
        if (camera.mode.value == NavigationCameraMode.FOLLOWING && followPhase != FollowPhase.OFF && followingChanged) {
            // Re-enter following so the new padding / pitch / zoom animate in; a per-frame camera
            // write would apply a padding change as a jump.
            beginFollowing(animated = true)
        } else if (camera.mode.value == NavigationCameraMode.OVERVIEW && overviewChanged) {
            showOverview(animated = true)
        }
    }

    /** A style switch removes all runtime layers and images; re-add them with the current state. */
    fun styleDidLoad(style: Style) {
        if (!isRunning) return
        addLayers(style)
    }

    // --- Camera modes ---

    fun setCameraMode(mode: NavigationCameraMode, animated: Boolean) {
        if (!isRunning) return
        when (mode) {
            NavigationCameraMode.FOLLOWING -> {
                // Already following (or moving into it): nothing to do.
                if (camera.mode.value == NavigationCameraMode.FOLLOWING && followPhase != FollowPhase.OFF) return
                beginFollowing(animated)
            }
            NavigationCameraMode.OVERVIEW -> showOverview(animated)
            NavigationCameraMode.FREE -> releaseCamera()
        }
    }

    /**
     * Moves the camera onto the puck in one animated transition, after which per-frame following
     * takes over in its completion.
     */
    private fun beginFollowing(animated: Boolean) {
        val controller = controller ?: return
        transitionToken += 1
        val token = transitionToken
        handoff = null
        lastAppliedCamera = null
        isFollowCameraSettled = false
        publishMode(NavigationCameraMode.FOLLOWING)

        // Recorded as the map's padding; the transition below animates it in with the camera.
        val padding = followingPadding
        controller.setCameraPadding(padding, animated = animated)
        val zoom = preferredFollowZoom()
        followZoom = zoom

        val duration = NavigationTuning.TRANSITION_DURATION
        // Aim where the puck will be when the transition ends, not where it is now.
        val target = animation.state(now() + duration, route) ?: routeStartState()
        if (!animated || target == null || style() == null || mapWidth <= 0 || mapHeight <= 0) {
            followPhase = FollowPhase.TRACKING
            ensureDisplayLink()
            return
        }

        val heading = if (options.courseUp) target.course else 0.0
        followPhase = FollowPhase.TRANSITIONING
        // Safety net: should the transition never report its end, following starts anyway.
        transitionDeadline = now() + duration + NavigationTuning.TRANSITION_SAFETY_MARGIN
        val destination = makeCamera(target.coordinate, heading, options.followingPitch, zoom, padding)
        transitions.start(controller.map, destination, duration) {
            if (isRunning && transitionToken == token && camera.mode.value == NavigationCameraMode.FOLLOWING &&
                followPhase == FollowPhase.TRANSITIONING
            ) {
                startTracking(target.coordinate, heading)
            }
        }
        ensureDisplayLink()
    }

    private fun startTracking(center: Coordinate, heading: Double) {
        followPhase = FollowPhase.TRACKING
        handoff = Handoff(center, heading, now())
        lastAppliedCamera = null
        isFollowCameraSettled = false
        ensureDisplayLink()
    }

    /** Frames the rest of the route, puck to destination, flat and north up. */
    private fun showOverview(animated: Boolean) {
        val controller = controller ?: return
        val map = controller.map
        transitionToken += 1
        followPhase = FollowPhase.OFF
        handoff = null
        publishMode(NavigationCameraMode.OVERVIEW)

        // Frame inside the overview padding alone, as the camera padding: the host's padding from
        // before navigation (e.g. a route-preview card's) is not stacked under it.
        val padding = overviewPadding
        controller.setCameraPadding(padding, animated = animated)
        val width = mapWidth
        val height = mapHeight
        if (width <= 0 || height <= 0) return

        val coordinates = ArrayList<Coordinate>()
        displayed?.let { coordinates += it.coordinate }
        route?.let { route ->
            val from = if (displayed?.routeId == route.id) traveledDistance else 0.0
            val remaining = route.coordinates(from, route.distance)
            coordinates += remaining.ifEmpty { listOf(route.destination) }
        }
        val points = coordinates.filter { it.isValid }

        val current = map.cameraPosition
        val target = if (points.size >= 2) {
            val d = density.toDouble()
            val insets = EdgeInsets(
                top = padding.top / d, left = padding.leading / d,
                bottom = padding.bottom / d, right = padding.trailing / d,
            )
            val fit = FlatCameraFit.fit(
                points, width / d, height / d, insets,
                minZoom = controller.options.minZoom, maxZoom = controller.options.maxZoom,
            ) ?: return
            CameraValues(fit.center, fit.zoom, bearing = 0.0, tilt = 0.0, padding = padding.cameraPadding())
        } else {
            val center = points.firstOrNull() ?: current.target?.let { Coordinate(it.latitude, it.longitude) } ?: return
            CameraValues(center, current.zoom, bearing = 0.0, tilt = 0.0, padding = padding.cameraPadding())
        }
        transitions.start(map, target, if (animated) NavigationTuning.TRANSITION_DURATION else 0.0) {}
    }

    /** Leaves the camera where it is (the user moved the map). The puck keeps animating. */
    private fun releaseCamera() {
        transitionToken += 1
        followPhase = FollowPhase.OFF
        handoff = null
        publishMode(NavigationCameraMode.FREE)
    }

    private fun publishMode(mode: NavigationCameraMode) {
        camera.publish(mode)
    }

    /** A pan, pinch, rotate, quick zoom, double or two-finger tap started. */
    private fun userDidInteract() {
        if (!isRunning || camera.mode.value == NavigationCameraMode.FREE) return
        releaseCamera()
    }

    // --- Navigator updates ---

    override fun routeDidChange(route: NavigationRoute?) {
        if (!isRunning || route?.id == this.route?.id) return
        this.route = route
        // A new route starts untraveled; progress on it re-grows the traveled part.
        traveledDistance = 0.0
        appliedTraveledStop = null
        style()?.let { style ->
            style.getSourceAs<GeoJsonSource>(LayerID.ROUTE_SOURCE)?.setGeoJson(routeShape())
            style.getSourceAs<GeoJsonSource>(LayerID.DESTINATION_SOURCE)?.setGeoJson(destinationShape())
            updateStops(style)
            applyTraveledProgress(style)
        }
        // A reroute while the whole route is shown: frame the new one.
        if (route != null && camera.mode.value == NavigationCameraMode.OVERVIEW) showOverview(animated = true)
        // Before the first fix the following camera aims at the route start, which just moved;
        // wake a loop paused with nothing to follow.
        if (camera.mode.value == NavigationCameraMode.FOLLOWING && followPhase == FollowPhase.TRACKING) ensureDisplayLink()
    }

    override fun progressDidChange(progress: RouteProgress?) {
        if (!isRunning) return
        if (progress == null) {
            // The navigator stopped: nothing left to show.
            clearPuck()
            return
        }

        val now = now()
        val location = progress.location
        val target = PuckState(
            coordinate = location.coordinate, course = location.course,
            distanceAlong = location.distanceAlongRoute, isOnRoute = location.isOnRoute,
            routeId = progress.route.id,
        )
        speed = max(location.speed, 0.0)

        // Animate from what is on screen now, over about the time the next fix will take. In the
        // background nothing is drawn, so the style and camera writes are skipped; the first frame
        // back jumps to the latest fix instead of replaying everything missed as one long glide.
        val visible = isVisible
        val current = displayed
        val isFirst = current == null
        if (visible && current != null && !PuckMotion.isSameSpot(current, target) &&
            RouteGeometry.distance(current.coordinate, target.coordinate) < NavigationTuning.TELEPORT_DISTANCE
        ) {
            animation.from = current
            animation.duration = PuckMotion.animationDuration(now - (lastProgressTime ?: now))
        } else {
            // Also for a fix where the puck already is (standing still): no animation, so the
            // loop can pause instead of running for the whole interval to the next fix.
            animation.from = null
            animation.duration = 0.0
        }
        animation.to = target
        animation.start = now
        lastProgressTime = now

        // The first fix after following began with nothing to follow: glide to it, don't jump.
        // Start the glide before drawing: a tracking frame would put the camera straight on the
        // puck, leaving the glide nothing to animate.
        if (visible && isFirst && hasEnteredCamera && camera.mode.value == NavigationCameraMode.FOLLOWING &&
            followPhase == FollowPhase.TRACKING
        ) {
            beginFollowing(animated = true)
        }
        if (visible) renderFrame(now)
        ensureDisplayLink()
    }

    /** A stop was reached (or a new session started): the stops reached turn grey. */
    override fun nextStopDidChange(index: Int?) {
        if (!isRunning || index == nextStopIndex) return
        nextStopIndex = index
        style()?.let { updateStops(it) }
    }

    /**
     * A trip started (or ended): mark where it began. Published before the trip's route, so the
     * stops' memory of an earlier trip is gone before the new route's stops are placed.
     */
    override fun tripOriginDidChange(origin: Coordinate?) {
        if (!isRunning || origin == tripOrigin) return
        tripOrigin = origin
        markedStops.clear()
        style()?.getSourceAs<GeoJsonSource>(LayerID.ORIGIN_SOURCE)?.setGeoJson(originShape())
    }

    override fun stateDidChange(state: NavigationManager.State) {
        if (!isRunning) return
        val rerouting = state == NavigationManager.State.REROUTING
        if (rerouting == isRerouting) return
        isRerouting = rerouting
        style()?.let { applyRouteStyle(it) }
    }

    private fun clearPuck() {
        displayed = null
        animation.clear()
        lastProgressTime = null
        lastAppliedPuck = null
        style()?.getSourceAs<GeoJsonSource>(LayerID.PUCK_SOURCE)?.setGeoJson(emptyShape())
    }

    private fun routeStartState(): PuckState? = route?.let { PuckMotion.routeStart(it) }

    // --- Frames ---

    private fun onFrame(frameTimeNanos: Long) {
        framePosted = false
        if (!isRunning || paused) return
        // Not drawn in the background; ON_START resumes the loop.
        if (!isVisible) {
            paused = true
            lastFrameTime = null
            return
        }
        val time = frameTimeNanos / 1e9
        // ~30 fps, like iOS's preferred frame rate.
        val last = lastRenderTime
        if (last != null && time - last < 1.0 / NavigationTuning.FRAME_RATE - 0.004) {
            postFrame()
            return
        }
        lastRenderTime = time
        renderFrame(time)
        if (!needsFrames(time)) {
            paused = true
            lastFrameTime = null
        } else {
            postFrame()
        }
    }

    /**
     * Whether the next frame can still change something. `false` pauses the loop; a new fix, a
     * route change or a move into following resumes it ([ensureDisplayLink]).
     */
    private fun needsFrames(time: Double): Boolean {
        // The puck is still gliding to the latest fix.
        if (animation.isRunning(time)) return true
        if (camera.mode.value != NavigationCameraMode.FOLLOWING) return false
        return when (followPhase) {
            FollowPhase.OFF -> false
            // Frames check the transition's safety deadline.
            FollowPhase.TRANSITIONING -> true
            // The puck is at rest: only until the camera has caught up with it. This also pauses
            // with nothing to follow (before the first route, or after the navigator stopped).
            FollowPhase.TRACKING -> !isFollowCameraSettled
        }
    }

    private fun ensureDisplayLink() {
        if (!isRunning) return
        if (paused) {
            lastFrameTime = null
            paused = false
        }
        postFrame()
    }

    private fun postFrame() {
        if (framePosted) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun renderFrame(time: Double) {
        val dt = lastFrameTime?.let { min(max(time - it, 0.0), NavigationTuning.MAXIMUM_FRAME_STEP) } ?: 0.0
        lastFrameTime = time

        animation.state(time, route)?.let { state ->
            displayed = state
            applyPuck(state)
            val route = route
            if (route != null && state.routeId == route.id) {
                traveledDistance = state.distanceAlong
                style()?.let { applyTraveledProgress(it) }
            }
        }

        when (followPhase) {
            FollowPhase.TRACKING -> if (camera.mode.value == NavigationCameraMode.FOLLOWING) applyFollowCamera(time, dt)
            FollowPhase.TRANSITIONING -> {
                if (now() > transitionDeadline) {
                    val position = controller?.map?.cameraPosition
                    val target = position?.target
                    if (position != null && target != null) {
                        startTracking(Coordinate(target.latitude, target.longitude), position.bearing)
                    }
                }
            }
            FollowPhase.OFF -> Unit
        }
    }

    private fun applyPuck(state: PuckState) {
        lastAppliedPuck?.let { if (PuckMotion.isSameSpot(it, state)) return }
        val source = style()?.getSourceAs<GeoJsonSource>(LayerID.PUCK_SOURCE) ?: return
        source.setGeoJson(puckFeature(state))
        lastAppliedPuck = state
    }

    // --- Following camera ---

    private fun applyFollowCamera(time: Double, dt: Double) {
        // Nothing to follow (no route or fix yet, or the navigator stopped): nothing to animate.
        isFollowCameraSettled = true
        val map = controller?.map ?: return
        val target = displayed ?: routeStartState() ?: return

        val step = FollowCameraMath.smoothZoom(followZoom, preferredFollowZoom(), dt, isFixed = options.followingZoom != null)
        val zoom = step.zoom
        followZoom = zoom

        var center = target.coordinate
        var heading = if (options.courseUp) target.course else 0.0
        handoff?.let { handoff ->
            val t = (time - handoff.start) / NavigationTuning.HANDOFF_DURATION
            if (t >= 1) {
                this.handoff = null
            } else {
                val eased = FollowCameraMath.smoothstep(max(t, 0.0))
                center = RouteGeometry.interpolate(handoff.center, center, eased)
                heading = handoff.heading + PuckMotion.shortestDelta(handoff.heading, heading) * eased
            }
        }
        isFollowCameraSettled = step.converged && handoff == null

        val width = mapWidth
        val height = mapHeight
        if (width <= 0 || height <= 0 || !center.isValid) return
        val pitch = options.followingPitch
        lastAppliedCamera?.let { last ->
            if (last.width == width && last.height == height &&
                abs(last.center.latitude - center.latitude) < 1e-8 &&
                abs(last.center.longitude - center.longitude) < 1e-8 &&
                abs(PuckMotion.shortestDelta(last.heading, heading)) < 0.01 &&
                abs(last.pitch - pitch) < 0.01 && abs(last.zoom - zoom) < NavigationTuning.ZOOM_EPSILON
            ) {
                return
            }
        }
        val camera = makeCamera(center, heading, pitch, zoom, followingPadding)
        map.moveCamera(CameraUpdateFactory.newCameraPosition(camera.toCameraPosition()))
        lastAppliedCamera = AppliedCamera(center, heading, pitch, zoom, width, height)
    }

    /** The following zoom: fixed by the options, or by speed (closer when slow, wider when fast). */
    private fun preferredFollowZoom(): Double = FollowCameraMath.preferredZoom(options.followingZoom, route?.profile, speed)

    private fun makeCamera(center: Coordinate, heading: Double, pitch: Double, zoom: Double, padding: MapPadding): CameraValues =
        CameraValues(center, zoom, bearing = RouteGeometry.normalized(heading), tilt = pitch, padding = padding.cameraPadding())

    // --- Layers ---

    private fun addLayers(style: Style) {
        removeLayers(style)

        // Route: line metrics make `line-progress` available to the traveled-part gradient.
        style.addSource(GeoJsonSource(LayerID.ROUTE_SOURCE, routeShape(), GeoJsonOptions().withLineMetrics(true)))
        val casing = LineLayer(LayerID.ROUTE_CASING, LayerID.ROUTE_SOURCE).withProperties(
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        )
        val line = LineLayer(LayerID.ROUTE_LINE, LayerID.ROUTE_SOURCE).withProperties(
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        )
        // Below the base map's labels so street names stay readable over the route.
        val labels = style.layers.firstOrNull { it is SymbolLayer && !it.id.startsWith("yarrow-") }
        if (labels != null) {
            style.addLayerBelow(casing, labels.id)
            style.addLayerBelow(line, labels.id)
        } else {
            style.addLayer(casing)
            style.addLayer(line)
        }
        appliedTraveledStop = null
        applyRouteStyle(style)

        addOrigin(style)
        addStops(style)
        addDestination(style)

        // Puck, added last so it draws over everything, labels and markers included.
        puckImage()?.let { image ->
            style.addImage(LayerID.PUCK_IMAGE, image)
            val source = GeoJsonSource(LayerID.PUCK_SOURCE, displayed?.let { FeatureCollection.fromFeature(puckFeature(it)) } ?: emptyShape())
            style.addSource(source)
            val puck = SymbolLayer(LayerID.PUCK_LAYER, LayerID.PUCK_SOURCE).withProperties(
                PropertyFactory.iconImage(LayerID.PUCK_IMAGE),
                PropertyFactory.iconRotate(Expression.get(LayerID.COURSE_ATTRIBUTE)),
                // Lie flat on the (tilted) map and turn with it: the arrow points along the road.
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            )
            style.addLayer(puck)
            lastAppliedPuck = displayed
        }
    }

    private fun removeLayers(style: Style) {
        removeLayersAndSource(style, LayerID.PUCK_SOURCE, listOf(LayerID.PUCK_LAYER))
        removeLayersAndSource(style, LayerID.DESTINATION_SOURCE, listOf(LayerID.DESTINATION_LAYER))
        removeStops(style)
        removeLayersAndSource(style, LayerID.ORIGIN_SOURCE, listOf(LayerID.ORIGIN_LAYER))
        removeLayersAndSource(style, LayerID.ROUTE_SOURCE, listOf(LayerID.ROUTE_LINE, LayerID.ROUTE_CASING))
        runCatching { style.removeImage(LayerID.PUCK_IMAGE) }
        runCatching { style.removeImage(LayerID.DESTINATION_IMAGE) }
        runCatching { style.removeImage(LayerID.ORIGIN_IMAGE) }
        lastAppliedPuck = null
        appliedTraveledStop = null
    }

    /** The destination pin: the controller's `routeMarkerStyle` (the same pin `drawRoute` uses). */
    private fun destinationImage(): Bitmap? {
        val controller = controller ?: return null
        if (!options.showsDestinationMarker || !controller.routeMarkerStyle.showsDestination) return null
        return controller.routeMarkerStyle.resolvedDestination(controller.markerScale)
    }

    /** `YarrowMapController.routeMarkerStyle` changed: re-draw the start, the stops and the destination pin. */
    fun routeMarkerStyleDidChange() {
        if (!isRunning) return
        style()?.let { rebuildMarkers(it) }
    }

    /** Re-draws the start, the stops and the destination pin (new images, shown or not), in their order under the puck. */
    private fun rebuildMarkers(style: Style) {
        removeLayersAndSource(style, LayerID.DESTINATION_SOURCE, listOf(LayerID.DESTINATION_LAYER))
        runCatching { style.removeImage(LayerID.DESTINATION_IMAGE) }
        removeStops(style)
        removeLayersAndSource(style, LayerID.ORIGIN_SOURCE, listOf(LayerID.ORIGIN_LAYER))
        runCatching { style.removeImage(LayerID.ORIGIN_IMAGE) }
        addOrigin(style)
        addStops(style)
        addDestination(style)
    }

    /**
     * Adds a marker layer under the puck (on top while there is none yet), so the markers stack in
     * the order they are added: start, stops, destination pin, then the puck over them all.
     */
    private fun insertMarkerLayer(layer: Layer, style: Style) {
        if (style.getLayer(LayerID.PUCK_LAYER) != null) style.addLayerBelow(layer, LayerID.PUCK_LAYER) else style.addLayer(layer)
    }

    /** The grey of what is behind the user: the traveled line's colour. */
    private val passedMarkerColor: Int
        get() = colorFromHex(options.traveledRouteColor ?: NavigationTuning.PASSED_MARKER_COLOR)

    // --- Start ---

    /**
     * The trip's start: `routeMarkerStyle`'s origin ring in the passed grey (a custom
     * `originImage` as given). Only with `showsOriginMarker` and `routeMarkerStyle.showsOrigin`.
     */
    private fun addOrigin(style: Style) {
        val controller = controller ?: return
        val markerStyle = controller.routeMarkerStyle
        if (!options.showsOriginMarker || !markerStyle.showsOrigin) return
        val image = markerStyle.originImage ?: RouteMarkerImages.origin(passedMarkerColor, controller.markerScale)
        style.addImage(LayerID.ORIGIN_IMAGE, image)
        style.addSource(GeoJsonSource(LayerID.ORIGIN_SOURCE, originShape()))
        val layer = SymbolLayer(LayerID.ORIGIN_LAYER, LayerID.ORIGIN_SOURCE).withProperties(
            PropertyFactory.iconImage(LayerID.ORIGIN_IMAGE),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
        insertMarkerLayer(layer, style)
    }

    private fun originShape(): FeatureCollection {
        val origin = tripOrigin ?: return emptyShape()
        return FeatureCollection.fromFeature(Feature.fromGeometry(origin.toPoint(), JsonObject(), "yarrow-nav-origin"))
    }

    // --- Stops ---

    /**
     * The numbered stop markers, over the start and under the destination pin and the puck. Only
     * with `routeMarkerStyle.showsStops`; the reached ones in the passed grey.
     */
    private fun addStops(style: Style) {
        val controller = controller ?: return
        if (!controller.routeMarkerStyle.showsStops) return
        registerStopImages(style)
        style.addSource(GeoJsonSource(LayerID.STOPS_SOURCE, stopsShape()))
        val layer = SymbolLayer(LayerID.STOPS_LAYER, LayerID.STOPS_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(LayerID.STOP_IMAGE_ATTRIBUTE)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
        if (style.getLayer(LayerID.DESTINATION_LAYER) != null) {
            style.addLayerBelow(layer, LayerID.DESTINATION_LAYER)
        } else {
            insertMarkerLayer(layer, style)
        }
    }

    private fun removeStops(style: Style) {
        removeLayersAndSource(style, LayerID.STOPS_SOURCE, listOf(LayerID.STOPS_LAYER))
        for (number in 1..stopImageCount) {
            runCatching { style.removeImage(LayerID.stopImage(number)) }
            runCatching { style.removeImage(LayerID.passedStopImage(number)) }
        }
        stopImageCount = 0
    }

    /** The route or the next stop changed: re-shape the markers (new images for a longer trip). */
    private fun updateStops(style: Style) {
        val source = style.getSourceAs<GeoJsonSource>(LayerID.STOPS_SOURCE) ?: return
        registerStopImages(style)
        source.setGeoJson(stopsShape())
    }

    /** Images for stops 1..n of the current route the style does not have yet, ahead and reached. */
    private fun registerStopImages(style: Style) {
        val controller = controller ?: return
        val count = route?.stops?.size ?: return
        if (count <= stopImageCount) return
        val markerStyle = controller.routeMarkerStyle
        val scale = controller.markerScale
        val typeface = controller.markerNumberTypeface
        val passed = passedMarkerColor
        for (number in (stopImageCount + 1)..count) {
            style.addImage(LayerID.stopImage(number), markerStyle.resolvedStop(number, scale, typeface))
            style.addImage(LayerID.passedStopImage(number), RouteMarkerImages.stop(number, passed, scale, typeface))
        }
        stopImageCount = count
    }

    /**
     * A point per stop of the trip, naming its numbered image: grey for the stops reached (before
     * `nextStopIndex`; all of them once it is `null`), the marker colour for the ones ahead.
     */
    private fun stopsShape(): FeatureCollection {
        val route = route ?: return emptyShape()
        if (route.stops.isEmpty()) return emptyShape()
        val next = nextStopIndex ?: route.stops.size
        val features = route.stops.indices.mapNotNull { index ->
            val coordinate = stopPoint(index, route) ?: return@mapNotNull null
            val properties = JsonObject().apply {
                addProperty(
                    LayerID.STOP_IMAGE_ATTRIBUTE,
                    if (index < next) LayerID.passedStopImage(index + 1) else LayerID.stopImage(index + 1),
                )
            }
            Feature.fromGeometry(coordinate.toPoint(), properties, "yarrow-nav-stop-${index + 1}")
        }
        return FeatureCollection.fromFeatures(features)
    }

    /**
     * Where stop [index] is marked: where [route] reaches it while it lies on the route (ahead, or
     * reached on this route); a stop reached before a reroute keeps the point it was marked at,
     * or (never marked in this session) the requested point.
     */
    private fun stopPoint(index: Int, route: NavigationRoute): Coordinate? {
        if (index >= route.reachedStopCount) {
            route.stopCoordinate(index)?.let { point ->
                markedStops[index] = point
                return point
            }
        }
        return markedStops[index] ?: route.stops.getOrNull(index)
    }

    private fun addDestination(style: Style) {
        val image = destinationImage() ?: return
        style.addImage(LayerID.DESTINATION_IMAGE, image)
        style.addSource(GeoJsonSource(LayerID.DESTINATION_SOURCE, destinationShape()))
        val pin = SymbolLayer(LayerID.DESTINATION_LAYER, LayerID.DESTINATION_SOURCE).withProperties(
            PropertyFactory.iconImage(LayerID.DESTINATION_IMAGE),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
        // Keep the puck on top when the pin is re-added mid-session.
        insertMarkerLayer(pin, style)
    }

    /** Width, opacity and colours of the route layers (colours via the traveled gradient). */
    private fun applyRouteStyle(style: Style) {
        val opacity = if (isRerouting) NavigationTuning.REROUTING_OPACITY.toFloat() else 1f
        (style.getLayer(LayerID.ROUTE_LINE) as? LineLayer)?.setProperties(
            PropertyFactory.lineWidth(options.routeWidth.toFloat()),
            PropertyFactory.lineOpacity(opacity),
        )
        (style.getLayer(LayerID.ROUTE_CASING) as? LineLayer)?.setProperties(
            PropertyFactory.lineWidth((options.routeWidth + NavigationTuning.CASING_EXTRA_WIDTH * 2).toFloat()),
            PropertyFactory.lineOpacity(opacity),
        )
        appliedTraveledStop = null
        applyTraveledProgress(style)
    }

    /**
     * Moves the traveled / ahead boundary of both route layers to the displayed progress. Called
     * every frame; returns before touching the style unless the boundary really moved.
     */
    private fun applyTraveledProgress(style: Style) {
        val stop = TraveledGradient.stop(route, traveledDistance)
        if (!TraveledGradient.needsWrite(appliedTraveledStop, stop)) return
        val line = style.getLayer(LayerID.ROUTE_LINE) as? LineLayer ?: return
        val casing = style.getLayer(LayerID.ROUTE_CASING) as? LineLayer ?: return
        appliedTraveledStop = stop

        val ahead = colorFromHex(options.routeColor)
        val border = colorFromHex(options.routeCasingColor)
        // No traveled colour: the traveled part disappears, casing included. With one, the casing
        // keeps its colour so the grey line stays as wide, and as outlined, as the line ahead.
        val traveled = options.traveledRouteColor?.let { colorFromHex(it) } ?: Color.TRANSPARENT
        val traveledBorder = if (options.traveledRouteColor == null) Color.TRANSPARENT else border
        line.setProperties(PropertyFactory.lineGradient(gradient(traveled, ahead, stop)))
        casing.setProperties(PropertyFactory.lineGradient(gradient(traveledBorder, border, stop)))
    }

    /** [traveled] below [stop] (a `line-progress` fraction), [ahead] from it on. */
    private fun gradient(traveled: Int, ahead: Int, stop: Double): Expression =
        Expression.step(Expression.lineProgress(), Expression.color(traveled), Expression.stop(stop, Expression.color(ahead)))

    // --- Shapes and images ---

    private fun emptyShape(): FeatureCollection = FeatureCollection.fromFeatures(emptyList<Feature>())

    private fun routeShape(): FeatureCollection {
        val route = route ?: return emptyShape()
        if (route.coordinates.size < 2) return emptyShape()
        val line = LineString.fromLngLats(route.coordinates.map { it.toPoint() })
        return FeatureCollection.fromFeature(Feature.fromGeometry(line, JsonObject(), "yarrow-nav-route"))
    }

    private fun destinationShape(): FeatureCollection {
        val route = route ?: return emptyShape()
        return FeatureCollection.fromFeature(Feature.fromGeometry(route.destination.toPoint(), JsonObject(), "yarrow-nav-destination"))
    }

    private fun puckFeature(state: PuckState): Feature {
        val properties = JsonObject().apply { addProperty(LayerID.COURSE_ATTRIBUTE, state.course) }
        return Feature.fromGeometry(state.coordinate.toPoint(), properties, "yarrow-nav-puck")
    }

    /** The host's puck image, or the default arrow rendered for the current size and density. */
    private fun puckImage(): Bitmap? {
        options.puckImage?.let { return it }
        val controller = controller ?: return null
        val density = controller.density
        defaultPuckImage?.let { (image, size, cachedDensity) ->
            if (size == options.puckSize && cachedDensity == density) return image
        }
        return NavigationPuck.defaultArrow(controller.context, options.puckSize, density).also {
            defaultPuckImage = Triple(it, options.puckSize, density)
        }
    }

    private fun Coordinate.toPoint(): Point = Point.fromLngLat(longitude, latitude)
}
