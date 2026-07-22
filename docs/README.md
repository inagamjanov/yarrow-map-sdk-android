# YarrowMapSDK for Android — Documentation

A MapLibre-based Android map SDK with a token-initialized, manager-based API in the style of
MapBox / Yandex MapKit. Version **2.0.0** · `minSdk 26` · Kotlin 2.0 · Jetpack Compose.

The Android SDK mirrors the iOS YarrowMapSDK one-to-one — same architecture, same behavior,
adapted to Android idioms (`Bitmap` for `UIImage`, `suspend` for `async`, `YarrowResult` for
`Result`).

## Guides

| Page | Covers |
|---|---|
| [Getting Started](getting-started.md) | Installation, permissions, token setup, your first map, the sample app |
| [Configuration](configuration.md) | `YarrowMaps`, tokens, language, hosts, gateway↔GIS fallback |
| [Map & Camera](map-and-camera.md) | `YarrowMapView`, `YarrowMapController`, camera moves, fitting, constraints, gestures, styles & themes, events, snapshots |
| [Annotations & Overlays](annotations.md) | Markers (labels, animation, dragging, callouts), clustering, polylines, polygons, circles, zones, GeoJSON, heatmaps, ground overlays, custom tiles |
| [Search & Geocoding](search-and-geocoding.md) | POI search, autosuggest, place details, forward/reverse/batch geocoding, bounds & corridor search |
| [Routing & Navigation](routing-and-navigation.md) | Routes, drawing, route progress & off-route detection, distance matrix, stop-order optimization |
| [Location & Tracking](location-and-tracking.md) | User-location puck, follow modes, geofencing, track recording & playback |
| [Offline Maps](offline-maps.md) | Downloading, listing and deleting offline regions |
| [Map Editor](map-editor.md) | Incident reports and map-edit suggestions |
| [Error Handling](error-handling.md) | `YarrowError`, `YarrowResult`, threading & coroutine conventions |
| [Migration Guide](migration-guide.md) | Moving from SDK 1.x (`YarrowInstance`) to 2.0 |

## Quick reference

The one-line **feature → API** catalog lives in [FEATURES.md](../FEATURES.md).

## At a glance

```kotlin
// 1. Configure once (Application.onCreate)
YarrowMaps.configure(accessToken = "yarrow_live_sk_…")

// 2. Show a map (Compose)
YarrowMapView { controller ->
    controller.showUserLocation()
    controller.onTap { coord -> /* … */ }
}

// 3. Use services anywhere
val page = SearchManager().search("кофе", SearchOptions(near = center))
val route = RoutingManager().route(from = a, to = b)
```

## Package map

| Package | Contents |
|---|---|
| `uz.yarrow.map_sdk.core` | `YarrowMaps` (configuration), `YarrowError` |
| `uz.yarrow.map_sdk.map` | `YarrowMapView`, `YarrowMapController`, camera types, `StyleMode`, `MapTheme` |
| `uz.yarrow.map_sdk.map.annotations` | `Marker`, `MarkerGroup`, `Polyline`, `Polygon`, `Circle`, `Zone`, `GeoJsonOverlay`, `Heatmap`, `ImageOverlay` |
| `uz.yarrow.map_sdk.model` | `Coordinate`, `BBox`, `YPlace`, `YAddress`, `Route`, `YForecast`, … |
| `uz.yarrow.map_sdk.service` | `SearchManager`, `GeocodingManager`, `RoutingManager`, `DistanceMatrixManager`, `WeatherManager`, `MapEditorManager`, `OfflineMapManager`, `GeofenceTracker`, `RouteTracker`, `TrackRecorder` |
| `uz.yarrow.map_sdk.support` | `YarrowResult`, `JsonValue` |
