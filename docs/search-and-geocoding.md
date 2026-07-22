# Search & Geocoding

Three managers cover discovery:

- `SearchManager` - POI search, autosuggest, place details, and forward geocoding over the gateway's `GET /api/search/`.
- `GeocodingManager` - coordinate to address and back, plus batch variants for data import.
- `TransitManager` - live bus arrivals for a stop.

All three are stateless and cheap: construct them where needed, no context or token argument.
They read the global configuration set by `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")`
(see [Getting Started](getting-started.md)). The primary API is `suspend`; the most common calls
also have callback overloads that deliver a [`YarrowResult`](error-handling.md) on the main thread.

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.model.YSuggestion
import uz.yarrow.map_sdk.service.BusArrival
import uz.yarrow.map_sdk.service.GeocodingManager
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.service.SearchManager
import uz.yarrow.map_sdk.service.SearchOptions
import uz.yarrow.map_sdk.service.TransitManager
```

## SearchManager

| Function | Returns | Notes |
|---|---|---|
| `search(query, options)` | `YSearchPage` | Paged POI search with filters and facets |
| `searchInBounds(query, bounds, options)` | `YSearchPage` | `search` restricted to a `BBox` |
| `searchAlongRoute(query, route, corridorKm, limit)` | `List<YPlace>` | Results within a corridor around a route |
| `suggest(query, near, limit)` | `List<YSuggestion>` | Lightweight autocomplete projection |
| `placeDetail(id, isBusStop)` | `YPlace` | One place by id |
| `boundary(id)` | `List<Coordinate>` | Outer polygon ring; throws `YarrowError.NoResults` if none |
| `forwardGeocode(text, near)` | `YPlace?` | Best match for a free-form address, or `null` |

`search` and `placeDetail` also have callback overloads (see [Callback API](#callback-api)).

### POI search

```kotlin
val search = SearchManager()
val center = Coordinate(41.3111, 69.2797) // Tashkent

viewModelScope.launch {                   // any coroutine scope
    val page: YSearchPage = search.search("coffee", SearchOptions(near = center, radius = 3.0))
    page.total          // Int - total matches across all pages
    page.results        // List<YPlace>, distance-ranked around `near`
    page.aggregations   // YAggregations? - category/city/country/tag facets
}
```

`SearchOptions` (all fields optional; defaults shown):

| Field | Type | Default | Meaning |
|---|---|---|---|
| `near` | `Coordinate?` | `null` | Proximity bias center. Results are distance-ranked around it and `YPlace.distance` is populated |
| `radius` | `Double?` | `null` | Radius in km |
| `bbox` | `String?` | `null` | `"minLng,minLat,maxLng,maxLat"`; build one with `BBox.queryString` |
| `category` | `String?` | `null` | Category filter |
| `tags` | `List<String>?` | `null` | Tag filter; sent comma-joined |
| `city` | `String?` | `null` | City filter |
| `country` | `String?` | `null` | Country filter |
| `sortBy` | `String?` | `null` | Sort key passed through to the backend |
| `page` | `Int` | `1` | 1-based page number |
| `pageSize` | `Int` | `20` | Results per page |

A blank or whitespace-only query returns an empty page (`total = 0`) without a network request,
so it is safe to call on every keystroke.

Paging:

```kotlin
val first = search.search("coffee", SearchOptions(near = center))
if (first.total > first.pageSize) {
    val second = search.search("coffee", SearchOptions(near = center, page = 2))
}
```

Facets, when the backend returns them, arrive as `YAggregations` buckets:

```kotlin
page.aggregations?.categories?.forEach { bucket ->
    println("${bucket.name}: ${bucket.count}")
}
// also: .cities, .countries, .tags
```

### Autosuggest

`suggest` is a reduced projection of `search` (one request, `pageSize = limit`), shaped for a
dropdown. Debounce input yourself; the SDK does not.

```kotlin
val suggestions: List<YSuggestion> = search.suggest("kof", near = center, limit = 8)
suggestions.forEach { s ->
    // s.id (place id), s.title (name), s.subtitle (formatted address), s.coordinate
}
```

### Place details & boundary

```kotlin
val place: YPlace = search.placeDetail(id = 47625)
```

Pass `isBusStop = true` for bus-stop places; it sets the `is_bus_stop` flag on the detail
request (`GET /api/search/{id}`):

```kotlin
val stop: YPlace = search.placeDetail(id = 1234, isBusStop = true)
```

`boundary` returns the outer ring of a place's polygon (a district, park, or building footprint)
from `GET /api/search/boundary/{id}`. It throws `YarrowError.NoResults` when the place has no
extractable ring, so treat that as "no boundary", not a failure:

```kotlin
try {
    val ring: List<Coordinate> = search.boundary(id = 47625)
    // draw with controller.addPolygon(...) - see Annotations & Overlays
} catch (e: YarrowError.NoResults) {
    // place has no polygon boundary
}
```

### Search within bounds

`searchInBounds` is `search` with the `bbox` option filled from a `BBox`. Pair it with the map's
visible region:

```kotlin
val visible: YSearchPage = search.searchInBounds("kafe", controller.visibleBounds)
controller.showPlaces(visible.results)
```

An extra `SearchOptions` argument carries the remaining filters; its `bbox` field is overwritten
by the `bounds` parameter.

### Search along a route

Results within `corridorKm` of the route's primary leg ("pharmacies on the way"). Implemented
client-side: one bounding-box search around the route, then a distance filter against the leg's
polyline. Search ranking order is preserved.

```kotlin
val route = RoutingManager().route(from = a, to = b)
val onTheWay: List<YPlace> = search.searchAlongRoute("apteka", route, corridorKm = 1.0, limit = 25)
controller.showPlaces(onTheWay)
```

Returns an empty list when the route has no legs.

### Forward geocoding (best match)

The single best-matching place for a free-form address string, or `null` when nothing matches:

```kotlin
val best: YPlace? = search.forwardGeocode("Amir Temur 1", near = center)
val coord: Coordinate? = best?.coordinate
```

For a candidate list instead of one winner, use `GeocodingManager.forward` below.

### Callback API

For callers without coroutines. Results are delivered on the main thread:

```kotlin
search.search("coffee", SearchOptions(near = center)) { result ->
    result
        .onSuccess { page -> render(page.results) }
        .onFailure { error -> show(error.message) }
}

search.placeDetail(id = 47625) { result -> /* ... */ }
```

## GeocodingManager

| Function | Returns | Notes |
|---|---|---|
| `reverse(coordinate)` | `YAddress` | Coordinate to address |
| `forward(text, near, limit)` | `List<YAddress>` | Address to candidates, best first |
| `batchForward(queries, near, maxConcurrent)` | `List<YPlace?>` | Bounded-concurrency import; failures are `null` |
| `batchReverse(coordinates, maxConcurrent)` | `List<YAddress?>` | Same, for coordinates |

`reverse` also has a callback overload.

### Reverse (coordinate to address)

Served by the GIS host (`POST gis.yarrow.uz/api/geocoding/`). Under the `GATEWAY_ONLY`
[fallback policy](configuration.md) it switches to the gateway's `GET /api/geocoding/address`
(with GIS kept as fallback). Either response shape resolves into one `YAddress`.

```kotlin
val geocoder = GeocodingManager()

val address: YAddress = geocoder.reverse(coord)
address.formatted    // single-line display string, never null
// components: street, building, city, district, region, country, fullAddress, coordinate

geocoder.reverse(coord) { result ->
    result.onSuccess { show(it.formatted) }
}
```

### Forward (address to candidates)

Layered on `SearchManager` (there is no dedicated forward endpoint): one search request, mapped
to the matching places' addresses, best match first. Places without an address are dropped.

```kotlin
val matches: List<YAddress> = geocoder.forward("Amir Temur 1", near = coord, limit = 10)
```

### Batch geocoding (data import)

Both batch calls fan out with bounded concurrency (default 4 in-flight requests). A failed item
yields `null` at its index instead of failing the batch, and the output list always aligns with
the input list:

```kotlin
val places: List<YPlace?> = geocoder.batchForward(addressStrings, maxConcurrent = 4)
val addresses: List<YAddress?> = geocoder.batchReverse(coordinates, maxConcurrent = 4)

addressStrings.zip(places).forEach { (query, place) ->
    if (place == null) log("no match: $query")
}
```

`batchForward` also accepts a shared `near` bias. Note the asymmetry: `batchForward` returns
places (`YPlace?`, full POI records), `batchReverse` returns addresses (`YAddress?`).

## Bus arrivals: `TransitManager`

Live arrival estimates for a bus stop (`GET /api/bus/{bus_id}`). Bus stops are places: find them
via search, read details with `placeDetail(id, isBusStop = true)`; the place id is the stop id.

```kotlin
val arrivals: List<BusArrival> = TransitManager().busArrivals(busStopId = 1234)
arrivals.forEach { show("${it.route}: ${it.minutesToArrival} min") }

TransitManager().busArrivals(1234) { result -> /* callback form */ }
```

The backend publishes no response schema for this endpoint yet, so `BusArrival` decodes
tolerantly: `route` and `minutesToArrival` are best-effort extractions from common key names,
and `raw` (`Map<String, JsonValue>`) always carries the full record. Read extra fields through
`JsonValue` accessors:

```kotlin
val direction: String? = arrival.raw["direction"]?.stringValue
// also: intValue, doubleValue, boolValue, arrayValue, objectValue
```

## Models

The Y-prefixed types live in `uz.yarrow.map_sdk.model`; the prefix keeps them from clashing
with your app's own `Place` / `Address` types. `BusArrival` is declared in
`uz.yarrow.map_sdk.service` next to `TransitManager`, and `JsonValue` in
`uz.yarrow.map_sdk.support`.

| Type | Key fields |
|---|---|
| `YPlace` | `id: Int`, `name`, `category: YPlaceCategory?`, `tags: List<String>`, `address: YAddress?`, `distance: Double?` (km from the `near` bias; `null` without one), `coordinate` (derived from `address`) |
| `YPlaceCategory` | `id: Int?`, `name: String?` |
| `YAddress` | `street`, `building`, `city`, `district`, `region`, `country`, `fullAddress`, `coordinate` (all nullable), `formatted` |
| `YSuggestion` | `id: Int`, `title`, `subtitle: String?`, `coordinate: Coordinate?` |
| `YSearchPage` | `total`, `page`, `pageSize`, `results: List<YPlace>`, `aggregations: YAggregations?` |
| `YAggregations` | `categories`, `cities`, `countries`, `tags` - each `List<YBucket>` |
| `YBucket` | `name: String`, `count: Int` |
| `BusArrival` | `route: String?`, `minutesToArrival: Int?`, `raw: Map<String, JsonValue>` |

Notes:

- `YPlace.coordinate` comes from the place's address; a place without an address has no
  coordinate, and `controller.showPlaces` skips such places.
- `YAddress.formatted` returns `fullAddress` when the backend supplied one, otherwise joins the
  non-empty components (region, district, city, street, building). It is never `null`, but can
  be an empty string for a fully blank address.

### `PlacePoint` (map taps, not search)

`PlacePoint` describes a base-map POI the user tapped, delivered through
[`controller.onPlaceTap`](map-and-camera.md); it is not returned by any search call. Fields:
`id`, `name`, `description`, `nodeType`, `address` (a plain string, not `YAddress`),
`phone: List<String>?`, `socials: PlaceSocials?` (facebook, instagram, telegram, whatsapp),
`website`, `rating: Float?`, `reviewsCount`, `workingHours`, `distance: Float?`.

## See also

- [Annotations & Overlays](annotations.md) - `showPlaces` for result markers, `addPolygon` for boundaries
- [Map & Camera](map-and-camera.md) - `visibleBounds`, `onPlaceTap`
- [Routing & Navigation](routing-and-navigation.md) - building the `Route` for `searchAlongRoute`
- [Configuration](configuration.md) - hosts and the fallback policy
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading rules
