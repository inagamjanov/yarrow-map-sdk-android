// Map side of turn-by-turn navigation: renders a NavigationManager session on the map (the route
// with its traveled part greyed out, the trip's start and the stops reached too), a navigation
// puck that glides along the route, and a camera that follows it (course-up, tilted) until the
// user pans away. Port of the iOS SDK's Navigation/Map/YarrowMapController+Navigation.swift.
//
//     val navigator = NavigationManager(context)
//     navigator.start(to = destination)
//     val camera = controller.startNavigation(navigator)
//     ...
//     camera.follow()             // "Recenter" after the user panned
//     camera.showOverview()       // frame the remaining route
//     controller.stopNavigation()
//
// The renderer itself is navigation/map/NavigationMapRenderer.kt; this file keeps one per map
// controller (a feature state) and plugs it into the controller's hooks: style reloads (the
// navigation layers go on top of everything the SDK draws), route marker style changes, camera
// commands (which end the navigation camera's own animated moves) and the map's teardown.

package uz.yarrow.map_sdk.map

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.map.NavigationCameraTransitions
import uz.yarrow.map_sdk.navigation.map.NavigationMapRenderer
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** The navigation camera's mode. [rawValue] is the iOS SDK's raw value. */
enum class NavigationCameraMode(val rawValue: String) {
    /**
     * Follows the puck: centred in the following padding, rotated to the direction of travel,
     * tilted, zoomed by speed.
     */
    FOLLOWING("following"),

    /** Frames the remaining route, north up, flat. */
    OVERVIEW("overview"),

    /** The user moved the map; the camera stays where they left it. */
    FREE("free"),
}

/**
 * The navigation camera of a map, returned by [YarrowMapController.startNavigation]. Observe
 * [mode] (or [onModeChange]) to show a "Recenter" button while the camera is [NavigationCameraMode.FREE].
 * Main thread only.
 */
class NavigationCamera internal constructor() {

    private val _mode = MutableStateFlow(NavigationCameraMode.FOLLOWING)

    /**
     * The current mode. Switches to [NavigationCameraMode.FREE] by itself when the user pans,
     * zooms or rotates the map.
     *
     * Meaningful only while this camera's navigation is on the map: after `stopNavigation()`, or a
     * newer `startNavigation`, it keeps its last value and the methods below do nothing.
     */
    val mode: StateFlow<NavigationCameraMode> = _mode.asStateFlow()

    private var modeHandler: ((NavigationCameraMode) -> Unit)? = null

    internal var renderer: WeakReference<NavigationMapRenderer>? = null

    /** Resumes following the puck. */
    fun follow() {
        renderer?.get()?.setCameraMode(NavigationCameraMode.FOLLOWING, animated = true)
    }

    /** Frames the remaining route. */
    fun showOverview() {
        renderer?.get()?.setCameraMode(NavigationCameraMode.OVERVIEW, animated = true)
    }

    /**
     * The overview button's action: from [NavigationCameraMode.OVERVIEW] resumes following; from
     * following or free shows the overview. Use [follow] for a "Recenter" button.
     */
    fun toggleOverview() {
        if (mode.value == NavigationCameraMode.OVERVIEW) follow() else showOverview()
    }

    /** Called whenever [mode] changes (replaces the previous handler; `null` removes it). */
    fun onModeChange(handler: ((NavigationCameraMode) -> Unit)?) {
        modeHandler = handler
    }

    internal fun publish(mode: NavigationCameraMode) {
        if (_mode.value == mode) return
        _mode.value = mode
        modeHandler?.invoke(mode)
    }
}

/**
 * Appearance and camera behaviour of navigation on the map.
 *
 * Paddings are [MapPadding]s in pixels, like every camera padding of the SDK; `null` (the
 * default) uses the iOS SDK's defaults in dp, converted for the screen density.
 */
data class NavigationMapOptions(
    /** Color of the route ahead (hex). */
    val routeColor: String = "#FE6D00",
    /** Color of the casing drawn under the route (hex). */
    val routeCasingColor: String = "#FFFFFF",
    /**
     * Color of the part already traveled (hex); `null` hides it. The trip's start and the stops
     * already reached are marked in it too (in the default grey when `null`).
     */
    val traveledRouteColor: String? = "#AEB4BE",
    /** Route line width, in dp. */
    val routeWidth: Double = 8.0,
    /**
     * Custom puck image, pointing up (north): it is rotated to the direction of travel. `null`
     * uses the SDK's navigation arrow. Set the bitmap's density so it shows at the size you want.
     */
    val puckImage: Bitmap? = null,
    /** Puck size in dp (the longer side), used for the default arrow. */
    val puckSize: Double = 44.0,
    /** Show a pin at the destination. */
    val showsDestinationMarker: Boolean = true,
    /**
     * Keep the trip's start marked for the whole trip (`NavigationManager.tripOrigin`): the route
     * preview's start ring, greyed as passed; reroutes keep it where the trip began.
     */
    val showsOriginMarker: Boolean = true,
    /** Zoom while following; `null` adapts to speed (closer when slow, wider when fast). */
    val followingZoom: Double? = null,
    /** Camera tilt while following, in degrees (0 = flat). */
    val followingPitch: Double = 45.0,
    /** Rotate the map to the direction of travel while following (`false` keeps north up). */
    val courseUp: Boolean = true,
    /**
     * Screen insets while following, in pixels. The puck sits at the centre of the area left
     * inside them: a large top inset puts it low on the screen, leaving the road ahead visible.
     * Account for your own overlays (instruction banner, bottom bar) here. `null`: 300 dp top,
     * 40 dp bottom.
     */
    val followingPadding: MapPadding? = null,
    /**
     * Screen insets used to frame the route in overview mode, in pixels. The route is framed
     * inside these alone: camera padding set with `setCameraPadding` before navigation is not
     * added to them. `null`: 180 dp top, 48 dp leading and trailing, 230 dp bottom.
     */
    val overviewPadding: MapPadding? = null,
    /** Hide the map's own user-location dot while navigating (the puck replaces it). */
    val hidesUserLocation: Boolean = true,
) {

    /** [followingPadding], or its default for the screen [density]. */
    internal fun resolvedFollowingPadding(density: Float): MapPadding =
        followingPadding ?: dpPadding(DEFAULT_FOLLOWING_PADDING_DP, density)

    /** [overviewPadding], or its default for the screen [density]. */
    internal fun resolvedOverviewPadding(density: Float): MapPadding =
        overviewPadding ?: dpPadding(DEFAULT_OVERVIEW_PADDING_DP, density)

    internal companion object {
        /** iOS `MapPadding(top: 300, leading: 0, bottom: 40, trailing: 0)`, in dp. */
        val DEFAULT_FOLLOWING_PADDING_DP = listOf(300.0, 0.0, 40.0, 0.0)

        /** iOS `MapPadding(top: 180, leading: 48, bottom: 230, trailing: 48)`, in dp. */
        val DEFAULT_OVERVIEW_PADDING_DP = listOf(180.0, 48.0, 230.0, 48.0)

        /** A padding given in dp (top, leading, bottom, trailing), in pixels. */
        fun dpPadding(dp: List<Double>, density: Float): MapPadding = MapPadding(
            top = (dp[0] * density).roundToInt(), leading = (dp[1] * density).roundToInt(),
            bottom = (dp[2] * density).roundToInt(), trailing = (dp[3] * density).roundToInt(),
        )
    }
}

// --- Controller API ---

/**
 * Renders a navigation session on this map until [stopNavigation]: the route (traveled part
 * greyed), the trip's start (greyed), the stops, the destination pin, the navigation puck and a
 * following camera. Replaces a route drawn with `drawRoute` / `addRoute`, and any previous
 * navigation rendering.
 *
 * Start the [NavigationManager] before or after this call; the map picks up its route and
 * progress as they are published, including reroutes. Replacing a running session keeps the map
 * state from before the first one: that is what [stopNavigation] restores. While navigating the
 * renderer owns the camera padding: pass new padding through [updateNavigationOptions] instead of
 * calling `setCameraPadding`.
 *
 * @return the navigation camera, also available as [navigationCamera].
 */
fun YarrowMapController.startNavigation(
    navigator: NavigationManager,
    options: NavigationMapOptions = NavigationMapOptions(),
): NavigationCamera {
    val state = navigationState
    // The running session hands over the host state it saved; the map itself now shows that
    // session's state (tracking off, navigation padding), which must not be saved instead.
    val hostState = state.renderer?.stopForReplacement()
    clearRoutes()
    val camera = NavigationCamera()
    val renderer = NavigationMapRenderer(this, navigator, options, camera, state.transitions)
    camera.renderer = WeakReference(renderer)
    state.renderer = renderer
    renderer.start(hostState)
    return camera
}

/**
 * Removes the navigation rendering and restores the map: user-location dot, camera padding (the
 * automatic inset of the system bars if you never called `setCameraPadding`), a flat north-up
 * camera, then your user-tracking mode. Does not stop the [NavigationManager]: call
 * `navigator.stop()` too.
 */
fun YarrowMapController.stopNavigation() {
    val state = featureOrNull(NavigationMapState::class) ?: return
    val renderer = state.renderer ?: return
    state.renderer = null
    renderer.stop()
}

/** Whether navigation is being rendered on this map. */
val YarrowMapController.isNavigating: Boolean
    get() = navigationRendererOrNull() != null

/** The navigation camera while navigating, `null` otherwise. */
val YarrowMapController.navigationCamera: NavigationCamera?
    get() = navigationRendererOrNull()?.camera

/**
 * Updates the navigation appearance / camera settings mid-session (e.g. new padding when your
 * overlays change size). Only what changed is applied; a padding change animates in.
 */
fun YarrowMapController.updateNavigationOptions(options: NavigationMapOptions) {
    navigationRendererOrNull()?.update(options)
}

// --- Plumbing ---

/** The navigation renderer of a map controller and the camera moves it runs. */
internal class NavigationMapState(controller: YarrowMapController) {

    /** The renderer while `startNavigation` is active. */
    var renderer: NavigationMapRenderer? = null

    val transitions = NavigationCameraTransitions()

    init {
        // Navigation layers go last: the route sits below the base labels, the puck above all.
        controller.lateStyleLoadedHooks += { style -> renderer?.styleDidLoad(style) }
        controller.routeMarkerStyleHooks += { renderer?.routeMarkerStyleDidChange() }
        // Any camera move the controller starts ends the navigation camera's own animated move,
        // as any new camera change ends a running setCamera animation on iOS.
        controller.cameraCommandHooks += { transitions.cancel() }
        controller.destroyHooks += {
            transitions.cancel(runsCompletion = false)
            renderer?.detach()
            renderer = null
        }
    }
}

private val YarrowMapController.navigationState: NavigationMapState
    get() = feature(NavigationMapState::class) { NavigationMapState(this) }

/** The navigation renderer while navigating (iOS `controller.navigationRenderer`). */
internal fun YarrowMapController.navigationRendererOrNull(): NavigationMapRenderer? =
    featureOrNull(NavigationMapState::class)?.renderer
