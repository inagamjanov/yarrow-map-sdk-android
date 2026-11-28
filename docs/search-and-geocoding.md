# Search & Geocoding

Three managers cover discovery:

- `SearchManager` - POI search, category browsing, autosuggest, place details, administrative-area boundaries and forward geocoding over the gateway's `GET /api/search/...`.
- `GeocodingManager` - coordinate to address and back, plus batch variants for data import.
- `TransitManager` - live bus arrivals for a stop.

All three are stateless and cheap: construct them where needed, no context or token argument.
They read the global configuration set by `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")`
(see [Getting Started](getting-started.md)). The primary API is `suspend`; the most common calls
also have callback overloads that deliver a [`YarrowResult`](error-handling.md) on the main thread.

The models that come with them parse what places carry: contacts (`PlaceContact`), opening hours
(`OpeningHours`), map links (`YarrowLink`) and coordinates typed into a search box
(`CoordinateParser`).

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.CoordinateParser
import uz.yarrow.map_sdk.model.OpeningHours
import uz.yarrow.map_sdk.model.PlaceContact
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YSearchCategory
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.model.YSuggestion
import uz.yarrow.map_sdk.model.YarrowLink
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
| `search(query, options)` | `YSearchPage` | Paged POI search with filters, facets and "did you mean" |
| `categories()` | `List<YSearchCategory>` | The top-level POI categories, in backend order |
| `browse(categoryID, options)` | `YSearchPage` | Places in a category, no text query needed |
| `searchInBounds(query, bounds, options)` | `YSearchPage` | `search` restricted to a `BBox` |
| `searchAlongRoute(query, route, corridorKm, limit)` | `List<YPlace>` | Results within a corridor around a route |
| `suggest(query, near, limit)` | `List<YSuggestion>` | Lightweight autocomplete projection |
| `placeDetail(id, isBusStop)` | `YPlace` | One place by id |
| `adminArea(id)` | `AdminArea` | A mahalla or district with its boundary; throws `YarrowError.NoResults` if none |
| `boundary(id)` | `List<Coordinate>` | The outline of an area's largest polygon; throws `YarrowError.NoResults` if none |
| `forwardGeocode(text, near)` | `YPlace?` | Best match for a free-form address, or `null` |

`search`, `categories`, `browse`, `placeDetail` and `adminArea` also have callback overloads
(see [Callback API](#callback-api)).

### POI search

```kotlin
val search = SearchManager()
val center = Coordinate(41.3111, 69.2797) // Tashkent

viewModelScope.launch {                   // any coroutine scope
    val page: YSearchPage = search.search("coffee", SearchOptions(near = center, radius = 3.0))
    page.total          // Int - total matches across all pages (capped at 10 000 by the backend)
    page.results        // List<YPlace>, distance-ranked around `near`
    page.aggregations   // YAggregations? - category/city/country/tag facets
    page.hasMorePages   // Boolean - whether page + 1 can return more results
    page.didYouMean     // List<String> - spelling suggestions, empty when none
}
```

`SearchOptions` (all fields optional; defaults shown):

| Field | Type | Default | Meaning |
|---|---|---|---|
| `near` | `Coordinate?` | `null` | Proximity bias center (`lat`/`lng`). Results are distance-ranked around it and `YPlace.distance` (km) is populated |
| `radius` | `Double?` | `null` | Kilometres around `near` (`1` keeps results within ~1 km); ignored without `near` |
| `bbox` | `String?` | `null` | Raw `bbox` string, passed through. Prefer `boundingBox` (see below) |
| `category` | `String?` | `null` | The spec's free-text filter; the live backend currently ignores it |
| `tags` | `List<String>?` | `null` | Matches places carrying ANY of the tags; sent comma-joined |
| `city` | `String?` | `null` | Exact name as it appears in `aggregations.cities` |
| `country` | `String?` | `null` | Country filter; the backend defaults to "Uzbekistan" |
| `sortBy` | `String?` | `null` | `"relevance"` (backend default) or `"distance"` (needs `near`) |
| `page` | `Int` | `1` | 1-based page number; values below 1 are sent as 1 |
| `pageSize` | `Int` | `20` | Sent clamped to 1...100 (the backend caps at 100); `0` or less sends no `page_size`, so the backend's default of 15 applies |
| `boundingBox` | `BBox?` | `null` | Restricts results to a box; normalised, then serialized in the order the backend accepts. Wins over `bbox` |
| `categoryID` | `Int?` | `null` | A `YSearchCategory.id`; also matches its sub-categories |

> **Bounding-box order.** The search backend accepts `bbox` only as the box's top-left corner
> followed by its bottom-right corner, `"maxLat,minLng,minLat,maxLng"`, and answers 502 to any
> other order, including `BBox.queryString` (GeoJSON order, `minLng,minLat,maxLng,maxLat`).
> Don't pass `queryString` as `bbox`: set `boundingBox` instead and the SDK serializes it
> correctly, even for a box with its minimum and maximum swapped.

A blank or whitespace-only query returns an empty page (`total = 0`) without a network request,
so it is safe to call on every keystroke.

Paging: `YSearchPage.pageSize` is the page size the backend actually applied (the requested size
capped at 100, or 15 when none was sent), and `hasMorePages` is based on it and on `total`. It
also turns `false` before the next page would reach past the backend's 10 000-result window,
where the backend answers 502 even when `total` says more matches exist.

```kotlin
var page = search.search("coffee", SearchOptions(near = center))
while (page.hasMorePages) {
    page = search.search("coffee", SearchOptions(near = center, page = page.page + 1))
    render(page.results)
}
```

Facets, when the backend returns them, arrive as `YAggregations` buckets (nameless buckets,
which the backend sends for documents without a value, are dropped):

```kotlin
page.aggregations?.categories?.forEach { bucket ->
    println("${bucket.name}: ${bucket.count}")
}
// also: .cities, .countries, .tags
```

**Did you mean.** `didYouMean` holds the backend's spelling suggestions, best first. The Yarrow
web app shows them as chips under "Nothing found"; applying one searches again with it as the
query. They are read from the response's `didYouMean` or, failing that, `did_you_mean` /
`suggestions`, as one string or a list (`{"text": ...}` entries and Elasticsearch
phrase-suggester `options` too); blanks, duplicates and a suggestion that only repeats the query
are dropped. No live response has carried one yet, so expect an empty list for now.

```kotlin
if (page.results.isEmpty()) {
    page.didYouMean.forEach { suggestion -> showChip(suggestion) { search.search(suggestion) } }
}
```

### Categories

`categories()` returns the top-level POI categories (`GET /api/search/categories`). Filter by a
category's `id`: the filter also matches the category's sub-categories ("Finance" covers banks
and ATMs, for example). An empty response gives an empty list.

```kotlin
val categories: List<YSearchCategory> = search.categories()   // id, name; backend order

// Everything in a category, nearest first: no text query needed ("pharmacies near me").
val healthcare = categories.first { it.name == "Healthcare" }
val nearby = search.browse(healthcare.id, SearchOptions(near = center, sortBy = "distance"))

// Or combine a text query with a category filter:
val banks = search.search("bank", SearchOptions(near = center, categoryID = 2265))   // 2265 = "Finance"
```

`browse` overrides `options.categoryID` with its argument and sends an empty `q`. A category's
`name` is the backend's own label, passed through as sent; localize it in the app if needed.

### Autosuggest

`suggest` is a reduced projection of `search` (one request, `pageSize = limit`), shaped for a
dropdown. Debounce input yourself; the SDK does not.

```kotlin
val suggestions: List<YSuggestion> = search.suggest("kof", near = center, limit = 8)
suggestions.forEach { s ->
    // s.id (place id), s.title (name), s.subtitle (formatted address), s.coordinate
}
```

A search box can also offer a typed point instead of searching its digits as words; see
[Typed coordinates](#typed-coordinates-coordinateparser).

### Place details

```kotlin
val place: YPlace = search.placeDetail(id = 47625)
place.summary        // String? - a secondary line, e.g. "Shodlik MFY"
place.addressLine    // String? - "Guliston shoh 28, Guliston shahri"
place.phones; place.website; place.openingHours   // contacts, when the data has them
```

Pass `isBusStop = true` for bus-stop places so the backend can add live bus data. That lookup
currently fails server-side (502 "Bus service unavailable"), so on any 5xx the SDK fetches the
place again without the flag: you still get the place, just without bus data.

```kotlin
val stop: YPlace = search.placeDetail(id = 1234, isBusStop = true)
```

- The place is read from the response's `search.data`. A `search.success: false` there throws
  `YarrowError.Http(status = 200, serverMessage = ...)` with the backend's message, and a `null`
  or non-object `data` throws `YarrowError.Decoding`.
- `placeDetail` also reads the GeoJSON shape the Yarrow web app accepts from `/search/{id}`
  (`{"features": [{"id", "geometry", "properties"}]}`): the feature's id and point fill what the
  properties lack.
- **Bus stops.** A search place's id is **not** a transit station id (the stop "Uchrashuv" is
  station 36979 but search id 290991). `YPlace.isBusStop` is true for a `bus_stop` node type or
  tag; use `YPlace.stationID` when the data carries a `station_id`, otherwise resolve the station
  by the stop's position.

### Administrative areas

`adminArea(id)` returns a mahalla or a district (cities of district rank such as "Guliston
shahar" included) with its boundary, by the id its map label carries. `boundary(id)` returns just
the main outline.

```kotlin
val area: AdminArea = search.adminArea(id = 598)
area.name            // "Bog'ishamol mahallasi" (the backend's name, Uzbek in every language)
area.level           // AdminArea.Level.MAHALLA / DISTRICT / REGION / COUNTRY / OTHER
area.parentName      // "Guliston shahar" (a mahalla's district), null for districts
area.centroid        // Coordinate? - where the name is drawn
area.polygons        // per polygon: the outer ring, then its holes
area.bounds          // BBox? - around every polygon
area.labelCoordinate // the centroid, else the centre of the bounds
area.outerRing       // the largest polygon's outline
area.contains(point) // inside a polygon and outside its holes

val ring: List<Coordinate> = search.boundary(id = 598)   // the same area's outerRing

try {
    search.adminArea(id = 11)
} catch (e: YarrowError.NoResults) {
    // no border on the backend: regions, the country and POI ids get a 404 today
}
```

- The live response is flat, `{"success": true, "name", "type": "mfy" | "district", "district"?,
  "centroid": {"lat", "lng"}, "geometry_json": "<stringified MultiPolygon>"}`; like the web app,
  the SDK also accepts a `data` wrapper, a FeatureCollection, a Feature, a bare (Multi)Polygon or
  `geometry` / `boundary` as an object or a string. `type` maps onto `AdminArea.Level` (`"mfy"`
  to `MAHALLA`, `"district"` to `DISTRICT`, unknown to `OTHER`).
- Both calls throw `YarrowError.NoResults` for the backend's 404 "Boundary not found" and for a
  body with no readable polygon.
- Ids are unique per level only (a mahalla and a district may share one), so key areas by id
  **and** level.
- Build an `AdminArea` yourself from your own data:
  `AdminArea(id, name, level, parentName, centroid, polygons, boundarySource)`. Rings with fewer
  than 3 valid points are dropped. `boundarySource = BoundarySource.BASE_MAP` marks an area read
  from the base map's own boundary tiles (`polygons` may then be empty).
- `AdminAreaLabel` (`id`, `name` in the SDK language, `level`, `coordinate`, `parentID`) is an
  area's name label tapped on the base map; the map delivers it.

### Search within bounds

`searchInBounds` is `search` with `boundingBox` set to the given `BBox`. Pair it with the map's
visible region:

```kotlin
val visible: YSearchPage = search.searchInBounds("kafe", controller.visibleBounds)
controller.showPlaces(visible.results)
```

An extra `SearchOptions` argument carries the remaining filters; its `boundingBox` is replaced
by the `bounds` parameter (and wins over any raw `bbox`).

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

search.categories { result -> /* ... */ }
search.browse(categoryID = 2264) { result -> /* ... */ }
search.placeDetail(id = 47625) { result -> /* ... */ }
search.adminArea(id = 598) { result -> /* ... */ }
```

## Place contacts & opening hours

Places carry contact details: a tapped map POI (`PlacePoint`, the vector tile's attributes)
usually does, and search results (`YPlace`) do when the backend sends them. None of these fields
is in the backend's spec; the SDK reads them under the names the tiles and the Yarrow web app use
(`phone` / `phones`, `website`, `working_hours` / `openingHours`, `socials`, `rating`,
`reviews_count`, `node_type`, `station_id`), in snake_case or camelCase, numbers as text too. A
value that cannot be made usable is dropped rather than failing the whole place.

```kotlin
// PlacePoint (onPlaceTap)                          // YPlace (search / placeDetail)
poi.phones            // List<String>               place.phones          // List<String>
poi.websiteURL        // String? - https:// added   place.website         // String?
poi.socialLinks       // {"telegram": url, ...}     place.socials         // {"telegram": url, ...}
poi.workingHours      // String? (raw)              place.workingHours    // String? (raw)
poi.openingHours      // OpeningHours?              place.openingHours    // OpeningHours?
poi.rating            // Float?                     place.rating          // Double?
poi.reviewsCount      // Int?                       place.reviewsCount    // Int?
poi.isBusStop         // node_type == bus_stop      place.isBusStop       // node_type or the bus_stop tag
poi.stationID         // station_id ?: id           place.stationID       // station_id only
                                                    place.addressLine     // "Guliston shoh 28, Guliston shahri"

PlaceContact.phoneURL("+998 (71) 200-00-00")                        // "tel:+998712000000"
PlaceContact.websiteURL("yarrow.uz")                                // "https://yarrow.uz"
PlaceContact.socialURL(network = "telegram", value = "@yarrow_uz")  // "https://t.me/yarrow_uz"

place.phones.firstOrNull()?.let { PlaceContact.phoneURL(it) }?.let { url ->
    startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(url)))
}
```

- **Phones** arrive as an array, a JSON array serialized into a string, or one string with
  several numbers (`,` `;` `/` separated); blanks and duplicates are dropped.
- **Socials** map a network to a URL or a handle; handles become profile URLs (`t.me`,
  `instagram.com`, `wa.me/<digits>` for a WhatsApp number, `facebook.com`, `youtube.com/@`,
  `tiktok.com/@`, `x.com`). Flat `telegram` / `instagram` / ... attributes are read too.
  `PlaceSocials.others` keeps networks beyond the four named fields; `PlaceSocials.links` has
  them all as URLs.
- **Bus stops.** For a tapped stop, `stationID` is the tile's `station_id`, else its `id` (the
  web app's rule, `station_id ?: id`). A search place's id is not a station id, so
  `YPlace.stationID` is only an explicit `station_id`.
- **`YAddress.addressLine`** is the street-level line for rows and cards: `fullAddress` without
  the blank parts the backend pads it with (`"... 59-uy , , , , Uzbekistan"`) and without the
  trailing country; when that is no finer than a city, `street` + `building` with `district` /
  `city`; `null` when there is nothing finer than a city or country.
- `PlacePoint` and `PlaceSocials` decode with Gson (`Gson().fromJson(attributes, PlacePoint::class.java)`):
  only `id` is strict (a whole JSON number), so labels and buildings with a text id are not taken
  for POIs.

### `OpeningHours`

`OpeningHours.parse(text)` reads `working_hours` text: a practical subset of OpenStreetMap's
`opening_hours` plus the Russian and Uzbek spellings people type.

| Written | Understood as |
|---|---|
| `Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off` | rules; a later rule replaces its days' hours |
| `Mo-Fr 08:00-12:00, We 14:00-18:00` | `, ` before a day adds to that day (hours overlapping the day's replace them: `Ежедневно 10-22, Вс 10-18`) |
| `24/7`, `Круглосуточно`, `Kecha-kunduz`, `24 soat` | always open |
| `09:00-18:00`, `Ежедневно 9:00–21:00`, `har kuni 8-20`, `9:00-21:00 без выходных` | no day selector: every day |
| `9:00-18:00 Пн-Пт`, `с 10 до 22 ежедневно`, `Выходной: Вс` | days after the hours name those hours' days |
| `Mo,We,Fr 10:00-13:00,14:00-19:00` | day lists, several intervals |
| `Fr-Mo 18:00-02:00` | wrapping day ranges; past midnight |
| `Пн-Пт 9:00-18:00, Сб-Вс - выходной`, `с понедельника по пятницу с 9 до 18` | Russian |
| `Du-Ju 09:00-18:00; Sh 10:00-15:00; Ya dam olish`, `09:00 dan 18:00 gacha` | Uzbek (Latin and Cyrillic) |

`PH` (public holiday) rules are skipped. Anything else (months, `sunrise`, open ends `18:00+`,
comments, breaks "перерыв", "до 22:00" without an opening time) makes `parse` return `null`:
show the raw text then. So does text that names no hours: only days off ("Выходной: Вс"), a bare
"Ежедневно" or "Без выходных", or bare days beside other rules. A day no rule mentions is closed,
as in OSM; bare days as the whole text (`Mo-Fr`) are open all day.

Moments are `java.time.Instant`s read in a `ZoneId` (the device's by default); pass the place's
zone to get its local hours:

```kotlin
val hours = place.openingHours ?: return showRaw(place.workingHours)
val zone = ZoneId.of("Asia/Tashkent")
hours.isOpen(Instant.now(), zone)          // Boolean?
hours.nextChange(Instant.now(), zone)      // Instant? - next opening or closing; null for 24/7
hours.status(zone = zone)                  // Status.Open(closesAt) / Status.Closed(opensAt)
hours.is24x7

val text = hours.statusDescription(zone = zone, language = "ru")   // SDK language by default
text.title    // "Открыто" / "Закрыто" / "Круглосуточно"
text.detail   // "Закроется в 18:00", "Откроется завтра в 09:00", "Откроется в пн в 09:00"

for (line in hours.weekLines(language = "ru")) {   // consecutive equal days merged, Monday first
    println("${line.days} ${line.hours}")           // "Пн–Пт 09:00–18:00", "Сб 10:00–14:00", "Вс Выходной"
}
hours.schedule    // List<ScheduleDay(weekday, ranges)> - Calendar weekdays (1 = Sunday), Monday first;
                  // minutes after midnight, a range past midnight ends above 1440
```

The status and week-table strings come in Russian, Uzbek (Latin) and English and follow
`YarrowMaps.language` unless a `language` is given.

## Links (`YarrowLink`)

Parses and builds links in the Yarrow **web app's own URL formats**, so a link copied on
map.yarrow.uz opens the right thing in the app and a link shared from the app opens on the web.
The app scheme mirrors the web paths with the first path segment as the host.

| Link | Web (`https://map.yarrow.uz/...`) | App |
|---|---|---|
| `YarrowLink.Place(id, name, nodeType, coordinate)` | `/poi?id=&name=&node_type=&station_id=&lat=&lng=` (also `/poi/busstop?...`, `/search-out-more/:id`) | `yarrow://poi?...` |
| `YarrowLink.Point(coordinate, zoom, marker)` | `/?center=lat,lng&z=zoom&marker=true` (also `/building?id=&lat=&lng=`) | `yarrow://map?center=...` |
| `YarrowLink.Route(from, to, destinationName)` | `/roadmap?aLat=&aLng=&bLat=&bLng=&destinationName=` | `yarrow://roadmap?...` |
| `YarrowLink.Search(query, near)` | `/?q=&category=&lat=&lng=` | `yarrow://map?q=...` |

```kotlin
// Opening (in the activity that receives the intent)
val link = intent.data?.let { YarrowLink.parse(it) } ?: return   // web or app URL
when (link) {
    is YarrowLink.Place -> openPlace(link.id, link.coordinate)   // id or coordinate is set
    is YarrowLink.Point -> showPoint(link.coordinate, link.zoom, link.marker)
    is YarrowLink.Route -> planRoute(link.from, link.to)          // from == null: from my location
    is YarrowLink.Search -> runSearch(link.query, link.near)
}
YarrowLink.stationID(url)     // Int? - a bus stop's station_id (a search id is not one)
YarrowLink.category(url)      // String? - a category search's node type: SearchOptions.category
YarrowLink.fromString("map.yarrow.uz/poi?id=5")                     // pasted text, scheme optional

// Sharing
val share = YarrowLink.Place(id = place.id, name = place.name, nodeType = null, coordinate = place.coordinate)
share.webURL                  // "https://map.yarrow.uz/poi?id=...&name=...&lat=...&lng=..."
share.appURL                  // "yarrow://poi?..."
YarrowLink.Point(pin, zoom = null, marker = true).webURL            // ".../?center=41.311081,69.240562&z=17&marker=true"
YarrowLink.Route(from = here, to = dest, destinationName = "Uy").webURL   // "Send route to phone"
stopLink.webURL(stationID = 36979)                                  // ".../poi?id=...&node_type=bus_stop&station_id=36979&lat=..."
YarrowLink.Search("pharmacy", near = c).webURL(category = "pharmacy")   // ".../?q=pharmacy&category=pharmacy&lat=..."

startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
    .putExtra(Intent.EXTRA_TEXT, share.webURL), null))
```

- Parsing reads queries the way the web writes them (`URLSearchParams`: `+` is a space) and
  accepts `http`, `www.map.yarrow.uz`, any case and scheme-less text (`fromString`). It returns
  `null` for other hosts, other paths (profile, friends, guide), and links missing what they need
  (a place with neither id nor coordinate, a route without `bLat`/`bLng`, an invalid coordinate).
  A zoom outside 1...22 is dropped, as the web ignores it.
- Building percent-encodes every value (names with `+ & # =` survive the round trip) and writes
  coordinates with up to 6 decimals. A `Point` without a zoom is shared at
  `YarrowLink.DEFAULT_POINT_ZOOM` (17): the web reads `center` only together with `z`.
- The web's own POI links carry every attribute of the card (`phone`, `working_hours`,
  `station_id`, ...); they parse, and only the four `Place` fields are kept.
- `station_id` and `category` live beside the cases, not in them, so existing `when`s keep
  compiling. Share a stop with `webURL(stationID = ...)` and open it by `stationID(url)`;
  `category` is the web's "search nearby" filter: search with `SearchOptions.category` rather
  than the slug as text. Each is ignored on the other links.
- Every function takes the URL as a `String`; `parse`, `stationID` and `category` also take an
  `android.net.Uri`.
- Receiving links needs host-app setup: an intent filter with `<data android:scheme="yarrow"/>`
  (`YarrowLink.APP_SCHEME`) for `appURL`s; for web links, a verified App Links intent filter for
  `map.yarrow.uz` (`android:autoVerify="true"`) plus an `assetlinks.json` on the web host.

## Typed coordinates (`CoordinateParser`)

A search box can offer the point itself when the text is a coordinate, rather than searching its
digits as words. `CoordinateParser.parse` is cheap enough to run on every keystroke.

```kotlin
CoordinateParser.parse("41.3111, 69.2797")           // Coordinate(41.3111, 69.2797)
CoordinateParser.parse("41,3111 69,2797")            // decimal commas
CoordinateParser.parse("41°18'40\"N 69°16'47\"E")    // degrees, minutes, seconds
CoordinateParser.parse("N 41.3 E 69.2")              // hemisphere letters before or after (С/Ю/В/З too)
CoordinateParser.parse("12 5")                       // null: bare integers are a house and a flat
CoordinateParser.parse("5 с 2")                      // null: a Russian address, not 2° N

CoordinateParser.parse(query)?.let { point ->
    offer("Координаты ${CoordinateParser.display(point)}")   // "41.31110, 69.27970"
}
```

Latitude comes first, as the Yarrow web app's route planner reads it, unless the hemisphere
letters say otherwise. Something must mark the text as a coordinate: a decimal fraction, a ° (or
minutes / seconds), or hemisphere letters on both halves, one per axis.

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
(with GIS kept as fallback). Either response shape resolves into one `YAddress`; every field is
optional, so a response without address fields is an empty address, not an error.

```kotlin
val geocoder = GeocodingManager()

val address: YAddress = geocoder.reverse(coord)
address.formatted    // single-line display string, never null
address.addressLine  // street-level line, or null when nothing finer than a city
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
| `YPlace` | `id: Int`, `name`, `category: YPlaceCategory?`, `tags: List<String>`, `address: YAddress?`, `distance: Double?` (km from the `near` bias; `null` without one), `summary: String?`, `coordinate` and `addressLine` (derived from `address`); contacts `phones`, `website`, `workingHours` / `openingHours`, `socials` (network to URL), `rating`, `reviewsCount`; `nodeType`, `isBusStop`, `stationID` |
| `YPlaceCategory` | a place's own (often fine-grained) category: `id: Int?`, `name: String?` |
| `YSearchCategory` | a top-level category from `categories()`: `id: Int` (for `categoryID` / `browse`), `name` |
| `YAddress` | `street`, `building`, `city`, `district`, `region`, `country`, `fullAddress`, `coordinate` (all nullable), `formatted`, `addressLine` |
| `YSuggestion` | `id: Int`, `title`, `subtitle: String?`, `coordinate: Coordinate?` |
| `YSearchPage` | `total`, `page`, `pageSize` (as applied, 0...100), `results: List<YPlace>`, `aggregations: YAggregations?`, `didYouMean: List<String>`, `hasMorePages` |
| `YAggregations` | `categories`, `cities`, `countries`, `tags` - each `List<YBucket>` |
| `YBucket` | `name: String`, `count: Int` |
| `AdminArea` / `.Level` / `.BoundarySource` | `id`, `name`, `level` (`MAHALLA` / `DISTRICT` / `REGION` / `COUNTRY` / `OTHER`), `parentName`, `centroid`, `polygons` (per polygon: outer ring, holes), `bounds`, `boundarySource` (`GEOMETRY` / `BASE_MAP`), `labelCoordinate`, `outerRing`, `contains(coordinate)` |
| `AdminAreaLabel` | a tapped area name: `id`, `name` (SDK language), `level`, `coordinate`, `parentID` |
| `PlacePoint` | tapped-POI attributes: `id`, `name`, `description`, `nodeType`, `address`, `phone` / `phones`, `website` / `websiteURL`, `socials` / `socialLinks`, `workingHours` / `openingHours`, `rating`, `reviewsCount`, `distance`, `isBusStop`, `stationID` |
| `PlaceSocials` / `PlaceContact` | a POI's social handles (`facebook`, `instagram`, `telegram`, `whatsapp`, `others`; `links`: network to URL); `tel:` / website / social URL builders |
| `OpeningHours` | parsed working hours: `raw`, `isOpen(at, zone)`, `nextChange(after, zone)`, `status`, `statusDescription`, `schedule`, `weekLines`, `intervals(weekday)`, `is24x7` |
| `YarrowLink` | map links: `Place`, `Point`, `Route`, `Search`; `parse(url)`, `fromString(text)`, `webURL`, `appURL`; `stationID(url)`, `category(url)`, `webURL(stationID, category)` |
| `CoordinateParser` | `parse(text): Coordinate?`, `display(coordinate)` |
| `BusArrival` | `route: String?`, `minutesToArrival: Int?`, `raw: Map<String, JsonValue>` |

Notes:

- `YPlace.coordinate` comes from the place's address; a place without an address has no
  coordinate, and `controller.showPlaces` skips such places.
- `YAddress.formatted` returns `fullAddress` when the backend supplied one, otherwise joins the
  non-empty components (region, district, city, street, building). It is never `null`, but can
  be an empty string for a fully blank address.
- URLs (`YPlace.website`, `socials`, `PlacePoint.websiteURL`, `YarrowLink.webURL`, ...) are
  `String`s holding an absolute URL; wrap one in `Uri.parse(...)` for an intent.

### `PlacePoint` (map taps, not search)

`PlacePoint` describes a base-map POI the user tapped, delivered through
[`controller.onPlaceTap`](map-and-camera.md); it is not returned by any search call. Its contact
fields are read as described in [Place contacts & opening hours](#place-contacts--opening-hours):
`phones`, `websiteURL`, `socialLinks`, `openingHours`, and `stationID` (`station_id`, else the
id for a bus stop).

## See also

- [Annotations & Overlays](annotations.md) - `showPlaces` for result markers, `addPolygon` for boundaries
- [Map & Camera](map-and-camera.md) - `visibleBounds`, `onPlaceTap`
- [Routing & Navigation](routing-and-navigation.md) - building the `Route` for `searchAlongRoute`
- [Configuration](configuration.md) - hosts and the fallback policy
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading rules
