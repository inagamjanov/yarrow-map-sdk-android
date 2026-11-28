// The complete navigation chrome, laid out for a full-screen map: instruction banner on top, under
// it a row with the speed badge on the leading side and the round controls on the trailing edge,
// Recenter bottom-leading, and the trip bar at the bottom. Port of the iOS SDK's
// Navigation/UI/NavigationOverlay.swift.
//
// The overlay has no background of its own and takes no touches itself, so the map between the
// components keeps receiving pans, pinches and taps.
//
// Tapping the banner (or pulling it down by the chevron along its bottom edge, which says it
// opens) brings the route's maneuvers (ManeuverList) as a panel in the banner's place, down to the
// trip bar; closing it (x, a tap on its heading, its upturned chevron, or a pull up) brings the
// banner back. The regular chrome stays laid out (invisible) under the panel, so the sizes it
// reports, and with them the camera padding YarrowNavigationView fits to it, do not change while
// the list is open.
//
// On tablets and in landscape the cards narrow to a leading column (as in Apple Maps / Yandex
// Navigator) instead of stretching across the screen and hiding the road ahead.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.yarrow.map_sdk.map.NavigationCamera
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import kotlin.math.max

/**
 * Drop-in navigation UI to place over a full-screen map: `ManeuverBanner` at the top, under it
 * `SpeedIndicator` on the leading side level with the first of the `NavigationControls` on the
 * trailing edge, `RecenterButton` bottom-leading and `TripProgressBar` at the bottom, all inside
 * the safe drawing insets. Touches between the components reach the map. Tapping the banner (a
 * chevron on its bottom edge says it opens; a pull down works too) shows every maneuver of the
 * route (`ManeuverList`) in a panel until it is closed.
 *
 * ```
 * var camera by remember { mutableStateOf<NavigationCamera?>(null) }
 * Box(Modifier.fillMaxSize()) {
 *     YarrowMapView(Modifier.fillMaxSize()) { controller -> camera = controller.startNavigation(navigator) }
 *     NavigationOverlay(navigator, camera) {
 *         navigator.stop()
 *         onDismiss()
 *     }
 * }
 * ```
 *
 * Use `YarrowNavigationView` for the same screen with the map included.
 *
 * @param navigator the navigation session to display.
 * @param camera the camera returned by `YarrowMapController.startNavigation`. While `null` (e.g.
 *   before the map is ready) the camera controls and the Recenter button are hidden.
 * @param accentColor accent of the maneuver tile and active buttons; `null` uses the SDK brand orange.
 * @param showsSpeed show the current speed (`SpeedIndicator`) under the banner, leading, level with
 *   the mute button.
 * @param confirmsEnd ask "End the route?" before End stops a trip under way (see `TripProgressBar`).
 *   Done, after arrival, never asks.
 * @param showsManeuverList tapping (or pulling down) the banner opens the route's maneuvers in a
 *   panel (the banner wears a chevron that says so), closed with its x button, a tap on its
 *   heading or chevron, or a pull up. `false` keeps the banner inert, without the chevron.
 * @param onEnd called when End / Done is tapped (and confirmed). Stop the navigator and dismiss
 *   your navigation screen here.
 */
@Composable
fun NavigationOverlay(
    navigator: NavigationManager,
    camera: NavigationCamera?,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    showsSpeed: Boolean = true,
    confirmsEnd: Boolean = true,
    showsManeuverList: Boolean = true,
    onEnd: () -> Unit,
) {
    val state by navigator.state.collectAsStateWithLifecycle()
    val route by navigator.route.collectAsStateWithLifecycle()
    var isShowingManeuverList by remember { mutableStateOf(false) }
    // The list has something to show: a route is being navigated. Not once arrived: the list
    // would hold nothing left to drive (the banner says "You have arrived" and goes inert).
    val canShowManeuverList = state != NavigationManager.State.ARRIVED && showsManeuverList &&
        route != null && state != NavigationManager.State.IDLE
    val listOpen = isShowingManeuverList && canShowManeuverList
    val sideColumn = usesSideColumn()
    val chromeAlpha by animateFloatAsState(if (listOpen) 0f else 1f, NavigationUIStyle.contentAnimation(), label = "chrome")
    // The session ended under the panel: the next one starts with the banner.
    LaunchedEffect(canShowManeuverList) { if (!canShowManeuverList) isShowingManeuverList = false }

    // Sizes for YarrowNavigationView's camera padding.
    var bannerSize by remember { mutableStateOf<DpSize?>(null) }
    var controlsSize by remember { mutableStateOf<DpSize?>(null) }
    var tripBarSize by remember { mutableStateOf<DpSize?>(null) }
    val sink = LocalNavigationChromeSink.current
    val sizes = NavigationChromeSizes(bannerSize, if (camera != null) controlsSize else null, tripBarSize, sideColumn)
    LaunchedEffect(sizes, sink) { sink?.invoke(sizes) }
    val density = LocalDensity.current
    fun Modifier.reportsSize(report: (DpSize) -> Unit): Modifier =
        onSizeChanged { report(with(density) { DpSize(it.width.toDp(), it.height.toDp()) }) }

    val margin = NavigationOverlay.margin
    val columnWidth = NavigationOverlay.columnWidth
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = margin, vertical = NavigationOverlay.verticalPadding),
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            // Kept laid out under the panel (see the file header), just not shown or touchable.
            CompositionLocalProvider(LocalChromeInteractive provides !listOpen) {
                UpperChrome(
                    navigator = navigator,
                    camera = camera,
                    accentColor = accentColor,
                    showsSpeed = showsSpeed,
                    sideColumn = sideColumn,
                    onBannerTap = if (canShowManeuverList) ({ isShowingManeuverList = true }) else null,
                    onBannerSize = { bannerSize = it },
                    controlsModifier = Modifier.reportsSize { controlsSize = it },
                    modifier = Modifier
                        .fillMaxSize()
                        // SwiftUI's `.opacity` fades each drawn element, not a flattened layer.
                        .graphicsLayer {
                            alpha = chromeAlpha
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        }
                        .then(if (listOpen) Modifier.clearAndSetSemantics { } else Modifier),
                )
            }
            // The panel slides down from the top, over the (faded) chrome.
            androidx.compose.animation.AnimatedVisibility(
                visible = listOpen,
                modifier = Modifier.align(Alignment.TopStart),
                enter = slideInVertically(NavigationUIStyle.contentAnimation()) { -it } + fadeIn(NavigationUIStyle.contentAnimation()),
                exit = slideOutVertically(NavigationUIStyle.contentAnimation()) { -it } + fadeOut(NavigationUIStyle.contentAnimation()),
                label = "maneuverList",
            ) {
                ManeuverListPanel(
                    navigator = navigator,
                    accentColor = accentColor,
                    onClose = { isShowingManeuverList = false },
                    modifier = Modifier
                        .padding(bottom = margin)
                        .then(if (sideColumn) Modifier.widthIn(max = columnWidth) else Modifier)
                        .fillMaxWidth(),
                )
            }
        }

        TripProgressBar(
            navigator = navigator,
            accentColor = accentColor,
            confirmsEnd = confirmsEnd,
            onEnd = onEnd,
            modifier = Modifier
                .then(if (sideColumn) Modifier.widthIn(max = columnWidth) else Modifier)
                .fillMaxWidth()
                .reportsSize { tripBarSize = it },
        )
    }
}

/** Layout constants of [NavigationOverlay] (iOS static members). */
internal object NavigationOverlay {
    /** Horizontal margin between the cards and the screen edges, and between components. */
    val margin: Dp = 12.dp

    /** Inset of the banner from the top and of the trip bar from the bottom of the safe area. */
    val verticalPadding: Dp = 8.dp

    /** Card width in the side-column layout (tablets, landscape). */
    val columnWidth: Dp = 400.dp
}

/** Everything above the trip bar: banner, speed and controls, Recenter. */
@Composable
private fun UpperChrome(
    navigator: NavigationManager,
    camera: NavigationCamera?,
    accentColor: Color?,
    showsSpeed: Boolean,
    sideColumn: Boolean,
    onBannerTap: (() -> Unit)?,
    onBannerSize: (DpSize?) -> Unit,
    controlsModifier: Modifier,
    modifier: Modifier,
) {
    val margin = NavigationOverlay.margin
    val speed: (@Composable () -> Unit)? = if (showsSpeed) {
        { SpeedIndicator(navigator, accentColor = accentColor) }
    } else {
        null
    }
    val controls: (@Composable () -> Unit)? = if (camera != null) {
        { NavigationControls(navigator, camera, controlsModifier, accentColor) }
    } else {
        null
    }
    Column(modifier) {
        if (sideColumn) {
            // Controls beside the narrow banner rather than below it; the speed under the banner,
            // in its column.
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val reserved = if (controls != null) margin * 2 + NavigationUIStyle.roundButtonDiameter else margin
                val width = min(NavigationOverlay.columnWidth, maxWidth - reserved)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(margin)) {
                        Banner(navigator, accentColor, onBannerTap, onBannerSize)
                        speed?.invoke()
                    }
                    Spacer(Modifier.weight(1f))
                    controls?.invoke()
                }
            }
        } else {
            Banner(navigator, accentColor, onBannerTap, onBannerSize)
            // One row under the banner: the speed where the eye returns to it at a glance, the
            // controls trailing, both clear of the road ahead of the puck.
            SpeedControlsRow(speed, controls, Modifier.padding(top = margin))
        }

        Spacer(Modifier.height(margin))
        Spacer(Modifier.weight(1f))

        if (camera != null) {
            RecenterButton(camera, Modifier.padding(bottom = margin), accentColor)
        }
    }
}

@Composable
private fun Banner(navigator: NavigationManager, accentColor: Color?, onTap: (() -> Unit)?, onSize: (DpSize?) -> Unit) {
    CapFontScale(DynamicTypeCap.ACCESSIBILITY_1) {
        ManeuverBannerCard(navigator, accentColor, onTap = onTap, modifier = Modifier.fillMaxWidth(), onSize = onSize)
    }
}

/**
 * The speed badge and the controls in one row: the badge centred on the first round control (the
 * mute button) rather than top-aligned with it, the badge being the larger of the two. iOS:
 * `HStack(alignment: .top)` with the badge's top guide at its centre minus half a button.
 */
@Composable
private fun SpeedControlsRow(speed: (@Composable () -> Unit)?, controls: (@Composable () -> Unit)?, modifier: Modifier) {
    val half = NavigationUIStyle.roundButtonDiameter / 2
    val none: @Composable () -> Unit = {}
    Layout(
        contents = listOf(speed ?: none, controls ?: none),
        modifier = modifier.fillMaxWidth(),
    ) { (speedMeasurables, controlsMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val speedPlaceable = speedMeasurables.firstOrNull()?.measure(loose)
        val controlsPlaceable = controlsMeasurables.firstOrNull()?.measure(loose)
        val speedHeight = speedPlaceable?.height ?: 0
        // The alignment line, from the row's top: the badge's centre lines up with the button's.
        val guide = speedHeight / 2 - half.roundToPx()
        val line = max(guide, 0)
        val speedY = line - guide
        val controlsY = line
        val height = max(
            if (speedPlaceable != null) speedY + speedHeight else 0,
            if (controlsPlaceable != null) controlsY + controlsPlaceable.height else 0,
        )
        layout(constraints.maxWidth, height) {
            speedPlaceable?.placeRelative(0, speedY)
            controlsPlaceable?.placeRelative(constraints.maxWidth - controlsPlaceable.width, controlsY)
        }
    }
}

/** Tablets (wide windows) or a phone in landscape (short windows). */
@Composable
@ReadOnlyComposable
internal fun usesSideColumn(): Boolean {
    val configuration = LocalConfiguration.current
    return configuration.screenWidthDp >= 600 || configuration.screenHeightDp < 480
}

// --- Chrome geometry ---

/**
 * Sizes of the overlay's components, reported to YarrowNavigationView so it can fit the map's
 * camera padding to the chrome actually shown (text size, a two-line street, the "Then" strip and a
 * hidden mute button all change them). Sizes rather than frames: positions follow from the fixed
 * layout constants, and sizes do not depend on the coordinate space or the layout direction.
 */
internal data class NavigationChromeSizes(
    /** `null` while the banner renders nothing (no progress yet). */
    val banner: DpSize? = null,
    /** `null` while there is no camera (the controls are hidden). */
    val controls: DpSize? = null,
    val tripBar: DpSize? = null,
    /** Whether the overlay uses the side-column layout (tablets, landscape). */
    val usesSideColumn: Boolean = false,
)

/** Provided only by YarrowNavigationView; receives the chrome sizes the camera padding is fitted to. */
internal val LocalNavigationChromeSink = staticCompositionLocalOf<((NavigationChromeSizes) -> Unit)?> { null }
