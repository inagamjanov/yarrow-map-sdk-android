// The whole turn-by-turn screen in one composable: a full-screen map rendering the session (route,
// puck, following camera) under NavigationOverlay. The host owns the NavigationManager: it starts
// the session before or after showing this screen and stops it in `onEnd`. Port of the iOS SDK's
// Navigation/UI/YarrowNavigationView.swift.
//
// The map's camera padding is fitted to the overlay the screen actually shows (portrait or side
// column, the system bars, the measured banner / controls / trip bar) and refitted when the size,
// orientation or text size changes, so the puck never drives under a card and the overview frames
// the route in the space the cards leave free.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import uz.yarrow.map_sdk.map.CameraPosition
import uz.yarrow.map_sdk.map.MapPadding
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.NavigationCamera
import uz.yarrow.map_sdk.map.NavigationMapOptions
import uz.yarrow.map_sdk.map.StyleMode
import uz.yarrow.map_sdk.map.YarrowMapController
import uz.yarrow.map_sdk.map.YarrowMapView
import uz.yarrow.map_sdk.map.isNavigating
import uz.yarrow.map_sdk.map.startNavigation
import uz.yarrow.map_sdk.map.stopNavigation
import uz.yarrow.map_sdk.map.updateNavigationOptions
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import kotlin.math.abs
import kotlin.math.max

/**
 * A full-screen, drop-in navigation screen: a `YarrowMapView` that renders the navigator's session
 * (`YarrowMapController.startNavigation`) with `NavigationOverlay` on top.
 *
 * ```
 * if (isNavigating) {
 *     YarrowNavigationView(navigator) {
 *         navigator.stop()
 *         isNavigating = false
 *     }
 * }
 * ...
 * navigator.start(route)
 * isNavigating = true
 * ```
 *
 * The map rendering is removed when the screen leaves the composition; stopping the navigator
 * (location updates, voice) is left to the host, typically in `onEnd`. Passing a different
 * navigator instance re-binds the map to the new session.
 *
 * @param navigator the navigation session to display. Start it before or after showing the screen.
 * @param styleMode base-map style (standard / satellite / hybrid).
 * @param theme light or dark base map.
 * @param mapOptions route, puck and camera appearance on the map. Its `followingPadding` and
 *   `overviewPadding` are replaced by insets fitted to the overlay; changes to the other fields
 *   apply mid-session.
 * @param accentColor accent of the UI components; `null` uses the SDK brand orange.
 * @param confirmsEnd ask "End the route?" before End stops a trip under way. Done, after arrival,
 *   never asks.
 * @param showsManeuverList tapping the banner opens every maneuver of the route in a panel
 *   (`ManeuverList`); `false` keeps the banner inert.
 * @param onEnd called when End / Done is tapped (and confirmed). Stop the navigator and dismiss here.
 */
@Composable
fun YarrowNavigationView(
    navigator: NavigationManager,
    modifier: Modifier = Modifier,
    styleMode: StyleMode = StyleMode.STANDARD,
    theme: MapTheme = MapTheme.LIGHT,
    mapOptions: NavigationMapOptions = NavigationMapOptions(),
    accentColor: Color? = null,
    confirmsEnd: Boolean = true,
    showsManeuverList: Boolean = true,
    onEnd: () -> Unit,
) {
    // Deliberately not observing the navigator: this composable only wires the map to the
    // session; the overlay's components observe what they display.
    var controller by remember { mutableStateOf<YarrowMapController?>(null) }
    var camera by remember { mutableStateOf<NavigationCamera?>(null) }
    // The map's bounds and the area inside the safe drawing insets, in root pixels.
    var mapBounds by remember { mutableStateOf(Rect.Zero) }
    var safeBounds by remember { mutableStateOf(Rect.Zero) }
    // The overlay components' latest sizes, and the tallest banner seen at the current width.
    var chrome by remember { mutableStateOf(NavigationChromeSizes()) }
    var tallestBanner by remember { mutableStateOf(DpSize.Zero) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    // The host's options with the camera padding fitted to the overlay. The host's own padding is
    // used only until the overlay has been laid out.
    val viewport = NavigationViewport.of(mapBounds, safeBounds, density.density, layoutDirection)
    val fittedOptions = remember(mapOptions, viewport, chrome, tallestBanner.height, layoutDirection, density.density) {
        val layout = NavigationCameraLayout(
            viewport, chrome, bannerHeight = tallestBanner.height.value.toDouble(),
            rightToLeft = layoutDirection == LayoutDirection.Rtl,
        )
        layout.padding(density.density)?.let { mapOptions.copy(followingPadding = it.following, overviewPadding = it.overview) }
            ?: mapOptions
    }
    val currentOptions by rememberUpdatedState(fittedOptions)
    val currentNavigator by rememberUpdatedState(navigator)
    // Opens on the user's position (or the route start) at street level, so the following camera's
    // first move is short rather than a flight in from the SDK's default framing.
    val initialCamera = remember { initialNavigationCamera(navigator) }
    val sink = remember {
        { sizes: NavigationChromeSizes ->
            chrome = sizes
            tallestBanner = noteBanner(tallestBanner, sizes.banner)
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { mapBounds = it.boundsInRoot() },
    ) {
        YarrowMapView(
            modifier = Modifier.fillMaxSize(),
            styleMode = styleMode,
            theme = theme,
            initialCamera = initialCamera,
        ) { mapController ->
            controller = mapController
            camera = mapController.startNavigation(currentNavigator, currentOptions)
        }
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .onGloballyPositioned { safeBounds = it.boundsInRoot() },
        ) {
            CompositionLocalProvider(LocalNavigationChromeSink provides sink) {
                NavigationOverlay(
                    navigator = navigator,
                    camera = camera,
                    accentColor = accentColor,
                    confirmsEnd = confirmsEnd,
                    showsManeuverList = showsManeuverList,
                    onEnd = onEnd,
                )
            }
        }
    }

    // Refit on rotation / resize / banner growth, and pick up the host's new appearance.
    LaunchedEffect(fittedOptions) {
        controller?.takeIf { it.isNavigating }?.updateNavigationOptions(fittedOptions)
    }
    // A new session under the same screen (e.g. a per-trip navigator swapped in): the overlay
    // re-binds by itself, the map rendering must be replaced.
    val boundNavigator = remember { NavigatorHolder(navigator) }
    LaunchedEffect(navigator) {
        if (boundNavigator.value === navigator) return@LaunchedEffect
        boundNavigator.value = navigator
        val mapController = controller ?: return@LaunchedEffect
        if (mapController.isNavigating) camera = mapController.startNavigation(navigator, currentOptions)
    }
    DisposableEffect(Unit) {
        onDispose {
            controller?.stopNavigation()
            camera = null
        }
    }
}

private class NavigatorHolder(var value: NavigationManager)

/** The user's position (or the route start) at zoom 16. */
private fun initialNavigationCamera(navigator: NavigationManager): CameraPosition {
    val center = navigator.progress.value?.location?.coordinate
        ?: navigator.location.value?.coordinate
        ?: navigator.route.value?.origin
    return CameraPosition(center = center ?: CameraPosition.TASHKENT.center, zoom = 16.0)
}

/**
 * Keeps the tallest banner seen at the current width. The padding then follows the banner only as
 * it grows (a two-line street, the "Then" strip) instead of shifting the puck, or re-framing the
 * overview, on every maneuver change; a new width (rotation, resize) starts over.
 */
internal fun noteBanner(current: DpSize, size: DpSize?): DpSize = when {
    size == null || size.height.value < 1f -> current
    abs(size.width.value - current.width.value) > 0.5f -> size
    size.height > current.height -> DpSize(current.width, size.height)
    else -> current
}

// --- Camera layout ---

/** Insets in dp, in layout terms (leading / trailing follow the layout direction). */
internal data class LayoutInsets(
    val top: Double = 0.0,
    val leading: Double = 0.0,
    val bottom: Double = 0.0,
    val trailing: Double = 0.0,
) {
    /** Scales each axis down so it leaves at least [minimumSpan] of a [width] x [height] area free. */
    fun fitted(width: Double, height: Double, minimumSpan: Double): LayoutInsets {
        var insets = this
        val vertical = top + bottom
        val maxVertical = max(height - minimumSpan, 0.0)
        if (vertical > maxVertical && vertical > 0) {
            insets = insets.copy(top = top * maxVertical / vertical, bottom = bottom * maxVertical / vertical)
        }
        val horizontal = leading + trailing
        val maxHorizontal = max(width - minimumSpan, 0.0)
        if (horizontal > maxHorizontal && horizontal > 0) {
            insets = insets.copy(leading = leading * maxHorizontal / horizontal, trailing = trailing * maxHorizontal / horizontal)
        }
        return insets
    }
}

/** The screen's size inside the safe drawing insets (dp), and the insets the full-screen map extends into. */
internal data class NavigationViewport(
    val width: Double = 0.0,
    val height: Double = 0.0,
    val safeArea: LayoutInsets = LayoutInsets(),
) {
    companion object {
        /** From the map's bounds and the bounds inside the insets, in pixels at [density]. */
        fun of(map: Rect, safe: Rect, density: Float, layoutDirection: LayoutDirection): NavigationViewport {
            if (map.width <= 0f || map.height <= 0f || safe.width <= 0f || safe.height <= 0f) return NavigationViewport()
            val d = density.toDouble()
            val left = max(safe.left - map.left, 0f) / d
            val right = max(map.right - safe.right, 0f) / d
            val rtl = layoutDirection == LayoutDirection.Rtl
            return NavigationViewport(
                width = safe.width / d,
                height = safe.height / d,
                safeArea = LayoutInsets(
                    top = max(safe.top - map.top, 0f) / d,
                    leading = if (rtl) right else left,
                    bottom = max(map.bottom - safe.bottom, 0f) / d,
                    trailing = if (rtl) left else right,
                ),
            )
        }
    }
}

/**
 * Camera padding for a full-screen map under NavigationOverlay, derived from the overlay's layout
 * constants and measured component sizes. Map insets are measured from the map's edges, which lie
 * outside the safe area, so every chrome edge adds the safe-area inset on its side. All in dp.
 *
 * @param bannerHeight height of the tallest banner shown so far (0 before the first).
 */
internal class NavigationCameraLayout(
    private val viewport: NavigationViewport,
    private val chrome: NavigationChromeSizes,
    private val bannerHeight: Double,
    private val rightToLeft: Boolean,
) {

    /** The fitted following and overview insets, in layout terms. */
    data class Insets(val following: LayoutInsets, val overview: LayoutInsets)

    /** The fitted paddings, physical and in pixels. */
    data class Padding(val following: MapPadding, val overview: MapPadding)

    /** `null` until the overlay has been laid out. */
    fun insets(): Insets? {
        val tripBar = chrome.tripBar ?: return null
        if (viewport.width <= 0 || viewport.height <= 0) return null
        val margin = NavigationOverlay.margin.value.toDouble()
        val verticalPadding = NavigationOverlay.verticalPadding.value.toDouble()
        val safe = viewport.safeArea
        val mapWidth = viewport.width + safe.leading + safe.trailing
        val mapHeight = viewport.height + safe.top + safe.bottom
        // Outer edges of the chrome: the overlay's vertical padding inside the safe area.
        val chromeTop = safe.top + verticalPadding
        val chromeBottom = safe.bottom + verticalPadding
        // The trailing controls column, from the trailing screen edge.
        val controlsEdge = chrome.controls?.let { safe.trailing + margin + it.width.value } ?: safe.trailing

        val following: LayoutInsets
        val overview: LayoutInsets
        if (chrome.usesSideColumn) {
            // Banner, Recenter and trip bar share a leading column; the map to its trailing side is
            // free apart from the controls at the top.
            val columnWidth = max(chrome.banner?.width?.value?.toDouble() ?: 0.0, tripBar.width.value.toDouble())
            val columnEdge = safe.leading + margin + columnWidth
            val band = mapHeight - chromeTop - chromeBottom
            following = LayoutInsets(
                top = chromeTop + (2 * PUCK_POSITION - 1) * max(band, 0.0),
                leading = columnEdge + margin,
                bottom = chromeBottom,
                // The controls sit high, above the puck: centre it in the full width beside the column.
                trailing = safe.trailing + margin,
            )
            overview = LayoutInsets(
                top = chromeTop + OVERVIEW_MARGIN,
                leading = columnEdge + OVERVIEW_MARGIN,
                bottom = chromeBottom + OVERVIEW_MARGIN,
                trailing = controlsEdge + OVERVIEW_MARGIN,
            )
        } else {
            // Banner across the top, trip bar across the bottom, controls trailing under the banner.
            val bannerBottom = chromeTop + bannerHeight
            val tripBarTop = chromeBottom + tripBar.height.value
            val followingBottom = tripBarTop + margin
            val band = mapHeight - bannerBottom - followingBottom
            following = LayoutInsets(
                top = bannerBottom + (2 * PUCK_POSITION - 1) * max(band, 0.0),
                leading = safe.leading,
                bottom = followingBottom,
                trailing = safe.trailing,
            )
            // Clearing the controls sideways costs less map than clearing them from above.
            overview = LayoutInsets(
                top = bannerBottom + OVERVIEW_MARGIN,
                leading = safe.leading + OVERVIEW_MARGIN,
                bottom = tripBarTop + margin + RECENTER_HEIGHT + OVERVIEW_MARGIN,
                trailing = controlsEdge + OVERVIEW_MARGIN,
            )
        }
        return Insets(
            following.fitted(mapWidth, mapHeight, MINIMUM_SPAN),
            overview.fitted(mapWidth, mapHeight, MINIMUM_SPAN),
        )
    }

    /** The paddings in pixels at [density]; `null` until the overlay has been laid out. */
    fun padding(density: Float): Padding? {
        val insets = insets() ?: return null
        return Padding(mapPadding(insets.following, density), mapPadding(insets.overview, density))
    }

    /**
     * `MapPadding` is applied as physical insets (leading = left), while the overlay mirrors in
     * right-to-left layouts. Rounded half away from zero, like Swift's `rounded()`.
     */
    private fun mapPadding(insets: LayoutInsets, density: Float): MapPadding {
        fun px(dp: Double): Int = roundHalfAwayFromZero(dp * density)
        return MapPadding(
            top = px(insets.top),
            leading = px(if (rightToLeft) insets.trailing else insets.leading),
            bottom = px(insets.bottom),
            trailing = px(if (rightToLeft) insets.leading else insets.trailing),
        )
    }

    companion object {
        /**
         * Where the puck sits in the free band between the top and bottom chrome while following,
         * as a fraction from its top: below the middle, so more road ahead shows than behind.
         */
        const val PUCK_POSITION = 0.65

        /**
         * Space between the route framed by the overview and the chrome / screen edges; also keeps
         * the destination pin, drawn above its coordinate, clear of the banner.
         */
        const val OVERVIEW_MARGIN = 20.0

        /**
         * Height of the row above the trip bar: the Recenter capsule (44 dp). It shows whenever the
         * camera is not following, so the overview must clear the row. A constant rather than a
         * measurement: measured, it would only arrive after entering the overview and re-frame it.
         */
        const val RECENTER_HEIGHT = 44.0

        /** The smallest span the padding may leave on either axis, so a small view still gets a usable camera. */
        const val MINIMUM_SPAN = 64.0

        /** Swift `.rounded()`: half away from zero (Kotlin's `round` is half-even). */
        fun roundHalfAwayFromZero(value: Double): Int =
            if (value >= 0) kotlin.math.floor(value + 0.5).toInt() else kotlin.math.ceil(value - 0.5).toInt()
    }
}
