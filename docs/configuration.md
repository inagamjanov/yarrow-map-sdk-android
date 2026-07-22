# Configuration

All global SDK state lives in the `YarrowMaps` object (`uz.yarrow.map_sdk.core`). Configure it once
at launch; managers read the configuration at call time, so runtime changes apply to subsequent
requests without recreating any objects.

Installation (Maven Central coordinates `io.github.inagamjanov:yarrow-map-sdk:2.0.0`) and
requirements are covered in [Getting Started](getting-started.md).

## Configure at launch

Call `configure` once, before rendering a map or using a manager. `Application.onCreate` is the
usual place:

```kotlin
import android.app.Application
import uz.yarrow.map_sdk.core.YarrowMaps

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        YarrowMaps.configure(accessToken = "yarrow_live_sk_...")
    }
}
```

Using a manager before `configure` fails with
[`YarrowError.NotConfigured`](error-handling.md). Calling `configure` again replaces the
configuration and logs a warning (tag `YarrowSDK`).

## The two `configure` overloads

The convenience overload covers the common knobs:

```kotlin
YarrowMaps.configure(
    accessToken = "yarrow_live_sk_...",                  // your project key (required)
    language = "ru",                                     // "ru" / "uz" / "en", default "ru"
    fallback = YarrowMaps.FallbackPolicy.AUTOMATIC,      // default
)
```

The full overload takes a `YarrowMaps.Configuration`, which additionally lets you override the
host base URLs:

```kotlin
YarrowMaps.configure(
    YarrowMaps.Configuration(
        accessToken = "yarrow_live_sk_...",
        language = "ru",
        hosts = YarrowMaps.Hosts.DEFAULT,
        fallback = YarrowMaps.FallbackPolicy.AUTOMATIC,
    )
)
```

### `YarrowMaps.Configuration`

| Property | Type | Default | Meaning |
|---|---|---|---|
| `accessToken` | `String` | required | Project key (`yarrow_live_sk_...`). Sent as the `api_key` query parameter on metered requests. |
| `language` | `String` | `"ru"` | `"ru"` / `"uz"` / `"en"`. Sent as the `Accept-Language` header on every request; also biases tile labels. |
| `hosts` | `Hosts` | `Hosts.DEFAULT` | Base URLs for the map services. |
| `fallback` | `FallbackPolicy` | `AUTOMATIC` | Behavior when a gateway endpoint is unavailable. |

## Runtime properties

Every knob is also exposed as a property on `YarrowMaps`, so you can change it after launch.
Changes apply to subsequent requests:

```kotlin
YarrowMaps.language = "uz"                // future requests send Accept-Language: uz
YarrowMaps.accessToken = "yarrow_live_sk_..."  // rotate the key
YarrowMaps.fallbackPolicy = YarrowMaps.FallbackPolicy.GATEWAY_ONLY

if (!YarrowMaps.isConfigured) {
    YarrowMaps.configure(accessToken = "yarrow_live_sk_...")
}
```

| Property | Type | Access | Behavior before `configure` |
|---|---|---|---|
| `YarrowMaps.isConfigured` | `Boolean` | read-only | Returns `false`. |
| `YarrowMaps.accessToken` | `String` | read/write | Getter throws `IllegalStateException`; setter is a no-op. |
| `YarrowMaps.language` | `String` | read/write | Getter returns `"ru"`; setter is a no-op. |
| `YarrowMaps.fallbackPolicy` | `YarrowMaps.FallbackPolicy` | read/write | Getter returns `AUTOMATIC`; setter is a no-op. |

The setters write into the stored configuration, which is why they do nothing until `configure`
has been called. All access is lock-protected, so it is safe to configure or mutate these
properties from any thread; managers read a consistent snapshot per request.

## How the key is sent

The project key travels as the **`api_key` query parameter** on every metered request. It is never
used as a bearer header:

```
GET https://api.yarrow.uz/api/search/?q=...&api_key=yarrow_live_sk_...
```

- Free GIS endpoints (weather, POI icons, the legacy reverse-geocoding endpoint) omit `api_key`.
- The [Map Editor](map-editor.md) endpoints additionally send the signed-in *user's* token as
  `Authorization: Bearer ...`, on top of the project `api_key`.
- Every request also carries `Accept-Language` with the configured `language`.

## Hosts

`YarrowMaps.Hosts` holds the two base URLs. `Hosts.DEFAULT` is the production pair; a trailing
slash is appended automatically if you omit it.

| Property | Default | Serves |
|---|---|---|
| `gateway` | `https://api.yarrow.uz/api/` | Search, place details, boundaries, routing, bus arrivals, map editor (metered per token) |
| `gis` | `https://gis.yarrow.uz/` | Map style, POI icons, weather, legacy reverse-geocoding and routing |

Point the SDK at a staging gateway like this:

```kotlin
YarrowMaps.configure(
    YarrowMaps.Configuration(
        accessToken = "yarrow_live_sk_...",
        hosts = YarrowMaps.Hosts(
            gateway = "https://staging-api.yarrow.uz/api/",
            gis = "https://gis.yarrow.uz/",
        ),
    )
)
```

## Fallback policy

`YarrowMaps.FallbackPolicy` controls what happens when a gateway endpoint misbehaves:

| Policy | Behavior |
|---|---|
| `AUTOMATIC` *(default)* | Try the gateway first. On an HTTP error (any non-2xx status), a network failure, or a response that fails to decode, retry the request's legacy GIS variant when one exists. Keeps every capability working even when a gateway endpoint is down. |
| `GATEWAY_ONLY` | Never fall back; gateway errors surface as-is. Also switches reverse geocoding and the map style to the gateway's tokenized (metered) endpoints, see below. |
| `GIS_ONLY` | Requests that have a legacy GIS variant skip the gateway and go straight to the GIS host. Useful for debugging or a gateway outage. Requests without a legacy variant still use the gateway. |

### What each capability uses

- **Gateway only** (no legacy variant, identical under every policy): search (`GET /api/search/`),
  place details (`GET /api/search/{id}`), boundaries (`GET /api/search/boundary/{id}`),
  bus arrivals (`GET /api/bus/{id}`), map editor (`/api/map-editor/...`).
- **Gateway with a GIS fallback**: routing. `POST /api/routing/route` falls back to the legacy
  `POST /route/` on the GIS host (the fallback is also metered with `api_key`).
- **GIS host**: reverse geocoding (`POST /api/geocoding/`), weather (`GET /api/weather/`),
  POI icons (`GET /icons-image/`). The base-map style comes from `styles/`, `styles/satellite/`,
  or `styles/hybrid/` on the GIS host.
- **`GATEWAY_ONLY` switches**: reverse geocoding moves to the gateway's
  `GET /api/geocoding/address`, and the map style becomes the tokenized (metered)
  `GET /api/style/get-style?api_key=...`.
- **Derived client-side** (no dedicated endpoint): forward geocoding is layered on search;
  the distance matrix is computed from pairwise routing requests.

## Timeouts

Requests use a shared HTTP client with 30-second connect, read, and write timeouts. The timeouts
are not configurable.

## See also

- [Getting Started](getting-started.md) - installation, permissions, first map
- [Error Handling](error-handling.md) - `YarrowError`, `YarrowResult`, threading conventions
- [Map Editor](map-editor.md) - the one API area that also uses a user bearer token
- [Documentation index](README.md)
