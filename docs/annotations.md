# Annotations & Overlays

Everything you add through the controller is kept in a registry and **automatically re-rendered
when the base style or theme changes** — add once, switch styles freely. `clearAll()` wipes every
SDK-added annotation.

## Markers

A `Marker` takes a ready `Bitmap` and an `id`. Adding a marker whose `id` already exists **moves /
updates** it in place — reuse one id for a single "selected" pin.

```kotlin
controller.addMarker(
    Marker(
        id = "selected",
        image = pinBitmap,                       // android.graphics.Bitmap
        coordinate = Coordinate(41.31, 69.28),
        anchor = MarkerAnchor.BOTTOM,            // CENTER (default), TOP, BOTTOM, TOP_LEFT, …
        rotation = 0f,
        rotatesWithMap = false,                  // true: rotates with the map (vehicles)
        allowsOverlap = true,
        label = MarkerLabel("Chorsu Bazaar"),    // optional text under the pin
        popIn = true,                            // springs out of the map point when first added
        draggable = false,
    )
)
controller.addMarkers(listOf(pin1, pin2))
controller.removeMarker("selected")
controller.removeAllMarkers()
controller.onMarkerTap { marker -> }
```

`MarkerLabel(text, textColor = "#1A1A1A", haloColor = "#FFFFFF", fontSize = 12.0)` — the halo keeps
text legible over any base map.

### Animated movement (vehicles)

Glides a marker smoothly; with `rotateAlongPath` the icon rotates to the direction of travel
(pair with `rotatesWithMap = true`). Repeated calls supersede the running animation and continue
from the current position — feed it live driver positions:

```kotlin
controller.addMarker(Marker("car", carBitmap, start, rotatesWithMap = true))
controller.animateMarker("car", to = next, durationMs = 1_000, rotateAlongPath = true) { /* arrived */ }
```

### Draggable markers

Long-press picks the marker up, dragging moves it, releasing drops it (map panning is suspended
during the drag) — the classic pickup-pin adjustment:

```kotlin
controller.addMarker(Marker("pickup", pinBitmap, position, draggable = true))
controller.onMarkerDragStart { id, coord -> }
controller.onMarkerDrag { id, coord -> }        // continuous
controller.onMarkerDragEnd { id, coord -> updatePickup(coord) }
```

### Callout bubble

A single white text bubble anchored at a coordinate (rendered at runtime, no assets):

```kotlin
controller.showCallout(at = coord, text = "Chorsu Bazaar")
controller.hideCallout()
```

## Marker groups & clustering (POI workloads)

For anything beyond a handful of pins use a `MarkerGroup`: one shared render pipeline, per-item
icons and titles, optional clustering (count bubbles that zoom-expand on tap automatically).

```kotlin
controller.addMarkerGroup(
    MarkerGroup(
        id = "branches",
        items = branches.map { b ->
            MarkerGroup.Item(
                id = b.code,
                coordinate = b.coordinate,
                title = b.name,                          // drawn under the icon
                icon = if (b.isOpen) "open" else "closed", // key into `icons`
                userInfo = mapOf("code" to b.code),      // echoed back on tap
            )
        },
        icon = defaultPin,                               // Bitmap fallback
        icons = mapOf("open" to openPin, "closed" to closedPin),
        anchor = MarkerAnchor.BOTTOM,
        titleStyle = MarkerLabel(""),                    // null hides titles
        clustering = MarkerGroup.Clustering.STANDARD,    // or Clustering(radius, maxZoom, color, textColor); null = off
    )
)
controller.onGroupItemTap { groupId, item -> open(item.userInfo["code"]) }
controller.removeMarkerGroup("branches")
controller.removeAllMarkerGroups()
```

**Search results in one line** — items carry the place id in `userInfo["placeID"]`:

```kotlin
val page = SearchManager().search("кофе", SearchOptions(near = center))
controller.showPlaces(page.results)
controller.onGroupItemTap { _, item -> openDetail(item.userInfo["placeID"]!!.toInt()) }
controller.clearPlaces()
```

## Polylines

```kotlin
controller.addPolyline(
    Polyline(
        id = "path",
        coordinates = listOf(a, b, c),
        color = "#FE6D00",                       // hex
        width = 5.0,
        opacity = 1.0,
        dashPattern = listOf(2.0, 1.0),          // multiples of width; null = solid
        casing = Polyline.Casing(color = "#FFFFFF", extraWidth = 2.0),   // outline underneath
        directionArrows = true,                  // white arrows along the line (one-ways, flows)
    )
)
controller.removePolyline("path"); controller.removeAllPolylines()
```

## Polygons & circles

```kotlin
controller.addPolygon(
    Polygon(
        id = "area",
        coordinates = ring,                      // ≥ 3 points
        fillColor = "#FE6D00", strokeColor = "#FE6D00",
        strokeWidth = 2.0, opacity = 0.2,
        interiorRings = listOf(hole),            // optional holes
    )
)

// Metric-radius circle (delivery area, geofence visual) — accurate at every latitude/zoom:
controller.addCircle(Circle(id = "delivery", center = store, radius = 1_500.0))

controller.removePolygon("area"); controller.removeCircle("delivery")
```

## Zones (named business areas)

A `Zone` is a named, colored area with geometry tests for business rules. The factory returns
`null` for degenerate input (fewer than 3 points, or non-positive radius):

```kotlin
Zone(id = "park", coordinates = corners, name = "Park zone",
     style = Zone.Style(fillColor = "#2E7D32", borderColor = "#2E7D32", opacity = 0.3))
    ?.let { controller.addZone(it) }

Zone(id = "airport", coordinates = ring, name = "No pickup", style = Zone.Style.RESTRICTED)
    ?.let { controller.addZone(it) }             // red diagonal hatch, dashed border

Zone(id = "delivery", center = store, radius = 1_500.0, name = "Delivery")
    ?.let { controller.addZone(it) }             // circular zone

// Business rules:
controller.zone(containing = pickup)             // Zone? — first zone containing the point
controller.zones(crossing = route)               // zones the route passes through
zone.contains(coord); zone.intersects(route)

controller.onZoneTap { zone, coord -> }
controller.removeZone("park"); controller.removeAllZones()
val all: List<Zone> = controller.zones
```

`Zone.Style(fillColor, borderColor, opacity, hatched, dashedBorder)`; presets `STANDARD` and
`RESTRICTED`. Zones support holes via the `holes` parameter.

## GeoJSON overlays

Render any GeoJSON document (geometry, `Feature`, or `FeatureCollection`) as one styled overlay.
Invalid GeoJSON throws [`YarrowError.Decoding`](error-handling.md) — bad payloads fail loudly.

```kotlin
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
controller.removeGeoJson("districts")
controller.onGeoJsonTap { overlay, coord -> }
```

### Data-driven styling

Color features by one of their properties — e.g. parking zones by live availability:

```kotlin
GeoJsonOverlay.Style(
    fillColorProperty = "availability",
    fillColorMap = mapOf("free" to "#43A047", "busy" to "#FDD835", "full" to "#E53935"),
    fillColor = "#9E9E9E",                       // fallback for unmatched values
)
```

Re-add the overlay with the same id to refresh it when the data changes.

## Heatmaps

```kotlin
controller.addHeatmap(
    Heatmap(
        id = "demand",
        points = samples.map { Heatmap.Point(it.coordinate, weight = it.orders.toDouble()) },
        radius = 40.0,                           // screen px
        intensity = 1.2,
        opacity = 0.8,
    )
)
// Unweighted convenience:
controller.addHeatmap(Heatmap.fromCoordinates("demand", coordinates))
controller.removeHeatmap("demand"); controller.removeAllHeatmaps()
```

## Ground / image overlays

Pin a bitmap to geographic corners — parking-lot schemes, floor plans, historical maps:

```kotlin
controller.addImageOverlay(ImageOverlay.fromBounds("lot", schemeBitmap, lotBBox, opacity = 0.75))

// Or full four-corner placement (rotated/skewed imagery):
controller.addImageOverlay(ImageOverlay("lot", bitmap, topLeft, topRight, bottomRight, bottomLeft))
controller.removeImageOverlay("lot"); controller.removeAllImageOverlays()
```

## Custom raster tile layers

Render your own tile server over the base map (weather radar, cadastre, …). Survives style
switches; **not** removed by `clearAll` — treat it as base imagery:

```kotlin
controller.addRasterTileLayer("radar", "https://tiles.example.com/{z}/{x}/{y}.png",
                              opacity = 0.6, tileSize = 256)
controller.removeRasterTileLayer("radar")
```

## Clearing

```kotlin
controller.clearAll()   // markers, groups, shapes, zones, GeoJSON, heatmaps, image overlays, routes
```

## See also

- [Map & Camera](map-and-camera.md) — tap-dispatch order, style switching
- [Routing & Navigation](routing-and-navigation.md) — drawing routes
