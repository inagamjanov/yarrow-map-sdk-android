# Map & Camera

This guide covers the map view composable, the controller it hands you, and everything camera
related: reads and writes, the compass, fitting, padding and the logo, constraints, projection,
gestures, tap dispatch, styles and themes, user tracking (including a simulated location),
buildings, and snapshots.

Prerequisites: the `io.github.inagamjanov:yarrow-map-sdk:2.0.0` dependency from `mavenCentral()`
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`.
See [Getting Started](getting-started.md) and [Configuration](configuration.md). The camera and
view types below live in `uz.yarrow.map_sdk.map`; `Coordinate`, `BBox`, `Route`, and `PlacePoint`
live in `uz.yarrow.map_sdk.model`; annotation payloads (`Marker`, `MarkerGroup`, `Polyline`,
`Polygon`, `Circle`, `Zone`, `GeoJsonOverlay`) live in `uz.yarrow.map_sdk.map.annotations`.

## The map view: `YarrowMapView`

`YarrowMapView` is a Jetpack Compose composable backed by MapLibre. It renders the map with the
Yarrow logo in its bottom-left corner, forwards host lifecycle events to the underlying `MapView`,
and calls `onReady` once with a `YarrowMapController` when the map and its first style have loaded.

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
| `theme` | `MapTheme.LIGHT` | Applied when the value changes, keeping everything drawn. Pass `if (isSystemInDarkTheme()) MapTheme.DARK else MapTheme.LIGHT` to follow the system. |
| `initialCamera` | `CameraPosition.TASHKENT` | Initial only. The map opens three zoom levels out and zooms in to it. Later changes are ignored; move the camera through the controller. |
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
  track playback, a marker drag, pending `addRoute` fetches, and running snapshots.
- Under memory pressure (`TRIM_MEMORY_MODERATE` and above) the map sheds tile caches.
- The initial camera is framed before the style URL loads, so you never see MapLibre's default
  world view at (0, 0) during startup. It starts three zoom levels out and eases in to
  `initialCamera` right before `onReady`; a camera move you make in `onReady` replaces that.
- MapLibre's own compass, logo, and attribution controls are hidden (draw your own compass with
  [`onBearingChange`](#compass-bearing--pitch)), and tile prefetching is on.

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
| `bearing` | `Double` | The map's rotation in degrees clockwise from north (0 = north up), whatever turned it. |
| `pitch` | `Double` | The camera tilt in degrees (0 = looking straight down). |
| `orientation` | `CameraOrientation` | The bearing (normalized to `0 until 360`) and pitch together, with `isNorthUp`. |
| `visibleBounds` | `BBox` | Coordinate bounds of the visible region. |

```kotlin
val position: CameraPosition = controller.camera
val bounds: BBox = controller.visibleBounds
val rotation = controller.bearing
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
| `animateCamera(to: Coordinate, zoom: Double)` | Eases center and zoom over 0.3 s. |
| `animateCamera(to: CameraPosition, durationMs: Int = 800, completion: (() -> Unit)? = null)` | Eases to a full camera position; `0` jumps. |
| `flyTo(to: CameraPosition, durationMs: Int = 1400, completion: (() -> Unit)? = null)` | Flies to a camera position along an arc (zooming out mid-way on long moves). |
| `zoomIn()` / `zoomOut()` | Animates one zoom level in or out. Keeps following the user while tracking. |
| `setZoom(level: Double)` | Animates to a zoom level, keeping the center. Keeps following the user while tracking. |
| `setPitch(degrees: Double, animated: Boolean = true)` | Sets camera tilt, keeping the center, zoom and bearing; 0 flattens the map. |
| `resetNorth(animated: Boolean = true)` | North-up and flat again (bearing 0, pitch 0), keeping the center and zoom. |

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

## Compass (bearing & pitch)

The map rotates with two fingers (and, with `GestureOptions.ALL`, tilts), and follow-with-heading
and navigation turn it too. MapLibre's own compass is hidden, so draw your own:

```kotlin
controller.onBearingChange { orientation ->          // CameraOrientation
    compassAngle = -orientation.bearing.toFloat()    // rotate the needle against the map
    compassVisible = !orientation.isNorthUp          // north-up and flat within 0.5 degrees
}
controller.resetNorth()                              // the compass button: bearing 0, pitch 0
controller.resetNorth(animated = false)
val now = controller.orientation                     // bearing (0 until 360), pitch, isNorthUp
```

- `onBearingChange` fires once right away, then for **every** source of rotation or tilt:
  gestures, camera animations, follow-with-heading, navigation, `resetNorth`. (`onCameraChange`
  stays gesture-only.) While the camera moves it reports changes of about a degree or more, once it
  settles the exact value, and always the moment the map enters or leaves north-up, so the closure
  is cheap to drive UI from.
- `resetNorth` keeps the center and zoom. In **follow-with-heading** it drops to plain **follow**:
  the camera keeps tracking the user's position, north-up, so update a geo button that shows the
  tracking mode. Plain following survives the reset.
- `CameraChange` (from `onCameraChange`) also has `bearing`, the same value as `heading`.

## Fitting content

| Signature | Frames |
|---|---|
| `fitBounds(bounds: BBox, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null)` | A bounding box. |
| `fitCoordinates(coordinates: List<Coordinate>, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null)` | The smallest box containing the coordinates. |
| `fitRoute(route: Route, padding: MapPadding = MapPadding.STANDARD, animated: Boolean = true, completion: (() -> Unit)? = null)` | Every coordinate of every route leg. |

```kotlin
controller.fitBounds(bbox)
controller.fitCoordinates(listOf(a, b, c), padding = MapPadding(all = 60))
controller.fitRoute(route, padding = MapPadding(top = 360, bottom = 1080)) { startNavigation() }
```

An uneven padding frames the shape in the **middle of the part of the screen it leaves clear**
(above a sheet, under top controls), not in the middle of the screen. The fit padding is transient:
the next zoom or recenter keeps using only the persistent camera padding below. The fit also stays
clear of the current camera padding (or the system bars, see below).

`fitCoordinates` with an empty list does nothing (and does not invoke `completion`). The animated
fit takes 800 ms.

### `MapPadding`

Edge insets in pixels. `leading` is the left edge, `trailing` the right, whatever the layout
direction:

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

`setCameraPadding(padding: MapPadding, animated: Boolean = false)` shifts the visual center for the
current camera and all subsequent camera operations, so framing lands in the uncovered part of the
screen:

```kotlin
controller.setCameraPadding(MapPadding(bottom = 900))                   // sheet opened
controller.setCameraPadding(MapPadding(bottom = 900), animated = true)  // ease the shift (0.3 s)
controller.setCameraPadding(MapPadding.ZERO)                            // sheet closed
```

The map moves with the padding right away: the point at the center of the old padded area moves to
the center of the new one, eased with `animated = true`. While the camera follows the user, it keeps
following.

Until you call `setCameraPadding`, the camera uses an **automatic inset**: the part of the map under
the status bar, the navigation bar and a display cutout (never the keyboard), so a full-screen
(edge-to-edge) map centers in the area you can see. Your first `setCameraPadding` replaces it; pass
the bars' heights in your padding if the map draws under them.

### The logo

The Yarrow logo sits in the map's bottom-left corner, 8 dp in from the left and 8 dp above the
navigation bar. Camera padding doesn't move it: sheets slide over it. To keep it visible under a
floating bottom card, center it in the strip the card leaves above the screen bottom:

```kotlin
// A card resting 6 dp above the gesture bar, the logo 28 dp in from the left (pixels, like MapPadding):
controller.setLogoPlacement(LogoPlacement.BelowFloatingCard(cardGap = 18, leading = 84))
controller.setLogoPlacement(LogoPlacement.Standard)
```

Where that strip is too short for the logo (a device without a gesture inset), the standard spot is
used. The placement is kept through camera padding changes.

## Constraints

| Signature | Behavior |
|---|---|
| `setZoomLimits(min: Double, max: Double)` | Restricts the zoom range. The SDK default is 4 to 19. |
| `setPanBounds(bounds: BBox?)` | Keeps the camera center inside the box: when the camera comes to rest outside it (dragged or moved there), it glides back inside. `null` lifts the constraint. |

```kotlin
controller.setZoomLimits(min = 4.0, max = 19.0)
controller.setPanBounds(cityBBox)
controller.setPanBounds(null)
```

## Projection & visibility

| Signature | Converts |
|---|---|
| `screenPoint(for_: Coordinate): PointF` | World coordinate -> screen pixels (map view space). |
| `coordinate(at: PointF): Coordinate` | Screen pixels -> world coordinate. |
| `coordinate(x: Float, y: Float): Coordinate` | The same, from two floats. |
| `isVisible(coordinate: Coordinate): Boolean` | Whether the coordinate is on screen (inside the map view). |

```kotlin
val pt: PointF = controller.screenPoint(coord)
val under: Coordinate = controller.coordinate(at = PointF(100f, 200f))
val onScreen: Boolean = controller.isVisible(coord)
```

## Gestures

`setGestures(gestures: GestureOptions)` replaces the active gesture set at any time:

```kotlin
data class GestureOptions(
    val zoom: Boolean = true,      // pinch, double-tap and one-finger zoom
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

Disabling gestures does not block programmatic camera moves.

## Base style & theme

```kotlin
enum class StyleMode { STANDARD, SATELLITE, HYBRID }
enum class MapTheme { LIGHT, DARK }
```

| Member | Behavior |
|---|---|
| `setStyleMode(mode: StyleMode)` | Switches the base style. |
| `setTheme(theme: MapTheme)` | Switches light/dark. Only the standard style has a dark variant: on satellite / hybrid the theme is remembered and applies when the standard style returns. |
| `reloadStyle()` | Reloads the current style even if nothing changed (e.g. after connectivity returns). |
| `styleMode: StyleMode` | Read-only current style mode. |
| `theme: MapTheme` | Read-only current theme. |
| `styleImage(named: String): Bitmap?` | An icon registered in the current style, or `null`. |
| `setBaseMapPOIsVisible(visible: Boolean)` | Shows/hides the base map's own POI symbols (best effort). |
| `logLayers()` | Logs every style layer id at debug level, for troubleshooting. |

Switching the style or theme replaces the whole underlying MapLibre style, which drops all runtime
layers. The SDK re-renders every registered annotation (markers, groups in the order they were
added, shapes, zones, overlays, heatmaps, the ruler, the drawn route with its markers) into the
fresh style automatically, restores the POI icon set, the user puck, and the POI/building
visibility flags, then fires `onStyleLoaded`. `setStyleMode` and `setTheme` do nothing when the
resulting style is the one already shown (a theme change on satellite); `reloadStyle()` forces a
reload.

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

## Buildings

`setBuildingsVisible(visible: Boolean)` shows or hides the base style's 3D building extrusions
(best effort; the flag persists across style switches). Taps on buildings are delivered through
`onBuildingTap` with a `BuildingFeature` (also known as `BuildingInfo`), what the vector tiles carry
for the tapped building:

| Member | Meaning |
|---|---|
| `identifier` / `id` | The tile feature's id as text / as an `Int` when it is one. |
| `kind` | The building type (the tiles' `polygon_type`: "building", "apartments", "retail", ...). |
| `houseNumber` | The building's own number, else the number label drawn on it. |
| `name`, `street`, `address`, `levels`, `height` | When the tiles carry them (usually `null` on the Yarrow tiles). |
| `formattedAddress` | "Amir Temur ko'chasi, 15": street and number, else `address`, else the number. |
| `outline` | The footprint's outer ring as rendered (clipped at tile edges: fine for a highlight). |
| `attributes` | Every raw attribute as text. |

```kotlin
controller.setBuildingsVisible(false)

controller.onBuildingTap { coord, building ->
    Log.d("map", "building ${building?.id} ${building?.formattedAddress ?: ""} at $coord")
    // For the full address, reverse-geocode the tap: GeocodingManager().reverse(coord)
}
```

Only real buildings count (the style's building layers); parks, water and landuse polygons fall
through to `onTap`. Without an `onBuildingTap` handler a building tap reaches `onTap`. Pair with
`setPitch(60.0)` and `GestureOptions.ALL` for a tiltable 3D view.

## Events

Register handlers on the controller after `onReady`. Each registration replaces the previous
handler for that event. All payloads are SDK value types, delivered on the main thread.

| Registration | Payload | Fires on |
|---|---|---|
| `onTap((Coordinate) -> Unit)` | tapped coordinate | Tap on the bare map. |
| `onLongPress((Coordinate) -> Unit)` | pressed coordinate | Long press (drop a pin, "what's here?"). |
| `onMarkerTap((Marker) -> Unit)` | the marker | Tap on a single marker. |
| `onGroupItemTap((String, MarkerGroup.Item) -> Unit)` | group id, item | Tap on a marker-group item. |
| `onPlaceTap((Coordinate, PlacePoint?) -> Unit)` | coordinate, decoded POI | Tap on a base-map POI (never a house number). |
| `onRouteTap((Coordinate, Route.Leg) -> Unit)` | coordinate, leg | Tap on a drawn route leg. |
| `onPolylineTap((Polyline) -> Unit)` | the polyline | Tap on a custom polyline. |
| `onPolygonTap((Polygon) -> Unit)` | the polygon | Tap on a custom polygon. |
| `onCircleTap((Circle) -> Unit)` | the circle | Tap on a circle. |
| `onZoneTap((Zone, Coordinate) -> Unit)` | zone, coordinate | Tap inside a zone. |
| `onGeoJsonTap((GeoJsonOverlay, Coordinate) -> Unit)` | overlay, coordinate | Tap on a GeoJSON overlay feature. |
| `onBuildingTap((Coordinate, BuildingFeature?) -> Unit)` | coordinate, building | Tap on a base-map building. |
| `onMarkerDrag(...)`, `onRouteMarkerDrag(...)` | id / role, phase, position | Marker drags; see [Annotations & Overlays](annotations.md#dragging-markers). |
| `onCameraChange((CameraChange) -> Unit)` | camera state | User gestures only, during movement. |
| `onBearingChange((CameraOrientation) -> Unit)` | bearing, pitch | Any rotation or tilt; once right away. |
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

1. The highlighted area's name pill -> `onAreaHighlightTap` (see [Administrative Areas](admin-areas.md))
2. Cluster: consumed by the SDK, which zooms to the cluster's expansion level. No handler fires.
3. Marker-group item -> `onGroupItemTap`
4. Single marker -> `onMarkerTap`
5. Area name (mahalla, district, region label) -> `onAdminAreaLabelTap`
6. GeoJSON overlay -> `onGeoJsonTap`
7. Base-map POI -> `onPlaceTap` (a house number drawn on a building, or an area name, is not a POI)
8. Route leg -> `onRouteTap`
9. Custom polyline -> `onPolylineTap`
10. Zone (its fill or its name) -> `onZoneTap`
11. Circle -> `onCircleTap`
12. Custom polygon -> `onPolygonTap`
13. Base-map building -> `onBuildingTap`
14. Zone containing the tap point (geometric fallback) -> `onZoneTap`
15. Bare map -> `onTap`

If a category's handler is not registered, taps on that content fall through to the next category.
One exception: a tap that hits a GeoJSON overlay is always consumed there; without an
`onGeoJsonTap` handler it fires `onTap` instead of falling through to POIs, routes, or zones. Taps on
a measured path (the ruler) reach `onTap`, so the next point can be placed on top of it.

Two more interactions to know about:

- A long press on a draggable marker starts a drag instead of firing `onLongPress`; see
  [Annotations & Overlays](annotations.md#dragging-markers).
- `onCameraChange` fires only for user-driven gestures (pan, zoom, rotate, tilt), never for
  programmatic moves, which makes it the reliable "user grabbed the map" signal for exiting follow
  mode. `onMapIdle` fires when the camera comes to rest after any movement, user or programmatic.

`CameraChange` mirrors the camera fields:

```kotlin
data class CameraChange(
    val center: Coordinate,
    val zoom: Double,
    val heading: Double,
    val pitch: Double,
) {
    val bearing: Double   // = heading
}
```

## User tracking

Tracking modes drive the camera from the user's location. The SDK never triggers the system
permission prompt; request `ACCESS_FINE_LOCATION` (or at least `ACCESS_COARSE_LOCATION`) yourself
first, otherwise these calls are safe no-ops (call `showUserLocation` again after the grant).

```kotlin
enum class UserTrackingMode { NONE, FOLLOW, FOLLOW_WITH_HEADING }
```

| Member | Behavior |
|---|---|
| `showUserLocation(animated: Boolean = true)` | Shows the brand-orange puck with its heading; `animated` recenters once shortly after, skipped when no fix exists yet. |
| `setUserTracking(mode: UserTrackingMode)` | Starts following, zooming to 17; `FOLLOW_WITH_HEADING` also rotates with the compass. Shows the puck if needed; asked before the puck can show, the mode applies as soon as it does. |
| `stopUserTracking()` | Detaches the camera from the puck. |
| `recenterOnUser(zoom: Double = 17.0)` | One-shot animate to the user. No-op before the first fix. |
| `userLocation: Coordinate?` | Most recent fix, `null` before the first one and while the puck is off. |

```kotlin
controller.showUserLocation()
controller.setUserTracking(UserTrackingMode.FOLLOW)
controller.onCameraChange { controller.stopUserTracking() }   // exit follow when the user pans
```

A pan ends following (rotating also ends follow-with-heading); `zoomIn`, `zoomOut`, `setZoom`,
`setCameraPadding` and `resetNorth` keep it. The puck and tracking mode survive style and theme
switches. Geofencing and track recording live in [Location & Tracking](location-and-tracking.md).

### Simulated user location (testing & demos)

Pin the map's user location to a fixed coordinate instead of the device GPS, e.g. to test "my
location" routes from inside the area the backend covers while you're somewhere else:

```kotlin
controller.setSimulatedUserLocation(Coordinate(40.4995, 68.7813))
controller.simulatedUserLocation            // Coordinate? -- null while the device GPS is used
controller.setSimulatedUserLocation(null)     // back to the device GPS
```

- While set, the puck, `userLocation`, `recenterOnUser()` and `setUserTracking(...)` all use the
  coordinate. Calling it again with another coordinate moves the puck (a following camera follows).
  It can be called before or after `showUserLocation()`: a puck already showing jumps to the new
  source, and a running tracking mode keeps going.
- It needs **no location permission** (no real location is read), never goes stale, and the compass
  still turns follow-with-heading with the phone.
- Only the **map's** location changes. Your own location client keeps reporting the real position,
  and navigation takes fixes from its own provider.

## Snapshots

`snapshot(width: Int? = null, height: Int? = null, callback: (Bitmap?) -> Unit)` renders the
current viewport (style plus camera) to a `Bitmap` of that many pixels at the screen density, for
trip receipts and share sheets:

```kotlin
controller.snapshot { bitmap ->
    if (bitmap != null) share(bitmap)
}
controller.snapshot(width = 600, height = 400) { bitmap -> }
```

Size defaults to the current view size. The callback receives `null` when the size is zero or the
render fails. The snapshotter re-fetches tiles and draws the base style only (not your
annotations), so completion can take a moment; snapshots still in flight are cancelled when the map
view leaves the composition.

## See also

- [Getting Started](getting-started.md) - install, permissions, first map
- [Configuration](configuration.md) - token, language, hosts, fallback
- [Annotations & Overlays](annotations.md) - markers, drags, shapes, zones, overlays, the ruler
- [Location & Tracking](location-and-tracking.md) - the puck, geofencing, track recording
- [Routing & Navigation](routing-and-navigation.md) - fetching and drawing routes, `fitRoute` input
- [Error Handling](error-handling.md) - threading rules, suspend vs. callback conventions
