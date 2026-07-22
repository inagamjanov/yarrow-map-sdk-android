# Map & Camera

## The map view

`YarrowMapView` is a Jetpack Compose composable backed by MapLibre. It renders the map, forwards
lifecycle events, and hands you a `YarrowMapController` once the map is ready.

```kotlin
YarrowMapView(
    modifier = Modifier.fillMaxSize(),
    styleMode = StyleMode.STANDARD,        // STANDARD / SATELLITE / HYBRID
    theme = MapTheme.LIGHT,                // LIGHT / DARK
    initialCamera = CameraPosition.TASHKENT,
    gestures = GestureOptions(),           // zoom/scroll/rotate on, pitch off
) { controller -> /* called once, map ready */ }
```

The controller is the imperative API: **no MapLibre type appears in its public surface**. All
inputs and outputs are SDK value types (`Coordinate`, `CameraPosition`, `Marker`, ...).

## Camera

```kotlin
controller.zoomIn(); controller.zoomOut(); controller.setZoom(15.0)

controller.animateCamera(to = Coordinate(41.31, 69.28), zoom = 16.0)
controller.animateCamera(to = CameraPosition(center = c, zoom = 15.0), durationMs = 600) { /* done */ }
controller.flyTo(CameraPosition(center = c, zoom = 16.0, pitch = 45.0, heading = 90.0))
controller.setCamera(CameraPosition(center = c, zoom = 14.0), animated = false)   // jump

controller.resetNorth()
controller.setPitch(60.0)                  // 3D tilt; 0 = flat

val current: CameraPosition = controller.camera        // center, zoom, pitch, heading
val visible: BBox = controller.visibleBounds
```

`CameraPosition.TASHKENT` is a ready-made default (`41.3038, 69.2479 @ z12`).

### Projection

```kotlin
val pt: PointF = controller.screenPoint(for_ = coord)  // world -> screen pixels
val c: Coordinate = controller.coordinate(x = 100f, y = 200f)  // screen -> world
val onScreen: Boolean = controller.isVisible(coord)
```

## Fitting content

`MapPadding` values are **pixels**; `MapPadding.STANDARD` is 48 px on all edges.

```kotlin
controller.fitBounds(bbox, padding = MapPadding.STANDARD)
controller.fitCoordinates(listOf(a, b, c), padding = MapPadding(all = 60))
controller.fitRoute(route, padding = MapPadding(top = 120, bottom = 360))
```

### Persistent padding (bottom sheets)

Shifts the visual center for this and all subsequent camera operations, so camera framing lands in
the uncovered part of the screen:

```kotlin
controller.setCameraPadding(MapPadding(bottom = 300))
controller.setCameraPadding(MapPadding.ZERO)           // reset
```

## Constraints

```kotlin
controller.setZoomLimits(min = 4.0, max = 19.0)        // SDK default is 4 to 19
controller.setPanBounds(cityBBox)                      // camera center cannot leave the box
controller.setPanBounds(null)                          // lift the constraint
```

## Gestures

```kotlin
controller.setGestures(GestureOptions(zoom = true, scroll = true, rotate = true, pitch = true))
controller.setGestures(GestureOptions.ALL)             // everything, including pitch
controller.setGestures(GestureOptions.NONE)            // static preview map
```

Default: zoom / scroll / rotate enabled, pitch disabled (flat map).

## Base style & theme

Switching the style replaces the whole underlying MapLibre style. The SDK **re-renders every
registered annotation** (markers, groups, shapes, zones, overlays, heatmaps, the drawn route) into
the fresh style automatically, then fires `onStyleLoaded`.

```kotlin
controller.setStyleMode(StyleMode.SATELLITE)
controller.setTheme(MapTheme.DARK)
controller.reloadStyle()
val mode: StyleMode = controller.styleMode

controller.setBaseMapPOIsVisible(false)   // hide the base map's own POI pins
controller.setBuildingsVisible(false)     // hide 3D building extrusions
val icon: Bitmap? = controller.styleImage(named = placePoint.nodeType ?: "")
```

## Events

Handlers receive SDK value types only. A tap fires **exactly one** handler, the most specific
match, in this order: cluster (auto-expands) → group item → marker → GeoJSON overlay → base-map
POI → route leg → polyline → zone → circle → polygon → building → bare map.

```kotlin
controller.onTap { coord -> }                          // tap on empty map
controller.onLongPress { coord -> }                    // long press (drop a pin, "what's here?")
controller.onMarkerTap { marker -> }
controller.onGroupItemTap { groupId, item -> }
controller.onPlaceTap { coord, place -> }              // place: PlacePoint? (base-map POI)
controller.onRouteTap { coord, leg -> }
controller.onPolylineTap { line -> }
controller.onPolygonTap { polygon -> }
controller.onCircleTap { circle -> }
controller.onZoneTap { zone, coord -> }
controller.onGeoJsonTap { overlay, coord -> }
controller.onBuildingTap { coord, building -> }
controller.onMarkerDragStart { id, coord -> }          // draggable markers
controller.onMarkerDrag { id, coord -> }
controller.onMarkerDragEnd { id, coord -> }
controller.onCameraChange { change -> }                // USER gestures only
controller.onMapIdle { camera -> }                     // settled (gestures AND programmatic)
controller.onStyleLoaded { }                           // after each style load + restore
```

`onCameraChange` fires only for user-driven gestures; hosts rely on this to exit follow mode on
user interaction. `onMapIdle` fires when the camera comes to rest after *any* movement.

## Snapshots

Renders the current viewport (style + camera) to a `Bitmap`, for trip receipts and share sheets:

```kotlin
controller.snapshot { bitmap -> /* Bitmap? */ }
controller.snapshot(width = 600, height = 400) { bitmap -> }
```

The snapshotter re-fetches tiles, so completion can take a moment.

## Threading

All controller methods must be called on the **main thread** (Compose callbacks and SDK events
already are). Service managers are `suspend` and do their I/O on background dispatchers internally.

## See also

- [Annotations & Overlays](annotations.md)
- [Location & Tracking](location-and-tracking.md)
