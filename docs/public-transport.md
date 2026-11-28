# Public Transport: Stations, Vehicles & Arrivals

`TransitManager` serves public transport over the gateway's `/api/bus/...` endpoints: the bus-stop
catalogue, live vehicle positions and arrival predictions. It needs no signed-in user. Live
tracking currently covers the **Guliston** area; stops elsewhere are listed, but usually have no
route data or predictions.

Requires the SDK dependency (`io.github.inagamjanov:yarrow-map-sdk:2.0.0` from `mavenCentral()`)
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`.
See [Getting Started](getting-started.md).

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.TransitArrival
import uz.yarrow.map_sdk.model.TransitDirection
import uz.yarrow.map_sdk.model.TransitRoute
import uz.yarrow.map_sdk.model.TransitStation
import uz.yarrow.map_sdk.model.TransitStationArrivals
import uz.yarrow.map_sdk.model.TransitVehicle
import uz.yarrow.map_sdk.service.TransitManager
```

## API surface

All functions are `suspend` and throw a [`YarrowError`](error-handling.md) on failure; each one also
has a callback overload that delivers a `YarrowResult` on the main thread.

| Function | Returns | Endpoint |
|---|---|---|
| `stations(forceRefresh = false)` | `List<TransitStation>` | `GET /api/bus/stations` (cached) |
| `stations(near, radius = 500.0)` | `List<TransitStation>` | cached catalogue, filtered on the device |
| `stations(bounds)` | `List<TransitStation>` | cached catalogue, filtered on the device |
| `station(near, named = null, within = 60.0)` | `TransitStation?` | cached catalogue, filtered on the device |
| `vehicles(routeId = null)` | `List<TransitVehicle>` | `GET /api/bus/vehicles[?route_id=]` |
| `arrivals(atStation)` | `TransitStationArrivals` | `GET /api/bus/stations/{id}/` |
| `arrivalsForBus(busId)` | `List<TransitArrival>` | `GET /api/bus/{bus_id}` (experimental) |

```kotlin
val transit = TransitManager()

viewModelScope.launch {
    try {
        // Stops, from the cached nationwide catalogue (see below)
        val all: List<TransitStation> = transit.stations()
        val nearby = transit.stations(near = userCoord, radius = 500.0)   // meters, nearest first
        val visible = transit.stations(bounds = visibleBox)               // stops inside a BBox
        val stop = transit.station(near = place.coordinate!!, named = place.name)   // the catalogue
                                                                          // stop for a searched / tapped stop
        nearby[0].id; nearby[0].name; nearby[0].coordinate; nearby[0].routeIds

        // Arrival board of one stop
        val board: TransitStationArrivals = transit.arrivals(atStation = nearby[0].id)
        for (arrival in board.arrivals) {                                 // soonest first
            val route: TransitRoute? = board.route(arrival)              // number, name, terminals
            show("${arrival.routeNumber ?: "?"} in ${arrival.etaMinutes} min")   // eta: seconds from board.updatedAt
        }
        board.station       // TransitStation?: null when the stop's position is unusable
        board.routes        // List<TransitRoute>
        board.message       // String?: e.g. "No upcoming vehicles..." when arrivals is empty

        // Live vehicles: poll for movement; null = every route, an unknown route gives []
        val buses: List<TransitVehicle> = transit.vehicles(routeId = 3015)
        buses[0].coordinate; buses[0].heading; buses[0].routeNumber; buses[0].plateNumber; buses[0].direction
    } catch (e: YarrowError) {
        // e.g. YarrowError.Http(404, "Station ... was not found") for an unknown stop
    }
}

transit.stations(near = userCoord) { result -> result.onSuccess { show(it) } }   // callback form
```

## Stop catalogue and caching

The backend publishes one nationwide list of about 15,000 stops (about 2 MB, uncompressed) and
offers no area filter. `stations()` downloads it once and keeps it in memory for
`TransitManager.STATION_CACHE_LIFETIME` (600 seconds).

- The cache is shared by every `TransitManager` and keyed by the configured gateway, so
  reconfiguring the SDK to another backend never serves the previous backend's stops.
- Concurrent first calls share one download. A caller whose coroutine is cancelled stops waiting
  at once, while the download continues for the other callers; it is cancelled only when no caller
  is left.
- A failed download is not cached, and neither is an empty station list: the next call asks again.
  An empty refresh does not evict a good list.
- `stations(near, radius)`, `stations(bounds)` and `station(near, named, within)` filter the
  cached list on the device. `stations(forceRefresh = true)` downloads it again.
- Stops with impossible positions (live rows carry latitudes like `6.4e15`) are dropped.

**Distances.** `radius` and `within` are in **meters** (while `SearchOptions.radius` is in km), and
are measured on the WGS-84 ellipsoid, like iOS. `TransitArrival.remainingDistance` is in meters.

**Search ids are not station ids.** A bus stop found by search (stop "Uchrashuv": search id 290991)
has a different id in the transit catalogue (station 36979). Resolve it with
`station(near = place.coordinate, named = place.name)`: among the stops within `within` meters, one
whose name matches wins (case, punctuation and a trailing "bekati" / "остановка" are ignored);
otherwise the nearest; `null` when no stop is that close.

## Arrival boards

`arrivals(atStation)` returns a `TransitStationArrivals`:

| Field | Type | Notes |
|---|---|---|
| `station` | `TransitStation?` | `null` when the backend omits the stop or sends it without a usable position; the rest of the board is still that of the stop you asked for |
| `arrivals` | `List<TransitArrival>` | Soonest first; equal ETAs keep the backend's order. Empty when nothing is on the way |
| `routes` | `List<TransitRoute>` | For a stop without route data the backend currently lists every tracked route, so prefer `station.routeIds` when it is non-empty |
| `message` | `String?` | A server note in English, e.g. "No upcoming vehicles are currently available for this station." |
| `updatedAt` | `Instant?` | When the predictions were computed; `TransitArrival.eta` counts from here |

`board.route(arrival)` looks up the arrival's route on the board. An unknown stop throws
`YarrowError.Http(404, "Station ... was not found")`.

| `TransitArrival` | Type | Notes |
|---|---|---|
| `routeId`, `routeNumber` | `Int?`, `String?` | `routeNumber` is the number shown on the bus (`"13"`) |
| `vehicleId`, `plateNumber` | `String?` | `vehicleId` matches `TransitVehicle.id` |
| `eta` | `Double` | Seconds until arrival, within `0..86_400`: an overdue vehicle reads as `0`, and a row with an ETA beyond a day is treated as corrupt and skipped |
| `etaMinutes` | `Int` | Whole minutes as the backend rounds them (up), for display |
| `remainingDistance` | `Double?` | Meters left to the stop |
| `direction` | `TransitDirection?` | See below |
| `vehicleCoordinate`, `vehicleRecordedAt` | `Coordinate?`, `Instant?` | Where the vehicle was when the prediction was made |
| `confidence` | `Double?` | The backend's confidence, `0..1` |
| `stationId`, `stationName` | `Int?`, `String?` | `null` on a station board; set on `arrivalsForBus` rows when the backend names the stop |

## Live vehicles

`vehicles(routeId)` returns live positions, never cached; poll it for movement (the backend
refreshes positions every few seconds). `null` asks for every route; an unknown route yields `[]`.

| `TransitVehicle` | Type | Notes |
|---|---|---|
| `id` | `String` | The GPS tracker's id, stable per vehicle (the plate when no tracker id is sent) |
| `plateNumber` | `String?` | e.g. `"20069YAA"` |
| `routeId`, `routeNumber` | `Int?`, `String?` | `routeNumber` is the number shown on the bus |
| `coordinate` | `Coordinate` | Rows without a usable position are dropped |
| `heading` | `Double?` | Course over ground, `0 until 360` degrees clockwise from north; `null` when not reported (typically while stationary) |
| `direction` | `TransitDirection?` | See below |
| `isInService` | `Boolean` | `is_on_line`; vehicles that don't report it count as in service |
| `capacity`, `passengerCount` | `Int?` | `passengerCount` `0` is common and may mean "not counted" |
| `distanceTravelled` | `Double?` | `distance_meters`; looks like the distance covered this shift |
| `recordedAt`, `receivedAt` | `Instant?` | Tracker timestamps arrive in Tashkent local time with no zone marker and are converted |

**Direction.** `TransitDirection` is an open set of raw values, so a value the backend adds later
still decodes: `TransitDirection.TOWARDS_LAST_TERMINAL` (`KPP1_TO_KPP2`, seen live) and
`TransitDirection.TOWARDS_FIRST_TERMINAL` (`KPP2_TO_KPP1`, inferred from the naming). Compare by
value, or read `direction.rawValue`.

`TransitStation` has `id`, `code` (currently equal to `id`), `name` (as entered by the operator,
Latin or Cyrillic, not localized), `coordinate` and `routeIds`. `TransitRoute` has `id`, `number`,
`name` ("first terminal - last terminal"), `firstTerminal` (`kpp1`) and `lastTerminal` (`kpp2`).

## Arrivals of one bus (experimental)

`arrivalsForBus(busId)` reads `GET /api/bus/{bus_id}`. The endpoint has answered `502` "Bus service
unavailable" on every probe, so today it throws `YarrowError.Http(502, "Bus service unavailable")`.
Its response has never been seen: what `busId` identifies (a route or a vehicle) and the row shape
are guesses, decoded with the same tolerant rules as a station board. No prediction time is
returned, so `eta` has no reference point there (read it as "from about now"). The signature may
change once the endpoint works; `arrivals(atStation)` is the verified way to get predictions.

The original `busArrivals(busStopId)` call reads the same endpoint into raw `BusArrival` records
(`route`, `minutesToArrival`, `raw`). It keeps working but is deprecated in favour of
`arrivalsForBus` and `arrivals(atStation)`.

## On the map

Stops and live vehicles go on the map through four `YarrowMapController` extension functions in
`uz.yarrow.map_sdk.map`. They are built on [marker groups](annotations.md#marker-groups--clustering),
so they cluster, survive style and theme switches and report taps through `onGroupItemTap`:

```kotlin
import uz.yarrow.map_sdk.map.clearTransitStations
import uz.yarrow.map_sdk.map.clearTransitVehicles
import uz.yarrow.map_sdk.map.showTransitStations
import uz.yarrow.map_sdk.map.showTransitVehicles

scope.launch {                                               // a CoroutineScope you own
    controller.showTransitStations(transit.stations(bounds = controller.visibleBounds))   // clustered, built-in badge
    controller.showTransitVehicles(transit.vehicles(routeId = 3015))   // route numbers + heading pointer
}

controller.onGroupItemTap { groupId, item ->
    if (groupId != "yarrow-transit-stations") return@onGroupItemTap
    val stationId = item.userInfo["stationID"]?.toIntOrNull() ?: return@onGroupItemTap
    scope.launch { showBoard(transit.arrivals(atStation = stationId)) }
}

controller.clearTransitStations()
controller.clearTransitVehicles()
```

Full signatures:

```kotlin
fun YarrowMapController.showTransitStations(
    stations: List<TransitStation>,
    groupId: String = "yarrow-transit-stations",
    icon: Bitmap? = null,
    showTitles: Boolean = false,
    clustering: MarkerGroup.Clustering? = MarkerGroup.Clustering.STANDARD,
)
fun YarrowMapController.showTransitVehicles(
    vehicles: List<TransitVehicle>,
    groupId: String = "yarrow-transit-vehicles",
    icon: Bitmap? = null,
    showRouteNumbers: Boolean = true,
    clustering: MarkerGroup.Clustering? = null,
)
fun YarrowMapController.clearTransitStations(groupId: String = "yarrow-transit-stations")
fun YarrowMapController.clearTransitVehicles(groupId: String = "yarrow-transit-vehicles")
```

- **Tap data.** Station items (ids `"<groupId>-<station id>"`) carry `userInfo["stationID"]` and
  `["stationName"]`. Vehicle items (ids `"<groupId>-<vehicle id>"`) carry `userInfo["vehicleID"]`,
  plus `["routeID"]` and `["plateNumber"]` when known; their title is the route number.
- **Look.** By default stops are a 20 dp blue badge with a white bus, centred on the stop, clustered
  with the standard bubbles, without names (`showTitles = true` draws them; stop names are long and
  dense in city centres). Vehicles are a 22 dp green badge labelled with the route number
  (`showRouteNumbers = false` hides it), never clustered unless you pass a `clustering`. A custom
  `icon` replaces the badge: a stop icon is anchored at its bottom, a vehicle icon at its centre.
- **Heading pointer.** With the built-in vehicle badge, a vehicle's `heading` puts a pointer on it,
  quantized to 45°. It is drawn relative to the screen, so it is exact only while the map is
  north-up. A vehicle with no heading, or a NaN or infinite one, gets the plain badge. A custom
  `icon` has no pointer.
- **Refreshing.** Calling `showTransitVehicles` again with fresh `vehicles(routeId)` results moves
  the buses: reusing a `groupId` replaces the previous set in one pass. Use your own `groupId` to
  show several sets at once (say, two routes in different groups).
- The built-in badges are drawn in code at the screen density, once per process, so polling every
  few seconds redraws no bitmaps. A highlighted area's name pill
  ([Administrative Areas](admin-areas.md)) stays above them as they update.

## See also

- [Search & Geocoding](search-and-geocoding.md) - finding bus stops by name
- [Annotations & Overlays](annotations.md) - marker groups, clustering and `onGroupItemTap`
- [Error Handling](error-handling.md) - `YarrowError` cases, `YarrowResult`, coroutine conventions
