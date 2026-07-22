# Map Editor: Incidents & Suggestions

`MapEditorManager` files map incident reports and edit suggestions over `/api/map-editor/`. Users
flag problems on the map (a crash, a closed road, wrong map data) and each report lands in a
moderation queue as a *suggestion*.

These endpoints act on behalf of a signed-in user: every request carries the user's access token as
`Authorization: Bearer ...` in addition to the SDK's `api_key` query parameter (see
[Configuration](configuration.md) for the token model).

Requires the SDK dependency (`io.github.inagamjanov:yarrow-map-sdk:2.0.0` from `mavenCentral()`)
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`.
See [Getting Started](getting-started.md).

## Creating the manager

| Constructor | Use when |
|---|---|
| `MapEditorManager(authorization: () -> String? = { null })` | The token can change (refresh, sign-out). Called before each request; return `null` when no user is signed in. |
| `MapEditorManager(token: String)` | You hold one fixed token for the manager's lifetime. |

```kotlin
import uz.yarrow.map_sdk.service.MapEditorManager

val editor = MapEditorManager { session.accessToken }   // called before each request
// or with a fixed token:
val editor = MapEditorManager(token = "...")
```

When the callback returns `null` (or an empty string) the request goes out without an
`Authorization` header, and user-scoped endpoints will reject it.

## API surface

All functions are `suspend` and throw a [`YarrowError`](error-handling.md) on failure. Callback
overloads exist for `reportIncident` and `mySuggestions` only.

| Function | Returns | Endpoint |
|---|---|---|
| `reportIncident(category, at, comment, placeId, placeName)` | `Unit` | `POST /api/map-editor/` |
| `createSuggestion(draft)` | `Unit` | `POST /api/map-editor/` |
| `suggestions()` | `List<MapSuggestion>` | `GET /api/map-editor/` |
| `mySuggestions()` | `List<MapSuggestion>` | `GET /api/map-editor/user` |
| `suggestions(withStatus)` | `List<MapSuggestion>` | `GET /api/map-editor/status/{status}` |
| `suggestion(id)` | `MapSuggestion` | `GET /api/map-editor/{id}` |
| `suggestionCount()` | `Int` | `GET /api/map-editor/count` |
| `suggestionCounts()` | `Map<String, Int>` | `GET /api/map-editor/count-by-status` |
| `updateSuggestion(id, draft, status, rejectReason)` | `Unit` | `PUT /api/map-editor/{id}` |
| `deleteSuggestion(id)` | `Unit` | `DELETE /api/map-editor/{id}` |

## Report an incident

The one-call path for "user taps Report on the map". All parameters after `at` are optional:

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.service.IncidentCategory
import uz.yarrow.map_sdk.service.MapEditorManager

viewModelScope.launch {
    try {
        editor.reportIncident(
            category = IncidentCategory.ROAD_CLOSED,
            at = Coordinate(41.311, 69.280),
            comment = "Blocked by construction",     // optional
            placeId = place.id,                      // optional, for a known POI
            placeName = place.name,                  // optional, helps moderators
        )
        // accepted: the report lands with status "pending"
    } catch (e: YarrowError) {
        // e.g. YarrowError.Http(401, ...) when the user token is missing or expired
    }
}
```

Creation returns no id; read your reports back via `mySuggestions()`.

### Incident categories

`IncidentCategory` is sent in the suggestion's `properties.category`. The SDK also adds
`properties.source = "android-sdk"` automatically.

| Case | Wire value |
|---|---|
| `CRASH` | `crash` |
| `ROAD_CLOSED` | `road_closed` |
| `ROAD_WORKS` | `road_works` |
| `TRAFFIC_JAM` | `traffic_jam` |
| `POLICE` | `police` |
| `HAZARD` | `hazard` |
| `MAP_ERROR` | `map_error` |
| `OTHER` | `other` |

`IncidentCategory.fromWire(value)` maps a wire string back to the enum (`null` for unknown values).

## Suggestion drafts (any map edit)

`SuggestionDraft` is the payload for `createSuggestion` and `updateSuggestion`:

| Field | Type | Default | Notes |
|---|---|---|---|
| `objectId` | `Int` | `0` | Id of the map object the edit refers to; `0` for a bare coordinate |
| `action` | `SuggestionAction` | required | `CREATE`, `UPDATE`, or `DELETE` (strict backend enum) |
| `geometryType` | `String` | `"point"` | `"point"` is the verified value for point geometry |
| `geometryData` | `Map<String, JsonValue>` | required | Geometry payload, e.g. GeoJSON-shaped point |
| `properties` | `Map<String, JsonValue>` | `emptyMap()` | Free-form attributes (category, comment, place name, ...) |

```kotlin
import uz.yarrow.map_sdk.service.SuggestionAction
import uz.yarrow.map_sdk.service.SuggestionDraft
import uz.yarrow.map_sdk.support.JsonValue

viewModelScope.launch {
    editor.createSuggestion(
        SuggestionDraft(
            objectId = place.id,
            action = SuggestionAction.UPDATE,
            geometryType = "point",
            geometryData = mapOf(
                "type" to JsonValue.Str("Point"),
                "coordinates" to JsonValue.Arr(listOf(JsonValue.Num(lng), JsonValue.Num(lat))),
            ),
            properties = mapOf("comment" to JsonValue.Str("Entrance is on the north side")),
        )
    )
}
```

`SuggestionDraft.incident(category, at, comment = null, placeId = null, placeName = null)` builds
the incident-shaped draft used by `reportIncident`; use it when you need the draft itself, for
example to pass to `updateSuggestion`.

## Reading suggestions

```kotlin
// from a coroutine; all reads are suspend functions
val all: List<MapSuggestion> = editor.suggestions()
val mine: List<MapSuggestion> = editor.mySuggestions()
val pending: List<MapSuggestion> = editor.suggestions(withStatus = "pending")
val one: MapSuggestion = editor.suggestion(id = 42)
```

`suggestion(id)` throws `YarrowError.NoResults` when the response carries no suggestion. The list
calls return an empty list rather than failing when the response holds none.

### Counts

```kotlin
val total: Int = editor.suggestionCount()
val byStatus: Map<String, Int> = editor.suggestionCounts()   // {"pending": 2, "approved": 5}
```

## Update and delete

`updateSuggestion` takes a full draft plus the moderation status (the backend requires `status` on
every edit); pass `rejectReason` when rejecting:

```kotlin
// from a coroutine
editor.updateSuggestion(id = 42, draft = draft, status = "approved")
editor.updateSuggestion(id = 42, draft = draft, status = "rejected", rejectReason = "duplicate")
editor.deleteSuggestion(id = 42)
```

## MapSuggestion

The backend publishes no response schema, so decoding is tolerant: every field except `id` is
nullable, and rows that cannot be decoded are dropped from lists.

| Field | Type | Notes |
|---|---|---|
| `id` | `Int` | Always present |
| `objectId` | `Int?` | The referenced map object |
| `action` | `String?` | `"create"`, `"update"`, or `"delete"` |
| `geometryType` | `String?` | e.g. `"point"` |
| `coordinate` | `Coordinate?` | Extracted from `geometry_data`; handles GeoJSON `[lng, lat]` arrays, `{lat, lng}` objects, and stringified coordinate arrays |
| `properties` | `Map<String, JsonValue>` | Free-form attributes as submitted |
| `status` | `String?` | Moderation status: `"pending"`, `"approved"`, `"rejected"` |
| `rejectReason` | `String?` | Set when a moderator rejected the suggestion |
| `createdAt` | `String?` | Server timestamp |
| `category` | `IncidentCategory?` | Computed from `properties.category`, for incident reports |
| `comment` | `String?` | Computed from `properties.comment` |

## Callback overloads

For non-coroutine call sites, `reportIncident` and `mySuggestions` have callback forms. Results are
delivered as a [`YarrowResult`](error-handling.md) on the main thread; failures that are not
already a `YarrowError` are mapped to `YarrowError.Network`.

```kotlin
editor.reportIncident(IncidentCategory.HAZARD, at = coord) { result ->
    result
        .onSuccess { println("Reported") }
        .onFailure { error -> println("Failed: ${error.message}") }
}

editor.mySuggestions { result ->
    result.onSuccess { mine -> println("${mine.size} suggestions") }
}
```

## See also

- [Error Handling](error-handling.md) - `YarrowError` cases, coroutine conventions
- [Configuration](configuration.md) - token model (`api_key` vs. user bearer token)
- [Search & Geocoding](search-and-geocoding.md) - where `place.id` / `place.name` come from
