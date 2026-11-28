# Navigation UI: the map and the drop-in screen

The [navigation engine](navigation.md) (`NavigationManager`) has no UI of its own. This guide covers
what draws a session:

- **Navigation on the map**: `YarrowMapController.startNavigation` renders the route with its
  traveled part greyed out, the trip's start and stops, the destination pin, a navigation puck that
  glides along the route, and a camera that follows it (course-up, tilted) until the user pans away.
- **The drop-in UI**: Jetpack Compose components that observe a `NavigationManager`, up to a
  complete turn-by-turn screen in one call (`YarrowNavigationView`).

Everything here is main-thread only. Packages:

| Package | Contents |
|---|---|
| `uz.yarrow.map_sdk.map` | `startNavigation` / `stopNavigation` / `updateNavigationOptions`, `isNavigating`, `navigationCamera`, `NavigationCamera`, `NavigationCameraMode`, `NavigationMapOptions` |
| `uz.yarrow.map_sdk.navigation.ui` | `YarrowNavigationView`, `NavigationOverlay`, `ManeuverBanner`, `ManeuverList`, `ManeuverListItem`, `maneuverListItems`, `TripProgressBar`, `NavigationControls`, `RecenterButton`, `SpeedIndicator`, `SpeedBadge`, `ManeuverIcon`, `LocalYarrowDarkTheme` |

## Quick start: the whole screen

```kotlin
class TripViewModel(application: Application) : AndroidViewModel(application) {
    val navigator = NavigationManager(application)

    fun go(destination: Coordinate) = viewModelScope.launch {
        navigator.destinationName = "Chorsu"          // shown on arrival (optional)
        navigator.start(to = destination)              // routes from the device location
    }

    override fun onCleared() = navigator.stop()
}

@Composable
fun TripScreen(model: TripViewModel, onDone: () -> Unit) {
    YarrowNavigationView(model.navigator) {            // End / Done tapped (and confirmed)
        model.navigator.stop()
        onDone()
    }
}
```

`YarrowNavigationView` is a full-screen `YarrowMapView` rendering the session with `NavigationOverlay`
on top. Start the navigator before or after showing it: the map and the cards pick up the route and
progress as they are published, including reroutes. The map rendering ends when the composable
leaves the composition; stopping the navigator (location updates, voice) is yours, typically in
`onEnd`.

## Navigation on the map

`startNavigation` takes over the map until `stopNavigation()`: it clears a route drawn with
`drawRoute` / `addRoute`, hides the user-location dot (`hidesUserLocation`; the puck replaces it) and
follows the puck. The route line sits below the base map's street labels, the puck above everything,
and both survive style and theme switches like any other annotation. The trip's start keeps
`routeMarkerStyle`'s start ring for the whole trip, greyed as passed (in `traveledRouteColor`) and
left where the trip began after a reroute (`navigator.tripOrigin`; `showsOriginMarker = false` hides
it). The intermediate stops carry the numbered markers (over the start, under the destination pin):
in the marker colour while ahead, grey once reached.

```kotlin
YarrowMapView(Modifier.fillMaxSize()) { controller ->
    val camera = controller.startNavigation(navigator, NavigationMapOptions(
        routeColor = "#FE6D00",                 // the route ahead (hex)
        routeCasingColor = "#FFFFFF",
        traveledRouteColor = "#AEB4BE",         // the part behind the puck; null hides it (the start
                                                // and the stops reached keep this grey)
        routeWidth = 8.0,                       // dp
        puckImage = null,                       // Bitmap pointing up (north); null = the SDK arrow
        puckSize = 44.0,                        // dp
        showsDestinationMarker = true,
        showsOriginMarker = true,               // the trip's start, greyed as passed
        followingZoom = null,                   // null = by speed (closer when slow, wider when fast)
        followingPitch = 45.0,                  // tilt while following; 0 = flat
        courseUp = true,                        // rotate to the direction of travel; false = north up
        followingPadding = null,                // pixels; null = 300 dp top, 40 dp bottom
        overviewPadding = null,                 // pixels; null = 180 dp top, 230 dp bottom, 48 dp sides
        hidesUserLocation = true,
    ))                                          // all shown with their defaults
}

controller.isNavigating                         // Boolean
controller.navigationCamera                     // NavigationCamera? (the same object)
controller.updateNavigationOptions(newOptions)  // mid-session: padding, colours, puck ...
controller.stopNavigation()                     // map only: stop the navigator too
```

`MapPadding` values are pixels everywhere in the SDK, so the two paddings are too. Left `null` they
use the iOS SDK's defaults in dp, converted for the screen.

### Camera modes

`NavigationCamera.mode` is a `StateFlow<NavigationCameraMode>` (`onModeChange { }` for a listener):

```kotlin
camera.mode.value        // FOLLOWING / OVERVIEW / FREE
camera.follow()          // follow the puck again ("Recenter")
camera.showOverview()    // frame the rest of the route: flat, north up
camera.toggleOverview()  // overview -> following; following or free -> overview
```

- `FOLLOWING`: the puck is centred in the area inside `followingPadding`, the map rotated to the
  direction of travel and tilted. The puck glides between fixes along the route geometry and the
  camera moves with it every frame.
- `OVERVIEW`: the remaining route, puck to destination, framed inside `overviewPadding`. Reroutes
  re-frame it.
- `FREE`: **any pan, pinch, rotate, quick zoom, double tap or two-finger tap switches the camera to
  `FREE`** and leaves it where the user put it; the puck keeps moving. `RecenterButton` appears by
  itself in this state; `camera.follow()` resumes.

The moves into following and overview are animated (0.8 s, ease-in-out); a gesture, or any camera
call of the controller (`animateCamera`, `fitBounds`, ...), ends them where they are.

### Padding

While navigating, the renderer owns the camera padding:

- Make `followingPadding` cover your overlays. The puck sits at the centre of what is left, so a
  large top inset puts it low on the screen and shows more road ahead.
- Make `overviewPadding` clear the banner, the trip bar and the trailing control column.
- Don't call `setCameraPadding` during navigation; when your overlays change size (rotation, a sheet),
  pass new padding through `updateNavigationOptions`: it animates the change in without re-uploading
  the route. (`YarrowNavigationView` does all of this for its own overlay.)

`stopNavigation()` removes the layers and gives the map back: the user-location dot, the padding you
last set with `setCameraPadding` (or, if you never set one, the automatic inset of the system bars),
a flat north-up camera, and your user-tracking mode. Calling `startNavigation` again while navigating
keeps that original state for the eventual stop. It does **not** stop the `NavigationManager`: call
`navigator.stop()` as well. (`navigator.stop()` alone clears the route and puck from the map but
leaves the navigation camera in place.)

The layers are named like the iOS SDK's, bottom to top: `yarrow-nav-route-casing`,
`yarrow-nav-route-line` (both under the base map's first label layer), `yarrow-nav-origin`,
`yarrow-nav-stops`, `yarrow-nav-destination`, `yarrow-nav-puck`. A ruler (`setMeasurement`) stays
under the points.

## Drop-in UI

Compose components that observe a `NavigationManager`. Text follows `YarrowMaps.language`;
`accentColor: Color?` defaults to the SDK brand orange (`#FE6D00`). Cards are solid and adapt to light
and dark mode so they read over any base map; their text grows with the font scale up to the iOS
accessibility caps.

| Component | What it is |
|---|---|
| `YarrowNavigationView(navigator, modifier, styleMode, theme, mapOptions, accentColor, confirmsEnd, showsManeuverList, onEnd)` | The whole screen: a full-screen map rendering the session, with `NavigationOverlay` on top. The map's camera padding is fitted to the overlay it shows (portrait or side column, the system bars, the measured banner, controls and trip bar) and refitted when the size or text size changes; `mapOptions`' other fields apply mid-session. |
| `NavigationOverlay(navigator, camera, modifier, accentColor, showsSpeed, confirmsEnd, showsManeuverList, onEnd)` | All the chrome for a full-screen map: banner on top; under it the speed badge on the leading side, level with the mute button, and the controls on the trailing edge; Recenter bottom-leading; trip bar at the bottom (`showsSpeed = false` hides the speed). It pads itself with the safe drawing insets and has no background: touches between the components reach the map. On tablets and in landscape the cards narrow to a leading column. While `camera` is `null` the camera controls and Recenter are hidden. **Tapping the banner**, or pulling it down, opens the route's maneuvers (`ManeuverList`) in a panel in its place, down to the trip bar; a wide chevron along the banner's bottom edge says it opens (it nudges down twice when the banner first shows, unless animations are off). The panel ends in the same chevron turned up and closes with its x, a tap on its heading or chevron, or a pull up (`showsManeuverList = false` keeps the banner inert, without the chevron). |
| `ManeuverList(route, modifier, accentColor, destinationName, scrolls)` / `ManeuverList(navigator, modifier, accentColor, hidesPassedManeuvers, scrolls)` | Every maneuver of a route as a list: arrow tile, instruction, street, distance; intermediate stops (numbered) and the arrival as rows of their own. From a `NavigationRoute` (preview / planner) each row shows the distance from the previous maneuver; live from a `NavigationManager`, maneuvers behind are dimmed (or hidden), the next one is highlighted with the banner's distance and kept in view, the rest count down from the position, and a reroute replaces the rows. Rows have no background; `scrolls = false` drops the built-in scrolling for a container of your own (a sheet). |
| `ManeuverBanner(navigator, modifier, accentColor)` | The upcoming maneuver: arrow tile, distance, street and instruction, plus a "Then ..." strip for a closely following turn. Shows "Recalculating...", off-route, "Couldn't recalculate the route" with the `rerouteFailure` reason, arrival, and "Location unavailable" / "Precise location is off" (with a Settings button) states. |
| `TripProgressBar(navigator, modifier, accentColor, confirmsEnd, onEnd)` | ETA with an "Arrival" caption, time · distance left, and End (Done after arrival). End asks "End the route?" (End / Cancel dialog) while the trip is under way; `confirmsEnd = false` ends at once. Done, after arrival, never asks. Shows placeholders while location is unavailable. |
| `NavigationControls(navigator, camera, modifier, accentColor)` | Round buttons: mute / unmute (hidden when voice guidance is off), and following / overview. |
| `RecenterButton(camera, modifier, accentColor)` | A "Recenter" capsule, shown only while the camera isn't following. |
| `SpeedIndicator(navigator, modifier, accentColor, maxSpeed)` | A round speedometer: the current speed in whole km/h ("52" over "км/ч") inside a 250 degree gauge arc (open at the bottom, where the unit sits) that fills with the accent towards `maxSpeed`; `null` follows the travel mode: 120 by car, 40 by bicycle, 12 on foot. The digits roll and the arc eases between readings. Reads 0 below walking pace; hidden when not navigating. |
| `SpeedBadge(speed, modifier, accentColor, diameter, maxSpeed, surface)` | The same speedometer for any speed source (m/s; `null` hides it), e.g. a browse map fed by your own location client. `maxSpeed` (km/h, default `SpeedBadge.DEFAULT_MAX_SPEED` = 120) fills the arc; `diameter` defaults to `SpeedBadge.DEFAULT_DIAMETER` (58 dp). `surface`: `CARD` (default: the navigation cards' solid surface), `MATERIAL` (translucent, hairline, soft shadow) or `PLAIN` (none: put your own behind it). |
| `ManeuverIcon(maneuver, modifier, color)` / `ManeuverIcon(kind, direction, modifier, color)` | The maneuver arrow, drawn from paths; fills (square) whatever size you give it. |

`onEnd` is called when End / Done is tapped (and, for End, confirmed): stop the navigator and
dismiss your screen there.

### Over your own map

```kotlin
var camera by remember { mutableStateOf<NavigationCamera?>(null) }
Box(Modifier.fillMaxSize()) {
    YarrowMapView(Modifier.fillMaxSize()) { controller ->
        camera = controller.startNavigation(navigator, NavigationMapOptions(
            followingPadding = MapPadding(top = 900, bottom = 360),   // pixels: clear your cards
        ))
    }
    NavigationOverlay(navigator, camera) {
        navigator.stop()
        onDone()
    }
}
```

Compose your own layout from the parts:

```kotlin
Box(Modifier.fillMaxSize()) {
    YarrowMapView(Modifier.fillMaxSize()) { camera = it.startNavigation(navigator) }
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 12.dp)) {
        ManeuverBanner(navigator, accentColor = Color(0xFF3F51B5))
        Spacer(Modifier.weight(1f))
        camera?.let { RecenterButton(it) }
        TripProgressBar(navigator) { navigator.stop(); onDone() }
    }
}
```

### Route preview steps

The steps of a route before starting, as a list or as rows for a layout of your own:

```kotlin
val option = NavigationRoute(response, leg = leg, profile = RouteProfile.CAR)
ManeuverList(route = option, accentColor = Color(0xFFFE6D00), destinationName = place.name)   // scrolls
ManeuverList(route = option, scrolls = false)                                                 // in your column

val rows = option.maneuverListItems(destinationName = place.name)   // List<ManeuverListItem>
rows[1].title          // "Поверните налево"
rows[1].detail         // "Sayxun shoh ko‘cha" (street; the destination name on the arrival row)
rows[1].distance       // metres from the previous maneuver (`showsDistance`: not for the departure)
rows[1].status         // AHEAD in a preview; PASSED / NEXT / AHEAD in a live list
rows[1].maneuver       // kind / direction for ManeuverIcon, stopNumber for a stop
response.maneuverListItems(leg = leg, profile = RouteProfile.CAR)   // straight from a Route (empty if unusable)
```

### Appearance

- **Light and dark.** The cards follow `isSystemInDarkTheme()`. When your app's theme differs from
  the system's, provide it:
  `CompositionLocalProvider(LocalYarrowDarkTheme provides appIsDark) { YarrowNavigationView(...) }`.
  Pass the map's `theme` (`MapTheme.DARK`) to `YarrowNavigationView` as well.
- **Text size.** Text scales with the user's font scale, capped where the iOS components cap Dynamic
  Type: the banner, trip bar and Recenter at 1.65x, the maneuver list at 1.94x. At large sizes the
  trip bar stacks its summary over the button.
- **Layout.** A window at least 600 dp wide (tablets) or under 480 dp tall (a phone in landscape)
  gets the side column: banner, speed, Recenter and trip bar in a 400 dp leading column, controls
  at the trailing edge.

## Host app requirements on Android

- **Edge to edge.** `YarrowNavigationView` fills the window: the map extends under the system bars,
  and the cards stay inside the safe drawing insets (`WindowInsets.safeDrawing`; insets a parent
  already consumed are respected). Call `enableEdgeToEdge()` in the activity for the full-screen look.
- **Location.** The engine needs the location permission for the device source (see
  [Host app requirements](navigation.md#host-app-requirements-on-android)). When locations stop, the
  banner shows "Location unavailable" or "Precise location is off" with a Settings button: it opens
  the app's settings page, or the device's location settings when only the location switch is off.
- **With the screen off**, guidance needs your foreground service (see
  [navigation.md](navigation.md#host-app-requirements-on-android)); the map and cards simply stop
  drawing in the background and catch up with the latest fix when the app comes back.
- **Always stop the navigator** when the navigation screen goes away (a `DisposableEffect`, a
  ViewModel's `onCleared`), not only from `onEnd`.

## Current limitations

- **The puck can trail the camera by a frame.** MapLibre Android 11.8 updates a GeoJSON source
  asynchronously (the iOS SDK moves the puck through a synchronous source), so at speed the puck can
  sit a dp or two behind the centre of the following camera for a frame.
- **Icons are Material icons** (`warning`, `wifi_off`, `volume_up`, `route`, ...), the closest to the
  iOS SDK's SF Symbols; the maneuver arrows themselves are the same vector geometry on both. Text
  uses the system font, and the SDK's bundled rounded face where iOS uses SF Pro Rounded.
- **Soft shadows need Android 9 (API 28)**; older versions draw elevation shadows.
- The backend's limits apply to the UI too: no lanes, speed limits or live traffic (see
  [navigation.md](navigation.md#current-limitations)).

## Sample app

The sample app's catalog has a **Navigation > Simulated trip** demo (`app/.../NavigationDemo.kt`): a
route across Guliston (routing covers the Guliston / Syrdarya area, not Tashkent) driven by
`LocationSource.Simulation` at twice the expected speed on `YarrowNavigationView`, with voice
prompts. Without routing (no access token, offline) it drives a built-in route so the screen can
still be tried.

## See also

- [Navigation](navigation.md) - `NavigationManager`, the engine this UI draws
- [Map & Camera](map-and-camera.md) - `YarrowMapView`, `YarrowMapController`, camera padding
- [Routing & Navigation](routing-and-navigation.md) - `RoutingManager`, the `Route` model
- [Annotations & Overlays](annotations.md) - `RouteMarkerStyle` (the start ring, stop markers and destination pin), the ruler
