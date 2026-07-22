# Map Editor — Incidents & Suggestions

`MapEditorManager` files map incident reports and edit suggestions (`/api/map-editor/`). Users flag
problems on the map — a crash, a closed road, wrong map data — and each report lands in a
moderation queue as a *suggestion*.

These endpoints act **on behalf of a signed-in user**: the manager takes an authorization callback
that supplies the user's access token (sent as `Authorization: Bearer …`, in addition to the SDK's
`api_key`).

```kotlin
val editor = MapEditorManager { session.accessToken }   // called before each request
// or with a fixed token:
val editor = MapEditorManager(token = "…")
```

## Report an incident (the one-liner)

```kotlin
editor.reportIncident(
    category = IncidentCategory.ROAD_CLOSED,
    at = coordinate,
    comment = "Blocked by construction",     // optional
    placeId = place.id,                      // optional — when it's a known POI
    placeName = place.name,                  // optional — helps moderators
)
```

Categories: `CRASH`, `ROAD_CLOSED`, `ROAD_WORKS`, `TRAFFIC_JAM`, `POLICE`, `HAZARD`, `MAP_ERROR`,
`OTHER`.

A normal return means the report was accepted (it lands with status `"pending"`). Creation returns
no id — read your reports back via `mySuggestions()`.

## Generic suggestions (any map edit)

`action` is a strict backend enum — `CREATE` / `UPDATE` / `DELETE`; `geometryType` is validated
(`"point"` for point geometry):

```kotlin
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
```

`SuggestionDraft.incident(category, at, comment, placeId, placeName)` builds the incident-shaped
draft used by `reportIncident`.

## Reading & managing

```kotlin
val all: List<MapSuggestion> = editor.suggestions()
val mine: List<MapSuggestion> = editor.mySuggestions()
val pending: List<MapSuggestion> = editor.suggestions(withStatus = "pending")
val one: MapSuggestion = editor.suggestion(id = 42)

val total: Int = editor.suggestionCount()
val byStatus: Map<String, Int> = editor.suggestionCounts()      // {"pending": 2, "approved": 5}

editor.updateSuggestion(id = 42, draft = draft, status = "approved")
editor.updateSuggestion(id = 42, draft = draft, status = "rejected", rejectReason = "duplicate")
editor.deleteSuggestion(id = 42)
```

`MapSuggestion` decodes tolerantly (the backend publishes no response schema): `id`, `objectId`,
`action`, `geometryType`, `coordinate`, `properties` (`Map<String, JsonValue>`), `status`,
`rejectReason`, `createdAt`, plus typed `category` / `comment` accessors for incident reports.

## Callback overloads

```kotlin
editor.reportIncident(IncidentCategory.HAZARD, at = coord) { result -> … }
editor.mySuggestions { result -> … }
```

## See also

- [Error Handling](error-handling.md)
- [Configuration](configuration.md) — token model (`api_key` vs. user bearer token)
