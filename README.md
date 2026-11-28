# YarrowMapSDK (Android)

[![Maven Central](https://img.shields.io/maven-central/v/io.github.inagamjanov/yarrow-map-sdk?label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.inagamjanov/yarrow-map-sdk)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![minSdk](https://img.shields.io/badge/minSdk-26-brightgreen)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF)](#)

**[Documentation website](https://inagamjanov.github.io/yarrow-map-sdk-android/)** ·
[GitHub](https://github.com/inagamjanov/yarrow-map-sdk-android) ·
[Guides](docs/README.md) ·
[Publishing](PUBLISHING.md)

A MapLibre-based Android map SDK with a token-initialized, manager-based API in the style of
MapBox / Yandex MapKit. Configure once with your project key, then use a Jetpack Compose map view and
a set of service managers for search, geocoding, multi-stop routing, turn-by-turn navigation, public
transport, distance matrices and weather, plus signed-in user features (saved places, reviews and
ratings, map reports).

- One token: configure once and every request is authenticated. No key threading through call sites.
- No MapLibre (`org.maplibre.*`) types leak out; your app never needs to `import org.maplibre.*`.
- `suspend`/coroutines first, with completion-callback overloads for callback-style code.
- Annotations survive style switches: markers, zones, routes and overlays re-render when the base
  style or theme changes.
- Batched marker groups with built-in clustering for large POI sets.
- Named zones (service areas, no-go regions) with `contains` / route-intersection tests.
- Services fall back to a secondary host when the primary is down.

Requires **Android 8.0+ (API 26)**, Kotlin 2.0, Jetpack Compose.

> Full documentation is in [`docs/`](docs/README.md): [Getting Started](docs/getting-started.md) ·
> [Configuration](docs/configuration.md) · [Map & Camera](docs/map-and-camera.md) ·
> [Annotations & Overlays](docs/annotations.md) · [Search & Geocoding](docs/search-and-geocoding.md) ·
> [Routing & Navigation](docs/routing-and-navigation.md) · [Location & Tracking](docs/location-and-tracking.md) ·
> [Turn-by-turn Navigation](docs/navigation.md) · [Navigation UI](docs/navigation-ui.md) ·
> [Administrative Areas](docs/admin-areas.md) · [Public Transport](docs/public-transport.md) ·
> [User Services](docs/user-services.md) · [Offline Maps](docs/offline-maps.md) · [Map Editor](docs/map-editor.md) ·
> [Error Handling](docs/error-handling.md) · [Migration 1.x → 2.0](docs/migration-guide.md) ·
> [Feature → API map](docs/FEATURES.md)

This is a Kotlin port of the YarrowMapSDK for iOS; the public API mirrors
it one-to-one, adapted to Android idioms (`Bitmap` instead of `UIImage`, `suspend` instead of
`async`, `YarrowResult` instead of `Result`). The 2.1 update brings it back to parity with the iOS
SDK as of October 2026: see [What's new in 2.1](#whats-new-in-21).

## What's new in 2.1

The features below match the iOS SDK one-to-one, ported with its unit tests (JVM tests in
`YarrowMapSDK/src/test`, using the same captured API responses as fixtures).

- **Turn-by-turn navigation** ([guide](docs/navigation.md)): `NavigationManager` with states,
  route progress and maneuvers, off-route detection and rerouting, multi-stop trips and arrival;
  device and simulated location providers; ru / uz / en voice guidance on Android TextToSpeech.
- **Drop-in navigation UI** ([guide](docs/navigation-ui.md)): `YarrowNavigationView`, a Compose
  screen with the maneuver banner and list, speed indicator, trip progress and controls; or
  `controller.startNavigation(navigator)` on your own map for the route progress line, the puck and
  the following / overview camera.
- **Multi-stop routing**: `RoutingManager().route(from, via, to)` with waypoint validation, and
  `YarrowError.OutsideCoverage` when a point lies outside the area the routing service covers.
- **Signed-in user services** ([guide](docs/user-services.md)): saved places and folders
  (`SavedPlacesManager`), reviews and ratings (`FeedbackManager`).
- **Public transport** ([guide](docs/public-transport.md)): stations, live vehicles and arrival
  boards (`TransitManager.stations / vehicles / arrivals`), and on the map with
  `controller.showTransitStations` / `showTransitVehicles`.
- **Administrative areas on the map** ([guide](docs/admin-areas.md)): area-name taps
  (`onAdminAreaLabelTap`), `highlightArea` with its outline, fit and tap handler, areas from the
  base map, and area names on satellite imagery.
- **Places** ([guide](docs/search-and-geocoding.md)): contacts (phones, website, socials),
  `OpeningHours` (open now, next change, weekly schedule), `YarrowLink` deep links,
  `CoordinateParser`, search categories and browsing, "did you mean", administrative areas
  (`SearchManager.adminArea`, `AdminArea`).
- **Map** ([guide](docs/map-and-camera.md)): camera orientation and `onBearingChange`, automatic
  content inset, soft pan bounds, logo placement, building details, route markers with numbered
  stops, marker and route-marker dragging with phases, a measuring ruler (`setMeasurement`), a
  simulated user location, and GeoJSON overlays from raw bytes.

Version 2.1.0 is not on Maven Central yet. Until it is released (see [Publishing](PUBLISHING.md)),
use the SDK from this repository, as the sample app does.

### Behaviour changes for 2.0 apps

The 2.0 API stays source- and binary-compatible. Some behaviour changes to match iOS:

- Routing covers the Guliston / Syrdarya area. A route whose ends land more than 2 km from the
  requested points now throws `YarrowError.OutsideCoverage`; `RoutingManager(maxEndpointGap = null)`
  returns the raw answer. Routes with three or more waypoints are requested stretch by stretch and
  merged (the backend rejects more than two coordinates).
- `searchInBounds` / `searchAlongRoute` send the bounding box in the corner order the backend
  accepts (it used to answer 502), and `SearchManager.boundary` reads the live response shape.
- Map-editor edits send the stored `created_at` (the backend rejected every edit with 422 before).
  Request bodies are sorted JSON, and a user token travels as `Authorization: Bearer` and as the
  `access_token` cookie.
- The dark theme loads the dark GIS style; weather decoding is strict.
- Camera: an edge-to-edge map centres in the area outside the system bars until you call
  `setCameraPadding`, padding applies at once, pan bounds are soft, and `animateCamera` /
  `setCamera` ease instead of flying (`flyTo` is unchanged). Snapshots render at screen density.
- Visuals: the Yarrow logo shows bottom-left (`setLogoPlacement`), the user puck is brand orange,
  route ends are a ring and a finish pin, and the default `showPlaces` pin is 22 dp.
- Marker drag picks up after 0.3 s through the SDK's own touch handling.
- `TransitManager.busArrivals` is deprecated in favour of `arrivals(atStation)` and
  `arrivalsForBus(busId)`.

---

## Contents

1. [Installation](#installation)
2. [Configuration](#configuration)
3. [Showing a map](#showing-a-map)
4. [The map controller](#the-map-controller)
5. [Services](#services)
6. [Models](#models)
7. [Error handling](#error-handling)
8. [Backend & fallback](#backend--fallback)
9. [Build notes](#build-notes)

---

## Installation

The SDK is published to Maven Central as `io.github.inagamjanov:yarrow-map-sdk`. Installing needs
nothing but the dependency; `mavenCentral()` is already in every Android project:

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
}
```

The Maven group id is `io.github.inagamjanov`, but the Kotlin package is unchanged: all imports
stay `uz.yarrow.map_sdk.*`.

### Publishing a new version (maintainers)

> Full walkthrough (first publish, releases, troubleshooting): [PUBLISHING.md](PUBLISHING.md)

1. Bump `version = "..."` in `YarrowMapSDK/build.gradle.kts`.
2. Push to `master`; the [CI workflow](.github/workflows/ci.yml) builds and publishes to GitHub
   Packages automatically using the workflow's built-in `GITHUB_TOKEN` (no secrets to configure).
3. Or publish from your machine (token needs the `write:packages` scope):

```bash
GITHUB_USERNAME=you GITHUB_TOKEN=ghp_... ./gradlew publish
```

> The publish URL must match the repository (`maven.pkg.github.com/inagamjanov/yarrow-map-sdk-android`).
> If the repo lives elsewhere, update the URL in `YarrowMapSDK/build.gradle.kts`.

Add the location permissions your app needs (the SDK never requests them itself):

```xml
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
```

### Sample app

The repo ships a runnable **`:app`** module that exercises every feature: a live search bar, a
categorized demo sheet (markers, shapes and overlays, camera and style, search and places, routing,
location and tracking, data and offline), quick-action buttons for locate/zoom/style, and snackbar
feedback for every action. Add your key to the git-ignored `local.properties`:

```properties
yarrow.accessToken=yarrow_live_sk_...
```

then run:

```bash
./gradlew :app:installDebug     # build + install on a connected device/emulator
```

The base map, reverse-geocoding and weather work even with the placeholder token (they resolve via
the GIS host); POI search and routing need a real gateway key.

---

## Configuration

Call `configure` **once**, early (typically in your `Application.onCreate()`), before rendering a map
or using any manager. This is the equivalent of MapBox's `MapboxOptions.accessToken`.

```kotlin
import uz.yarrow.map_sdk.core.YarrowMaps

class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        YarrowMaps.configure(accessToken = "yarrow_live_sk_...")          // your project key
        // or with options:
        // YarrowMaps.configure(accessToken = "...", language = "ru",
        //                      fallback = YarrowMaps.FallbackPolicy.AUTOMATIC)
    }
}
```

Runtime knobs (settable any time after `configure`):

```kotlin
YarrowMaps.language = "uz"                                   // re-biases future requests (Accept-Language)
YarrowMaps.accessToken = "..."                               // rotate the key at runtime
YarrowMaps.fallbackPolicy = YarrowMaps.FallbackPolicy.AUTOMATIC
val configured: Boolean = YarrowMaps.isConfigured
```

> If a manager or the map is used before `configure`, requests fail with `YarrowError.NotConfigured`.

---

## Showing a map

`YarrowMapView` is a `@Composable`. It renders the map and hands you a `YarrowMapController` once the
map is ready; keep that reference to drive the map imperatively.

```kotlin
import uz.yarrow.map_sdk.map.*
import uz.yarrow.map_sdk.model.Coordinate

@Composable
fun MapScreen() {
    var controller by remember { mutableStateOf<YarrowMapController?>(null) }

    YarrowMapView(
        modifier = Modifier.fillMaxSize(),
        styleMode = StyleMode.STANDARD,                        // STANDARD / SATELLITE / HYBRID
        theme = MapTheme.LIGHT,                                // LIGHT / DARK
        initialCamera = CameraPosition(center = Coordinate(41.31, 69.28), zoom = 13.0),
    ) { c ->
        controller = c
        c.showUserLocation()
        c.onCameraChange { change -> Log.d("map", "centre=${change.center} zoom=${change.zoom}") }
    }
}
```

All parameters have defaults (`STANDARD`, `LIGHT`, Tashkent), so `YarrowMapView { controller -> ... }`
is the minimal form.

---

## The map controller

Everything you add through the controller is kept in a registry and re-rendered automatically when
the base style or theme changes: add your annotations once and switch styles freely. `clearAll()`
wipes every SDK-added annotation in one call. All coordinates use the SDK's `Coordinate`.

### Camera

```kotlin
controller.zoomIn(); controller.zoomOut(); controller.setZoom(15.0)
controller.animateCamera(to = Coordinate(41.31, 69.28), zoom = 16.0)
controller.animateCamera(to = CameraPosition(center = c, zoom = 15.0), durationMs = 600) { /* done */ }
controller.flyTo(CameraPosition(center = c, zoom = 16.0, pitch = 45.0, heading = 90.0))
controller.setCamera(CameraPosition(center = c, zoom = 14.0))
controller.resetNorth()
controller.setPitch(60.0)                                    // 3D tilt; 0 = flat
val current: CameraPosition = controller.camera
val box: BBox = controller.visibleBounds

val pt = controller.screenPoint(for_ = coord)                // world -> screen (PointF, pixels)
val coord2 = controller.coordinate(x = 100f, y = 200f)       // screen -> world
```

`CameraPosition.TASHKENT` is a ready-made default.

### Camera fitting & constraints

```kotlin
controller.fitBounds(bbox, padding = MapPadding.STANDARD)              // 48px all around
controller.fitCoordinates(listOf(c1, c2, c3), padding = MapPadding(all = 60))
controller.fitRoute(route, padding = MapPadding(top = 120, bottom = 360))
controller.setCameraPadding(MapPadding(bottom = 300))                 // shift the visual centre
controller.setZoomLimits(min = 4.0, max = 19.0)
controller.setPanBounds(cityBBox)                                     // null lifts the constraint
```

### Gestures

```kotlin
controller.setGestures(GestureOptions(zoom = true, scroll = true, rotate = true, pitch = true))
controller.setGestures(GestureOptions.ALL)
controller.setGestures(GestureOptions.NONE)                          // static preview map
```

The default enables zoom / scroll / rotate and disables pitch (flat map).

### Markers

A `Marker` takes a ready `Bitmap` and an `id`. Adding a marker whose `id` already exists **moves** it.

```kotlin
val pin = Marker(
    id = "selected",
    image = myPinBitmap,                                     // android.graphics.Bitmap
    coordinate = Coordinate(41.31, 69.28),
    anchor = MarkerAnchor.BOTTOM,                            // CENTER (default), TOP, BOTTOM, ...
    label = MarkerLabel("Chorsu Bazaar"),                    // optional text under the pin
)
controller.addMarker(pin)
controller.addMarkers(listOf(pin1, pin2))
controller.removeMarker("selected")
controller.removeAllMarkers()
controller.onMarkerTap { marker -> /* ... */ }
```

### Marker groups & clustering (POI)

```kotlin
val group = MarkerGroup(
    id = "branches",
    items = branches.map { b ->
        MarkerGroup.Item(
            id = b.code, coordinate = b.coordinate, title = b.name,
            icon = if (b.isOpen) "open" else "closed",       // key into `icons`
            userInfo = mapOf("branchCode" to b.code),        // echoed back on tap
        )
    },
    icon = defaultPinBitmap,
    icons = mapOf("open" to openPin, "closed" to closedPin),
    clustering = MarkerGroup.Clustering.STANDARD,            // or Clustering(radius, maxZoom, color, textColor); null to disable
)
controller.addMarkerGroup(group)
controller.onGroupItemTap { groupId, item -> openDetail(item.userInfo["branchCode"]) }
controller.removeMarkerGroup("branches")
```

To show search results / POIs, `showPlaces` builds a clustered group from `YPlace` values (each
item's `userInfo["placeID"]` carries the place id):

```kotlin
val page = SearchManager().search("кофе", SearchOptions(near = center))
controller.showPlaces(page.results)
controller.onGroupItemTap { _, item -> openDetail(placeId = item.userInfo["placeID"]) }
controller.clearPlaces()
```

### Lines, polygons & circles

```kotlin
controller.addPolyline(Polyline(
    id = "path", coordinates = listOf(c1, c2, c3), color = "#FE6D00", width = 5.0,
    dashPattern = listOf(2.0, 1.0),                          // null = solid
    casing = Polyline.Casing(color = "#FFFFFF", extraWidth = 2.0),
))
controller.addPolygon(Polygon(
    id = "area", coordinates = ring, fillColor = "#FE6D00", strokeColor = "#FE6D00",
    opacity = 0.2, interiorRings = listOf(hole),             // optional holes
))
controller.addCircle(Circle(id = "delivery", center = store, radius = 1_500.0))  // metric radius

controller.onPolylineTap { line -> /* ... */ }
controller.onPolygonTap { polygon -> /* ... */ }
controller.onCircleTap { circle -> /* ... */ }
```

### Zones (named areas)

A `Zone` is a named, colored area with business-rule geometry tests. The factory returns `null` for
fewer than 3 points (or a non-positive radius).

```kotlin
Zone(id = "park", coordinates = corners, name = "Park zone",
     style = Zone.Style(fillColor = "#2E7D32", borderColor = "#2E7D32", opacity = 0.3))
    ?.let { controller.addZone(it) }

Zone(id = "airport", coordinates = airportRing, name = "No pickup area", style = Zone.Style.RESTRICTED)
    ?.let { controller.addZone(it) }

Zone(id = "delivery", center = store, radius = 1_500.0, name = "Delivery")
    ?.let { controller.addZone(it) }

controller.onZoneTap { zone, coord -> toast(zone.name ?: "Zone") }

controller.zone(containing = pickup)?.let { /* inside a zone */ }
val crossed = controller.zones(crossing = route)
zone.contains(coord); zone.intersects(route)
controller.removeZone("park"); controller.removeAllZones()
val all = controller.zones
```

`Zone.Style`: `fillColor`, `borderColor`, `opacity`, `hatched`, `dashedBorder`. Presets `STANDARD`
(solid orange) and `RESTRICTED` (red hatch, dashed border).

### GeoJSON overlays

```kotlin
controller.addGeoJson(GeoJsonOverlay(
    id = "districts", geoJson = geoJsonString,
    style = GeoJsonOverlay.Style(fillColor = "#4A90D9", fillOpacity = 0.15, lineColor = "#4A90D9", lineWidth = 2.0),
))
controller.removeGeoJson("districts")
```

Invalid GeoJSON throws `YarrowError.Decoding`.

### Routes on the map

```kotlin
// (a) fetch + draw in one call:
controller.addRoute(from = userCoord, to = placeCoord, profile = RouteProfile.CAR) { result ->
    result.onSuccess { route -> controller.fitRoute(route, MapPadding(top = 120, bottom = 360)) }
          .onFailure { error -> Log.e("route", error.message ?: "") }
}
// or suspend:
val route = controller.addRoute(from = userCoord, to = placeCoord, profile = RouteProfile.CAR)

// (b) fetch with RoutingManager, then draw:
val r = RoutingManager().route(from = a, to = b, profile = RouteProfile.CAR)
controller.drawRoute(r)                                     // highlighted leg over a white casing + start/end pins
controller.onRouteTap { coord, leg -> controller.drawRoute(r, highlighted = leg) }
controller.clearRoutes()
```

### User location

```kotlin
controller.showUserLocation()                               // shows the puck, recenters once
controller.setUserTracking(UserTrackingMode.FOLLOW)         // NONE / FOLLOW / FOLLOW_WITH_HEADING
controller.stopUserTracking()
controller.recenterOnUser()
val here: Coordinate? = controller.userLocation
```

> Request `ACCESS_FINE_LOCATION` from your app first; `showUserLocation()` is a no-op without it.

### Base style & events & snapshots

```kotlin
controller.setStyleMode(StyleMode.SATELLITE)
controller.setTheme(MapTheme.DARK)
controller.reloadStyle()
controller.setBaseMapPOIsVisible(false)

controller.onTap { coord -> }
controller.onLongPress { coord -> }
controller.onPlaceTap { coord, place -> }                   // place: PlacePoint?
controller.onBuildingTap { coord, building -> }
controller.onMapIdle { camera -> }
controller.onStyleLoaded { }
val visible = controller.isVisible(coord)

controller.snapshot(width = 600, height = 400) { bitmap -> /* Bitmap? of the viewport */ }
```

A tap fires **exactly one** handler, the most specific match: cluster (auto-expands) → group item →
marker → GeoJSON overlay → base-map POI → route leg → polyline → zone → circle → polygon → building →
bare map.

---

## Advanced capabilities

### Marker dynamics (taxi / fleet)

```kotlin
// Smooth vehicle movement, rotating toward the direction of travel:
controller.addMarker(Marker("car", carBitmap, position, rotatesWithMap = true))
controller.animateMarker("car", newPosition, durationMs = 1_000, rotateAlongPath = true)

// Draggable pickup pin: long-press to pick up, drag, release:
controller.addMarker(Marker("pickup", pinBitmap, position, draggable = true))
controller.onMarkerDragEnd { id, coord -> updatePickupPoint(coord) }

// Track recording and playback (fleet history):
val recorder = TrackRecorder()
recorder.record(coordinate)                      // on every location update
controller.playTrack(recorder.coordinates(), durationMs = 10_000)

// Callout bubble:
controller.showCallout(at = coord, text = "Chorsu Bazaar"); controller.hideCallout()
```

### Heatmaps, ground overlays, data-driven styling, custom tiles

```kotlin
controller.addHeatmap(Heatmap.fromCoordinates("demand", points, radius = 40.0))

controller.addImageOverlay(ImageOverlay.fromBounds("lot", schemeBitmap, lotBounds))   // parking scheme

// Color zones by live availability (data-driven GeoJSON styling):
controller.addGeoJson(GeoJsonOverlay("zones", geoJson, GeoJsonOverlay.Style(
    fillColorProperty = "availability",
    fillColorMap = mapOf("free" to "#43A047", "busy" to "#FDD835", "full" to "#E53935"),
)))

controller.addPolyline(Polyline("oneway", coords, directionArrows = true))            // flow arrows
controller.addRasterTileLayer("radar", "https://tiles.example.com/{z}/{x}/{y}.png")   // your own tiles
controller.setBuildingsVisible(false)                                                 // 3D extrusions toggle
```

### Geofencing & route progress (client-side)

```kotlin
val fences = GeofenceTracker(dwellMillis = 30_000)
fences.addCircular("pickup", pickupPoint, radius = 150.0)
fences.onEvent = { e -> if (e.type == GeofenceTracker.EventType.ENTER) driverArrived() }
fences.update(currentLocation)                   // feed any location source

val tracker = RouteTracker(route, offRouteToleranceMeters = 50.0)
val progress = tracker.update(currentLocation)   // distanceRemaining, ETA share, currentStep, isOffRoute
if (progress.isOffRoute) reroute()
```

### Offline maps

```kotlin
val offline = OfflineMapManager(context)
offline.download("Tashkent center", bounds, minZoom = 11.0, maxZoom = 15.0,
    onProgress = { f -> show(f) }) { result -> ... }
offline.regions { result -> ... }
offline.delete(regionId) { result -> ... }
```

### Dispatch helpers

```kotlin
// Waypoint order optimization (open-path TSP over the SDK's own matrix; max 10 stops):
val order = DistanceMatrixManager().optimizeOrder(start = depot, stops = deliveries)

// Corridor + bounds search, batch geocoding:
val onTheWay = SearchManager().searchAlongRoute("аптека", route, corridorKm = 1.0)
val visible = SearchManager().searchInBounds("kafe", controller.visibleBounds)
val places = GeocodingManager().batchForward(addressList)      // List<YPlace?>
val addresses = GeocodingManager().batchReverse(coordinateList)
```

> **Backend-dependent (not included):** live traffic/transit layers, transit & truck routing
> profiles, isochrones, server map-matching, voice turn-by-turn / CarPlay / Android Auto, indoor
> floor plans, street view. These need new backend endpoints or vendor data before the client API
> can be added.

---

## Services

Each manager is a lightweight object; create it where you need it. It reads the global token. The
primary API is `suspend`; common calls also have `callback:` overloads returning
`YarrowResult<T>`.

### SearchManager

```kotlin
val search = SearchManager()
val page = search.search("кофе", SearchOptions(near = userCoord))       // YSearchPage
page.total; page.results; page.aggregations
val next = search.search("кофе", SearchOptions(near = userCoord, page = 2, pageSize = 20))
val suggestions = search.suggest("kof", near = userCoord)               // List<YSuggestion>
val place = search.placeDetail(id = 47625)                              // YPlace
val best = search.forwardGeocode("Amir Temur 1", near = userCoord)      // YPlace?
val ring = search.boundary(id = 47625)                                  // List<Coordinate>
```

### GeocodingManager

```kotlin
val geocoder = GeocodingManager()
val address = geocoder.reverse(coord)                                   // YAddress
address.formatted
val matches = geocoder.forward("Amir Temur 1", near = coord)            // List<YAddress>
```

### RoutingManager / DistanceMatrixManager / WeatherManager / TransitManager

```kotlin
val route = RoutingManager().route(from = a, to = b, profile = RouteProfile.CAR)
val route2 = RoutingManager().route(waypoints = listOf(a, via, b), profile = RouteProfile.FOOT)

val matrix = DistanceMatrixManager().matrix(sources = listOf(a, b), destinations = listOf(x, y, z))
matrix.distances[0][1]                                                  // Double? (a -> y)

val forecast = WeatherManager().forecast(at = coord)                    // YForecast
forecast.current?.main?.temp

val arrivals = TransitManager().busArrivals(busStopId)                  // List<BusArrival>
```

`RouteProfile.fromString("driving")` maps legacy strings onto the enum.

### MapEditorManager

Map incident reports and edit suggestions (`/api/map-editor/`), on behalf of a **signed-in user**.

```kotlin
val editor = MapEditorManager { session.accessToken }                  // or MapEditorManager(token = "...")
editor.reportIncident(IncidentCategory.ROAD_CLOSED, at = coordinate, comment = "Blocked by works")
val mine = editor.mySuggestions()                                      // List<MapSuggestion>
val pending = editor.suggestions(withStatus = "pending")
editor.deleteSuggestion(id = 42)
```

Categories: `CRASH`, `ROAD_CLOSED`, `ROAD_WORKS`, `TRAFFIC_JAM`, `POLICE`, `HAZARD`, `MAP_ERROR`,
`OTHER`.

---

## Models

Public value types (Y-prefixed where they might clash with your app's own types):

| Type | Key fields |
|---|---|
| `Coordinate` | `latitude`, `longitude`, `isValid`, `distance(to)`, `destination(meters, bearing)` |
| `BBox` | `min...max`, `queryString`, `contains`, `center`, `scaled`, `BBox.containing(list)` |
| `YPlace` / `YAddress` / `YSuggestion` / `YSearchPage` / `YAggregations` | search results |
| `Route` / `Route.Leg` / `RouteDirection` / `RouteStep` / `DistanceMatrix` | routing |
| `PlacePoint` / `PlaceSocials` | tapped-POI attributes |
| `YForecast` | weather |
| `Marker` / `MarkerLabel` / `MarkerGroup` | pins & clustering |
| `Polyline` / `Polygon` / `Circle` / `Zone` / `GeoJsonOverlay` | shapes & areas |
| `CameraPosition` / `CameraChange` / `MapPadding` / `GestureOptions` | camera & interaction |
| `StyleMode` / `MapTheme` / `UserTrackingMode` / `RouteProfile` / `MarkerAnchor` | enums |

---

## Error handling

`suspend` calls throw `YarrowError`; callback calls deliver a `YarrowResult<T>`.

```kotlin
try {
    val page = SearchManager().search("кофе")
} catch (e: YarrowError) {
    when (e) {
        is YarrowError.NotConfigured -> {}
        is YarrowError.InvalidURL -> {}
        is YarrowError.Network -> {}
        is YarrowError.Http -> { val status = e.status }
        is YarrowError.Decoding -> {}
        is YarrowError.NoResults -> {}
        is YarrowError.Unsupported -> {}
    }
    Log.e("yarrow", e.message ?: "")
}
```

---

## Backend & fallback

The SDK talks to the **Yarrow API Gateway** (`https://api.yarrow.uz/api/`), metered per token, and
falls back to the legacy **GIS host** (`https://gis.yarrow.uz/`) when a gateway endpoint is
unavailable. `FallbackPolicy` controls this:

- `AUTOMATIC` (default): try the gateway; on a `5xx` or a decode failure, retry the legacy GIS
  variant.
- `GATEWAY_ONLY`: gateway only; surface its errors. The map style also becomes the tokenized
  `GET /api/style/get-style`.
- `GIS_ONLY`: force the legacy host (debugging / gateway offline).

Search, place details, routing and bus arrivals are served by the gateway; style, icons, weather
and reverse-geocoding resolve via the GIS host (`GATEWAY_ONLY` switches geocoding and the style to
the gateway's tokenized endpoints). Forward geocoding is layered on search; the distance matrix is
derived from routing.

---

## Build notes

- The map renders with MapLibre Android (`org.maplibre.gl:android-sdk:11.8.0`). JSON is handled with
  Gson; networking with OkHttp; concurrency with Kotlin coroutines.
- The library targets `minSdk 26`, `compileSdk 35`, and is published to Maven Central and GitHub
  Packages (see [PUBLISHING.md](PUBLISHING.md)).
- The user-location puck uses MapLibre's `LocationComponent` with the default location engine
  (backed by `play-services-location`). The SDK never triggers the system permission prompt itself.

---

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
