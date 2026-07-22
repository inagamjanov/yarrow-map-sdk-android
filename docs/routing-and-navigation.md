# Routing & Navigation

Four pieces cover routing: `RoutingManager` fetches routes, `YarrowMapController` draws them,
`RouteTracker` turns location updates into progress and off-route signals, and
`DistanceMatrixManager` computes many-to-many travel costs and stop ordering. The managers are
lightweight; create them where needed, they read the token set by
[`YarrowMaps.configure`](configuration.md). The primary API is `suspend`; common calls also have
callback overloads delivering a [`YarrowResult`](error-handling.md) on the main thread.

All snippets assume coordinates like:

```kotlin
val pickup = Coordinate(41.311081, 69.240562)
val via = Coordinate(41.316700, 69.234800)
val dropoff = Coordinate(41.326540, 69.228840)
```

## Fetching routes: `RoutingManager`

| Function | Returns | Notes |
|---|---|---|
| `suspend route(from, to, profile = RouteProfile.CAR)` | `Route` | Two-point convenience |
| `suspend route(waypoints: List<Coordinate>, profile = RouteProfile.CAR)` | `Route` | Through all waypoints, in order; needs at least two |
| `suspend route(waypoints: List<Coordinate>, profile: String)` | `Route` | Maps legacy strings (`"driving"`, `"walking"`, ...) onto the enum |
| `route(from, to, profile = RouteProfile.CAR) { result -> }` | `Unit` | Callback form; `YarrowResult<Route>` on the main thread |

```kotlin
val router = RoutingManager()

val route: Route = router.route(from = pickup, to = dropoff)                       // CAR by default
val walk = router.route(from = pickup, to = dropoff, profile = RouteProfile.FOOT)
val multi = router.route(waypoints = listOf(pickup, via, dropoff))
val legacy = router.route(waypoints = listOf(pickup, dropoff), profile = "driving")
```

Callback form:

```kotlin
router.route(from = pickup, to = dropoff) { result ->
    result
        .onSuccess { route -> controller.drawRoute(route) }
        .onFailure { error -> Log.w("Routing", error.message ?: "route failed") }
}
```

Errors: fewer than two waypoints throws `YarrowError.Unsupported` before any network call; a
response with no legs throws `YarrowError.NoResults`. See [Error Handling](error-handling.md).

### Profiles

`RouteProfile` is a three-value enum. `RouteProfile.fromString` maps free-form strings, so code
migrating from string-based APIs keeps working:

| Profile | Wire value | `fromString` accepts |
|---|---|---|
| `RouteProfile.CAR` | `CAR` | `"car"`, `"driving"`, `"auto"`, and any unrecognized string |
| `RouteProfile.FOOT` | `FOOT` | `"foot"`, `"walk"`, `"walking"`, `"pedestrian"` |
| `RouteProfile.BICYCLE` | `BICYCLE` | `"bicycle"`, `"bike"`, `"cycling"`, `"cycle"` |

## The `Route` model

```kotlin
route.primary       // Route.Leg? - legs.firstOrNull(), the leg drawn highlighted by default
route.legs          // List<Route.Leg> - one polyline each; alternatives arrive as extra legs
route.directions    // List<RouteDirection> - turn-by-turn steps, when the server provides them
```

`Route.Leg`:

| Field | Type | Meaning |
|---|---|---|
| `id` | `Int` | Identifies the leg within the route (highlight tracking, tap resolution) |
| `coordinates` | `List<Coordinate>` | Decoded geometry; lat/lng order is normalized regardless of which host produced it |
| `distance` | `Double` | Meters |
| `duration` | `Double` | Seconds. The wire value is minutes; the SDK multiplies by 60 during mapping |
| `summary` | `String?` | Human-readable description, when provided |

`RouteDirection` is `identifier` plus `steps: List<RouteStep>`. `RouteStep`:

| Field | Type | Meaning |
|---|---|---|
| `instruction` | `String` | Maneuver text |
| `toStreet` | `String` | Street the maneuver leads onto |
| `modifier`, `modifierKey` | `String` | Maneuver qualifier ("left", "slight right", ...) |
| `distance` | `Double` | Meters for this step |
| `duration` | `Double` | Seconds (already seconds on the wire; no conversion) |

All durations on the public model are seconds after mapping, so `leg.duration` and a sum of
`step.duration` values are directly comparable.

## Drawing routes on the map

Controller surface:

| Function | Notes |
|---|---|
| `suspend addRoute(from, to, profile = RouteProfile.CAR): Route` | Fetches via `RoutingManager`, draws, returns the route |
| `addRoute(from, to, profile = RouteProfile.CAR) { result -> }` | Same, callback on the main thread |
| `drawRoute(route, highlighted: Route.Leg? = null)` | Draws an already-fetched route; replaces any previous one |
| `fitRoute(route, padding = MapPadding.STANDARD, animated = true, completion = null)` | Frames all legs' coordinates |
| `onRouteTap { coordinate, leg -> }` | Tap on any drawn leg |
| `clearRoutes()` | Removes route lines and the A/B markers |

**(a)** Let the controller fetch and draw in one call:

```kotlin
// Suspend:
val route = controller.addRoute(from = pickup, to = dropoff)
controller.fitRoute(route, MapPadding(top = 120, bottom = 360))

// Callback:
controller.addRoute(from = pickup, to = dropoff, profile = RouteProfile.CAR) { result ->
    result
        .onSuccess { route -> controller.fitRoute(route, MapPadding(top = 120, bottom = 360)) }
        .onFailure { error -> Log.w("Map", error.message ?: "route failed") }
}
```

**(b)** Fetch with `RoutingManager` (e.g. for multi-waypoint routes, which `addRoute` does not
take), then draw:

```kotlin
val route = RoutingManager().route(waypoints = listOf(pickup, via, dropoff))
controller.drawRoute(route)               // highlighted leg over a white casing + A/B pins
controller.onRouteTap { _, leg ->         // tap an alternative to re-highlight it
    controller.drawRoute(route, highlighted = leg)
}
```

The highlighted leg (the primary by default) is drawn last in the highlight color over a white
casing, with start and end markers; the other legs get distinct palette colors. The drawn route
survives style and theme switches and is removed by `clearRoutes()` or `clearAll()`.
`MapPadding(top, leading, bottom, trailing)` is in pixels; see [Map & Camera](map-and-camera.md).

## Route progress & off-route detection: `RouteTracker`

Pure client-side logic: feed it location samples, drive your own guidance UI. It is the building
block for lightweight navigation without a full nav engine.

```kotlin
val tracker = RouteTracker(route, offRouteToleranceMeters = 50.0)
tracker.totalDistanceMeters       // length of the tracked (primary) leg, from its geometry
```

`update(location)` snaps the sample onto the route polyline and returns a `Progress`:

```kotlin
val p = tracker.update(currentLocation)
```

| Field | Type | Meaning |
|---|---|---|
| `distanceCoveredMeters` | `Double` | Meters from the start to the snapped position |
| `distanceRemainingMeters` | `Double` | `totalDistanceMeters` minus covered |
| `durationRemainingSeconds` | `Double` | Remaining share of the route's reported duration (proportional, not live traffic) |
| `fraction` | `Double` | 0..1 along the primary leg |
| `isOffRoute` | `Boolean` | Distance to the route line exceeds the tolerance |
| `nearestPoint` | `Coordinate` | The sample snapped onto the route line |
| `currentStep` | `RouteStep?` | The step whose distance window contains the covered distance, when directions exist |

Behavior notes:

- The tracker follows `route.primary` only; steps come from `route.directions.firstOrNull()`.
- `update` is synchronous and cheap (one pass over the polyline); call it on every GPS tick.
- A route with fewer than two points reports `isOffRoute = true` with zero progress.

Typical guidance and rerouting loop:

```kotlin
var tracker = RouteTracker(route)

suspend fun onLocation(location: Coordinate) {
    val p = tracker.update(location)
    instructionText = p.currentStep?.instruction ?: "Follow the route"
    remainingText = "%.1f km, %d min".format(
        p.distanceRemainingMeters / 1000.0,
        (p.durationRemainingSeconds / 60).toInt(),
    )
    if (p.isOffRoute) {
        val fresh = RoutingManager().route(from = location, to = dropoff)
        controller.drawRoute(fresh)
        tracker = RouteTracker(fresh)
    }
}
```

For "has the user arrived" logic, prefer geofencing; see
[Location & Tracking](location-and-tracking.md).

## Distance matrix: `DistanceMatrixManager`

Many-to-many distances and durations for dispatch (nearest-driver logic). There is no dedicated
matrix endpoint yet, so cells come from pairwise route requests with bounded concurrency.

```kotlin
suspend fun matrix(
    sources: List<Coordinate>,
    destinations: List<Coordinate>,
    profile: RouteProfile = RouteProfile.CAR,
    maxConcurrent: Int = 6,
): DistanceMatrix
```

Semantics:

- `matrix.distances[i][j]` (meters) and `matrix.durations[i][j]` (seconds) describe
  `sources[i] -> destinations[j]`, taken from that pair's primary leg.
- A failed pair is `null`, not a whole-matrix failure. Check cells for `null` instead of catching.
- An identical source and destination short-circuits to `0.0` without a network round-trip.
- Every other cell is one route request, so a matrix costs up to `sources * destinations`
  requests. Keep the sets small. `maxConcurrent` caps in-flight requests.

Nearest driver to a pickup:

```kotlin
val matrix = DistanceMatrixManager().matrix(
    sources = drivers,               // List<Coordinate>
    destinations = listOf(pickup),
)
val nearest: Int? = drivers.indices
    .filter { matrix.durations[it][0] != null }
    .minByOrNull { matrix.durations[it][0]!! }
```

## Waypoint order optimization: `optimizeOrder`

Orders delivery stops for the shortest total drive from a start point. Builds a full duration
matrix over `[start] + stops`, then runs nearest-neighbour construction with 2-opt improvement.

```kotlin
suspend fun optimizeOrder(
    start: Coordinate,
    stops: List<Coordinate>,
    profile: RouteProfile = RouteProfile.CAR,
): List<Int>
```

- Returns the visiting order as indices into `stops`.
- The path is open: it starts at `start` and does not return to it.
- Cost is duration; a pair with a missing duration falls back to its distance.
- Capped at **10 stops** because the underlying matrix costs up to `(n + 1)^2` route requests
  (the diagonal short-circuits, so in practice `n * (n + 1)` reach the network); more
  throws `YarrowError.Unsupported`. Zero or one stop returns immediately without any requests.

```kotlin
val order: List<Int> = DistanceMatrixManager().optimizeOrder(
    start = depot,
    stops = deliveries,              // List<Coordinate>, up to 10
)
val ordered = order.map { deliveries[it] }
val route = RoutingManager().route(waypoints = listOf(depot) + ordered)
controller.drawRoute(route)
```

## See also

- [Map & Camera](map-and-camera.md) - `fitRoute` padding, camera moves, `MapPadding`
- [Search & Geocoding](search-and-geocoding.md) - `searchAlongRoute` ("pharmacies on the way")
- [Location & Tracking](location-and-tracking.md) - geofencing arrival detection, track playback
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading conventions
