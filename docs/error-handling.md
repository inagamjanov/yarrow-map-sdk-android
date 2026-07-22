# Error Handling & Conventions

## `YarrowError`

Every service failure is a `YarrowError` (`uz.yarrow.map_sdk.core`), a sealed class, so `when`
is exhaustive:

```kotlin
try {
    val page = SearchManager().search("кофе")
} catch (e: YarrowError) {
    when (e) {
        is YarrowError.NotConfigured -> {}   // configure() was never called
        is YarrowError.InvalidURL    -> {}   // bad host/path
        is YarrowError.Network       -> {}   // no connection, timeout - e.detail
        is YarrowError.Http          -> {}   // non-2xx - e.status, e.serverMessage
        is YarrowError.Decoding      -> {}   // 2xx body didn't match the model - e.detail
        is YarrowError.NoResults     -> {}   // succeeded but empty
        is YarrowError.Unsupported   -> {}   // capability has no backing endpoint / out of bounds
    }
    show(e.message)                          // always presentable
}
```

`YarrowError` extends `Exception`, and `message` is always human-presentable.

## `YarrowResult` (callback API)

Callback overloads deliver `YarrowResult<T>` (`uz.yarrow.map_sdk.support`) on the **main thread**:

```kotlin
RoutingManager().route(from = a, to = b) { result ->
    result
        .onSuccess { route -> controller.drawRoute(route) }
        .onFailure { e -> show(e.message) }
}
```

`YarrowResult` is a sealed class: `Success(value)` / `Failure(error: YarrowError)`. `onSuccess` and
`onFailure` chain and return the result.

## Suspend vs. callback

Every manager's primary API is `suspend`. Call it from a coroutine; I/O runs on background
dispatchers internally, so calling from the main thread is fine:

```kotlin
viewModelScope.launch {
    val address = GeocodingManager().reverse(coord)   // throws YarrowError
}
```

Common calls also have callback overloads for non-coroutine call sites (`search`, `placeDetail`,
`reverse`, `route`, `forecast`, `reportIncident`, `mySuggestions`, plus the controller's `addRoute`
and `snapshot`). Batch helpers (`batchForward`, `batchReverse`) and the matrix return partial
results with `null` holes instead of failing outright.

## Nullable-returning APIs

A few APIs return `null` rather than throwing, where absence is a normal outcome:

| API | `null` means |
|---|---|
| `SearchManager.forwardGeocode` | no match |
| `controller.userLocation` | no location fix yet |
| `Zone(id, coordinates = ...)` / `Zone(id, center, radius)` | degenerate geometry (< 3 points / radius ≤ 0) |
| `controller.zone(containing = ...)` | no zone contains the point |
| Matrix / batch cells | that pair/item failed |

## Threading rules

| What | Where |
|---|---|
| `YarrowMapController` methods | **Main thread** (Compose callbacks and SDK events already are) |
| Manager `suspend` functions | Any dispatcher; internal I/O is off-main |
| Callback overloads & SDK events | Delivered on the **main thread** |

## Fallback interplay

Under `FallbackPolicy.AUTOMATIC`, a gateway `5xx` or decode failure transparently retries the legacy
GIS variant before an error surfaces, so a thrown `Http`/`Decoding` error means *both* hosts
failed. See [Configuration](configuration.md#fallback-policy).
