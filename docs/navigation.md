# Navigation (turn-by-turn)

`NavigationManager` is the turn-by-turn engine: give it a route (or just a destination) and a
stream of locations, and it matches each fix to the route, publishes progress, detects leaving
the route and reroutes, handles intermediate stops, speaks voice prompts and detects arrival.
It has no UI of its own: observe its state from Compose or a view, or subscribe to its
callbacks, or show it with the SDK's map rendering and drop-in screen (`startNavigation`,
`YarrowNavigationView`; see [Navigation UI](navigation-ui.md)). Instructions, spoken prompts and
labels are generated in Russian, Uzbek or English, following `YarrowMaps.language`.

Everything here is main-thread only. Packages:

| Package | Contents |
|---|---|
| `uz.yarrow.map_sdk.navigation.core` | `NavigationManager`, the location providers, `LocationPermissionRequester` |
| `uz.yarrow.map_sdk.navigation.models` | `NavigationRoute`, `Maneuver`, `RouteProgress`, `NavigationLocation` |
| `uz.yarrow.map_sdk.navigation.guidance` | `VoiceGuidance`, `NavigationFormatter` |
| `uz.yarrow.map_sdk.navigation.ui` | the drop-in Compose UI: `YarrowNavigationView`, `NavigationOverlay`, ... ([Navigation UI](navigation-ui.md)) |
| `uz.yarrow.map_sdk.map` | the session on the map: `startNavigation`, `NavigationCamera`, `NavigationMapOptions` ([Navigation UI](navigation-ui.md)) |

## Quick start

```kotlin
class TripViewModel(application: Application) : AndroidViewModel(application) {
    val navigator = NavigationManager(application)

    fun go(destination: Coordinate) = viewModelScope.launch {
        try {
            navigator.start(to = destination)              // routes from the device location
        } catch (e: YarrowError) {
            Log.w("Trip", e.message ?: "navigation failed") // e.g. YarrowError.LocationUnavailable
        }
    }

    override fun onCleared() = navigator.stop()             // always stop: GPS and voice end with it
}

@Composable
fun TripBanner(navigator: NavigationManager) {
    val progress = navigator.progress.collectAsState().value ?: return
    val maneuver = progress.upcomingManeuver ?: return
    Text(maneuver.instruction)                                          // "Поверните налево на Sayxun shoh ko‘cha"
    Text(NavigationFormatter.distance(progress.distanceToUpcomingManeuver))   // "250 м"
}
```

The device location needs the location permission (see [Host app requirements](#host-app-requirements-on-android)).

## Creating a navigator

```kotlin
NavigationManager(context)                                  // device GPS, spoken prompts, screen kept on
NavigationManager(context, NavigationManager.Options(...))
NavigationManager(NavigationManager.Options(locationSource = LocationSource.Simulation()))  // no Context
```

The `Context` enables the device location source, speech (`TextToSpeech`, audio focus) and
keeping the screen on; an Activity context also lets the screen-on flag apply to that activity
at once. A navigator created without one works with the simulated, manual and custom sources,
and its prompts only reach `voice.onPrompt`.

Options (all have defaults):

```kotlin
val navigator = NavigationManager(context, NavigationManager.Options(
    locationSource = LocationSource.Device,     // or Simulation(speedMultiplier) / Manual / Custom(provider)
    voiceGuidanceEnabled = true,
    rerouteEnabled = true,                      // request a new route automatically when off route
    offRouteThreshold = null,                   // metres; null = per mode (car 45, bicycle 35, foot 30)
    arrivalThreshold = 20.0,                    // metres from the destination (and each stop) that count as reached
    allowsBackgroundLocationUpdates = true,     // go on with the screen off (needs the host's foreground service)
    keepsScreenOn = true,                       // FLAG_KEEP_SCREEN_ON while navigating
))
navigator.destinationName = place.name          // for UI on arrival (optional)
navigator.options.rerouteEnabled = false        // thresholds and rerouteEnabled apply at once;
                                                // the rest at the next start
```

## Starting a session

```kotlin
// 1. Just a destination. Without `from` the origin is the device location: an accurate fix
//    (<= 100 m, fresh), waiting up to 15 s once the user has answered the permission prompt,
//    else YarrowError.LocationUnavailable. stop() or cancelling the coroutine throws
//    CancellationException.
val prepared: NavigationRoute = navigator.start(to = place, profile = RouteProfile.CAR)
navigator.start(to = place, from = pickup, profile = RouteProfile.FOOT)
navigator.start(to = home, via = listOf(shop, school))          // through stops, in order

// 2. A Route you already fetched or drew, e.g. the alternative the user picked in a preview:
val response = RoutingManager().route(from = a, to = b, profile = RouteProfile.CAR)
navigator.start(response, leg = chosenLeg, profile = RouteProfile.CAR)   // leg defaults to response.primary

// 3. A prepared NavigationRoute: build it first to show maneuvers / ETA in a route preview.
val route = NavigationRoute(response, leg = chosenLeg, profile = RouteProfile.CAR)
navigator.start(route)

navigator.stop()     // ends the session: location updates and voice stop, route / progress cleared
```

Every `start` replaces a running session. Pass the `profile` the route was requested with: it
drives rerouting, voice timing and the off-route threshold. A `Route.Leg` is one alternative of a
routing response, not a stretch between waypoints; `leg` picks which one to drive.
`NavigationRoute(...)` and `start(route: Route, ...)` throw `YarrowError.NoResults` when the leg
has fewer than two distinct points; `start(to)` failures are also published as `lastError`.

`NavigationRoute`, one alternative prepared for guidance (equal by `id`):

```kotlin
route.id                     // UUID; a reroute produces a new one
route.route                  // the full Route response (all alternatives)
route.leg                    // the Route.Leg being navigated
route.profile                // RouteProfile
route.maneuvers              // List<Maneuver>: first DEPART, last ARRIVE
route.distance               // metres, measured on the geometry
route.expectedTravelTime     // seconds
route.coordinates            // List<Coordinate> polyline
route.origin / route.destination
route.maneuver(at = 2)       // Maneuver?
route.coordinates(from = 500.0, to = 1_200.0)   // polyline between two distances along the route
route.stops                  // the trip's intermediate stops, in order (see Multi-stop trips)
route.stopDistances          // metres from the start to where each stop is reached
```

## States & events

| `state` | Meaning |
|---|---|
| `IDLE` | No session: before `start`, or after `stop()`. |
| `NAVIGATING` | Following the route. |
| `REROUTING` | A new route is being requested: the user left the route, drove it the wrong way, went on past a stop without reaching it, or `reroute()` was called. Progress keeps updating meanwhile. |
| `ARRIVED` | At the destination. Locations keep updating; call `stop()` to finish. |

Published state, as `StateFlow`s:

```kotlin
navigator.state                     // StateFlow<State>
navigator.route                     // StateFlow<NavigationRoute?>: replaced on reroute
navigator.progress                  // StateFlow<RouteProgress?>: latest progress
navigator.location                  // StateFlow<NavigationLocation?>: latest matched location
navigator.isOffRoute                // StateFlow<Boolean>
navigator.isVoiceMuted              // StateFlow<Boolean>; change it with setVoiceMuted(...)
navigator.lastError                 // StateFlow<YarrowError?>: failed start / reroute, unavailable location;
                                    // cleared on start and as soon as a usable fix arrives after a location failure
navigator.rerouteFailure            // StateFlow<RerouteFailure?>: why the last reroute failed (below)
navigator.locationIssue             // StateFlow<NavigationLocationIssue?>: ACCESS_DENIED / PRECISE_LOCATION_OFF
navigator.nextStopIndex             // StateFlow<Int?>: index in route.stops of the next stop not reached
navigator.tripOrigin                // StateFlow<Coordinate?>: where the trip began, kept across reroutes
navigator.needsBackgroundExecution  // StateFlow<Boolean>: Android only, see Host app requirements
navigator.isActive                  // Boolean: any state but IDLE
navigator.remainingStops            // List<Coordinate>: the stops still ahead
navigator.distanceToNextStop        // Double?: metres along the route to the next stop
```

Listener callbacks, for code that doesn't collect flows:

```kotlin
navigator.onProgress { progress -> }          // every location update
navigator.onManeuverChange { maneuver -> }    // the upcoming maneuver changed (passed a turn, new route)
navigator.onOffRoute { location -> }          // the user left the route
navigator.onReroute { newRoute -> }           // a new route replaced the old one
navigator.onRerouteFailed { error -> }        // retried while the user stays off route
navigator.onStopReached { index -> }          // once per intermediate stop (index in route.stops)
navigator.onArrive { }                        // once, at the destination
navigator.onStateChange { state -> }
```

Each `on...` call replaces the previous handler of that kind (pass `null` to remove it), and the
navigator keeps it for its lifetime. Register handlers before `start`: the first progress and
upcoming maneuver are published synchronously inside it, so UI has data before the first fix.
Handlers run synchronously, in the engine's order: for example `rerouteFailure` is already set
when the `onStateChange` that follows a failed reroute runs.

## Progress, maneuvers & locations

`RouteProgress`, published on every location update:

```kotlin
progress.distanceRemaining            // metres to the destination
progress.durationRemaining            // seconds
progress.expectedArrival              // Date (ETA)
progress.distanceTraveled             // metres along the route
progress.fractionTraveled             // 0..1
progress.upcomingManeuver             // Maneuver?: the next one ahead (the arrival after the last turn)
progress.distanceToUpcomingManeuver   // metres
progress.followingManeuver            // Maneuver?: set only when it follows closely ("...then turn right")
progress.stepIndex                    // index of the maneuver most recently passed
progress.currentStep                  // that Maneuver: the stretch being traveled
progress.currentStreet                // String?
progress.location                     // NavigationLocation
progress.route                        // NavigationRoute
```

`Maneuver`, one instruction placed on the route:

```kotlin
maneuver.kind                  // DEPART / TURN / CONTINUE / ROUNDABOUT / UTURN / WAYPOINT / ARRIVE
maneuver.direction             // STRAIGHT, SLIGHT_LEFT / LEFT / SHARP_LEFT, SLIGHT_RIGHT / RIGHT / SHARP_RIGHT, UTURN
maneuver.direction.angle       // degrees: negative = left, positive = right, 0 = straight
maneuver.street                // String?: null for unnamed roads
maneuver.instruction           // SDK-generated, in YarrowMaps.language: "Поверните налево на Sayxun shoh ko‘cha"
maneuver.instruction(language = "en")   // "Turn left onto Sayxun shoh ko‘cha"
maneuver.shortInstruction      // without the street: "Поверните налево" (also shortInstruction(language))
maneuver.materialSymbolName    // a Material Symbols icon for the arrow: "turn_left"
maneuver.symbolName            // the iOS SDK's SF Symbol: "arrow.turn.up.left"
maneuver.serverInstruction     // the backend's own text, unmodified (mixed languages, "the road" placeholders)
maneuver.coordinate            // where on the route it happens
maneuver.distanceFromStart     // metres from the route start
maneuver.distance              // length of the stretch after it, metres
maneuver.expectedTravelTime    // seconds for that stretch
maneuver.index                 // position in route.maneuvers (also the `id`)
maneuver.stopIndex             // Int?: for WAYPOINT, the stop's index in route.stops
maneuver.stopNumber            // Int?: its number in instructions (stopIndex + 1), null when the trip has one stop
```

Prefer `instruction` over `serverInstruction` in UI: the SDK builds it from the structured fields,
so it is in one language and never says "the road". For a notification or widget, hand over
plain values: `materialSymbolName` (`Maneuver.materialSymbolName(kind, direction)` for a kind
and direction alone), the street, `shortInstruction` and `NavigationFormatter` text.

| Maneuver | `materialSymbolName` | `symbolName` (iOS) |
|---|---|---|
| depart, continue, straight | `arrow_upward` | `arrow.up` |
| slight left / right | `north_west` / `north_east` | `arrow.up.left` / `arrow.up.right` |
| left / right | `turn_left` / `turn_right` | `arrow.turn.up.left` / `arrow.turn.up.right` |
| sharp left / right | `south_west` / `south_east` | `arrow.down.left` / `arrow.down.right` |
| U-turn (loops left) | `u_turn_left` | `arrow.uturn.down` |
| roundabout (counter-clockwise) | `replay` | `arrow.counterclockwise` |
| intermediate stop | `pin_drop` | `mappin.and.ellipse` |
| arrival | `sports_score` | `flag.checkered` |

`NavigationLocation`, a device fix matched against the route:

```kotlin
location.coordinate            // snapped onto the route while on it, the raw fix otherwise: draw this
location.rawCoordinate         // the device fix
location.course                // degrees from north: route bearing while snapped, device course otherwise
location.speed                 // m/s (0 when unknown)
location.horizontalAccuracy    // metres
location.timestamp             // Date
location.isOnRoute             // whether `coordinate` is snapped
location.distanceFromRoute     // metres between the raw fix and the route
location.distanceAlongRoute    // metres from the route start (the last on-route value while off it)
```

`NavigationFormatter` formats for display, in `YarrowMaps.language` unless one is given:

```kotlin
NavigationFormatter.distance(1_200.0)             // "1,2 км" ("1.2 km" in English)
NavigationFormatter.duration(65.0 * 60)           // "1 ч 5 мин"
NavigationFormatter.time(progress.expectedArrival) // "14:35" ("2:35 PM" in English)
NavigationFormatter.speed(location.speed)         // "42 км/ч"
```

## Multi-stop trips

A route through intermediate stops (A -> stop 1 -> ... -> B) is navigated as one trip:

```kotlin
// Route and start in one go (origin: the device location unless `from` is given):
navigator.start(to = home, via = listOf(shop, school), profile = RouteProfile.CAR)

// Or plan first (e.g. show it on the map), then drive the same Route:
val route = RoutingManager().route(from = here, via = listOf(shop, school), to = home)
controller.drawRoute(route)
navigator.start(route, profile = RouteProfile.CAR)

navigator.onStopReached { index -> showToast("Stop ${index + 1} reached") }   // 0 -> shop, 1 -> school
navigator.nextStopIndex.value                         // 0, then 1, then null
navigator.remainingStops                              // [shop, school] -> [school] -> []
navigator.distanceToNextStop                          // metres along the route, null without a next stop
```

- **Stops on the route.** `NavigationRoute.stops` are the requested stop points; `stopDistances`
  says where the route reaches each: the stop snapped onto the polyline, in order, near where
  the route's waypoint step puts it (so a road driven twice, out to a stop and back, places it
  on the right pass). Each stop is a `WAYPOINT` maneuver there, read "Промежуточная точка 2" /
  "2-oraliq nuqta" / "Stopover 2" (the number only when there are several stops). A `Route` whose
  `waypoints` list stops but whose steps don't mark them (e.g. built by hand) gets the stop
  maneuvers inserted at the snapped points.
- **Reaching a stop**: on the route, within `arrivalThreshold` of it or once driven past it (a
  stop passed between two fixes still counts); off the route (a car park beside it), within
  `arrivalThreshold` of the stop, as requested or as snapped. The navigator speaks "Вы прибыли в
  промежуточную точку 2" once (with "..., затем развернитесь" when the route turns back there),
  advances `nextStopIndex`, then calls `onStopReached` once and keeps navigating. The handler may
  call `stop()` or `start` again: nothing more of the old session runs after that. Only the
  destination ends the trip, so a round trip (home -> shop -> home) does not arrive at its start.
- **Missing a stop.** When the user misses the turn to a stop (up a side street) and goes on
  along the route, the stop is not reached: it stays `nextStopIndex`, its prompts are skipped,
  and a reroute leads back to it. With `rerouteEnabled` off it stays next until the user comes
  back to it.
- **Progress** stays about the final destination: distance, time and ETA of the whole remaining
  trip. `distanceToNextStop` gives the distance to the next stop.
- **Rerouting** goes from the current position through the stops not reached yet to the
  destination: a reroute never skips a stop. The new `NavigationRoute` keeps the stops already
  reached at the front of `stops` (with distance 0), so indices and numbers stay the same for
  the whole trip. A response is taken only if it reaches every stop ahead within 1 km of where
  the current route reaches it. If a stop is reached while a request is in flight, that answer
  is dropped and a new one is requested at once.
- **Limits**: up to 8 stops (`RoutingManager.MAX_WAYPOINTS` = 10 waypoints), visited in the given
  order.

## Location sources

`Options.locationSource` picks where fixes come from:

```kotlin
// Device GPS (default): the fused location provider, high accuracy, one fix per second.
NavigationManager(context, Options(locationSource = LocationSource.Device))

// Simulation: drives the route for demos, QA and the emulator.
NavigationManager(Options(locationSource = LocationSource.Simulation(speedMultiplier = 2.0)))

// Manual: you feed fixes, e.g. from a location client you already own, or a recorded track.
val navigator = NavigationManager(Options(locationSource = LocationSource.Manual))
navigator.start(route)
navigator.update(location)            // android.location.Location; accepted with any source

// Custom provider:
class MyProvider : NavigationLocationProvider {
    override var locationHandler: ((Location) -> Unit)? = null   // set by the navigator: call it with every fix
    override var failureHandler: ((YarrowError) -> Unit)? = null // call it when you can't deliver locations
    override var lastLocation: Location? = null
    override fun startUpdating() { ... }
    override fun stopUpdating() { ... }
    override fun routeDidChange(route: NavigationRoute) { ... }   // optional: start / reroute
    override val locationIssue: NavigationLocationIssue? get() = ...   // optional: why you called failureHandler
}
NavigationManager(Options(locationSource = LocationSource.Custom(MyProvider())))
```

- **Simulation** (`SimulatedLocationProvider`) emits about one fix per second along the route, at
  each stretch's expected speed from the backend durations times `speedMultiplier`, slowing for
  turns, and continues from its current position after a reroute; it never leaves the route. It
  needs a real route: with `start(to)` pass `from`, otherwise the origin is the device GPS. For
  another interval: `LocationSource.Custom(SimulatedLocationProvider(speedMultiplier = 2.0,
  updateInterval = 0.5))`.
- **Manual / custom** fixes are ignored when they have no accuracy, the coordinate is invalid, or
  they are older (`Location.time`) than the previous fix. Set `accuracy` and `time` on the
  `Location`s you feed; set `speed` and `bearing` only when known (a missing speed is estimated
  from consecutive fixes). A custom provider's `lastLocation` is used as the origin of `start(to)`
  without `from`.
- `DeviceLocationProvider(context, profile, allowsBackgroundUpdates)` and
  `SimulatedLocationProvider(speedMultiplier, updateInterval, keepsRunningInBackground)` are
  public, so you can wrap them or pass them as a custom source.

## Off-route detection & rerouting

Each fix is snapped onto the route within the distance the user can plausibly have covered since
the last match, against the direction of travel (the last matched direction when the device is
too slow to report a course), so a car waiting at a light on a U-turn route stays on its own
carriageway. A jump to a distant part of the route is accepted only once a second fix confirms it.
Fixes less accurate than 100 m (cell / Wi-Fi positions, approximate location) are ignored.

A fix counts as **off route** when it is farther from the line than the threshold
(`offRouteThreshold`, or per mode car 45 m / bicycle 35 m / foot 30 m), widened automatically when
GPS accuracy is poor. Leaving is confirmed by at least two consecutive fixes over two seconds, or
at once when the fix is more than three times the threshold away. Driving the route the **wrong
way** for about 50 m also triggers a reroute, and so does going on past a stop not reached.
Until the first fix matches the route, heading towards its start (from a courtyard or car park,
within ~200 m and not moving away) is not a detour.

When the user leaves the route, the navigator:

1. sets `isOffRoute`, calls `onOffRoute`, and switches to `REROUTING`;
2. requests a new route from the current position to the same destination with the same profile,
   through the stops not reached yet, at most once every 8 s (also right after a successful
   reroute when the user is still off the new route);
3. on success replaces `route` (new `id`), speaks "Маршрут перестроен", calls `onReroute`, and
   returns to `NAVIGATING`. A response that does not start within 1 km of the position or end
   within 1 km of the destination (the out-of-coverage stub) is not taken: it fails as no route;
4. on failure sets `lastError` and `rerouteFailure`, returns to `NAVIGATING`, calls
   `onRerouteFailed`, and retries on later fixes while the user is still off route. The first
   failure of a streak is spoken once ("Не удалось перестроить маршрут"); the retries are silent.

| `RerouteFailure` | Cause |
|---|---|
| `OFFLINE` | the routing service can't be reached: no connection, timeout, host unreachable (any `YarrowError.Network`) |
| `NO_ROUTE` | no route from here: outside routing coverage (`YarrowError.OutsideCoverage`, or `NoResults`) |
| `OTHER` | a server error or an unreadable response |

`rerouteFailure` is cleared when a reroute succeeds, the user is back on the route (or, after a
failed wrong-way / requested reroute, drives on along it), on arrival and on `start` / `stop()`.
If the user gets back onto the route before the new one arrives, the request is cancelled and
the current route is kept. `navigator.reroute()` requests a new route from the latest fix right
away. With `rerouteEnabled = false` the navigator only reports (`isOffRoute`, `onOffRoute`).

## Arrival

The destination counts as reached when the distance remaining along the route drops to
`arrivalThreshold` (20 m) after the arrival has become the upcoming maneuver (one fix snapping
onto the route's last stretch cannot end the trip early), or, near the end of the route or while
off it, when the straight-line distance to the destination does. The navigator switches to
`ARRIVED`, speaks the arrival prompt and calls `onArrive` once. Guidance is over, so the session
no longer needs the background, location updates get cheaper and the screen-on flag is released;
locations keep updating until you call `stop()`. On a multi-stop trip arrival needs every stop
behind.

## Voice guidance

Voice prompts are on by default. Each maneuver gets at most two: an early one with the distance
("Через 300 метров поверните налево", for a car 250 to 1 000 m out) and one at the turn, timed
from the current speed. A turn right behind the next one is chained ("Поверните налево, затем
поверните направо"). The start, a reroute, a failed reroute (once per streak), each stop
reached and the arrival are announced too.

```kotlin
navigator.setVoiceMuted(true)                    // mute / unmute (prompts still reach onPrompt)
navigator.options.voiceGuidanceEnabled = false   // no prompts at all, from the next start

val voice = navigator.voice                      // VoiceGuidance
voice.language = "ru"                            // "ru" / "uz" / "en"; null (default) follows YarrowMaps.language
voice.rate = 1.0f                                // TextToSpeech rate; 1.0 keeps the system setting
voice.volume = 1f
voice.onPrompt = { text -> captions = text }     // every prompt's text, spoken or muted
voice.managesAudioSession = true                 // ducking audio focus while prompts play (default)
voice.speak("Test prompt")                       // speak any text now (interrupt = true by default)
voice.stopSpeaking()
```

Mute through `navigator.setVoiceMuted(...)` (`voice.isMuted` is read-only), so the published
`isVoiceMuted` and any mute button stay in sync.

- **Speech** uses `android.speech.tts.TextToSpeech` with navigation-guidance audio attributes, so
  prompts play whatever the ringer mode. While prompts play the voice holds transient, ducking
  audio focus: music and podcasts duck and come back up when the queue drains. A prompt due
  while another app holds the audio (a phone call) is not heard; the next one plays as usual.
- **Languages and fallback.** Prompts are spoken by the best installed voice for the language
  (on-device before network voices, then the highest quality, then the regional `ru-RU` /
  `uz-UZ` / `en-US` tag). Without one for the language they fall back to Russian, then English,
  and the prompt text is generated in the language of the voice that speaks it, so Uzbek text is
  never read by a Russian voice; the on-screen instructions stay in the UI language. The
  installed voices are only known once a `TextToSpeech` engine has started, so the first prompts
  after the app starts wait for it (a few hundred milliseconds).
- **Your own TTS or captions.** Prompts reach `onPrompt` even while muted: mute the navigator and
  speak the text yourself. A muted voice starts no `TextToSpeech` engine, so its prompts are worded
  in the voice's language once the app has spoken before (the installed voices are known), and in
  the preferred language otherwise.
- The voice releases its `TextToSpeech` engine when the session ends. A `VoiceGuidance(context)`
  you create yourself is released with `shutdown()`.

## Host app requirements on Android

**Permissions.** The SDK's manifest declares `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION`;
the app requests them at runtime. Navigation never needs `ACCESS_BACKGROUND_LOCATION`. A library
cannot show the permission dialog itself, so either request the permission before starting, or
install a `LocationPermissionRequester` and the device source asks in context, at `start`:

```kotlin
class MainActivity : ComponentActivity() {
    private var answer: CompletableDeferred<Unit>? = null
    private val launcher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        answer?.complete(Unit)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DeviceLocationProvider.permissionRequester = object : LocationPermissionRequester {
            override suspend fun requestLocationPermission() {
                val result = CompletableDeferred<Unit>().also { answer = it }
                launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                result.await()                    // return only once the user has answered
            }
            // Android 12+: an approximate-only grant can be upgraded by asking for FINE again.
            override suspend fun requestPreciseLocation(purposeKey: String) = requestLocationPermission()
        }
    }

    override fun onDestroy() {
        DeviceLocationProvider.permissionRequester = null
        super.onDestroy()
    }
}
```

Without the permission, `lastError` becomes `YarrowError.LocationUnavailable` and `locationIssue`
`ACCESS_DENIED` (also when location is turned off on the device); `start(to)` without `from`
throws it. With only approximate location granted, the device source asks once for precise
location (through `requestPreciseLocation`, with `DeviceLocationProvider.temporaryFullAccuracyPurposeKey`,
`"Navigation"` by default) or reports `PRECISE_LOCATION_OFF`: kilometre-scale fixes cannot drive
guidance. Both clear as soon as a usable fix arrives (for example after the user changed the
permission in Settings and came back).

**With the screen off.** Android lets an app receive location updates without a visible activity
only from a foreground service of type `location`. The SDK starts no service (a library cannot
rely on the host's manifest); it publishes `navigator.needsBackgroundExecution`, `true` while the
trip should go on in the background: the device source runs with `allowsBackgroundLocationUpdates`,
a simulated drive runs, or a voice prompt (such as the arrival prompt) is still being spoken.
Without a service navigation still works while the app is visible, and never crashes.

Declare a service in the app's manifest:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

<application>
    <service
        android:name=".NavigationTripService"
        android:exported="false"
        android:foregroundServiceType="location" />
</application>
```

```kotlin
class NavigationTripService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, TRIP_CHANNEL_ID)   // create the channel first
            .setSmallIcon(R.drawable.ic_navigation)
            .setContentTitle(getString(R.string.navigating))
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        return START_NOT_STICKY
    }
}
```

Start it from the foreground when the trip starts (Android does not let a background app start
a location service), with the location permission granted, and stop it once the session no
longer needs the background:

```kotlin
val service = Intent(context, NavigationTripService::class.java)
ContextCompat.startForegroundService(context, service)
navigator.start(to = destination)

scope.launch {
    combine(navigator.state, navigator.needsBackgroundExecution) { state, needed ->
        state == NavigationManager.State.IDLE || (state == NavigationManager.State.ARRIVED && !needed)
    }.first { it }
    context.stopService(service)              // arrived and the arrival prompt said, or stopped
}
```

`DeviceLocationProvider.hostSupportsBackgroundLocation(context)` tells whether the manifest
declares such a service and its permissions. `allowsBackgroundLocationUpdates = false` opts out.

**Screen on.** `keepsScreenOn` (default `true`) adds `FLAG_KEEP_SCREEN_ON` to the window of the
activity the navigator was created with (when its `Context` is one) and of activities resumed
while navigating, and removes it again on arrival or `stop()`; a window the app already keeps on
is left alone. Several navigators share it, so replacing one with another never lets the screen
turn off mid-trip.

**Always call `stop()`** when the navigation screen goes away (a `DisposableEffect`, a ViewModel's
`onCleared`), not only from an End button: location updates, voice and the screen-on flag end
with the session.

## Current limitations

- **Maneuvers are placed by distance.** The backend's steps carry text and distances but no
  coordinates; the SDK scales the step total to the route geometry and snaps each turn to a
  nearby polyline vertex, which can be a few metres off where steps are very short.
- **No lanes, speed limits, roundabout exit numbers or live traffic**: the backend doesn't
  provide them; remaining time uses the backend's per-step durations.
- **Multi-stop routes are merged client-side** (one request per stretch): up to 8 stops, in the
  given order, no alternatives, and one failing stretch fails the route.
- **Coverage**: routing covers the Guliston / Syrdarya area (e.g. `40.4995, 68.7813`), not
  Tashkent. Outside it `start(to)` throws `YarrowError.OutsideCoverage`, and a reroute fails as
  `NO_ROUTE`. For QA elsewhere, route between two points inside the area with `from` and drive it
  with `LocationSource.Simulation`.
- **Uzbek speech** needs an Uzbek text-to-speech voice on the device; without one, Uzbek sessions
  speak Russian prompts (the on-screen text stays Uzbek).
- The map rendering of a session (route progress, puck, following camera) and the drop-in UI are
  not part of this engine: see [Navigation UI](navigation-ui.md).

## See also

- [Navigation UI](navigation-ui.md) - the session on the map, and the drop-in Compose screen
- [Routing & Navigation](routing-and-navigation.md) - `RoutingManager`, the `Route` model, `RouteTracker`
- [Location & Tracking](location-and-tracking.md) - the map's user location
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading conventions
