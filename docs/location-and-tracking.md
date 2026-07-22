# Location & Tracking

This guide covers the user-location puck and tracking camera on `YarrowMapController`, client-side
geofencing with `GeofenceTracker`, movement recording with `TrackRecorder`, and replaying recorded
tracks with `playTrack`. All types live under `uz.yarrow.map_sdk`; the SDK must be configured with
`YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` before any of this runs (see
[Configuration](configuration.md)).

## Permissions

The SDK **never triggers the system permission prompt**. Requesting location access is your app's
job; the SDK only checks whether a grant exists.

- The library manifest declares `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION`, so manifest
  merging adds them to your app automatically. You still have to request one of them at runtime.
- Either a fine or a coarse grant is enough to show the puck.
- Without a grant, `showUserLocation` logs a warning and returns, `userLocation` stays `null`, and
  `recenterOnUser` does nothing. Nothing crashes.
- `setUserTracking` called before a grant stores the mode but cannot activate the puck; the stored
  mode is applied on the next style load. In practice: call the location APIs after the grant, not
  before.

A typical flow in an Activity or Fragment:

```kotlin
import android.Manifest
import androidx.activity.result.contract.ActivityResultContracts
import uz.yarrow.map_sdk.map.UserTrackingMode

private val locationPermissionRequest = registerForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
) { grants ->
    if (grants.values.any { it }) {
        controller.showUserLocation()
        controller.setUserTracking(UserTrackingMode.FOLLOW)
    }
}

locationPermissionRequest.launch(
    arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )
)
```

## User location (the puck)

The puck renders through MapLibre's location component as a compass-style indicator. The API on
`YarrowMapController`:

| Member | Signature | Behavior |
|---|---|---|
| `showUserLocation` | `fun showUserLocation(animated: Boolean = true)` | Shows the puck. With `animated = true`, recenters on the user about half a second later. No-op without a permission grant. |
| `setUserTracking` | `fun setUserTracking(mode: UserTrackingMode)` | Sets the tracking camera mode. Shows the puck first if needed and zooms to level 17 when entering a tracking mode. |
| `stopUserTracking` | `fun stopUserTracking()` | Releases the camera. The puck stays visible. |
| `recenterOnUser` | `fun recenterOnUser(zoom: Double = 17.0)` | Animates the camera to the user. Does nothing until a location fix exists. |
| `userLocation` | `val userLocation: Coordinate?` | The most recent fix, or `null` before the first fix (or before the puck is shown). |

`UserTrackingMode` (in `uz.yarrow.map_sdk.map`):

| Mode | Camera behavior |
|---|---|
| `NONE` | Free camera; the puck still renders if shown. |
| `FOLLOW` | Camera stays centered on the user. |
| `FOLLOW_WITH_HEADING` | Camera stays centered and the map rotates with the compass heading. |

```kotlin
controller.showUserLocation()                              // puck + one-time recenter
controller.setUserTracking(UserTrackingMode.FOLLOW)
val here: Coordinate? = controller.userLocation
controller.recenterOnUser(zoom = 15.0)
controller.stopUserTracking()
```

The puck and the tracking mode are restored automatically after `setStyleMode` / `setTheme`
switches; restores keep the current zoom instead of jumping back to 17.

To exit follow mode when the user pans, use `onCameraChange`. It fires only for user gestures
(pan, pinch, rotate), never for programmatic camera moves, so this does not fight the tracking
camera:

```kotlin
controller.onCameraChange { controller.stopUserTracking() }
```

## Geofencing: `GeofenceTracker`

`GeofenceTracker` (in `uz.yarrow.map_sdk.service`) produces ENTER / EXIT / DWELL events over the
SDK's `Zone` geometry, entirely on the client. It is pure logic: no Play Services, no system
geofencing APIs, no permissions of its own. Feed `update()` location samples from any source: the
map's `userLocation`, a fused location provider, a replayed track, or a test.

| Member | Signature |
|---|---|
| constructor | `GeofenceTracker(dwellMillis: Long = 30_000)` |
| `add` | `fun add(zone: Zone)` |
| `addCircular` | `fun addCircular(id: String, center: Coordinate, radius: Double): Boolean` |
| `remove` | `fun remove(id: String)` |
| `clear` | `fun clear()` |
| `fences` | `val fences: List<Zone>` |
| `onEvent` | `var onEvent: ((Event) -> Unit)?` |
| `update` | `fun update(coordinate: Coordinate, timestampMs: Long = System.currentTimeMillis()): List<Event>` |

Events are `GeofenceTracker.Event(zoneId: String, type: EventType, coordinate: Coordinate)` with
`EventType` one of:

| Event | Fires |
|---|---|
| `ENTER` | On the first sample inside a fence. |
| `EXIT` | On the first sample outside a fence that was occupied. |
| `DWELL` | Once per visit, on the first sample at least `dwellMillis` after the ENTER sample. |

```kotlin
import uz.yarrow.map_sdk.map.annotations.Zone
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.service.GeofenceTracker

val fences = GeofenceTracker(dwellMillis = 30_000)

// Circular fence: radius in meters. Returns false (and registers nothing) for radius <= 0.
fences.addCircular("pickup", pickupPoint, radius = 150.0)

// Polygon fence: any Zone works, the same type addZone draws on the map.
Zone(id = "airport", coordinates = ring)?.let { fences.add(it) }

fences.onEvent = { event ->
    when (event.type) {
        GeofenceTracker.EventType.ENTER -> driverArrived(event.zoneId)
        GeofenceTracker.EventType.DWELL -> stillWaiting(event.zoneId)
        GeofenceTracker.EventType.EXIT  -> driverLeft(event.zoneId)
    }
}

// On every location update:
val events = fences.update(currentCoordinate)   // also delivered through onEvent

// Management:
fences.remove("pickup")
fences.clear()
val registered: List<Zone> = fences.fences
```

Behavior notes:

- There is no internal timer. DWELL is evaluated only inside `update()`, so a stationary user
  produces no DWELL until the next location sample arrives. Feed samples at whatever rate your
  location source provides.
- `update()` both returns the sample's events and invokes `onEvent` for each one; use whichever
  fits your code.
- Re-registering an id with `add` or `addCircular` replaces the fence and resets its state.
- Pass `timestampMs` explicitly when replaying a recorded track or writing tests, so DWELL timing
  follows the samples instead of the wall clock.

## Track recording: `TrackRecorder`

`TrackRecorder` (in `uz.yarrow.map_sdk.service`) collects timestamped location samples and derives
stats and a GeoJSON export from them. There is no start/stop lifecycle: creating a recorder (or
calling `clear()`) starts a fresh track, and it records whatever you feed to `record()`.

| Member | Signature |
|---|---|
| `record` | `fun record(coordinate: Coordinate, timestampMs: Long = System.currentTimeMillis())` |
| `samples` | `val samples: List<Sample>` |
| `coordinates` | `fun coordinates(): List<Coordinate>` |
| `distanceMeters` | `val distanceMeters: Double` |
| `durationMs` | `val durationMs: Long` |
| `toGeoJson` | `fun toGeoJson(): String` |
| `clear` | `fun clear()` |

`Sample` is `TrackRecorder.Sample(coordinate: Coordinate, timestampMs: Long)`.

```kotlin
import uz.yarrow.map_sdk.service.TrackRecorder

val recorder = TrackRecorder()
recorder.record(coordinate)               // call on every location update

recorder.distanceMeters                   // total recorded distance, in meters
recorder.durationMs                       // first sample -> last sample, in milliseconds
recorder.coordinates()                    // bare path, for playTrack / addPolyline
recorder.samples                          // full samples with timestamps
recorder.clear()                          // start over
```

`distanceMeters` and `durationMs` are computed from the sample list on each read; cache them if
you read them per frame.

`toGeoJson()` returns the track as a GeoJSON `LineString` Feature string (with a `samples` count
property). Upload it as-is, or render it back on the map:

```kotlin
import uz.yarrow.map_sdk.map.annotations.GeoJsonOverlay

controller.addGeoJson(GeoJsonOverlay(id = "trip", geoJson = recorder.toGeoJson()))
```

## Track playback

`YarrowMapController.playTrack` replays a track by gliding a puck marker along it at uniform speed
in meters (not per-vertex), rotating the puck to the direction of travel. Useful for trip review
and fleet history.

```kotlin
fun playTrack(
    track: List<Coordinate>,
    durationMs: Long = 10_000,
    image: Bitmap? = null,                 // custom puck bitmap; null uses the SDK's default
    markerId: String = "yarrow-track-puck",
    onProgress: ((Double) -> Unit)? = null,
    completion: (() -> Unit)? = null,
)

fun stopTrackPlayback()
```

```kotlin
controller.playTrack(
    track = recorder.coordinates(),
    durationMs = 10_000,
    onProgress = { fraction -> bar.progress = (fraction * 100).toInt() },
) { showSummary() }

controller.stopTrackPlayback()
```

Behavior notes:

- Tracks with fewer than 2 points, or with zero total length, are ignored.
- Starting a new playback replaces the one in progress; only one runs at a time.
- `onProgress` receives 0..1. `completion` runs only when playback finishes, not after
  `stopTrackPlayback()`.
- Pair playback with `addPolyline(Polyline(id = "trace", coordinates = recorder.coordinates()))`
  to show the path underneath.

## Putting it together: arrival detection

A delivery screen that animates the driver's marker, detects arrival at the pickup point, and
records the trip:

```kotlin
val fences = GeofenceTracker(dwellMillis = 60_000)
fences.addCircular("pickup", order.pickupPoint, radius = 120.0)
fences.onEvent = { e ->
    if (e.zoneId == "pickup" && e.type == GeofenceTracker.EventType.ENTER) notifyRiderDriverArrived()
}

val recorder = TrackRecorder()

// animateMarker only moves an existing marker, so add it once up front.
controller.addMarker(
    Marker(id = "driver", image = carBitmap, coordinate = start, rotatesWithMap = true)
)

locationProvider.onUpdate { location ->
    val coord = Coordinate(location.latitude, location.longitude)
    controller.animateMarker("driver", coord, rotateAlongPath = true)   // smooth car
    fences.update(coord)                                                // arrival detection
    recorder.record(coord)                                              // trip history
}
```

## See also

- [Configuration](configuration.md) - access token setup, `YarrowMaps.configure`
- [Map & Camera](map-and-camera.md) - camera control, `onCameraChange`
- [Annotations & Overlays](annotations.md) - `Zone`, markers, `animateMarker`, `GeoJsonOverlay`
- [Routing & Navigation](routing-and-navigation.md) - `RouteTracker` for progress along a route
