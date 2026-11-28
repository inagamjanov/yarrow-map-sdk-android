# Annotations & Overlays

Everything you add through `YarrowMapController` lives in an internal registry and is re-rendered
automatically when the base style or theme changes. Add an annotation once and switch styles
freely; the SDK restores it into the new style.

Two conventions apply across all annotation types:

- **Ids are the identity.** Adding an annotation whose `id` already exists replaces (or, for
  single markers, updates in place) the existing one. Removing is always by id.
- **`clearAll()` wipes every SDK-added annotation** (markers, groups, shapes, zones, GeoJSON,
  heatmaps, image overlays, drawn routes, and the ruler) and stops track playback. Custom raster
  tile layers are the one exception; see [Raster tile layers](#raster-tile-layers).

All annotation types are in `uz.yarrow.map_sdk.map.annotations`. The drag, route-marker and ruler
types (`MarkerDragPhase`, `RouteMarkerRole`, `RouteMarkerStyle`, `MeasurementStyle`) and their
controller functions are in `uz.yarrow.map_sdk.map`.

## Markers

A `Marker` pairs a ready `Bitmap` with a coordinate. Adding a marker whose `id` already exists
updates it in place (position, rotation, label, and so on), so you can reuse one id for a single
"selected" pin.

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Unique id. Re-adding the same id updates the marker in place. |
| `image` | `Bitmap` | required | The marker icon, rendered at 1:1 pixel size. |
| `coordinate` | `Coordinate` | required | Where the marker sits. |
| `rotation` | `Float` | `0f` | Icon rotation in degrees clockwise. |
| `anchor` | `MarkerAnchor` | `CENTER` | Which point of the image is placed on the coordinate. |
| `rotatesWithMap` | `Boolean` | `false` | `true` aligns rotation with the map (vehicles); `false` keeps it screen-aligned. |
| `allowsOverlap` | `Boolean` | `true` | `false` lets the renderer hide the icon when it collides with others. |
| `label` | `MarkerLabel?` | `null` | Optional text rendered beneath the icon. |
| `popIn` | `Boolean` | `false` | Grows the marker from its anchor when first added (about 0.26 s, ease-out-back). Initial add only; updates and style-switch restores render at full size. |
| `draggable` | `Boolean` | `false` | Long-press picks the marker up; see [Dragging markers](#dragging-markers). |

`MarkerAnchor` values: `CENTER`, `TOP`, `BOTTOM`, `LEFT`, `RIGHT`, `TOP_LEFT`, `TOP_RIGHT`,
`BOTTOM_LEFT`, `BOTTOM_RIGHT`. The anchor names the part of the image that sits on the
coordinate: use `BOTTOM` for pin shapes so the tip touches the point.

`MarkerLabel(text, textColor = "#1A1A1A", haloColor = "#FFFFFF", fontSize = 12.0)`. The halo
keeps text legible over any base map.

```kotlin
controller.addMarker(
    Marker(
        id = "selected",
        image = pinBitmap,                      // android.graphics.Bitmap
        coordinate = Coordinate(41.31, 69.28),
        anchor = MarkerAnchor.BOTTOM,
        label = MarkerLabel("Chorsu Bazaar"),
        popIn = true,
    )
)
controller.addMarkers(listOf(pin1, pin2))

controller.onMarkerTap { marker -> select(marker.id) }

controller.removeMarker("selected")
controller.removeAllMarkers()
```

To move a marker instantly, add it again with the same id and a new coordinate. To move it
smoothly, use `animateMarker`.

### Animated movement (vehicles)

```kotlin
fun animateMarker(
    id: String,
    to: Coordinate,
    durationMs: Long = 1_000,
    rotateAlongPath: Boolean = false,
    completion: (() -> Unit)? = null,
)
```

Glides the marker to `to` over `durationMs`. With `rotateAlongPath = true` the icon also rotates
to the direction of travel; pair it with `rotatesWithMap = true` on the marker so the rotation
stays map-aligned. A call for an unknown id does nothing.

Repeated calls supersede the running animation and continue from the current position, so you
can feed it live driver positions as they arrive. `completion` runs only when the glide finishes;
it is skipped when a later call supersedes it or the marker is removed.

```kotlin
controller.addMarker(Marker(id = "car", image = carBitmap, coordinate = start, rotatesWithMap = true))
controller.animateMarker("car", to = next, durationMs = 1_000, rotateAlongPath = true) {
    // arrived at `next`
}
```

### Track playback

```kotlin
fun playTrack(
    track: List<Coordinate>,
    durationMs: Long = 10_000,
    image: Bitmap? = null,
    markerId: String = "yarrow-track-puck",
    onProgress: ((Double) -> Unit)? = null,
    completion: (() -> Unit)? = null,
)
```

Replays a recorded track by gliding a puck marker along it (fleet history, trip review). Speed is
uniform in meters, not per-vertex, so dense GPS segments do not slow the puck down. The puck
rotates to the direction of travel. `onProgress` receives 0..1 as playback advances.

Tracks with fewer than 2 points or zero length are ignored. When `image` is `null` a bundled
puck icon is used. The puck is a regular marker under `markerId`; it stays on the map after
playback until you call `removeMarker(markerId)`.

```kotlin
controller.playTrack(
    track = recordedCoordinates,
    durationMs = 8_000,
    onProgress = { fraction -> progressBar.progress = (fraction * 100).toInt() },
    completion = { showSummary() },
)
controller.stopTrackPlayback()   // cancels playback; completion is not called
```

## Dragging markers

Let the user move markers by **long-pressing one and dragging it**: single markers, the items of
a marker group, or the start / stop / end markers `drawRoute` draws. Each is opted in by id; the
marker follows the finger, the map doesn't pan meanwhile, and a haptic marks the pick-up and the
drop. Your handler hears every step and decides what the new position means:

```kotlin
// Single markers (addMarker): one handler for all, with the marker id.
controller.setMarkerDraggable("pin", true)          // or Marker(..., draggable = true)
controller.onMarkerDrag { markerId, phase, coordinate ->
    when (phase) {
        MarkerDragPhase.BEGAN, MarkerDragPhase.CHANGED -> Unit   // the marker already follows the finger
        MarkerDragPhase.ENDED -> updatePickup(coordinate)          // re-route, re-geocode...
        MarkerDragPhase.CANCELLED -> Unit                          // not moved / interrupted: back where it stood
    }
}

// The items of a marker group (e.g. the points of a planner):
controller.setMarkerGroupDraggable("plan", true)
controller.onMarkerDrag(groupId = "plan") { itemId, phase, coordinate ->
    if (phase == MarkerDragPhase.ENDED) plan.move(itemId, coordinate)
}

// The markers of the route drawn with drawRoute / addRoute (the line doesn't follow: re-route):
controller.setRouteMarkersDraggable(true)
controller.onRouteMarkerDrag { role, phase, coordinate ->   // Origin / Stop(index) / Destination
    if (phase != MarkerDragPhase.ENDED) return@onRouteMarkerDrag
    // ...
}
controller.isDraggingMarker                                 // Boolean
```

- The press becomes a drag after 0.3 s, a shade before the map's own long press (`onLongPress`),
  and **only on a draggable marker**: anywhere else the long press drops a pin and taps behave
  exactly as before. A press that picks a marker up never also fires `onLongPress`, a tap or a pan.
  A finger that wanders more than about 10 dp first, or a second finger, is a map gesture.
- A dropped group item or single marker stays where it was dropped (its registry entry moves too,
  so a style switch keeps it there); re-add it to put it elsewhere. A dropped route marker stays
  until you redraw the route. `CANCELLED` puts it back and reports where it stood: an interruption,
  the marker removed mid-drag, or **a press lifted without moving**. The marker only follows
  (`CHANGED`) once the finger has left the pick-up spot (3 dp), so holding a marker a moment too
  long never reports a "drop" at its own position.
- The setting belongs to the id: it applies to a group or marker added later under it and outlives
  `removeMarkerGroup` / `removeMarker`. `Marker.draggable = true` opts in that marker instance.
  Cluster bubbles are never dragged.

The 2.0 callbacks keep working for single markers: `onMarkerDragStart` (`BEGAN`),
`onMarkerDrag { id, coordinate -> }` (`CHANGED`) and `onMarkerDragEnd` (`ENDED`, or `CANCELLED` with
the position the marker stands at again).

## Callouts

`showCallout` renders a single white text bubble with a bottom pointer, drawn at runtime (no
assets needed) and anchored at a coordinate. There is one callout at a time; a second call
replaces the first.

```kotlin
controller.showCallout(at = coordinate, text = "Chorsu Bazaar")
controller.hideCallout()
```

The callout is implemented as a marker under the reserved id `"yarrow-callout"`; avoid that id
for your own markers.

## Marker groups & clustering

For anything beyond a handful of pins, use a `MarkerGroup`: all items render through one shared
source and layer set, with data-driven per-item icons and titles, and optional clustering that
collapses nearby items into count bubbles. Tapping a cluster zooms in far enough to expand it;
the SDK handles that automatically.

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Re-adding the same id replaces the whole group. |
| `items` | `List<Item>` | required | The markers in the group. |
| `icon` | `Bitmap` | required | Default icon for items that do not name one. |
| `icons` | `Map<String, Bitmap>` | `emptyMap()` | Named icon variants, referenced by `Item.icon`. |
| `anchor` | `MarkerAnchor` | `BOTTOM` | Applied to every item icon. |
| `titleStyle` | `MarkerLabel?` | `MarkerLabel("")` | Style for item titles drawn under the icons; `null` hides titles. The label's `text` is ignored (titles come from each `Item.title`); only its colors and font size apply. |
| `clustering` | `Clustering?` | `Clustering()` | `null` disables clustering; all items render individually. |

`MarkerGroup.Item`:

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Item id, echoed back in tap callbacks. |
| `coordinate` | `Coordinate` | required | Item position. |
| `title` | `String?` | `null` | Drawn below the icon when the group's `titleStyle` is set. |
| `icon` | `String?` | `null` | Key into the group's `icons` map; `null` uses the default `icon`. |
| `userInfo` | `Map<String, String>` | `emptyMap()` | Arbitrary data echoed back in tap callbacks. |

`MarkerGroup.Clustering`:

| Field | Type | Default | Description |
|---|---|---|---|
| `radius` | `Double` | `50.0` | Items within this many screen points collapse into one bubble. |
| `maxZoom` | `Double` | `14.0` | Above this zoom, items always render individually. |
| `color` | `String` | `"#FE6D00"` | Bubble fill color (hex). |
| `textColor` | `String` | `"#FFFFFF"` | Count text color (hex). |

`MarkerGroup.Clustering.STANDARD` is the all-defaults preset.

```kotlin
controller.addMarkerGroup(
    MarkerGroup(
        id = "branches",
        items = branches.map { branch ->
            MarkerGroup.Item(
                id = branch.code,
                coordinate = branch.coordinate,
                title = branch.name,
                icon = if (branch.isOpen) "open" else "closed",
                userInfo = mapOf("code" to branch.code),
            )
        },
        icon = defaultPin,
        icons = mapOf("open" to openPin, "closed" to closedPin),
        anchor = MarkerAnchor.BOTTOM,
        clustering = MarkerGroup.Clustering.STANDARD,
    )
)

controller.onGroupItemTap { groupId, item -> open(item.userInfo["code"]) }

controller.removeMarkerGroup("branches")
controller.removeAllMarkerGroups()
```

Groups stack in the order they're added: a group added (or replaced) later draws above the earlier
ones, and a style switch keeps that order. Within one group overlapping icons are ordered by their
position on screen, not by the items' order; to keep one pin over its neighbours (a selected one),
give it a one-item group of its own, added after the rest.

### Showing search results: showPlaces / clearPlaces

`showPlaces` turns a list of `YPlace` (from [SearchManager](search-and-geocoding.md)) into a
clustered marker group in one call:

```kotlin
fun showPlaces(
    places: List<YPlace>,
    groupId: String = "yarrow-places",
    icon: Bitmap? = null,
    showTitles: Boolean = true,
    clustering: MarkerGroup.Clustering? = MarkerGroup.Clustering.STANDARD,
)

fun clearPlaces(groupId: String = "yarrow-places")
```

Places without a coordinate are skipped. Reusing the same `groupId` replaces the previous set,
so calling `showPlaces` again with new results just works. When `icon` is `null` the SDK draws
a 22 dp orange disc with a white ring at runtime, centered on the place. Each item carries the
place id in `userInfo["placeID"]`:

```kotlin
// In a coroutine scope:
val page = SearchManager().search("coffee", SearchOptions(near = controller.camera.center))
controller.showPlaces(page.results)

controller.onGroupItemTap { _, item ->
    val placeId = item.userInfo["placeID"]?.toIntOrNull() ?: return@onGroupItemTap
    openDetail(placeId)
}

controller.clearPlaces()
```

`SearchManager` also has a callback overload of `search` for callers that do not use
coroutines; see [Search & Geocoding](search-and-geocoding.md).

## Polylines

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Re-adding the same id fully replaces the line, including its casing and arrows. |
| `coordinates` | `List<Coordinate>` | required | The line's vertices. An empty list renders nothing. |
| `color` | `String` | `"#FE6D00"` | Line color (hex). |
| `width` | `Double` | `5.0` | Line width in pixels. |
| `opacity` | `Double` | `1.0` | 0..1. |
| `dashPattern` | `List<Double>?` | `null` | Dash and gap lengths in multiples of the line width, e.g. `listOf(2.0, 1.0)`. `null` draws a solid line. |
| `casing` | `Polyline.Casing?` | `null` | Outline rendered beneath the main line. |
| `directionArrows` | `Boolean` | `false` | Small white chevrons along the line, pointing in coordinate order (one-way streets, flows). |

`Polyline.Casing(color = "#FFFFFF", extraWidth = 2.0)`: `extraWidth` is added on each side, so
the casing is `width + extraWidth * 2` wide.

```kotlin
controller.addPolyline(
    Polyline(
        id = "path",
        coordinates = listOf(a, b, c),
        color = "#FE6D00",
        width = 5.0,
        dashPattern = listOf(2.0, 1.0),
        casing = Polyline.Casing(color = "#FFFFFF", extraWidth = 2.0),
        directionArrows = true,
    )
)

controller.onPolylineTap { polyline -> highlight(polyline.id) }

controller.removePolyline("path")
controller.removeAllPolylines()
```

Polylines are inserted below single-marker layers, so markers on top of a line stay tappable.

## Polygons

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Re-adding the same id replaces the polygon. |
| `coordinates` | `List<Coordinate>` | required | The outer ring. Fewer than 3 points renders nothing. |
| `fillColor` | `String` | `"#FE6D00"` | Fill color (hex). |
| `strokeColor` | `String?` | `"#FE6D00"` | Outline color; `null` draws no outline. |
| `strokeWidth` | `Double` | `2.0` | Outline width in pixels. |
| `opacity` | `Double` | `0.2` | Fill opacity 0..1 (the outline is always fully opaque). |
| `interiorRings` | `List<List<Coordinate>>` | `emptyList()` | Rings subtracted from the fill (holes). Each ring needs at least 3 coordinates. |

```kotlin
controller.addPolygon(
    Polygon(
        id = "area",
        coordinates = ring,
        fillColor = "#FE6D00",
        strokeColor = "#FE6D00",
        strokeWidth = 2.0,
        opacity = 0.2,
        interiorRings = listOf(hole),
    )
)

controller.onPolygonTap { polygon -> }

controller.removePolygon("area")
controller.removeAllPolygons()
```

## Circles

A `Circle` has a radius in meters and renders as a geodesic polygon (72 segments), so the radius
stays accurate at every latitude and zoom. Use it for delivery areas and geofence visuals.

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Circle id. Circles and polygons never collide, even with the same id. |
| `center` | `Coordinate` | required | Center point. |
| `radius` | `Double` | required | Radius in meters. Non-positive radii render nothing. |
| `fillColor` | `String` | `"#FE6D00"` | Fill color (hex). |
| `strokeColor` | `String?` | `"#FE6D00"` | Outline color; `null` draws no outline. |
| `strokeWidth` | `Double` | `2.0` | Outline width in pixels. |
| `opacity` | `Double` | `0.2` | Fill opacity 0..1. |

`circle.ring` exposes the outline as a closed `List<Coordinate>` if you need the geometry.

```kotlin
controller.addCircle(Circle(id = "delivery", center = store, radius = 1_500.0))

controller.onCircleTap { circle -> }

controller.removeCircle("delivery")
controller.removeAllCircles()
```

## Zones

A `Zone` is a named, styled area with geometry tests for business rules (service areas, delivery
districts, no-go regions). Zones are created through two factory functions that look like
constructors but return `Zone?`; degenerate input (fewer than 3 points, or a non-positive
radius) yields `null` instead of an invalid zone.

```kotlin
// From an outline (3+ coordinates):
operator fun invoke(
    id: String,
    coordinates: List<Coordinate>,
    name: String? = null,
    style: Zone.Style = Zone.Style.STANDARD,
    holes: List<List<Coordinate>> = emptyList(),
): Zone?

// As a circle:
operator fun invoke(
    id: String,
    center: Coordinate,
    radius: Double,                 // meters
    name: String? = null,
    style: Zone.Style = Zone.Style.STANDARD,
): Zone?
```

When `name` is set, it is rendered as a label at the zone's centroid (`zone.center`).

`Zone.Style`:

| Field | Type | Default | Description |
|---|---|---|---|
| `fillColor` | `String` | `"#FE6D00"` | Fill color (hex). |
| `borderColor` | `String` | `"#FE6D00"` | Border and label color (hex). The border is 2 px wide. |
| `opacity` | `Double` | `0.3` | Fill opacity 0..1. |
| `hatched` | `Boolean` | `false` | Fills with 45-degree diagonal stripes instead of a solid color. |
| `dashedBorder` | `Boolean` | `false` | Draws the border dashed instead of solid. |

Presets: `Zone.Style.STANDARD` (all defaults) and `Zone.Style.RESTRICTED` (red `#E53935`
diagonal hatching, opacity 0.55, dashed border), the conventional look for no-go areas.

```kotlin
Zone(id = "park", coordinates = corners, name = "Park zone",
     style = Zone.Style(fillColor = "#2E7D32", borderColor = "#2E7D32", opacity = 0.3))
    ?.let { controller.addZone(it) }

Zone(id = "airport", coordinates = ring, name = "No pickup", style = Zone.Style.RESTRICTED)
    ?.let { controller.addZone(it) }

Zone(id = "delivery", center = store, radius = 1_500.0, name = "Delivery")
    ?.let { controller.addZone(it) }
```

### Geometry tests

Zones answer the questions business rules ask. On the zone itself:

```kotlin
zone.contains(coordinate)        // Boolean; points inside a hole do not count
zone.intersects(path)            // Boolean; path is a List<Coordinate>
zone.intersects(route)           // Boolean; true when any Route leg crosses the zone
```

And on the controller, across all added zones:

```kotlin
val zone: Zone? = controller.zone(containing = pickup)      // first zone containing the point
val crossed: List<Zone> = controller.zones(crossing = route)
val all: List<Zone> = controller.zones
```

`intersects` also catches paths that clip the area between two outside points, not just paths
with a vertex inside.

```kotlin
controller.onZoneTap { zone, coordinate -> }
controller.removeZone("park")
controller.removeAllZones()
```

## GeoJSON overlays

`GeoJsonOverlay` renders any GeoJSON document (a geometry, a `Feature`, or a
`FeatureCollection`) as one styled overlay. One style applies to the whole document, split by
geometry type: polygons get the fill, lines (and polygon outlines) get the line style, points
render as small circles.

`addGeoJson` validates the document and throws
[`YarrowError.Decoding`](error-handling.md) for malformed or non-GeoJSON input. Validation runs
before anything is touched, so a failed re-add leaves the previously rendered overlay intact.
Before the first style has loaded there is nothing to validate against: the overlay is kept and
drawn (or, if invalid, skipped) once the style arrives.

`GeoJsonOverlay(id, geoJson, style = GeoJsonOverlay.Style.STANDARD)` where `geoJson` is the raw
JSON string, or `GeoJsonOverlay(id, data, style)` with UTF-8 bytes (a file, a response body);
`overlay.data` gives the bytes back. `GeoJsonOverlay.Style`:

| Field | Type | Default | Description |
|---|---|---|---|
| `fillColor` | `String` | `"#FE6D00"` | Polygon fill (hex); also the fallback for data-driven fills. |
| `fillOpacity` | `Double` | `0.2` | Polygon fill opacity 0..1. |
| `lineColor` | `String` | `"#FE6D00"` | Color for lines and polygon outlines. |
| `lineWidth` | `Double` | `3.0` | Line width in pixels. |
| `pointColor` | `String` | `"#FE6D00"` | Fill color for point features. |
| `pointRadius` | `Double` | `5.0` | Point circle radius in pixels. |
| `fillColorProperty` | `String?` | `null` | Name of a feature property to key the fill color on. |
| `fillColorMap` | `Map<String, String>` | `emptyMap()` | Property value to hex color, used with `fillColorProperty`. |

```kotlin
try {
    controller.addGeoJson(
        GeoJsonOverlay(
            id = "districts",
            geoJson = jsonString,
            style = GeoJsonOverlay.Style(
                fillColor = "#4A90D9", fillOpacity = 0.15,
                lineColor = "#4A90D9", lineWidth = 2.0,
                pointColor = "#4A90D9", pointRadius = 5.0,
            ),
        )
    )
} catch (e: YarrowError.Decoding) {
    Log.e("Map", "invalid GeoJSON: ${e.message}")
}

controller.onGeoJsonTap { overlay, coordinate -> }
controller.removeGeoJson("districts")
```

### Data-driven styling

Color features by one of their properties, e.g. parking zones by live availability. Set
`fillColorProperty` to the property name and `fillColorMap` to the value-to-color mapping;
unmatched values fall back to `fillColor`:

```kotlin
GeoJsonOverlay.Style(
    fillColorProperty = "availability",
    fillColorMap = mapOf("free" to "#43A047", "busy" to "#FDD835", "full" to "#E53935"),
    fillColor = "#9E9E9E",
)
```

Re-add the overlay with the same id to refresh it when the data changes.

## Heatmaps

A density heatmap over a set of optionally weighted points, using the renderer's standard
blue-to-red density ramp.

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Re-adding the same id replaces the heatmap. |
| `points` | `List<Heatmap.Point>` | required | The samples. |
| `radius` | `Double` | `30.0` | Influence radius of each point, in screen pixels. |
| `intensity` | `Double` | `1.0` | Global multiplier; turn up for sparse data. |
| `opacity` | `Double` | `0.8` | Layer opacity 0..1. |

`Heatmap.Point(coordinate, weight = 1.0)`: `weight` scales the sample's contribution.

```kotlin
controller.addHeatmap(
    Heatmap(
        id = "demand",
        points = samples.map { Heatmap.Point(it.coordinate, weight = it.orders.toDouble()) },
        radius = 40.0,
        intensity = 1.2,
        opacity = 0.8,
    )
)

// Unweighted convenience with the same defaults:
controller.addHeatmap(Heatmap.fromCoordinates("demand", coordinates))

controller.removeHeatmap("demand")
controller.removeAllHeatmaps()
```

## Image (ground) overlays

Pins a bitmap to geographic corners: parking-lot schemes, floor plans, historical maps.

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | required | Re-adding the same id replaces the overlay. |
| `image` | `Bitmap` | required | The image to render. |
| `topLeft` | `Coordinate` | required | Geographic position of the image's top-left corner. |
| `topRight` | `Coordinate` | required | Top-right corner. |
| `bottomRight` | `Coordinate` | required | Bottom-right corner. |
| `bottomLeft` | `Coordinate` | required | Bottom-left corner. |
| `opacity` | `Double` | `1.0` | 0..1. |

`ImageOverlay.fromBounds(id, image, bounds, opacity = 1.0)` places the image axis-aligned over a
`BBox`; use the full four-corner constructor for rotated or skewed imagery.

```kotlin
controller.addImageOverlay(ImageOverlay.fromBounds("lot", schemeBitmap, lotBBox, opacity = 0.75))

// Full four-corner placement:
controller.addImageOverlay(
    ImageOverlay("lot", bitmap, topLeft, topRight, bottomRight, bottomLeft)
)

controller.removeImageOverlay("lot")
controller.removeAllImageOverlays()
```

## Raster tile layers

Renders your own raster tile server over the base map (weather radar, cadastre, satellite).
The URL is a standard slippy-map template with `{z}`, `{x}`, `{y}` placeholders.

```kotlin
fun addRasterTileLayer(id: String, tileUrlTemplate: String, opacity: Double = 1.0, tileSize: Int = 256)
fun removeRasterTileLayer(id: String)
```

Raster tile layers survive style switches like every other annotation, but they are **not**
removed by `clearAll()`; treat them as base imagery and remove them explicitly.

```kotlin
controller.addRasterTileLayer(
    "radar", "https://tiles.example.com/{z}/{x}/{y}.png",
    opacity = 0.6, tileSize = 256,
)
controller.removeRasterTileLayer("radar")
```

## Route markers

A route drawn with `drawRoute` / `addRoute` (see [Routing & Navigation](routing-and-navigation.md))
gets its markers drawn in code at screen density, in the brand orange by default: a hollow ring at
the start (distinct from the solid user-location dot), a drop pin with a checkered finish flag at
the end (its tip on the last point), and, on a multi-stop route, a small numbered disc where the
highlighted leg reaches each stop. Restyle them with `routeMarkerStyle`; setting it redraws the
current route:

```kotlin
controller.routeMarkerStyle = RouteMarkerStyle(color = "#0A84FF")                          // re-tint
controller.routeMarkerStyle = controller.routeMarkerStyle.copy(destinationImage = finishPin)  // tip at bottom center
controller.routeMarkerStyle = controller.routeMarkerStyle.copy(originImage = startPin)         // centered on the first point
controller.routeMarkerStyle = controller.routeMarkerStyle.copy(showsDestination = false)      // you show a place pin already
```

| Field | Type | Default | Description |
|---|---|---|---|
| `color` | `String` | `"#FE6D00"` | Fill color of the default markers (hex). |
| `originImage` | `Bitmap?` | `null` | Custom start artwork, centered on the route's first point. |
| `destinationImage` | `Bitmap?` | `null` | Custom end artwork; its bottom center sits on the route's last point. |
| `showsOrigin` | `Boolean` | `true` | Mark the route's first point. |
| `showsDestination` | `Boolean` | `true` | Mark the route's last point. |
| `showsStops` | `Boolean` | `true` | Number the intermediate stops 1, 2, ... in route order. |

The route markers are not `onMarkerTap` markers; let the user drag them with
`setRouteMarkersDraggable(true)` (see [Dragging markers](#dragging-markers)).

## Measuring distances (ruler)

Collect the points yourself (taps, a crosshair) and let the SDK draw the measured path: a dashed
line over a white casing, a dot at every vertex and, optionally, the distance at each vertex, over
the map's lines, shapes and routes and **under its markers** (so markers you draw on the vertices,
e.g. to drag them, stay on top). Call `setMeasurement` again as points are added or moved: once
drawn, an update only swaps the path's data in place, cheap enough for every frame of a drag,
without the path flickering. It survives style and theme switches like any annotation.

```kotlin
val ruler = mutableListOf<Coordinate>()
controller.onTap { coordinate ->                           // taps on the drawn path reach onTap too
    ruler += coordinate
    controller.setMeasurement(ruler, MeasurementStyle.LABELED)   // STANDARD = no labels
    totalMeters = YarrowMapController.pathLength(ruler)
}
controller.clearMeasurement()
controller.measurementPoints                               // List<Coordinate> on the map now

// Geodesic lengths (WGS-84 ellipsoid, Vincenty), usable from any thread:
YarrowMapController.pathLength(listOf(a, b, c))            // meters, sum of the segments
YarrowMapController.geodesicDistance(a, b)                 // meters
```

`MeasurementStyle`:

| Field | Type | Default | Description |
|---|---|---|---|
| `color` | `String` | `"#FE6D00"` | Line and vertex ring color (hex). |
| `lineWidth` | `Double` | `3.0` | Line width in dp. |
| `dashPattern` | `List<Double>` | `[2.0, 1.5]` | Dashes in multiples of the line width; empty draws a solid line. |
| `casingColor` | `String?` | `"#FFFFFF"` | A solid line under the dashes; `null` draws none. |
| `casingWidth` | `Double` | `1.5` | Added on each side of the line. |
| `vertexRadius` | `Double` | `5.0` | Radius of the vertex dots in dp; 0 hides them. |
| `vertexFillColor` | `String` | `"#FFFFFF"` | Dot fill (hex). |
| `vertexStrokeWidth` | `Double` | `2.5` | Dot ring width. |
| `labels` | `Labels` | `NONE` | `NONE`, `CUMULATIVE` (running total, the `LABELED` preset) or `SEGMENT` (each segment's length). The first point is never labeled. |
| `labelColor`, `labelHaloColor`, `labelFontSize` | | `"#1A1A1A"`, `"#FFFFFF"`, `12.0` | Label text. |
| `language` | `String?` | `null` | Language of the distances ("ru": "1,2 км", "uz" / "en": "1,2 km" / "1.2 km"); `null` uses `YarrowMaps.language`. |

One point draws just its dot; an empty list clears. Invalid coordinates are skipped. `clearAll()`
clears the measurement too.

## Clearing

```kotlin
controller.clearAll()
```

Removes markers, marker groups, polylines, polygons, circles, zones, heatmaps, image overlays,
GeoJSON overlays, drawn routes and the ruler, and stops track playback. Raster tile layers remain.

## Tap handling

Each tap is routed to exactly one handler, most specific first (cluster, then group item, then
marker, and so on down to the bare map). Register only the handlers you need; unhandled
annotation types fall through. The full dispatch order is documented in
[Map & Camera](map-and-camera.md).

Reserved ids used by controller conveniences: `"yarrow-callout"` (callout marker),
`"yarrow-track-puck"` (track playback puck), and `"yarrow-places"` (default `showPlaces` group).
Ids starting with `yarrow-` are the SDK's own (route markers, the ruler); avoid them for yours.

## See also

- [Map & Camera](map-and-camera.md): tap-dispatch order, style switching, camera fitting
- [Search & Geocoding](search-and-geocoding.md): `SearchManager`, `SearchOptions`, `YPlace`
- [Routing & Navigation](routing-and-navigation.md): fetching and drawing routes
- [Location & Tracking](location-and-tracking.md): track recording that feeds `playTrack`
- [Error Handling](error-handling.md): `YarrowError` cases and threading conventions
