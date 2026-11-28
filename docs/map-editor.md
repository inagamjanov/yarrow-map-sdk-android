# Map Editor: Incidents & Suggestions

`MapEditorManager` files map incident reports and edit suggestions over `/api/map-editor/`. Users
flag problems on the map (a crash, a closed road, wrong map data) and each report lands in a
moderation queue as a *suggestion*.

These endpoints act on behalf of a signed-in user: every request carries the user's access token
in addition to the SDK's `api_key` query parameter. The token is sent both as
`Authorization: Bearer ...` and as the `access_token` cookie, the two mechanisms the gateway's spec
declares (see [User Services](user-services.md#signed-in-user-services) for the token model and the
auth errors, shared with `SavedPlacesManager` and `FeedbackManager`).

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
`Authorization` header or cookie, and the gateway answers `401 {"detail":"Not authenticated"}`
(`YarrowError.Http(401, "Not authenticated")`).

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
| `updateSuggestion(id, draft, status, rejectReason)` | `Unit` | `GET` then `PUT /api/map-editor/{id}` |
| `updateSuggestion(id, draft, status, rejectReason, createdAt)` | `Unit` | `PUT /api/map-editor/{id}` (a `GET` first only when `createdAt` is `null`) |
| `updateSuggestion(suggestion, status, rejectReason)` | `Unit` | `PUT /api/map-editor/{id}` |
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

`SuggestionDraft` is the payload for `createSuggestion` and `updateSuggestion`. It is sent as the
spec's `MapEditorSchema`, where all five fields are required:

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

Bodies are JSON with sorted keys and whole numbers written as integers (`"object_id":291988`). JSON
has no NaN or infinity, so a draft holding a NaN or infinite number (say, a coordinate from an
uninitialised location fix) throws `YarrowError.Unsupported` and nothing is sent.

## Reading suggestions

```kotlin
// from a coroutine; all reads are suspend functions
val all: List<MapSuggestion> = editor.suggestions()
val mine: List<MapSuggestion> = editor.mySuggestions()
val pending: List<MapSuggestion> = editor.suggestions(withStatus = "pending")
val one: MapSuggestion = editor.suggestion(id = 42)
```

`suggestion(id)` accepts the suggestion as an object, wrapped (`{"data": {...}}`), or as a list,
where the row whose id matches wins. It throws `YarrowError.NoResults` when the response carries no
suggestion. The list calls return an empty list rather than failing when the response holds none.
The status is sent as one path segment, so `"in review/x"` cannot re-route the request.

### Counts

```kotlin
val total: Int = editor.suggestionCount()
val byStatus: Map<String, Int> = editor.suggestionCounts()   // {"pending": 2, "approved": 5}
```

## Update and delete

`PUT /api/map-editor/{id}` replaces the whole suggestion. The spec's `EditSuggestionSchema`
requires every field plus `status` and the integer `created_at`; without them the backend rejects
the edit with `422`. The SDK fills them in, and never makes up a `created_at` (that would rewrite
the creation time):

```kotlin
// from a coroutine

// Moderate a suggestion you read earlier: re-sends its stored fields and created_at.
val one = editor.suggestion(id = 42)
editor.updateSuggestion(one, status = "rejected", rejectReason = "Duplicate report")

// Replace its fields with a draft. The SDK reads the suggestion first and sends its stored
// created_at back unchanged.
editor.updateSuggestion(id = 42, draft = draft, status = "approved")

// Same, with an explicit created_at (the stored integer timestamp): no read.
editor.updateSuggestion(id = 42, draft = draft, status = "approved", createdAt = 1758726000)

editor.deleteSuggestion(id = 42)
```

- `updateSuggestion(id, draft, status, rejectReason)` reads the suggestion (`suggestion(id)`)
  before the `PUT`. If that read fails, its error is thrown; if the stored `created_at` cannot be
  read, the call throws `YarrowError.Decoding`. Nothing is sent in either case.
- `updateSuggestion(id, draft, status, rejectReason, createdAt)` skips the read when `createdAt` is
  not `null`. Pass the stored value unchanged (`MapSuggestion.createdAt` holds its digits).
- `updateSuggestion(suggestion, status, rejectReason)` throws `YarrowError.Decoding` without
  sending anything when the suggestion has no readable `created_at`; use the `createdAt` variant
  then.
- Pass `rejectReason` with a rejection. `deleteSuggestion` and the edits succeed on any 2xx,
  including an empty body.

## MapSuggestion

The backend publishes no response schema, so decoding is tolerant: every field except `id` is
nullable, numbers may arrive as strings, and rows that cannot be decoded are dropped from lists.

| Field | Type | Notes |
|---|---|---|
| `id` | `Int` | Always present (a numeric string is accepted) |
| `objectId` | `Int?` | The referenced map object |
| `action` | `String?` | `"create"`, `"update"`, or `"delete"` |
| `geometryType` | `String?` | e.g. `"point"` |
| `coordinate` | `Coordinate?` | Extracted from `geometry_data`; handles GeoJSON `[lng, lat]` arrays, `{lat, lng}` objects, and stringified coordinate arrays |
| `geometryData` | `Map<String, JsonValue>` | The raw `geometry_data` object as stored; re-sent by `updateSuggestion(suggestion, ...)` |
| `properties` | `Map<String, JsonValue>` | Free-form attributes as submitted |
| `status` | `String?` | Moderation status: `"pending"`, `"approved"`, `"rejected"` |
| `rejectReason` | `String?` | Set when a moderator rejected the suggestion |
| `createdAt` | `String?` | `created_at` as sent; a numeric timestamp is given as its digits (`"1758726000"`) |
| `createdDate` | `Instant?` | `created_at` read as epoch seconds, epoch milliseconds or ISO-8601 (a zone-less time is UTC) |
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

- [User Services](user-services.md) - saved places, folders, reviews and ratings (same token model)
- [Error Handling](error-handling.md) - `YarrowError` cases, coroutine conventions
- [Configuration](configuration.md) - token model (`api_key` vs. user bearer token)
- [Search & Geocoding](search-and-geocoding.md) - where `place.id` / `place.name` come from
