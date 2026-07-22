# Search & Geocoding

Two managers cover discovery: `SearchManager` (POI search on the gateway) and `GeocodingManager`
(address ↔ coordinate). Both are lightweight — create them where needed; they read the global
token. The primary API is `suspend`; common calls also have callback overloads delivering a
[`YarrowResult`](error-handling.md).

## SearchManager

### POI search

```kotlin
val search = SearchManager()

val page: YSearchPage = search.search("кофе", SearchOptions(near = userCoord))
page.total          // Int
page.results        // List<YPlace>
page.aggregations   // YAggregations? — category / city / country / tag facets

// Paging:
val next = search.search("кофе", SearchOptions(near = userCoord, page = 2, pageSize = 20))
```

`SearchOptions`:

| Field | Meaning |
|---|---|
| `near: Coordinate?` | Bias center — results are distance-ranked and `YPlace.distance` is filled |
| `radius: Double?` | km |
| `bbox: String?` | `"minLng,minLat,maxLng,maxLat"` (or `BBox.queryString`) |
| `category`, `tags`, `city`, `country`, `sortBy` | Filters |
| `page`, `pageSize` | Paging (defaults 1 / 20) |

### Autosuggest

```kotlin
val suggestions: List<YSuggestion> = search.suggest("kof", near = userCoord, limit = 8)
// YSuggestion: id, title, subtitle (formatted address), coordinate
```

### Place details & boundary

```kotlin
val place: YPlace = search.placeDetail(id = 47625)
val ring: List<Coordinate> = search.boundary(id = 47625)   // outer polygon ring; NoResults if none
```

### Search within bounds

```kotlin
val visible = search.searchInBounds("kafe", controller.visibleBounds)
```

### Search along a route (corridor)

Results within `corridorKm` of the route's primary leg — "pharmacies on the way":

```kotlin
val route = RoutingManager().route(from = a, to = b)
val onTheWay: List<YPlace> = search.searchAlongRoute("аптека", route, corridorKm = 1.0, limit = 25)
controller.showPlaces(onTheWay)
```

### Forward geocoding (best match)

```kotlin
val best: YPlace? = search.forwardGeocode("Amir Temur 1", near = userCoord)
```

### Callback overloads

```kotlin
search.search("кофе", SearchOptions(near = userCoord)) { result -> … }
search.placeDetail(id = 47625) { result -> … }
```

## GeocodingManager

### Reverse (coordinate → address)

Served by the gateway `GET /api/geocoding/address` (the service checks polygons, streets and
boundaries in that order); under the `AUTOMATIC` policy a gateway failure transparently falls back
to the legacy GIS endpoint — either response shape resolves into one `YAddress`.

```kotlin
val geocoder = GeocodingManager()
val address: YAddress = geocoder.reverse(coord)
address.formatted                       // single-line display string
// street, building, city, district, region, country, fullAddress, coordinate

geocoder.reverse(coord) { result -> … } // callback-style
```

### Forward (address → candidates)

```kotlin
val matches: List<YAddress> = geocoder.forward("Amir Temur 1", near = coord, limit = 10)
```

### Batch geocoding (data import)

Bounded-concurrency batches; a failed item yields `null` at its index instead of failing the batch:

```kotlin
val places: List<YPlace?> = geocoder.batchForward(addressStrings, maxConcurrent = 4)
val addresses: List<YAddress?> = geocoder.batchReverse(coordinates, maxConcurrent = 4)
```

## Bus arrivals — `TransitManager`

Live arrival estimates for a bus stop (`GET /api/bus/{bus_id}`). Bus stops are places — find them
via search, read details with `placeDetail(id, isBusStop = true)`; the place id is the stop id.

```kotlin
val arrivals: List<BusArrival> = TransitManager().busArrivals(busStopId = 1234)
arrivals.forEach { show("${it.route}: ${it.minutesToArrival} min") }

TransitManager().busArrivals(1234) { result -> … }   // callback-style
```

> The backend publishes no response schema for this endpoint yet, so `BusArrival` decodes
> tolerantly: `route` and `minutesToArrival` are best-effort extractions, and `raw`
> (`Map<String, JsonValue>`) always carries the full record.

## Models

| Type | Key fields |
|---|---|
| `YPlace` | `id`, `name`, `category`, `tags`, `address`, `distance` (km), `coordinate` |
| `YAddress` | `street`, `building`, `city`, `district`, `region`, `country`, `fullAddress`, `coordinate`, `formatted` |
| `YSuggestion` | `id`, `title`, `subtitle`, `coordinate` |
| `YSearchPage` | `total`, `page`, `pageSize`, `results`, `aggregations` |
| `YAggregations` / `YBucket` | facet buckets (`name`, `count`) |
| `PlacePoint` | attributes of a tapped base-map POI (name, phone, socials, rating, hours, …) |

Types are Y-prefixed so they never clash with your app's own `Place` / `Address`.

## See also

- [Annotations & Overlays](annotations.md) — `showPlaces` for displaying results
- [Configuration](configuration.md) — which host serves what
