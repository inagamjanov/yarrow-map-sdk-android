//
//  YarrowMapView.kt
//  YarrowMapSDK
//
//  Jetpack Compose map view backed by MapLibre. Renders vector tiles and delivers a
//  YarrowMapController once the map is ready. `YarrowMaps.configure(...)` must be called first; the
//  style URL and all services read the global configuration.
//
//      YarrowMapView { controller ->
//          controller.showUserLocation()
//          controller.onCameraChange { change -> … }
//      }
//

package uz.yarrow.map_sdk.map

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import uz.yarrow.map_sdk.service.StyleProvider
import org.maplibre.android.camera.CameraPosition as MlCameraPosition

// MARK: - MapViewOptions
/** Mutable view configuration shared between the Compose wrapper and the controller. */
internal class MapViewOptions {
    var minZoom: Double = 4.0
    var maxZoom: Double = 19.0
    var gestures = GestureOptions()

    fun apply(map: MapLibreMap) {
        map.setMinZoomPreference(minZoom)
        map.setMaxZoomPreference(maxZoom)
        map.prefetchesTiles = true
        map.uiSettings.apply {
            isZoomGesturesEnabled = gestures.zoom
            isDoubleTapGesturesEnabled = gestures.zoom
            isScrollGesturesEnabled = gestures.scroll
            isRotateGesturesEnabled = gestures.rotate
            isTiltGesturesEnabled = gestures.pitch
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false
        }
    }
}

/**
 * A MapLibre-backed map. Renders the map and calls [onReady] once with a [YarrowMapController] to
 * drive it imperatively.
 *
 * @param styleMode base style to launch with (standard / satellite / hybrid).
 * @param theme light or dark base-map theme.
 * @param initialCamera initial camera position (default: Tashkent).
 * @param gestures which user gestures the map responds to.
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
    val iconLoader = remember { IconLoader() }
    val options = remember { MapViewOptions().apply { this.gestures = gestures } }
    val controllerRef = remember { mutableStateOf<YarrowMapController?>(null) }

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
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controllerRef.value?.onDestroy()
            iconLoader.cancel()
            mapView.onDestroy()
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = {
            mapView.getMapAsync { map ->
                options.apply(map)
                map.setStyle(Style.Builder().fromUri(StyleProvider.styleUrl(styleMode, theme))) { style ->
                    val existing = controllerRef.value
                    if (existing == null) {
                        val controller = YarrowMapController(mapView, map, styleMode, theme, options, iconLoader)
                        controllerRef.value = controller
                        // Set the initial camera before onReady so any camera move the host makes in
                        // onReady takes precedence over the default framing.
                        map.moveCamera(
                            CameraUpdateFactory.newCameraPosition(
                                MlCameraPosition.Builder()
                                    .target(initialCamera.center.toLatLng())
                                    .zoom(initialCamera.zoom)
                                    .build()
                            )
                        )
                        onReady(controller)
                        controller.handleStyleLoaded(style)
                    } else {
                        existing.handleStyleLoaded(style)
                    }
                }
            }
            mapView
        },
    )
}
