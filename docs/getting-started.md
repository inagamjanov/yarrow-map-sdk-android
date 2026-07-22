# Getting Started

## Requirements

- Android **8.0+ (API 26)**, `compileSdk 35`
- Kotlin **2.0**, Jetpack Compose
- A Yarrow project key (`yarrow_live_sk_...`)

## 1. Add the dependency

The SDK is published to **GitHub Packages** as `io.github.inagamjanov:yarrow-map-sdk`. GitHub Packages
requires authentication to download (even from public repos), so first create a GitHub
**personal access token (classic)** with the `read:packages` scope
(GitHub → Settings → Developer settings → Personal access tokens), and store it in your global
`~/.gradle/gradle.properties`:

```properties
gpr.user=YOUR_GITHUB_USERNAME
gpr.key=ghp_yourTokenHere
```

Then wire the repository and dependency:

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

// app/build.gradle.kts
dependencies {
    implementation("io.github.inagamjanov:yarrow-map-sdk:2.0.0")
}
```

## 2. Declare permissions

```xml
<uses-permission android:name="android.permission.INTERNET" />
<!-- Only if you use the user-location puck / follow modes: -->
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
```

The SDK **never requests permissions itself**. Request location permission from your own UI before
calling `showUserLocation()`; without it the call is a no-op.

## 3. Configure the SDK

Call `configure` **once**, before any map or manager is used, typically in `Application.onCreate`:

```kotlin
import uz.yarrow.map_sdk.core.YarrowMaps

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        YarrowMaps.configure(accessToken = "yarrow_live_sk_...")
    }
}
```

See [Configuration](configuration.md) for language, hosts, and fallback options.

## 4. Show your first map

```kotlin
import uz.yarrow.map_sdk.map.*
import uz.yarrow.map_sdk.model.Coordinate

@Composable
fun MapScreen() {
    var controller by remember { mutableStateOf<YarrowMapController?>(null) }

    YarrowMapView(
        modifier = Modifier.fillMaxSize(),
        styleMode = StyleMode.STANDARD,          // STANDARD / SATELLITE / HYBRID
        theme = MapTheme.LIGHT,                  // LIGHT / DARK
        initialCamera = CameraPosition(center = Coordinate(41.311, 69.280), zoom = 13.0),
    ) { c ->
        controller = c
        c.onTap { coord -> Log.d("map", "tapped $coord") }
    }
}
```

`onReady` fires exactly once, when the map and its style are loaded. Keep the controller reference
to drive the map imperatively; everything you add through it survives style and theme switches.

All parameters have defaults; the minimal form is `YarrowMapView { controller -> ... }`.

## 5. Call a service

Services are lightweight objects; create them where needed. They read the global token.

```kotlin
// suspend-first:
viewModelScope.launch {
    try {
        val page = SearchManager().search("кофе", SearchOptions(near = center))
        controller?.showPlaces(page.results)
    } catch (e: YarrowError) {
        Log.e("search", e.message ?: "")
    }
}

// or callback-style:
SearchManager().search("кофе") { result ->
    result.onSuccess { page -> controller?.showPlaces(page.results) }
        .onFailure { e -> Log.e("search", e.message ?: "") }
}
```

## The sample app

The repo ships a runnable **`:app`** module that exercises every SDK feature behind buttons:
markers, clustering, shapes, zones, GeoJSON, heatmaps, ground overlays, routing, marker animation,
dragging, geofencing, offline download, stop-order optimization, and more.

1. Add your key to the git-ignored `local.properties`: `yarrow.accessToken=yarrow_live_sk_...`
2. Run:

```bash
./gradlew :app:installDebug
```

## Next steps

- [Map & Camera](map-and-camera.md): drive the camera, listen to events
- [Annotations & Overlays](annotations.md): put content on the map
- [Search & Geocoding](search-and-geocoding.md) · [Routing & Navigation](routing-and-navigation.md)
