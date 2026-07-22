# Configuration

All global state lives in the `YarrowMaps` object (`uz.yarrow.map_sdk.core`). Configure once at
launch; managers read the configuration at call time, so runtime changes apply to subsequent
requests without recreating anything.

## Basic

```kotlin
YarrowMaps.configure(
    accessToken = "yarrow_live_sk_...",                  // your project key
    language = "ru",                                     // "ru" / "uz" / "en"
    fallback = YarrowMaps.FallbackPolicy.AUTOMATIC,
)
```

Or with the full configuration object:

```kotlin
YarrowMaps.configure(
    YarrowMaps.Configuration(
        accessToken = "yarrow_live_sk_...",
        language = "ru",
        hosts = YarrowMaps.Hosts.DEFAULT,                // override base URLs if needed
        fallback = YarrowMaps.FallbackPolicy.AUTOMATIC,
    )
)
```

Calling `configure` again replaces the configuration (a warning is logged).

## Runtime knobs

```kotlin
YarrowMaps.language = "uz"          // re-biases future requests (Accept-Language)
YarrowMaps.accessToken = "..."      // rotate the key at runtime
YarrowMaps.fallbackPolicy = YarrowMaps.FallbackPolicy.GATEWAY_ONLY
val ok: Boolean = YarrowMaps.isConfigured
```

Using a manager before `configure` fails with [`YarrowError.NotConfigured`](error-handling.md).

## How the token is sent

The project key is sent as the **`api_key` query parameter** on every metered request; it is never
used as a bearer header. (The [Map Editor](map-editor.md) additionally sends the *user's* token as
`Authorization: Bearer ...`.)

## Hosts

| Host | Default | Serves |
|---|---|---|
| `gateway` | `https://api.yarrow.uz/api/` | Search, place details, routing, map editor (metered per token) |
| `gis` | `https://gis.yarrow.uz/` | Map style, POI icons, weather, legacy reverse-geocode & routing |

```kotlin
YarrowMaps.configure(YarrowMaps.Configuration(
    accessToken = "...",
    hosts = YarrowMaps.Hosts(gateway = "https://staging-api.yarrow.uz/api/", gis = "https://gis.yarrow.uz/"),
))
```

## Fallback policy

Controls what happens when a gateway endpoint is unavailable:

| Policy | Behavior |
|---|---|
| `AUTOMATIC` *(default)* | Try the gateway; on a `5xx` **or a decode failure**, retry the request's legacy GIS variant. Keeps every capability working even when a gateway endpoint misbehaves. |
| `GATEWAY_ONLY` | Gateway only; surface its errors. The map style also becomes the tokenized (metered) `GET /api/style/get-style`. |
| `GIS_ONLY` | Force the legacy host (debugging / gateway outage). |

What each capability uses (matching the gateway OpenAPI):

- **Gateway:** search (`/api/search/`), place details, boundaries, routing (`/api/routing/route`),
  bus arrivals, map editor
- **GIS:** map style, POI icons, weather, reverse-geocoding (`GATEWAY_ONLY` switches geocoding and
  the style to the gateway's tokenized endpoints)
- **Derived client-side:** forward geocoding (layered on search), distance matrix (pairwise routing)

## See also

- [Error Handling](error-handling.md)
- [Getting Started](getting-started.md)
