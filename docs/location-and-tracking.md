# Location & Tracking

## User location (the puck)

The SDK renders the user-location puck through MapLibre's location component. It **never triggers
the system permission prompt**. Request `ACCESS_FINE_LOCATION` from your own UI first; without a
grant these calls are safe no-ops.

```kotlin
controller.showUserLocation()                              // shows the puck, recenters once
controller.setUserTracking(UserTrackingMode.FOLLOW)        // NONE / FOLLOW / FOLLOW_WITH_HEADING
controller.stopUserTracking()
controller.recenterOnUser(zoom = 17.0)
val here: Coordinate? = controller.userLocation            // null before the first fix
```

`FOLLOW` keeps the camera on the user; `FOLLOW_WITH_HEADING` also rotates the map with the compass.
The puck and tracking mode are restored automatically after style/theme switches.

> Tip: exit follow mode when the user pans; `onCameraChange` fires only for user gestures:
> ```kotlin
> controller.onCameraChange { controller.stopUserTracking() }
> ```

## Geofencing: `GeofenceTracker`

Client-side ENTER / EXIT / DWELL events over the SDK's zone geometry. Pure logic: feed it location
updates from any source (the map's `userLocation`, FusedLocationProvider, a replayed track, a test
simulator). No system geofencing APIs, no permissions of its own.

```kotlin
val fences = GeofenceTracker(dwellMillis = 30_000)

fences.addCircular("pickup", pickupPoint, radius = 150.0)          // circular fence
Zone(id = "airport", coordinates = ring)?.let { fences.add(it) }   // polygon fence

fences.onEvent = { event ->
    when (event.type) {
        GeofenceTracker.EventType.ENTER -> driverArrived(event.zoneId)
        GeofenceTracker.EventType.DWELL -> stillWaiting(event.zoneId)
        GeofenceTracker.EventType.EXIT  -> driverLeft(event.zoneId)
    }
}

// On every location update:
fences.update(currentCoordinate)          // also RETURNS the events it produced

fences.remove("pickup"); fences.clear(); fences.fences   // management
```

Semantics: `ENTER` fires when a sample is first inside; `DWELL` fires once after `dwellMillis`
continuously inside; `EXIT` fires when a sample is first outside again.

## Track recording: `TrackRecorder`

Record a movement history (fleet traces, trip logs):

```kotlin
val recorder = TrackRecorder()
recorder.record(coordinate)               // call on every location update

recorder.samples                          // List<Sample>(coordinate, timestampMs)
recorder.coordinates()                    // List<Coordinate>
recorder.distanceMeters                   // total recorded distance
recorder.durationMs                       // first -> last sample
recorder.toGeoJson()                      // LineString Feature (renderable via GeoJsonOverlay)
recorder.clear()
```

## Track playback

Replays a track by gliding a puck marker along it at **uniform speed in meters** (not per-vertex),
rotating to the direction of travel. Useful for trip review and fleet history:

```kotlin
controller.playTrack(
    track = recorder.coordinates(),
    durationMs = 10_000,
    image = null,                          // optional custom puck Bitmap
    onProgress = { fraction -> bar.progress = fraction },
) { showSummary() }                        // completion

controller.stopTrackPlayback()
```

Pair it with `addPolyline(Polyline("trace", recorder.coordinates()))` to show the path underneath.

## Putting it together: arrival detection

```kotlin
val fences = GeofenceTracker(dwellMillis = 60_000)
fences.addCircular("pickup", order.pickupPoint, radius = 120.0)
fences.onEvent = { e ->
    if (e.zoneId == "pickup" && e.type == GeofenceTracker.EventType.ENTER) notifyRiderDriverArrived()
}

locationProvider.onUpdate { location ->
    val coord = Coordinate(location.latitude, location.longitude)
    controller.animateMarker("driver", coord, rotateAlongPath = true)   // smooth car
    fences.update(coord)                                                // arrival detection
    recorder.record(coord)                                              // trip history
}
```

## See also

- [Routing & Navigation](routing-and-navigation.md) - `RouteTracker` for progress along a route
- [Annotations & Overlays](annotations.md) - `animateMarker`, markers
