# Routing & Navigation

## Fetching routes — `RoutingManager`

```kotlin
val router = RoutingManager()

val route: Route = router.route(from = a, to = b, profile = RouteProfile.CAR)   // CAR / FOOT / BICYCLE
val multi: Route = router.route(waypoints = listOf(a, via, b), profile = RouteProfile.FOOT)
val legacy: Route = router.route(waypoints, profile = "driving")   // maps legacy strings

router.route(from = a, to = b) { result -> … }                     // callback-style
```

`RouteProfile.fromString("driving" | "walking" | "cycling" | …)` maps free-form strings onto the enum.

### The `Route` model

```kotlin
route.primary                 // Route.Leg? — the first (usually highlighted) leg
route.legs                    // List<Route.Leg>: id, coordinates, distance (m), duration (s), summary
route.directions              // List<RouteDirection> — turn-by-turn steps, when provided
```

## Drawing routes on the map

**(a)** Let the controller fetch + draw in one call:

```kotlin
controller.addRoute(from = userCoord, to = placeCoord, profile = RouteProfile.CAR) { result ->
    result.onSuccess { route -> controller.fitRoute(route, MapPadding(top = 120, bottom = 360)) }
        .onFailure { e -> show(e.message) }
}
// or suspend:
val route = controller.addRoute(from = userCoord, to = placeCoord)
controller.clearRoutes()
```

**(b)** Fetch with `RoutingManager`, then draw:

```kotlin
val route = RoutingManager().route(from = a, to = b)
controller.drawRoute(route)                        // highlighted leg over a white casing + A/B pins
controller.drawRoute(route, highlighted = leg)     // switch the highlighted alternative
controller.onRouteTap { coord, leg ->              // tap an alternative to re-highlight
    controller.drawRoute(route, highlighted = leg)
}
```

The drawn route survives style/theme switches and is removed by `clearRoutes()` / `clearAll()`.

## Route progress & off-route detection — `RouteTracker`

Pure client-side logic: feed location updates, drive your own guidance UI. This is the building
block for lightweight navigation without a full nav engine.

```kotlin
val tracker = RouteTracker(route, offRouteToleranceMeters = 50.0)

// On every location update:
val p = tracker.update(currentLocation)
p.distanceCoveredMeters
p.distanceRemainingMeters
p.durationRemainingSeconds     // remaining share of the route's reported duration
p.fraction                     // 0…1 along the primary leg
p.currentStep                  // RouteStep? — active turn instruction, when directions exist
p.nearestPoint                 // snapped position on the route line
if (p.isOffRoute) {            // farther than the tolerance from the line
    reroute()
}
```

Typical rerouting loop:

```kotlin
if (tracker.update(location).isOffRoute) {
    val fresh = RoutingManager().route(from = location, to = destination)
    controller.drawRoute(fresh)
    tracker = RouteTracker(fresh)
}
```

## Distance matrix — `DistanceMatrixManager`

Many-to-many distances/durations for dispatch (nearest-driver logic). Derived from pairwise
routing with bounded concurrency; a failed pair is `null`, not a whole-matrix failure.

```kotlin
val matrix = DistanceMatrixManager().matrix(
    sources = listOf(d1, d2),
    destinations = listOf(pickup),
    profile = RouteProfile.CAR,
    maxConcurrent = 6,
)
matrix.durations[i][j]   // Double? — sources[i] → destinations[j], seconds
matrix.distances[i][j]   // Double? — meters
```

> The matrix costs `sources × destinations` route requests. Keep the sets small.

## Waypoint order optimization (TSP) — `optimizeOrder`

Orders delivery stops for the shortest total drive from a start point (open path). Nearest-neighbour
construction + 2-opt improvement over the SDK's own duration matrix. Capped at **10 stops** because
the underlying matrix grows quadratically.

```kotlin
val order: List<Int> = DistanceMatrixManager().optimizeOrder(
    start = depot,
    stops = deliveries,          // List<Coordinate>
    profile = RouteProfile.CAR,
)
val ordered = order.map { deliveries[it] }
val route = RoutingManager().route(waypoints = listOf(depot) + ordered, profile = RouteProfile.CAR)
controller.drawRoute(route)
```

## See also

- [Location & Tracking](location-and-tracking.md) — geofencing arrival detection, track playback
- [Search & Geocoding](search-and-geocoding.md) — `searchAlongRoute`
