// Compose map view backed by MapLibre; delivers a YarrowMapController once the map is ready.
// YarrowMaps.configure(...) must be called first, the style URL and all services read the
// global configuration. Port of the iOS SDK's Map/YarrowMapView.swift.

package uz.yarrow.map_sdk.map

import android.content.ComponentCallbacks2
import android.content.res.Configuration as AndroidConfiguration
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import uz.yarrow.map_sdk.R
import uz.yarrow.map_sdk.service.StyleProvider
import kotlin.math.max
import org.maplibre.android.camera.CameraPosition as MlCameraPosition

/**
 * Mutable view configuration shared between the Compose wrapper and the controller: every change
 * (gestures, zoom limits, a marker drag) is re-applied from this one source, so none undoes another.
 */
internal class MapViewOptions {
    var minZoom: Double = 4.0
    var maxZoom: Double = 19.0
    var gestures = GestureOptions()

    /**
     * A marker is being dragged (YarrowMapController+MarkerDrag.kt): the map must not pan under the
     * finger, whatever [gestures] allows.
     */
    var suspendsPanning = false

    fun apply(map: MapLibreMap) {
        map.setMinZoomPreference(minZoom)
        map.setMaxZoomPreference(maxZoom)
        map.prefetchesTiles = true
        map.uiSettings.apply {
            isZoomGesturesEnabled = gestures.zoom
            isDoubleTapGesturesEnabled = gestures.zoom
            isQuickZoomGesturesEnabled = gestures.zoom
            isScrollGesturesEnabled = gestures.scroll && !suspendsPanning
            isRotateGesturesEnabled = gestures.rotate
            isTiltGesturesEnabled = gestures.pitch
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false
        }
    }
}

/**
 * A MapLibre-backed map with the Yarrow logo in its bottom-left corner. Renders the map and calls
 * [onReady] once with a [YarrowMapController] to drive it imperatively, when the map and its first
 * style have loaded.
 *
 * @param styleMode base style (standard / satellite / hybrid); changes on recomposition are applied.
 * @param theme light or dark base-map theme; changes on recomposition are applied, keeping everything
 *   drawn (e.g. pass `if (isSystemInDarkTheme()) MapTheme.DARK else MapTheme.LIGHT`).
 * @param initialCamera initial camera position (default: Tashkent). The map opens three zoom levels
 *   out and zooms in to it. Initial-only; move the camera afterwards through the controller.
 * @param gestures which user gestures the map responds to; changes on recomposition are applied.
 * @param onReady called once with the controller when the map is ready.
 */
@Composable
fun YarrowMapView(
    modifier: Modifier = Modifier,
    styleMode: StyleMode = StyleMode.STANDARD,
    theme: MapTheme = MapTheme.LIGHT,
    initialCamera: CameraPosition = CameraPosition.TASHKENT,
    gestures: GestureOptions = GestureOptions(),
    onReady: (YarrowMapController) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Density-aware so the 1x POI icon manifest renders at proper size on hi-dpi screens.
    val iconLoader = remember { IconLoader(context.resources.displayMetrics.density) }
    val options = remember { MapViewOptions().apply { this.gestures = gestures } }
    val controllerRef = remember { mutableStateOf<YarrowMapController?>(null) }
    val currentStyleMode by rememberUpdatedState(styleMode)
    val currentTheme by rememberUpdatedState(theme)
    val currentGestures by rememberUpdatedState(gestures)

    // Initialize MapLibre once, then create the MapView.
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        // Let MapLibre shed tile caches under memory pressure.
        val memoryCallbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: AndroidConfiguration) = Unit
            override fun onLowMemory() = mapView.onLowMemory()
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) mapView.onLowMemory()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        context.registerComponentCallbacks(memoryCallbacks)
        onDispose {
            context.unregisterComponentCallbacks(memoryCallbacks)
            lifecycleOwner.lifecycle.removeObserver(observer)
            controllerRef.value?.onDestroy()
            iconLoader.cancel()
            mapView.onDestroy()
        }
    }

    // Honor style / theme / gesture parameter changes on recomposition. initialCamera is
    // deliberately initial-only, use the controller for camera moves.
    LaunchedEffect(styleMode, theme, gestures) {
        val controller = controllerRef.value ?: return@LaunchedEffect
        if (controller.styleMode != styleMode) controller.setStyleMode(styleMode)
        if (controller.theme != theme) controller.setTheme(theme)
        if (options.gestures != gestures) controller.setGestures(gestures)
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                mapView.getMapAsync { map ->
                    options.apply(map)
                    // Frame the initial camera before the style URL loads, so the style-load
                    // interval never shows MapLibre's default world view at (0,0). It starts three
                    // zoom levels out, so the move to initialCamera once ready animates as a zoom-in.
                    map.moveCamera(
                        CameraUpdateFactory.newCameraPosition(
                            MlCameraPosition.Builder()
                                .target(initialCamera.center.toLatLng())
                                .zoom(max(initialCamera.zoom - 3, 1.0))
                                .build()
                        )
                    )
                    val launchStyleUrl = StyleProvider.styleUrl(styleMode, theme)
                    map.setStyle(Style.Builder().fromUri(launchStyleUrl)) { style ->
                        val existing = controllerRef.value
                        if (existing == null) {
                            val controller = YarrowMapController(
                                mapView, map, styleMode, theme, options, iconLoader, launchStyleUrl,
                            )
                            controllerRef.value = controller
                            // Before the ready callback, so a camera move the host makes in onReady
                            // takes precedence over the default framing.
                            map.easeCamera(
                                CameraUpdateFactory.newLatLngZoom(initialCamera.center.toLatLng(), initialCamera.zoom),
                                YarrowMapController.ANIMATION_MS,
                            )
                            onReady(controller)
                            controller.handleStyleLoaded(style)
                            // Parameters that changed while the first style was loading.
                            if (controller.styleMode != currentStyleMode) controller.setStyleMode(currentStyleMode)
                            if (controller.theme != currentTheme) controller.setTheme(currentTheme)
                            if (options.gestures != currentGestures) controller.setGestures(currentGestures)
                        } else {
                            existing.handleStyleLoaded(style)
                        }
                    }
                }
                mapView
            },
        )
        controllerRef.value?.let { YarrowLogo(it) }
    }
}

/** The Yarrow logo, placed by the controller (`setLogoPlacement`, camera padding). Never takes touches. */
@Composable
private fun BoxScope.YarrowLogo(controller: YarrowMapController) {
    val layout by controller.logoLayout.collectAsState()
    val density = LocalDensity.current
    Image(
        painter = painterResource(R.drawable.yarrow_sdk_logo),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        // Bottom-left whatever the layout direction, like the camera padding's `leading`.
        modifier = Modifier
            .align(AbsoluteAlignment.BottomLeft)
            .absolutePadding(
                left = with(density) { layout.start.toDp() },
                bottom = with(density) { layout.bottom.toDp() },
            )
            .size(width = LOGO_WIDTH_DP.dp, height = LOGO_HEIGHT_DP.dp),
    )
}
