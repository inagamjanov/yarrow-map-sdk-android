# Offline Maps

`OfflineMapManager` downloads base-map tiles for a bounding box and zoom range so the map keeps
rendering without connectivity. It wraps MapLibre's offline store — downloaded regions are shared
with the ambient tile cache and used by every `YarrowMapView` automatically; there is nothing to
"enable" at render time.

## Download a region

```kotlin
val offline = OfflineMapManager(context)

offline.download(
    name = "Tashkent center",
    bounds = controller.visibleBounds,       // or any BBox
    minZoom = 11.0,
    maxZoom = 15.0,                          // keep tight — tile count grows exponentially
    styleMode = StyleMode.STANDARD,
    theme = MapTheme.LIGHT,
    onProgress = { fraction -> progressBar.progress = fraction },   // 0…1
) { result ->
    result.onSuccess { region -> show("Saved region #${region.id}") }
        .onFailure { e -> show("Download failed: ${e.message}") }
}
```

The callback fires once — with the stored `OfflineRegionInfo(id, name)` on success, or a
[`YarrowError`](error-handling.md) on failure (including the tile-count limit).

> **Sizing guidance.** Each +1 on `maxZoom` roughly quadruples the tile count. City-center at
> zoom 11–15 is typically a few tens of MB; whole-country downloads should stay below zoom 12.

## List stored regions

```kotlin
offline.regions { result ->
    result.onSuccess { regions ->
        regions.forEach { println("#${it.id}  ${it.name}") }
    }
}
```

## Delete a region

```kotlin
offline.delete(regionId) { result ->
    result.onSuccess { show("Removed") }
}
```

Deleting frees the region's tiles unless another stored region still references them.

## Notes

- Downloads continue while the app is in the foreground; a killed process resumes nothing —
  re-request the region (already-cached tiles are not re-downloaded).
- The style downloaded matches the `styleMode`/`theme` you pass. If users switch styles offline,
  download each style they should have.
- Region metadata stores the human-readable `name` you provide.

## See also

- [Configuration](configuration.md) — which host serves the style
- [Map & Camera](map-and-camera.md)
