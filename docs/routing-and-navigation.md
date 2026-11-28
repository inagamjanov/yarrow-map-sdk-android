# Routing & Navigation

Five pieces cover routing: `RoutingManager` fetches routes, `YarrowMapController` draws them,
`NavigationManager` drives a route with turn-by-turn guidance (see [Navigation](navigation.md)),
`RouteTracker` turns location updates into lightweight progress and off-route signals, and
`DistanceMatrixManager` computes many-to-many travel costs and stop ordering. The managers are
lightweight; create them where needed, they read the token set by
[`YarrowMaps.configure`](configuration.md). The primary API is `suspend`; common calls also have
callback overloads delivering a [`YarrowResult`](error-handling.md) on the main thread.

All snippets assume coordinates like these, inside the area routing covers (Guliston /
Syrdarya, see [Coverage](#coverage)):

```kotlin
val pickup = Coordinate(40.4995, 68.7813)
val via = Coordinate(40.4950, 68.7760)
val dropoff = Coordinate(40.4891, 68.7703)
```

## Fetching routes: `RoutingManager`

| Function | Returns | Notes |
|---|---|---|
| `suspend route(from, to, profile = RouteProfile.CAR)` | `Route` | Two-point convenience |
| `suspend route(from, via: List<Coordinate>, to, profile = RouteProfile.CAR)` | `Route` | Through intermediate stops, in order |
| `suspend route(waypoints: List<Coordinate>, profile = RouteProfile.CAR)` | `Route` | The same as one list: origin, stops, destination |
| `suspend route(waypoints: List<Coordinate>, profile: String)` | `Route` | Maps legacy strings (`"driving"`, `"walking"`, ...) onto the enum |
| `route(from, to, profile = RouteProfile.CAR) { result -> }` | `Unit` | Callback form; `YarrowResult<Route>` on the main thread |
| `route(from, via, to, profile = RouteProfile.CAR) { result -> }` | `Unit` | Callback form of the via-stops call |
| `route(waypoints, profile) { result -> }` | `Unit` | Callback form of the waypoints call |

```kotlin
val router = RoutingManager()                    // RoutingManager(maxEndpointGap = null) skips the coverage check

val route: Route = router.route(from = pickup, to = dropoff)                       // CAR by default
val walk = router.route(from = pickup, to = dropoff, profile = RouteProfile.FOOT)
val viaStop = router.route(from = pickup, via = listOf(via), to = dropoff)
val multi = router.route(waypoints = listOf(pickup, via, dropoff))                 // the same route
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

The request is exactly the gateway spec's `RoutingRequest`: a profile plus two coordinates. It
has no alternatives or language field; the language travels as the `Accept-Language` header
(`YarrowMaps.language`).

### Multi-stop routes

The gateway answers `502` to a routing request with more than two coordinates, so for three or
more waypoints `RoutingManager` requests every consecutive pair (each a normal two-point
request, all at once) and merges the answers:

- **One leg**: the stretches' geometries end to end (a stop's joint point once), distances and
  durations summed, `summary` the stretches' summaries (joined with `" · "` when they differ).
  Only each stretch's primary alternative is used, so a multi-stop route has no alternatives.
- **One step list**, in order. Where a stretch arrives at a stop and the next departs from it,
  the two steps become one **waypoint step**: `RouteStep.isWaypoint` (`modifierKey ==
  RouteStep.WAYPOINT_MODIFIER_KEY`, `"waypoint"`), whose `toStreet`, `distance` and `duration`
  describe the stretch after the stop. Navigation turns it into a stop maneuver. Each stretch is
  routed without a heading, so the next one may leave the stop back the way the previous one
  came (more than 150 degrees apart): the waypoint step is then zero-length and a `"uturn"` step
  at the same point describes the stretch after the stop.
- If **any stretch fails, the route fails** with that stretch's error and the other requests are
  cancelled.
- At most `RoutingManager.MAX_WAYPOINTS` (10) waypoints: origin, 8 stops, destination.

Two waypoints stay a single request, with every alternative the backend returns.

### Errors

Waypoints are checked before anything is sent; each of these throws `YarrowError.Unsupported`:

- fewer than two waypoints, or more than `RoutingManager.MAX_WAYPOINTS` (10);
- a NaN or infinite coordinate (an uninitialised location fix), which cannot be encoded as JSON;
- a latitude outside +-90 or a longitude outside +-180, which the gateway would reject with `422`.

A response with no legs throws `YarrowError.NoResults`, and a route outside the covered area
throws `YarrowError.OutsideCoverage` (below). Network and server failures are
`YarrowError.Network` / `YarrowError.Http`. See [Error Handling](error-handling.md).

### Coverage

Routing currently covers the Guliston / Syrdarya area, not Tashkent. Outside it the backend does
not fail: it snaps the point to its nearest covered road, tens of kilometres away (or answers
with a degenerate stub a few metres long). `RoutingManager` catches this: a primary leg that
starts more than `RoutingManager.DEFAULT_MAX_ENDPOINT_GAP` (2 km) from the origin, or ends that
far from the destination, throws `YarrowError.OutsideCoverage`. `RoutingManager(maxEndpointGap
= null)` returns the raw answer; another value changes the limit.

```kotlin
try {
    val route = RoutingManager().route(from = pickup, to = dropoff)
} catch (e: YarrowError.OutsideCoverage) {
    showMessage("Routing isn't available here")
}
```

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
route.waypoints     // List<Coordinate> - as requested: origin, stops..., destination (empty for a hand-made Route)
route.stops         // List<Coordinate> - the intermediate stops (waypoints without both ends)
```

`Route.Leg`:

| Field | Type | Meaning |
|---|---|---|
| `id` | `Int` | Identifies the leg within the route (highlight tracking, tap resolution) |
| `coordinates` | `List<Coordinate>` | Decoded geometry; lat/lng order is normalized regardless of which host produced it |
| `distance` | `Double` | Meters |
| `duration` | `Double` | Seconds. The wire value is minutes, so the SDK uses the sum of the step durations (seconds) when the steps carry them, and converts the leg value from minutes otherwise |
| `summary` | `String?` | Human-readable description, when provided |

`RouteDirection` is `identifier` plus `steps: List<RouteStep>`. `RouteStep`:

| Field | Type | Meaning |
|---|---|---|
| `instruction` | `String` | Maneuver text from the backend (mixed languages, placeholder street names; navigation generates its own) |
| `toStreet` | `String` | Street the maneuver leads onto |
| `modifier`, `modifierKey` | `String` | Maneuver qualifier ("left", "slight right", ...) |
| `distance` | `Double` | Meters for this step |
| `duration` | `Double` | Seconds (already seconds on the wire; no conversion) |
| `isWaypoint` | `Boolean` | The step reaches an intermediate stop of a merged multi-stop route |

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

## Turn-by-turn navigation

To drive a route with guidance (snapped progress, maneuvers placed on the line, off-route
detection and automatic rerouting, multi-stop trips, arrival, spoken prompts in ru / uz / en),
hand it to `NavigationManager`:

```kotlin
val navigator = NavigationManager(context)
navigator.start(route, profile = RouteProfile.CAR)          // a Route from RoutingManager
// or route and start in one go, from the device location:
navigator.start(to = dropoff, via = listOf(via))
```

See [Navigation](navigation.md) for the engine, its states and events, and what the host app
must declare on Android. `RouteTracker` below stays for lightweight progress without the engine.

## Route progress & off-route detection: `RouteTracker`

Pure client-side logic: feed it location samples, drive your own guidance UI. It is the building
block for lightweight navigation without the full engine (`NavigationManager`, see
[Navigation](navigation.md)).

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

For "has the user arrived" logic, prefer geofencing (see
[Location & Tracking](location-and-tracking.md)), or `NavigationManager`, which detects arrival
itself.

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

A route takes at most `RoutingManager.MAX_WAYPOINTS` (10) waypoints, so the depot plus up to 9
ordered stops fit one route; split a longer tour into several routes.

## See also

- [Navigation](navigation.md) - turn-by-turn guidance with `NavigationManager`
- [Map & Camera](map-and-camera.md) - `fitRoute` padding, camera moves, `MapPadding`
- [Search & Geocoding](search-and-geocoding.md) - `searchAlongRoute` ("pharmacies on the way")
- [Location & Tracking](location-and-tracking.md) - geofencing arrival detection, track playback
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading conventions
