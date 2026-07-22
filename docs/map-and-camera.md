# Map & Camera

This guide covers the map view composable, the controller it hands you, and everything camera
related: reads and writes, fitting, padding, constraints, projection, gestures, tap dispatch,
styles and themes, user tracking, buildings, and snapshots.

Prerequisites: the `io.github.inagamjanov:yarrow-map-sdk:2.0.0` dependency from `mavenCentral()`
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`.
See [Getting Started](getting-started.md) and [Configuration](configuration.md). The camera and
view types below live in `uz.yarrow.map_sdk.map`; `Coordinate`, `BBox`, `Route`, and `PlacePoint`
live in `uz.yarrow.map_sdk.model`; annotation payloads (`Marker`, `MarkerGroup`, `Polyline`,
`Polygon`, `Circle`, `Zone`, `GeoJsonOverlay`) live in `uz.yarrow.map_sdk.map.annotations`.

## The map view: `YarrowMapView`

`YarrowMapView` is a Jetpack Compose composable backed by MapLibre. It renders the map, forwards
host lifecycle events to the underlying `MapView`, and calls `onReady` once with a
`YarrowMapController` when the map and its first style have loaded.

```kotlin
@Composable
fun YarrowMapView(
    modifier: Modifier = Modifier,
    styleMode: StyleMode = StyleMode.STANDARD,
    theme: MapTheme = MapTheme.LIGHT,
    initialCamera: CameraPosition = CameraPosition.TASHKENT,
    gestures: GestureOptions = GestureOptions(),
    onReady: (YarrowMapController) -> Unit,
)
```

| Parameter | Default | Recomposition behavior |
|---|---|---|
| `modifier` | `Modifier` | The view fills its parent; constrain it with a sized container. |
| `styleMode` | `StyleMode.STANDARD` | Applied when the value changes. |
| `theme` | `MapTheme.LIGHT` | Applied when the value changes. |
| `initialCamera` | `CameraPosition.TASHKENT` | Initial only. Later changes are ignored; move the camera through the controller. |
| `gestures` | `GestureOptions()` | Applied when the value changes. |
| `onReady` | required | Called exactly once. |

A complete screen:

```kotlin
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import uz.yarrow.map_sdk.map.*
import uz.yarrow.map_sdk.model.Coordinate

@Composable
fun MapScreen() {
    var controller by remember { mutableStateOf<YarrowMapController?>(null) }

    YarrowMapView(
        modifier = Modifier.fillMaxSize(),
        styleMode = StyleMode.STANDARD,
        theme = MapTheme.LIGHT,
        initialCamera = CameraPosition(center = Coordinate(41.311, 69.280), zoom = 13.0),
        gestures = GestureOptions(),
    ) { c ->
        controller = c
    }
}
```

All parameters have defaults; the minimal form is `YarrowMapView { controller -> ... }`.

### Lifecycle

The composable manages the MapLibre lifecycle for you; there is nothing to forward manually:

- `onStart` / `onResume` / `onPause` / `onStop` follow the composition's `LifecycleOwner`.
- Leaving the composition destroys the map and cancels in-flight work: marker glide animators,
  track playback, pending `addRoute` fetches, and running snapshots.
- Under memory pressure (`TRIM_MEMORY_MODERATE` and above) the map sheds tile caches.
- The initial camera is framed before the style URL loads, so you never see MapLibre's default
  world view at (0, 0) during startup.
- The built-in compass, logo, and attribution controls are hidden, and tile prefetching is on.

`CameraPosition.TASHKENT` is a ready-made default: `41.3038, 69.2479` at zoom 12.

## The controller

`YarrowMapController` is the imperative API. No MapLibre type appears in its public surface; all
inputs and outputs are SDK value types (`Coordinate`, `CameraPosition`, `BBox`, `Marker`, ...).
Every controller method must be called on the main thread. Compose callbacks and all SDK event
handlers already run there; see [Error Handling](error-handling.md) for the threading rules.

## Reading the camera

| Member | Type | Meaning |
|---|---|---|
| `camera` | `CameraPosition` | Current center, zoom, pitch, heading. |
| `visibleBounds` | `BBox` | Coordinate bounds of the visible region. |

```kotlin
val position: CameraPosition = controller.camera
val bounds: BBox = controller.visibleBounds
```

`CameraPosition` is a value type:

```kotlin
data class CameraPosition(
    val center: Coordinate,
    val zoom: Double,
    val pitch: Double = 0.0,     // tilt in degrees; 0 = straight down (flat)
    val heading: Double = 0.0,   // rotation in degrees clockwise from north; 0 = north up
)
```

## Moving the camera

| Signature | Behavior |
|---|---|
| `setCamera(position: CameraPosition, animated: Boolean = true)` | Sets the full camera; `animated = false` jumps without animation. |
| `animateCamera(to: Coordinate, zoom: Double)` | Animates center and zoom with the default duration. |
| `animateCamera(to: CameraPosition, durationMs: Int = 800, completion: (() -> Unit)? = null)` | Animates to a full camera position. |
| `flyTo(to: CameraPosition, durationMs: Int = 1400, completion: (() -> Unit)? = null)` | Same animation with a longer default duration, for long-distance moves. |
| `zoomIn()` / `zoomOut()` | Animates one zoom level in or out. |
| `setZoom(level: Double)` | Animates to a zoom level, keeping the center. |
| `setPitch(degrees: Double, animated: Boolean = true)` | Sets camera tilt; 0 flattens the map. |
| `resetNorth()` | Rotates heading back to north. |

```kotlin
val c = Coordinate(41.311, 69.280)

controller.setCamera(CameraPosition(center = c, zoom = 14.0), animated = false)   // jump
controller.animateCamera(to = c, zoom = 16.0)
controller.animateCamera(to = CameraPosition(center = c, zoom = 15.0), durationMs = 600) {
    // runs when the animation ends
}
controller.flyTo(CameraPosition(center = c, zoom = 16.0, pitch = 45.0, heading = 90.0))

controller.zoomIn()
controller.setZoom(15.0)
controller.setPitch(60.0)
controller.resetNorth()
```

The `completion` callback also runs when the animation is cut short by another camera move or a
user gesture, so it is safe to chain camera steps from it.

## Fitting content

| Signature | Frames |
|---|---|
| `fitBounds(bounds: BBox, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null)` | A bounding box. |
| `fitCoordinates(coordinates: List<Coordinate>, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null)` | The smallest box containing the coordinates. |
| `fitRoute(route: Route, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null)` | Every coordinate of every route leg. |

```kotlin
controller.fitBounds(bbox)
controller.fitCoordinates(listOf(a, b, c), padding = MapPadding(all = 60))
controller.fitRoute(route, padding = MapPadding(top = 120, bottom = 360)) { startNavigation() }
```

`fitCoordinates` with an empty list does nothing (and does not invoke `completion`). The animated
fit takes 800 ms.

### `MapPadding`

Edge insets in pixels. `leading` is the left edge, `trailing` the right:

```kotlin
data class MapPadding(
    val top: Int = 0,
    val leading: Int = 0,
    val bottom: Int = 0,
    val trailing: Int = 0,
)
```

| Member | Value |
|---|---|
| `MapPadding(all = n)` | Same inset on all four edges. |
| `MapPadding.ZERO` | No insets. |
| `MapPadding.STANDARD` | 48 px on all edges; the default for fitting. |

### Persistent padding (bottom sheets)

`setCameraPadding(padding: MapPadding, animated: Boolean = false)` shifts the visual center for
this and all subsequent camera operations, so framing lands in the uncovered part of the screen:

```kotlin
controller.setCameraPadding(MapPadding(bottom = 300))                   // sheet opened
controller.setCameraPadding(MapPadding(bottom = 300), animated = true)  // also re-frame now
controller.setCameraPadding(MapPadding.ZERO)                            // sheet closed
```

With `animated = true` the current camera is re-framed immediately under the new insets; the
default only affects future moves.

## Constraints

| Signature | Behavior |
|---|---|
| `setZoomLimits(min: Double, max: Double)` | Restricts the zoom range. The SDK default is 4 to 19. |
| `setPanBounds(bounds: BBox?)` | Keeps the camera center inside the box; `null` lifts the constraint. |

```kotlin
controller.setZoomLimits(min = 4.0, max = 19.0)
controller.setPanBounds(cityBBox)
controller.setPanBounds(null)
```

## Projection & visibility

| Signature | Converts |
|---|---|
| `screenPoint(for_: Coordinate): PointF` | World coordinate -> screen pixels (map view space). |
| `coordinate(x: Float, y: Float): Coordinate` | Screen pixels -> world coordinate. |
| `isVisible(coordinate: Coordinate): Boolean` | Whether the coordinate is inside the visible region. |

```kotlin
val pt: PointF = controller.screenPoint(coord)
val under: Coordinate = controller.coordinate(x = 100f, y = 200f)
val onScreen: Boolean = controller.isVisible(coord)
```

## Gestures

`setGestures(gestures: GestureOptions)` replaces the active gesture set at any time:

```kotlin
data class GestureOptions(
    val zoom: Boolean = true,      // pinch and double-tap zoom
    val scroll: Boolean = true,    // pan
    val rotate: Boolean = true,
    val pitch: Boolean = false,    // two-finger tilt
)
```

| Preset | Meaning |
|---|---|
| `GestureOptions()` | The default: zoom, scroll, rotate on; pitch off (flat map). |
| `GestureOptions.ALL` | Everything, including pitch. |
| `GestureOptions.NONE` | Static, non-interactive preview map. |

```kotlin
controller.setGestures(GestureOptions(zoom = true, scroll = true, rotate = false))
controller.setGestures(GestureOptions.NONE)
```

Double-tap zoom follows the `zoom` flag. Disabling gestures does not block programmatic camera
moves.

## Base style & theme

```kotlin
enum class StyleMode { STANDARD, SATELLITE, HYBRID }
enum class MapTheme { LIGHT, DARK }
```

| Member | Behavior |
|---|---|
| `setStyleMode(mode: StyleMode)` | Switches the base style and reloads. |
| `setTheme(theme: MapTheme)` | Switches light/dark and reloads. |
| `reloadStyle()` | Re-fetches the current style (e.g. after connectivity returns). |
| `styleMode: StyleMode` | Read-only current style mode. |
| `theme: MapTheme` | Read-only current theme. |
| `styleImage(named: String): Bitmap?` | An icon registered in the current style, or `null`. |
| `setBaseMapPOIsVisible(visible: Boolean)` | Shows/hides the base map's own POI symbols (best effort). |
| `logLayers()` | Logs every style layer id at debug level, for troubleshooting. |

Switching the style or theme replaces the whole underlying MapLibre style, which drops all runtime
layers. The SDK re-renders every registered annotation (markers, groups, shapes, zones, overlays,
heatmaps, the drawn route) into the fresh style automatically, restores the POI icon set, the user
puck, the tracking mode, and the POI/building visibility flags, then fires `onStyleLoaded`.

```kotlin
controller.setStyleMode(StyleMode.SATELLITE)
controller.setTheme(MapTheme.DARK)
controller.reloadStyle()
val mode: StyleMode = controller.styleMode

controller.setBaseMapPOIsVisible(false)
val icon: Bitmap? = controller.styleImage(named = placePoint.nodeType ?: "")
```

`PlacePoint.nodeType` is the style icon name for a tapped base-map POI, so `styleImage` lets you
show the same icon in your own UI.

## 3D buildings

`setBuildingsVisible(visible: Boolean)` shows or hides the base style's 3D building extrusions
(best effort; the flag persists across style switches). Taps on building polygons are delivered
through `onBuildingTap`:

```kotlin
controller.setBuildingsVisible(false)

controller.onBuildingTap { coord, building ->
    // building: BuildingFeature? with a nullable feature identifier
    Log.d("map", "building ${building?.identifier} at $coord")
}
```

Pair with `setPitch(60.0)` and `GestureOptions.ALL` for a tiltable 3D view.

## Events

Register handlers on the controller after `onReady`. Each registration replaces the previous
handler for that event. All payloads are SDK value types, delivered on the main thread.

| Registration | Payload | Fires on |
|---|---|---|
| `onTap((Coordinate) -> Unit)` | tapped coordinate | Tap on the bare map. |
| `onLongPress((Coordinate) -> Unit)` | pressed coordinate | Long press (drop a pin, "what's here?"). |
| `onMarkerTap((Marker) -> Unit)` | the marker | Tap on a single marker. |
| `onGroupItemTap((String, MarkerGroup.Item) -> Unit)` | group id, item | Tap on a marker-group item. |
| `onPlaceTap((Coordinate, PlacePoint?) -> Unit)` | coordinate, decoded POI | Tap on a base-map POI. |
| `onRouteTap((Coordinate, Route.Leg) -> Unit)` | coordinate, leg | Tap on a drawn route leg. |
| `onPolylineTap((Polyline) -> Unit)` | the polyline | Tap on a custom polyline. |
| `onPolygonTap((Polygon) -> Unit)` | the polygon | Tap on a custom polygon. |
| `onCircleTap((Circle) -> Unit)` | the circle | Tap on a circle. |
| `onZoneTap((Zone, Coordinate) -> Unit)` | zone, coordinate | Tap inside a zone. |
| `onGeoJsonTap((GeoJsonOverlay, Coordinate) -> Unit)` | overlay, coordinate | Tap on a GeoJSON overlay feature. |
| `onBuildingTap((Coordinate, BuildingFeature?) -> Unit)` | coordinate, feature | Tap on a 3D building. |
| `onMarkerDragStart((String, Coordinate) -> Unit)` | marker id, position | Draggable marker picked up. |
| `onMarkerDrag((String, Coordinate) -> Unit)` | marker id, position | Dragged marker moved (continuous). |
| `onMarkerDragEnd((String, Coordinate) -> Unit)` | marker id, position | Dragged marker dropped. |
| `onCameraChange((CameraChange) -> Unit)` | camera state | User gestures only, during movement. |
| `onMapIdle((CameraPosition) -> Unit)` | settled camera | Camera at rest after any movement. |
| `onStyleLoaded(() -> Unit)` | none | After each style load and annotation restore. |

```kotlin
controller.onTap { coord -> dropPin(coord) }
controller.onLongPress { coord -> showContextMenu(coord) }
controller.onPlaceTap { coord, place -> if (place != null) showPlaceCard(place) }
controller.onGroupItemTap { groupId, item -> openPlace(item.userInfo["placeID"]) }
controller.onCameraChange { change -> controller.stopUserTracking() }
controller.onMapIdle { camera -> refreshFor(controller.visibleBounds) }
controller.onStyleLoaded { /* re-apply anything you manage outside the SDK */ }
```

### Tap dispatch priority

A tap fires exactly one handler, the most specific match, checked in this order:

1. Cluster: consumed by the SDK, which zooms to the cluster's expansion level. No handler fires.
2. Marker-group item -> `onGroupItemTap`
3. Single marker -> `onMarkerTap`
4. GeoJSON overlay -> `onGeoJsonTap`
5. Base-map POI -> `onPlaceTap`
6. Route leg -> `onRouteTap`
7. Custom polyline -> `onPolylineTap`
8. Zone -> `onZoneTap`
9. Circle -> `onCircleTap`
10. Custom polygon -> `onPolygonTap`
11. 3D building -> `onBuildingTap`
12. Zone containing the tap point (geometric fallback) -> `onZoneTap`
13. Bare map -> `onTap`

If a category's handler is not registered, taps on that content fall through to the next category.
One exception: a tap that hits a GeoJSON overlay is always consumed there; without an
`onGeoJsonTap` handler it fires `onTap` instead of falling through to POIs, routes, or zones.

Two more interactions to know about:

- A long press on a draggable marker starts a drag instead of firing `onLongPress`; see
  [Annotations & Overlays](annotations.md#draggable-markers).
- `onCameraChange` fires only for user-driven gestures (pan, zoom, rotate), never for programmatic
  moves, which makes it the reliable "user grabbed the map" signal for exiting follow mode.
  `onMapIdle` fires when the camera comes to rest after any movement, user or programmatic.

`CameraChange` mirrors the camera fields:

```kotlin
data class CameraChange(
    val center: Coordinate,
    val zoom: Double,
    val heading: Double,
    val pitch: Double,
)
```

## User tracking

Tracking modes drive the camera from the user's location. The SDK never triggers the system
permission prompt; request `ACCESS_FINE_LOCATION` (or at least `ACCESS_COARSE_LOCATION`) yourself
first, otherwise these calls are safe no-ops.

```kotlin
enum class UserTrackingMode { NONE, FOLLOW, FOLLOW_WITH_HEADING }
```

| Member | Behavior |
|---|---|
| `showUserLocation(animated: Boolean = true)` | Shows the puck; `animated` recenters once shortly after, skipped when no fix exists yet. |
| `setUserTracking(mode: UserTrackingMode)` | Starts following; `FOLLOW_WITH_HEADING` also rotates with the compass. Zooms to 17 when enabling. |
| `stopUserTracking()` | Detaches the camera from the puck. |
| `recenterOnUser(zoom: Double = 17.0)` | One-shot animate to the user. No-op before the first fix. |
| `userLocation: Coordinate?` | Most recent fix, `null` before the first one. |

```kotlin
controller.showUserLocation()
controller.setUserTracking(UserTrackingMode.FOLLOW)
controller.onCameraChange { controller.stopUserTracking() }   // exit follow when the user pans
```

The puck and tracking mode are restored automatically after style and theme switches. Geofencing
and track recording live in [Location & Tracking](location-and-tracking.md).

## Snapshots

`snapshot(width: Int? = null, height: Int? = null, callback: (Bitmap?) -> Unit)` renders the
current viewport (style plus camera) to a `Bitmap`, for trip receipts and share sheets:

```kotlin
controller.snapshot { bitmap ->
    if (bitmap != null) share(bitmap)
}
controller.snapshot(width = 600, height = 400) { bitmap -> }
```

Size defaults to the current view size. The callback receives `null` when the view has zero size
or the render fails. The snapshotter re-fetches tiles, so completion can take a moment; snapshots
still in flight are cancelled when the map view leaves the composition.

## See also

- [Getting Started](getting-started.md) - install, permissions, first map
- [Configuration](configuration.md) - token, language, hosts, fallback
- [Annotations & Overlays](annotations.md) - markers, shapes, zones, overlays, callouts
- [Location & Tracking](location-and-tracking.md) - the puck, geofencing, track recording
- [Routing & Navigation](routing-and-navigation.md) - fetching and drawing routes, `fitRoute` input
- [Error Handling](error-handling.md) - threading rules, suspend vs. callback conventions
