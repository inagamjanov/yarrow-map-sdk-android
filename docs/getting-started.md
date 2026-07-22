# Getting Started

This guide takes you from an empty project to a rendered map with a working service call:
add the dependency, declare permissions, configure the token, show a map, run a search.

## Requirements

- Android **8.0+ (API 26)**, `compileSdk 35`
- Kotlin **2.0**, Jetpack Compose
- A Yarrow project key (`yarrow_live_sk_...`)

## 1. Add the dependency

The SDK is published to **Maven Central**. No token, no extra repository setup:

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
}
```

Make sure `mavenCentral()` is in your repository list (it is in every default Android
project template):

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
```

The Maven group id is `io.github.inagamjanov`, but the Kotlin package is unchanged: all
imports stay `uz.yarrow.map_sdk.*`.

### Alternative: GitHub Packages

The same artifact is also published to GitHub Packages. Use this only if your organization
mirrors dependencies through GitHub; unlike Maven Central it requires authentication even
for public packages.

Create a GitHub **personal access token (classic)** with the `read:packages` scope
(GitHub -> Settings -> Developer settings -> Personal access tokens) and store it in your
global `~/.gradle/gradle.properties`:

```properties
gpr.user=YOUR_GITHUB_USERNAME
gpr.key=ghp_yourTokenHere
```

Then add the repository; the dependency line is identical:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/inagamjanov/yarrow-map-sdk-android")
            credentials {
                username = providers.gradleProperty("gpr.user").orNull
                    ?: System.getenv("GITHUB_USERNAME")
                password = providers.gradleProperty("gpr.key").orNull
                    ?: System.getenv("GITHUB_TOKEN")
            }
        }
    }
}
```

## 2. Declare permissions

```xml
<!-- AndroidManifest.xml -->
<uses-permission android:name="android.permission.INTERNET" />

<!-- Only if you use the user-location puck / follow modes: -->
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
```

The SDK never requests permissions itself. Request location permission from your own UI
before calling `showUserLocation()`; without a granted fine or coarse location permission
the call is a no-op that logs a warning.

## 3. Configure the SDK

Call `YarrowMaps.configure` once, before any map or manager is used, typically in
`Application.onCreate`:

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

Register the class in the manifest (`<application android:name=".App" ...>`) if you have
not already. Calling a service manager before `configure` fails with
`YarrowError.NotConfigured`, whose message names the missing call, so a forgotten token
fails fast instead of as an opaque auth error on every request.

The overload above also accepts `language` (`"ru"` default, `"uz"`, `"en"`) and a
`fallback` policy; the full `Configuration` form adds custom hosts. See
[Configuration](configuration.md).

## 4. Show your first map

`YarrowMapView` is a composable. It renders the map and calls `onReady` exactly once, when
the map and its style have loaded, handing you a `YarrowMapController` to drive the map
imperatively:

```kotlin
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import uz.yarrow.map_sdk.map.CameraPosition
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.StyleMode
import uz.yarrow.map_sdk.map.YarrowMapController
import uz.yarrow.map_sdk.map.YarrowMapView
import uz.yarrow.map_sdk.model.Coordinate

@Composable
fun MapScreen() {
    var controller by remember { mutableStateOf<YarrowMapController?>(null) }

    YarrowMapView(
        modifier = Modifier.fillMaxSize(),
        styleMode = StyleMode.STANDARD,
        theme = MapTheme.LIGHT,
        initialCamera = CameraPosition(center = Coordinate(41.311, 69.280), zoom = 13.0),
    ) { map ->
        controller = map
        map.onTap { coordinate -> Log.d("map", "tapped $coordinate") }
    }
}
```

All parameters have defaults; the minimal form is `YarrowMapView { controller -> ... }`.

| Parameter | Type | Default | Notes |
|---|---|---|---|
| `modifier` | `Modifier` | `Modifier` | The view fills its container. |
| `styleMode` | `StyleMode` | `STANDARD` | `STANDARD`, `SATELLITE`, or `HYBRID`. Changing it on recomposition applies the new style. |
| `theme` | `MapTheme` | `LIGHT` | `LIGHT` or `DARK`. Changing it on recomposition applies the new theme. |
| `initialCamera` | `CameraPosition` | `CameraPosition.TASHKENT` | Initial-only. Move the camera afterwards through the controller. |
| `gestures` | `GestureOptions` | `GestureOptions()` | Zoom, scroll, and rotate on; pitch off. Changing it on recomposition applies. |
| `onReady` | `(YarrowMapController) -> Unit` | required | Called once when the map and style are loaded. |

Keep the controller reference and drive the map through it: everything you add (markers,
shapes, routes) is registered by the controller and re-rendered automatically after every
style or theme switch. Lifecycle is handled internally; there is no `onCreate`/`onDestroy`
forwarding to write.

## 5. Call a service

Service managers (`SearchManager`, `RoutingManager`, `GeocodingManager`, ...) are
stateless and cheap; create them where needed. They read the global configuration at call
time, so a token rotation or language switch applies to the next request.

Operations are suspend functions; the most common ones also have a callback overload.
The suspend form throws `YarrowError` on failure:

```kotlin
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.YarrowMapController
import uz.yarrow.map_sdk.service.SearchManager
import uz.yarrow.map_sdk.service.SearchOptions

class MapViewModel : ViewModel() {
    fun findCoffee(controller: YarrowMapController) {
        viewModelScope.launch {
            try {
                val page = SearchManager().search(
                    "coffee",
                    SearchOptions(near = controller.camera.center),
                )
                controller.showPlaces(page.results)
            } catch (e: YarrowError) {
                Log.e("search", e.message ?: "search failed")
            }
        }
    }
}
```

The callback form takes the same arguments plus a trailing callback and delivers a
`YarrowResult` on the main thread:

```kotlin
SearchManager().search("coffee") { result ->
    result
        .onSuccess { page -> controller.showPlaces(page.results) }
        .onFailure { error -> Log.e("search", error.message ?: "search failed") }
}
```

`showPlaces` renders the results as a clustered marker group with the default POI pin. See
[Search & Geocoding](search-and-geocoding.md) for options and the other search operations,
and [Error Handling](error-handling.md) for the `YarrowError` cases.

## Run the sample app

The repo at [github.com/inagamjanov/yarrow-map-sdk-android](https://github.com/inagamjanov/yarrow-map-sdk-android)
ships a runnable `:app` module that exercises every SDK feature from a categorized demo sheet:
markers, clustering, shapes, zones, GeoJSON, heatmaps, ground overlays, routing, marker animation,
dragging, geofencing, offline download, stop-order optimization, and more, plus a live search bar
and quick-action buttons for locate/zoom/style.

1. Add your key to the git-ignored `local.properties` at the repo root:

   ```properties
   yarrow.accessToken=yarrow_live_sk_...
   ```

   The build script injects it as a `BuildConfig` field, so it never lands in version
   control.

2. Build and install:

   ```bash
   ./gradlew :app:installDebug
   ```

## See also

- [Configuration](configuration.md): language, hosts, gateway/GIS fallback, token rotation
- [Map & Camera](map-and-camera.md): camera moves, fitting, constraints, events, snapshots
- [Annotations & Overlays](annotations.md): markers, clustering, shapes, zones, heatmaps
- [Search & Geocoding](search-and-geocoding.md) and [Routing & Navigation](routing-and-navigation.md)
- [Error Handling](error-handling.md): `YarrowError`, `YarrowResult`, threading conventions
- [Documentation index](README.md)
