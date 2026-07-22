# Migration Guide: 1.x to 2.0

SDK 2.0 is a **clean break**. The 1.x API (`YarrowMap` composable + `YarrowInstance`, drawable-id
markers, `ViewModelState` callbacks, MapLibre types in signatures) was replaced by a
token-initialized, value-type API that mirrors the iOS SDK. There is no compatibility layer.

## The big changes

| | 1.x | 2.0 |
|---|---|---|
| Init | none (hardcoded host) | `YarrowMaps.configure(accessToken = ...)` **required** |
| Map | `YarrowMap(context) { instance -> }` | `YarrowMapView { controller -> }` |
| Controller | `YarrowInstance` | `YarrowMapController` |
| Coordinates | MapLibre `LatLng` | SDK `Coordinate(latitude, longitude)` |
| Marker image | drawable res id (`Int`) | `Bitmap` |
| Results | `(ViewModelState, T?) -> Unit` | `suspend` throwing `YarrowError`, or `YarrowResult<T>` callbacks |
| MapLibre types in API | leaked (`LatLng`, `Feature`, `Style`) | none |
| Package layout | `Model` / `Helper` / `Location` | `core` / `map` / `map.annotations` / `model` / `service` / `support` |

## Step 0: update the dependency

2.0 ships on Maven Central:

```kotlin
dependencies {
    implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
}
```

`mavenCentral()` in your repositories is enough; no token is needed. The Kotlin package stays
`uz.yarrow.map_sdk`, so imports change only where a type was renamed (see the mapping below).

## Step 1: configure

```kotlin
// required once, before any map or service (Application.onCreate):
YarrowMaps.configure(accessToken = "yarrow_live_sk_...")
```

## API mapping

### Map view

```kotlin
// 1.x
YarrowMap(context = context, modifier = Modifier) { instance -> ... }

// 2.0
YarrowMapView(modifier = Modifier) { controller -> ... }
```

### Camera

| 1.x (`YarrowInstance`) | 2.0 (`YarrowMapController`) |
|---|---|
| `zoomIn()` / `zoomOut()` | same |
| `resetNorth()` | same |
| `animateCamera(LatLng, zoom)` | `animateCamera(to = Coordinate(...), zoom = ...)` |
| - | plus `flyTo`, `setCamera`, `setPitch`, `fitBounds/fitCoordinates/fitRoute`, `setCameraPadding`, `setZoomLimits`, `setPanBounds` |

### Markers

```kotlin
// 1.x: drawable resource id
instance.addMarker(CustomMarker(id = "me", image = R.drawable.me,
                                coordinates = LatLng(41.31, 69.28), rotateWithMap = true))

// 2.0: Bitmap + Coordinate
val bmp = BitmapFactory.decodeResource(resources, R.drawable.me)
controller.addMarker(Marker(id = "me", image = bmp,
                            coordinate = Coordinate(41.31, 69.28), rotatesWithMap = true))
```

| 1.x | 2.0 |
|---|---|
| `addMarker(CustomMarker)` / `addMarkers` | `addMarker(Marker)` / `addMarkers` |
| `removeMarker(id)` | `removeMarker(id)` / `removeAllMarkers()` |
| `CustomMarker.size` (scale) | pre-scale the `Bitmap` (`Bitmap.createScaledBitmap`) |
| `CustomMarker.anchor` (string) | `MarkerAnchor` enum |
| - | plus `label`, `popIn`, `draggable`, `animateMarker`, marker groups & clustering |

### Events

| 1.x | 2.0 |
|---|---|
| `addOnTapGesture { latLng -> }` | `onTap { coord -> }` |
| `addOnPointTapGesture { props: PointProperties? -> }` | `onPlaceTap { coord, place: PlacePoint? -> }` |
| `addOnRouteTapGesture { feature -> }` | `onRouteTap { coord, leg: Route.Leg -> }` |
| `addOnBuildingTapGesture { feature -> }` | `onBuildingTap { coord, building -> }` |
| `addOnScaleListener` / `addOnRotateListener` / `addOnCameraMoveListener` | `onCameraChange { change -> }` (user gestures, with center/zoom/heading/pitch) |
| `addOnCameraIdleListener { latLng -> }` | `onMapIdle { camera: CameraPosition -> }` |

`PointProperties` becomes `PlacePoint` (same data, camelCase names: `nodeType`, `reviewsCount`,
`workingHours`, `socials: PlaceSocials`).

### Routes

```kotlin
// 1.x
instance.addRoute(listOf(from, to), "driving") { state, response, selected -> ... }
instance.updateSelectedRoute(selectedFeature)
instance.removeRoute()

// 2.0
controller.addRoute(from = from, to = to, profile = RouteProfile.CAR) { result ->
    result.onSuccess { route ->
        controller.fitRoute(route)
        controller.onRouteTap { _, leg -> controller.drawRoute(route, highlighted = leg) }
    }
}
controller.clearRoutes()
```

Legacy profile strings still map: `RouteProfile.fromString("driving")`.

### Location

| 1.x | 2.0 |
|---|---|
| `getUserLocation(animate) { state, location -> }` | `showUserLocation()` + `controller.userLocation` |
| `trackUser(TrackingMode.FOLLOW)` | `setUserTracking(UserTrackingMode.FOLLOW)` |
| `TrackingMode.FOLLOW_WITH_HEADING` | `UserTrackingMode.FOLLOW_WITH_HEADING` |
| `animateToCurrentLocation()` | `recenterOnUser()` |
| (SDK requested permissions itself) | **host requests permissions**; SDK never prompts |

### Services

```kotlin
// 1.x
instance.fetchWeather { state, forecast -> ... }
instance.fetchGeoCoding(latLng) { state, geoData -> ... }

// 2.0
val forecast = WeatherManager().forecast(at = coord)          // suspend
val address = GeocodingManager().reverse(coord)               // suspend
// or callback:
WeatherManager().forecast(at = coord) { result -> ... }
```

| 1.x | 2.0 |
|---|---|
| `fetchWeather` -> `ForecastResponse` | `WeatherManager().forecast` -> `YForecast` (`main.feelsLike` etc. camelCase) |
| `fetchGeoCoding` -> `GeoData(street_address, area, ...)` | `GeocodingManager().reverse` -> `YAddress(street, city, ..., formatted)` |
| - | plus `SearchManager`, `RoutingManager`, `DistanceMatrixManager`, `MapEditorManager`, `OfflineMapManager`, `GeofenceTracker`, `RouteTracker`, `TrackRecorder` |

### Results & errors

```kotlin
// 1.x
{ state: ViewModelState, data: T? ->
    if (state == ViewModelState.POSITIVE && data != null) { ... }
}

// 2.0 suspend:
try { val data = manager.call() } catch (e: YarrowError) { ... }
// 2.0 callback:
manager.call { result -> result.onSuccess { ... }.onFailure { e -> ... } }
```

## Removed with no direct replacement

- `HelperVM` / view-model plumbing: the SDK no longer exposes ViewModels.
- Automatic runtime-permission requests: now the host's responsibility.

Still present: `logLayers()` survives as `controller.logLayers()` for layer debugging.

## See also

- [Getting Started](getting-started.md) - installation and first map
- [Configuration](configuration.md) - tokens, language, hosts, fallback
- [FEATURES.md](FEATURES.md) - the full feature-to-API map
