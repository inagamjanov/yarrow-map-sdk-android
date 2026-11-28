# Error Handling

Every service failure in the SDK surfaces as a `YarrowError` (`uz.yarrow.map_sdk.core`). The
suspend API throws it; the callback API delivers it inside a `YarrowResult.Failure`
(`uz.yarrow.map_sdk.support`). `YarrowError` is a sealed class that extends `Exception`, so a
`when` over it is exhaustive, and `message` is always human-presentable: you can show it in UI
directly.

## Suspend API: try/catch

Every manager's primary API is `suspend` (`OfflineMapManager`, which is callback-only, is the one
exception). Call it from a coroutine and catch `YarrowError`.
Network I/O runs on `Dispatchers.IO` internally, so launching from the main thread is fine:

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.service.RoutingManager

viewModelScope.launch {
    try {
        val route = RoutingManager().route(from = pickup, to = dropoff)
        controller.drawRoute(route)
    } catch (e: YarrowError) {
        when (e) {
            is YarrowError.NotConfigured -> {}  // configure() was never called; fix at startup
            is YarrowError.InvalidURL    -> {}  // bad hosts override; fix the configuration
            is YarrowError.Network       -> {}  // offline / timeout; offer a retry (e.detail)
            is YarrowError.Http          -> {}  // server rejected it; e.status, e.serverMessage
            is YarrowError.Decoding      -> {}  // 2xx body did not match the model; e.detail
            is YarrowError.NoResults     -> {}  // succeeded but empty; show an empty state
            is YarrowError.Unsupported   -> {}  // input the SDK refuses; e.detail
            is YarrowError.LocationUnavailable -> {}  // no usable device location; e.detail
            is YarrowError.OutsideCoverage     -> {}  // a point lies outside the routing area; e.detail
        }
        show(e.message)                         // always presentable
    }
}
```

## Callback API: `YarrowResult`

Callback overloads exist for call sites without coroutines. They deliver a `YarrowResult<T>` on
the main thread:

```kotlin
import uz.yarrow.map_sdk.service.RoutingManager

RoutingManager().route(from = pickup, to = dropoff) { result ->
    result
        .onSuccess { route -> controller.drawRoute(route) }
        .onFailure { error -> show(error.message) }
}
```

`YarrowResult<T>` is a sealed class with two cases and two chaining helpers:

| Member | Description |
|---|---|
| `Success(value: T)` | The call succeeded; `value` is what the suspend form would return. |
| `Failure(error: YarrowError)` | The call failed; `error` is what the suspend form would throw. |
| `onSuccess { value -> ... }` | Runs the block when this is `Success`. Returns the result, so calls chain. |
| `onFailure { error -> ... }` | Runs the block when this is `Failure`. Returns the result, so calls chain. |

A plain `when` works too and is exhaustive:

```kotlin
when (result) {
    is YarrowResult.Success -> render(result.value)
    is YarrowResult.Failure -> show(result.error.message)
}
```

The callback bridge maps any non-`YarrowError` exception escaping the underlying suspend call to
`YarrowError.Network(message)`, so a callback only ever sees `YarrowError` values.

### Which calls have callback overloads

| Class | Callback overloads |
|---|---|
| `SearchManager` | `search`, `placeDetail` |
| `GeocodingManager` | `reverse` |
| `RoutingManager` | `route(from, to, profile)` |
| `WeatherManager` | `forecast` |
| `TransitManager` | `busArrivals` |
| `MapEditorManager` | `reportIncident`, `mySuggestions` |
| `YarrowMapController` | `addRoute` |
| `OfflineMapManager` | `download`, `regions`, `delete` (callback-only; no suspend form) |

`controller.snapshot(width, height) { bitmap -> ... }` is the one callback that does not use
`YarrowResult`: it delivers a `Bitmap?`, with `null` on a zero-sized view or a render failure.

## `YarrowError` reference

| Case | Payload | Raised when |
|---|---|---|
| `NotConfigured` | none | Any service call before `YarrowMaps.configure(accessToken = ...)`. |
| `InvalidURL` | none | The request URL cannot be built, in practice a malformed custom `hosts` value. |
| `Network` | `detail: String` | Transport failure: no connectivity, DNS failure, or a timeout (the client uses 30 s connect/read/write timeouts). Also wraps unexpected exceptions in the callback bridge and MapLibre errors in `OfflineMapManager`. |
| `Http` | `status: Int`, `serverMessage: String?` | Non-2xx response, or a 2xx envelope that reported `success: false` (then `status` is 200). `serverMessage` is extracted from the body's `detail` or `message` field when present; `message` falls back to `"HTTP error <status>."`. |
| `Decoding` | `detail: String` | A 2xx body that does not match the expected model. Also thrown by `controller.addGeoJson` for an invalid GeoJSON document. |
| `NoResults` | none | The call succeeded but there is nothing to return: `RoutingManager.route` with zero legs, `SearchManager.boundary` with no ring, `MapEditorManager.suggestion(id)` or `suggestionCount()` with an empty response, `OfflineMapManager.delete` with an unknown region id. |
| `Unsupported` | `detail: String` | Input the SDK refuses up front: `route` with fewer than two waypoints, `DistanceMatrixManager.optimizeOrder` with more than 10 stops, an offline download that exceeds the tile limit, a request body with a NaN or infinite number. |
| `LocationUnavailable` | `detail: String` | Navigation must route from the user's position but has none: location permission denied, or no fix arrived in time. |
| `OutsideCoverage` | `detail: String` | `RoutingManager` (and navigation's `start(to)`) when the returned route starts or ends more than `RoutingManager.DEFAULT_MAX_ENDPOINT_GAP` (2 km) from the requested points: the routing service covers the Guliston / Syrdarya area and silently snaps points outside it to its nearest covered road. `RoutingManager(maxEndpointGap = null)` returns the raw answer instead. |

Two decoding details worth knowing:

- Some gateway endpoints wrap payloads in a `{ success, message, data }` envelope. A 2xx response
  carrying `success: false` is a failure: it surfaces as `Http` with `status = 200` and the
  server's message in `serverMessage`. It is the server's definitive answer, so it does not
  trigger the GIS fallback (below); only real decode failures do. This is the one case where a
  surfaced `Http.status` can be inside the 2xx range.
- A blank 2xx body is treated as success (some mutating endpoints answer `200` with no content),
  not as a `Decoding` error.

## APIs that return `null` instead of throwing

Where absence is a normal outcome, the API returns `null` rather than raising `NoResults`:

| API | `null` means |
|---|---|
| `SearchManager.forwardGeocode(text, near)` | No place matches the address string. |
| `GeocodingManager.batchForward` / `batchReverse` items | That item failed; its index is preserved. |
| `DistanceMatrixManager.matrix` cells (`distances[i][j]`, `durations[i][j]`) | That source/destination pair failed. |
| `controller.userLocation` | No location fix yet. |
| `controller.zone(containing = c)` | No zone contains the point. |
| `Zone(id, coordinates = ...)` / `Zone(id, center, radius)` | Degenerate geometry (fewer than 3 points / radius <= 0). |
| `controller.snapshot` bitmap | Zero-sized view or render failure. |

The batch and matrix helpers never fail as a whole: check for `null` holes instead of catching.

## Threading

| What | Where |
|---|---|
| Manager `suspend` functions | Call from any dispatcher; network I/O runs on `Dispatchers.IO` internally. |
| Manager callback overloads | The callback always runs on the **main thread** (an internal `Dispatchers.Main` scope). |
| `controller.addRoute` callback | **Main thread** (the controller's scope is `Dispatchers.Main`). |
| `OfflineMapManager` callbacks | **Main thread**, delivered by MapLibre. |
| `YarrowMapController` methods and SDK events | **Main thread**. Compose callbacks and SDK events already arrive there. |

## Errors and the GIS fallback

Some requests carry a legacy GIS variant of the same call (see
[Configuration](configuration.md#fallback-policy) for which capability uses which host). Under
`FallbackPolicy.AUTOMATIC` (the default), such a request transparently retries the GIS variant
before any error surfaces. The retry triggers on:

- any non-2xx HTTP status,
- a 2xx body that fails to decode,
- a transport-level I/O failure.

A 2xx envelope carrying `success: false` does NOT retry: the server answered, it just said no, and
that answer surfaces directly as `Http(200, serverMessage)`.

If the retry also fails, the error you catch describes the GIS attempt. In other words, a thrown
`Decoding` or `Network` (or an `Http` with a non-2xx status) on a fallback-capable endpoint means
both hosts failed.

`NotConfigured`, `InvalidURL`, `NoResults`, and `Unsupported` never trigger a retry; they are not
transport failures. Under `GATEWAY_ONLY` gateway errors surface directly with no retry; under
`GIS_ONLY` fallback-capable requests skip the gateway and go straight to the GIS host.

## Recommended handling

| Error | Typical handling |
|---|---|
| `Network` | Offer a retry; the device may be offline. |
| `Http` | Show `message`; log `status` and `serverMessage`. A 401/403 usually means a bad or exhausted access token. |
| `Decoding` | Log and report; the backend contract changed. |
| `NoResults` | Show an empty state, not an error dialog. |
| `NotConfigured`, `InvalidURL`, `Unsupported` | Programming errors; fix them at development time rather than handling at runtime. |

A compact suspend-side pattern that separates "empty" from "failed":

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.service.RoutingManager

suspend fun loadRoute(a: Coordinate, b: Coordinate): Route? =
    try {
        RoutingManager().route(a, b)
    } catch (e: YarrowError.NoResults) {
        null                        // "no route found" empty state
    } catch (e: YarrowError) {
        showError(e.message)        // presentable as-is
        null
    }
```

## See also

- [Configuration](configuration.md) - fallback policy, hosts, runtime token rotation
- [Getting Started](getting-started.md) - install (`io.github.inagamjanov:yarrow-map-sdk:2.0.0`) and first map
- [Search & Geocoding](search-and-geocoding.md) - batch helpers and their `null` holes
- [Routing & Navigation](routing-and-navigation.md) - `route`, `addRoute`, the distance matrix
- [Offline Maps](offline-maps.md) - the callback-only offline manager
- [Map Editor](map-editor.md) - user-authorized calls and their error behavior
