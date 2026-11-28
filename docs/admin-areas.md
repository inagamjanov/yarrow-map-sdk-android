# Administrative Areas

The base map writes the names of mahallas, districts (cities of district rank such as "Guliston
shahar" are districts), regions and the country. As in the Yarrow web app, tapping a name can show
that area's border: the SDK reports the tap, fetches the boundary (or reads it from the base map's
own tiles) and draws the highlight, a light brand-orange fill, an orange outline and the area's name
in a dark pill with an orange border at its centre.

Prerequisites: the `io.github.inagamjanov:yarrow-map-sdk:2.0.0` dependency from `mavenCentral()`
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`.
See [Getting Started](getting-started.md). The map functions below are extension functions on
`YarrowMapController` in `uz.yarrow.map_sdk.map`; `AdminArea` and `AdminAreaLabel` live in
`uz.yarrow.map_sdk.model`, `SearchManager` in `uz.yarrow.map_sdk.service`.

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.AreaHighlightStyle
import uz.yarrow.map_sdk.map.MapPadding
import uz.yarrow.map_sdk.map.areImageryAreaNamesVisible
import uz.yarrow.map_sdk.map.baseMapArea
import uz.yarrow.map_sdk.map.clearAreaHighlight
import uz.yarrow.map_sdk.map.fitArea
import uz.yarrow.map_sdk.map.highlightArea
import uz.yarrow.map_sdk.map.highlightedArea
import uz.yarrow.map_sdk.map.onAdminAreaLabelTap
import uz.yarrow.map_sdk.map.onAreaHighlightTap
import uz.yarrow.map_sdk.map.setImageryAreaNamesVisible
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.AdminAreaLabel
import uz.yarrow.map_sdk.service.SearchManager
```

## Quick start

```kotlin
val padding = MapPadding(top = 420, leading = 180, bottom = 840, trailing = 228)   // pixels

controller.onAdminAreaLabelTap { label, coordinate ->      // AdminAreaLabel, the tapped Coordinate
    // label.id, label.name (in YarrowMaps.language), label.level (MAHALLA / DISTRICT / REGION / COUNTRY),
    // label.coordinate (where the name is drawn), label.parentID (a mahalla's district id, ...)
    if (label.level != AdminArea.Level.MAHALLA && label.level != AdminArea.Level.DISTRICT) {
        // Regions and the country: the backend has no border, so draw it from the base map's tiles.
        val area = controller.baseMapArea(label) ?: return@onAdminAreaLabelTap   // boundarySource BASE_MAP
        controller.highlightArea(area, displayName = label.name)
        controller.fitArea(area, padding = padding)                // widens until the whole region is in
        return@onAdminAreaLabelTap
    }
    scope.launch {                                                 // a CoroutineScope you own
        try {
            val area = SearchManager().adminArea(id = label.id)    // boundarySource GEOMETRY
            controller.highlightArea(area, displayName = label.name)   // fill + outline + name pill
            controller.fitArea(area, padding = padding)
        } catch (e: YarrowError) {
            // No border on the backend (or no network): the tiles have it too.
            controller.baseMapArea(label)?.let { area ->
                controller.highlightArea(area, displayName = label.name)
                controller.fitArea(area, padding = padding)
            }
        }
    }
}
controller.onAreaHighlightTap { area ->                      // a tap on the name pill
    controller.clearAreaHighlight()
}

controller.highlightedArea                                 // AdminArea?: what is drawn now
controller.highlightArea(
    area,
    style = AreaHighlightStyle(fillColor = "#2E7D32", fillOpacity = 0.15, lineColor = "#2E7D32", lineWidth = 2.0),
)
controller.clearAreaHighlight()                            // fades out (~0.2 s)
controller.clearAreaHighlight(animated = false)            // gone in this frame

controller.baseMapArea(id = 11, level = AdminArea.Level.REGION)   // AdminArea?: by id, name from the tiles
controller.setImageryAreaNamesVisible(false)               // bare satellite / hybrid (names are on by default)
```

## API surface

| Function | Returns | Does |
|---|---|---|
| `onAdminAreaLabelTap(action: (AdminAreaLabel, Coordinate) -> Unit)` | | Reports taps on the base map's area names |
| `highlightArea(area, displayName = null, style = AreaHighlightStyle.STANDARD)` | | Draws one area (replaces the previous one) |
| `clearAreaHighlight(animated = true)` | | Removes it, fading out by default |
| `highlightedArea` | `AdminArea?` | The area drawn now |
| `onAreaHighlightTap(action: (AdminArea) -> Unit)` | | Reports taps on the name pill |
| `fitArea(area, padding = MapPadding.STANDARD, animated = true, completion = null)` | | Frames the area |
| `baseMapArea(label)` | `AdminArea?` | The tapped label's area, read from the base map's tiles |
| `baseMapArea(id, level, name = null, centroid = null)` | `AdminArea?` | Any area of the base map, by id and level |
| `setImageryAreaNamesVisible(visible)` | | Area names on satellite and hybrid (on by default) |
| `areImageryAreaNamesVisible` | `Boolean` | Whether they are on |

Fetching a boundary is `SearchManager.adminArea(id)` (and `boundary(id)` for the outline alone);
see [Search & Geocoding](search-and-geocoding.md#administrative-areas).

## Label taps

`onAdminAreaLabelTap` fires for the style's label layers, `mahallah_label_tile_layer`,
`districts_label_tile_layer`, `regions_label_tile_layer` and `countries_label_tile_layer`, hit-tested
layer by layer, so `level` says which one was tapped (most specific first when names overlap). The
handler also gets the tapped coordinate, not the label's anchor.

- **Reach.** A name is hit through its collision box, which the style's `text-padding` already
  widens (20 dp for the mahalla and district names in the Yarrow style). A tap up to 12 dp beyond
  that still takes the nearest name, but only when nothing else (a POI, a pin, a shape, an overlay, a
  building) is under the finger, so a building next to a name keeps opening the building.
- **Rank.** The step comes right after markers: the area pill, clusters, marker-group items and
  markers take a tap first (see [Tap dispatch](#tap-dispatch)). Without a handler, a label tap
  carries on down the chain (building, bare map).
- **Never a POI.** A label's tile attributes (a numeric `id` and a `name`) would pass for a place.
  They never reach `onPlaceTap`, handler or not, and neither does any point feature shaped like a
  label (no `node_type`, and a `district_id`, `region_id`, `country_id` or `soato_code`).
- **Names.** `label.name` is the tile's `name_ru` / `name_uz` / `name_en` for `YarrowMaps.language`,
  falling back to `name`. Mahalla names are Uzbek in every language; district, region and country
  names are translated. `AdminArea.name` is the backend's (Uzbek), so pass the label's name as
  `displayName` to show the UI language in the pill.
- **Ids.** A label's `id` is the boundary id. `search/boundary/{id}` takes the id alone, so mahalla
  and district boundaries share one id space (206 is Guliston shahar, 598 Bog'ishamol mahallasi).
  Region and country label ids are not boundary ids today: they answer `404`, which `adminArea(id)`
  throws as `YarrowError.NoResults`; read those areas from the base map instead. A region's id may
  repeat a mahalla's or district's, so key areas by id **and** level.

## Highlighting an area

`highlightArea(area, displayName, style)` draws one area at a time, replacing the last one, without
moving the camera (`fitArea` frames it).

- **Layering.** The fill and outline sit **under** the base map's labels and every SDK layer, and
  are never hit-tested: street names, POIs, routes and pins stay readable above the area, and a tap
  inside it still reaches the POI, building or label under the finger.
- **The pill.** The name is drawn in a pill at the area's centroid (else the centre of its bounds),
  **above** the markers, and kept above markers and groups added or updated later (moving transit
  vehicles included). It takes the tap before them, hides the base labels it covers (the area's own
  name among them) and is the only interactive part: `onAreaHighlightTap` reports it; without a
  handler the pill is decoration and its taps fall through. `displayName = null` uses `area.name`;
  an empty name draws no pill. Long names are cut with "…".
- **Animation.** The first draw fades the area in (0.35 s) and springs the pill out of its centre;
  `clearAreaHighlight()` fades it out (0.2 s), `clearAreaHighlight(animated = false)` removes it in
  one frame. Highlighting the same area again with the same name and style does nothing.
- **Lifetime.** It is restored after style and theme switches, and removed by `clearAll()`.

`AreaHighlightStyle`:

| Field | Type | Default | Description |
|---|---|---|---|
| `fillColor` | `String` | `"#FE6D00"` | Fill colour (hex) |
| `fillOpacity` | `Double` | `0.12` | Fill opacity, 0..1: keep it light, the map shows through |
| `lineColor` | `String` | `"#FE6D00"` | Outline colour (hex); also the pill's border |
| `lineWidth` | `Double` | `2.5` | Outline width, in dp |

`AreaHighlightStyle.STANDARD` is the web app's look. The pill itself is near-black with white bold
text in every theme.

## Framing: `fitArea`

`fitArea(area, padding, animated, completion)` moves the camera to fit the area's bounds, inset by
`padding` (pixels, like every `MapPadding`; keep floating controls and sheets out of it). An area
with no geometry does nothing and never calls `completion`.

- **An area with geometry** (`boundarySource == GEOMETRY`) is framed like `fitBounds(area.bounds)`:
  800 ms, `completion` when the move ends.
- **A base-map area** (`boundarySource == BASE_MAP`) is framed as far as its tiles have loaded,
  waiting for them first when none has (a region nothing of which has loaded yet is looked for at its
  name, at its level's zoom). Each time the map settles, the area is read again and the frame widens
  until all of it is in view: a region tapped close in is bigger than the screen, and its far tiles
  load only as the camera pulls out. A frame the area is cut off at is overshot three times, the last
  one is exact; usually one or two extra moves.
- **Stopping.** The widening stops when anything else moves the camera (a gesture, your own camera
  call), when the highlight changes (if the area was highlighted when `fitArea` was called), or when
  another `fitArea` starts. `completion` runs once, when the frame is final; a fit that is stopped
  never calls it.
- The highlighted copy (`highlightedArea`) gains the pieces `fitArea` finds, and its name pill moves
  to the centre of what has loaded when the area has no centroid.

## Areas from the base map: `baseMapArea`

Every Yarrow style carries each level's boundaries as vector tiles (`mahallah_tile`,
`district_tile`, `region_tile`, `country_tile`: polygons with the labels' `id`).

```kotlin
val region: AdminArea? = controller.baseMapArea(label)       // the tapped label's area
val sirdaryo = controller.baseMapArea(id = 11, level = AdminArea.Level.REGION)
val named = controller.baseMapArea(id = 11, level = AdminArea.Level.REGION, name = "Sirdaryo", centroid = anchor)
```

- No request is made. The result is `null` only when the current style has no boundary tiles for
  that level (`AdminArea.Level.OTHER` never has).
- The area has `boundarySource == BASE_MAP`, the label's name and anchor (the pill goes there).
  `baseMapArea(id, level)` takes the name from the tiles in `YarrowMaps.language`; it is empty while
  none of the area has loaded, and the pill then appears once `fitArea` has found the area.
- `highlightArea` draws such an area from the tile source itself, filtered to its id: whole and
  seamless at every zoom, however much was loaded when it was read.
- Its `polygons` are only the tile pieces loaded at the time (cut at tile edges; possibly none on
  imagery, where nothing used the tiles before the highlight), good for `bounds` and `contains`.
- Build an area yourself, `AdminArea(id = 11, name = "Sirdaryo", level = AdminArea.Level.REGION,
  polygons = emptyList(), boundarySource = AdminArea.BoundarySource.BASE_MAP)`, to draw any area of
  the base map by id and level.

## Area names on satellite and hybrid

The satellite and hybrid styles carry the name sources but draw no names, so the SDK adds them on
every style load: the standard style's four label layers (the same zooms, sizes, spacing and
padding), white on a dark halo to read over the photo, under everything the SDK draws (ids
`yarrow-imagery-area-name-<level>`). They are hit-tested like the standard style's, so a name taps
the same on every style. A style with names of its own (the standard one) is never touched.

```kotlin
controller.setImageryAreaNamesVisible(false)   // bare imagery, kept across style switches
controller.areImageryAreaNamesVisible          // false
```

## Tap dispatch

With the area features, a tap is routed in this order (first match wins):

1. The highlighted area's name pill -> `onAreaHighlightTap`
2. Cluster (zooms to expand), marker-group item -> `onGroupItemTap`, marker -> `onMarkerTap`
3. Area name -> `onAdminAreaLabelTap` (just off a name too, when nothing else is under the finger)
4. GeoJSON overlay, base-map POI (never an area name), route, polyline, zone, circle, polygon,
   building, bare map, as in [Map & Camera](map-and-camera.md#tap-dispatch-priority)

## See also

- [Search & Geocoding](search-and-geocoding.md#administrative-areas): `SearchManager.adminArea`,
  `AdminArea` and `AdminAreaLabel` fields
- [Map & Camera](map-and-camera.md): camera fitting, `MapPadding`, style switching, tap dispatch
- [Annotations & Overlays](annotations.md): markers and groups the pill stays above
