# YarrowMapSDK for Android Documentation

A MapLibre-based Android map SDK with a token-initialized, manager-based API in the style of
MapBox / Yandex MapKit. The Android SDK mirrors the iOS YarrowMapSDK one-to-one: same
architecture, same behavior, adapted to Android idioms (`Bitmap` for `UIImage`, `suspend` for
`async`, `YarrowResult` for `Result`).

Version 2.0.0. Requires Android 8.0+ (API 26), compileSdk 35, Kotlin 2.0, Jetpack Compose.
Source: [github.com/inagamjanov/yarrow-map-sdk-android](https://github.com/inagamjanov/yarrow-map-sdk-android).

## Install

The SDK is published on Maven Central. With `mavenCentral()` in your repositories, one line is
enough; no token or extra repository setup is needed:

```kotlin
dependencies {
    implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
}
```

[Getting Started](getting-started.md) covers the GitHub Packages alternative (token required),
permissions, and the rest of setup.

## At a glance

```kotlin
// 1. Configure once (Application.onCreate)
YarrowMaps.configure(accessToken = "yarrow_live_sk_...")

// 2. Show a map (Compose)
YarrowMapView { controller ->
    controller.showUserLocation()
    controller.onTap { coord -> /* ... */ }
}

// 3. Use services anywhere (suspend functions; call from a coroutine)
val page = SearchManager().search("кофе", SearchOptions(near = center))
val route = RoutingManager().route(from = a, to = b)
```

## Guides

Read them in this order the first time; after that each guide stands alone.

| # | Guide | Covers |
|---|---|---|
| 1 | [Getting Started](getting-started.md) | Installation, permissions, token setup, your first map, the sample app |
| 2 | [Configuration](configuration.md) | `YarrowMaps`, tokens, language, hosts, gateway/GIS fallback |
| 3 | [Map & Camera](map-and-camera.md) | `YarrowMapView`, `YarrowMapController`, camera moves, fitting, constraints, gestures, styles & themes, events, snapshots |
| 4 | [Annotations & Overlays](annotations.md) | Markers (labels, animation, dragging, callouts), clustering, polylines, polygons, circles, zones, GeoJSON, heatmaps, ground overlays, custom tiles |
| 5 | [Search & Geocoding](search-and-geocoding.md) | POI search, categories, autosuggest, place details, contacts & opening hours, links, administrative areas, forward/reverse/batch geocoding, bounds & corridor search |
| 6 | [Routing & Navigation](routing-and-navigation.md) | Routes, multi-stop routing, coverage, drawing, route progress & off-route detection, distance matrix, stop-order optimization |
| 6a | [Turn-by-turn Navigation](navigation.md) | `NavigationManager`, states & events, multi-stop trips, rerouting, arrival, voice guidance, host app requirements |
| 6b | [Public Transport](public-transport.md) | Stations, live vehicles, arrival boards |
| 6c | [User Services](user-services.md) | Saved places & folders, reviews & ratings |
| 6d | [Navigation UI](navigation-ui.md) | `YarrowNavigationView`, navigation on the map, camera modes, the drop-in Compose components |
| 6e | [Administrative Areas](admin-areas.md) | Area-name taps, highlighting an area, base-map areas, area names on imagery |
| 7 | [Location & Tracking](location-and-tracking.md) | User-location puck, follow modes, geofencing, track recording & playback |
| 8 | [Offline Maps](offline-maps.md) | Downloading, listing and deleting offline regions |
| 9 | [Map Editor](map-editor.md) | Incident reports and map-edit suggestions |
| 10 | [Error Handling](error-handling.md) | `YarrowError`, `YarrowResult`, threading & coroutine conventions |
| 11 | [Migration Guide](migration-guide.md) | Moving from SDK 1.x (`YarrowInstance`) to 2.0 |

## Quick reference

[FEATURES.md](FEATURES.md) is the one-line feature-to-API catalog: every capability in the SDK
and the exact call for it.

## Package map

| Package | Contents |
|---|---|
| `uz.yarrow.map_sdk.core` | `YarrowMaps` (configuration), `YarrowError` |
| `uz.yarrow.map_sdk.map` | `YarrowMapView`, `YarrowMapController`, `CameraPosition`, `MapPadding`, `GestureOptions`, `StyleMode`, `MapTheme` |
| `uz.yarrow.map_sdk.map.annotations` | `Marker`, `MarkerGroup`, `Polyline`, `Polygon`, `Circle`, `Zone`, `GeoJsonOverlay`, `Heatmap`, `ImageOverlay` |
| `uz.yarrow.map_sdk.model` | `Coordinate`, `BBox`, `YPlace`, `YAddress`, `Route`, `RouteProfile`, `YForecast`, ... |
| `uz.yarrow.map_sdk.service` | `SearchManager`, `GeocodingManager`, `RoutingManager`, `DistanceMatrixManager`, `WeatherManager`, `TransitManager`, `MapEditorManager`, `OfflineMapManager`, `GeofenceTracker`, `RouteTracker`, `TrackRecorder` |
| `uz.yarrow.map_sdk.support` | `YarrowResult`, `JsonValue` |
