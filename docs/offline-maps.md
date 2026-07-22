# Offline Maps

`OfflineMapManager` downloads base-map tiles for a bounding box and zoom range so the map keeps
rendering without connectivity. It wraps MapLibre's offline store. Downloaded regions are shared
with the ambient tile cache and used by every `YarrowMapView` automatically; there is nothing to
"enable" at render time.

Requires the SDK dependency (`io.github.inagamjanov:yarrow-map-sdk:2.0.0` from `mavenCentral()`)
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`,
since the downloaded style is resolved through the configured hosts. See
[Getting Started](getting-started.md) and [Configuration](configuration.md).

## API surface

All three operations are asynchronous and callback-based (there are no suspend variants). Each
callback receives a [`YarrowResult`](error-handling.md).

| Function | Result type | Purpose |
|---|---|---|
| `download(name, bounds, minZoom, maxZoom, styleMode, theme, onProgress, callback)` | `OfflineRegionInfo` | Download tiles for a region |
| `regions(callback)` | `List<OfflineRegionInfo>` | List stored regions |
| `delete(regionId, callback)` | `Unit` | Delete a stored region |

`OfflineRegionInfo` is a two-field data class:

```kotlin
data class OfflineRegionInfo(val id: Long, val name: String)
```

Create the manager on the main thread; MapLibre delivers progress and completion callbacks back on
it, so updating UI from them directly is safe.

## Download a region

```kotlin
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.StyleMode
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.service.OfflineMapManager

val offline = OfflineMapManager(context)

// Any BBox works; controller.visibleBounds gives you the on-screen region.
val bounds = BBox(
    minLatitude = 41.26, minLongitude = 69.20,
    maxLatitude = 41.36, maxLongitude = 69.33,
)

offline.download(
    name = "Tashkent center",
    bounds = bounds,
    minZoom = 11.0,
    maxZoom = 15.0,                          // keep tight, tile count grows exponentially
    styleMode = StyleMode.STANDARD,
    theme = MapTheme.LIGHT,
    onProgress = { fraction ->               // 0..1, called repeatedly
        progressBar.progress = (fraction * 100).toInt()
    },
) { result ->
    result
        .onSuccess { region -> println("Saved region #${region.id}: ${region.name}") }
        .onFailure { error -> println("Download failed: ${error.message}") }
}
```

The download starts immediately. `onProgress` fires as tiles arrive; `callback` fires exactly once,
with the stored `OfflineRegionInfo` on success or a [`YarrowError`](error-handling.md) on failure.

### Parameters

| Parameter | Type | Default | Notes |
|---|---|---|---|
| `name` | `String` | required | Stored as the region's metadata; returned by `regions()` |
| `bounds` | `BBox` | required | Area to cover (`controller.visibleBounds` works) |
| `minZoom` | `Double` | `10.0` | Lowest zoom level to store |
| `maxZoom` | `Double` | `15.0` | Highest zoom level to store |
| `styleMode` | `StyleMode` | `StyleMode.STANDARD` | `STANDARD`, `SATELLITE`, or `HYBRID` |
| `theme` | `MapTheme` | `MapTheme.LIGHT` | `LIGHT` or `DARK` |
| `onProgress` | `((Double) -> Unit)?` | `null` | Fraction complete, `0.0..1.0` |
| `callback` | `(YarrowResult<OfflineRegionInfo>) -> Unit` | required | Fires once |

### Sizing and the tile-count limit

Each +1 on `maxZoom` roughly quadruples the tile count. A city center at zoom 11-15 is typically a
few tens of MB; whole-country downloads should stay below zoom 12.

MapLibre enforces a ceiling on the total number of offline tiles. When a download would exceed it,
the callback fires with `YarrowError.Unsupported("Offline tile limit exceeded (N tiles)")` where
`N` is the limit. Recover by lowering `maxZoom`, shrinking the bounds, or deleting regions you no
longer need.

### Download errors

| Failure | Callback receives |
|---|---|
| Region could not be created | `YarrowError.Network` with MapLibre's error text |
| Tile fetch failed mid-download | `YarrowError.Network("reason: message")` |
| Tile-count limit exceeded | `YarrowError.Unsupported("Offline tile limit exceeded (N tiles)")` |

## List stored regions

```kotlin
offline.regions { result ->
    result
        .onSuccess { regions ->
            regions.forEach { println("#${it.id}  ${it.name}") }
        }
        .onFailure { error -> println("Listing failed: ${error.message}") }
}
```

`name` is decoded from the region's stored metadata; a region whose metadata cannot be decoded
lists with an empty name.

## Delete a region

```kotlin
offline.delete(regionId) { result ->
    result
        .onSuccess { println("Removed") }
        .onFailure { error -> println("Delete failed: ${error.message}") }
}
```

Deleting frees the region's tiles unless another stored region still references them. An unknown
`regionId` fails with `YarrowError.NoResults`.

## Behavior notes

- Downloads continue while the app is in the foreground; a killed process resumes nothing.
  Re-request the region after a restart (already-cached tiles are not re-downloaded).
- A region stores exactly one style: the `styleMode`/`theme` pair you pass. If users switch styles
  offline, download each combination they should have.
- Regions and the ambient cache share one tile store, so a tile downloaded for a region also
  serves normal online browsing.

## See also

- [Getting Started](getting-started.md) - installing the SDK, token setup
- [Configuration](configuration.md) - which host serves the style
- [Map & Camera](map-and-camera.md) - `controller.visibleBounds`, `StyleMode`, `MapTheme`
- [Error Handling](error-handling.md) - `YarrowResult` and `YarrowError`
