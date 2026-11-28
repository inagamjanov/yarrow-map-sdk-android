package uz.yarrow.sample

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.CameraPosition
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.StyleMode
import uz.yarrow.map_sdk.map.UserTrackingMode
import uz.yarrow.map_sdk.map.YarrowMapController
import uz.yarrow.map_sdk.map.YarrowMapView
import uz.yarrow.map_sdk.map.annotations.Circle
import uz.yarrow.map_sdk.map.annotations.GeoJsonOverlay
import uz.yarrow.map_sdk.map.annotations.Heatmap
import uz.yarrow.map_sdk.map.annotations.ImageOverlay
import uz.yarrow.map_sdk.map.annotations.Marker
import uz.yarrow.map_sdk.map.annotations.MarkerAnchor
import uz.yarrow.map_sdk.map.annotations.MarkerLabel
import uz.yarrow.map_sdk.map.annotations.Polygon
import uz.yarrow.map_sdk.map.annotations.Polyline
import uz.yarrow.map_sdk.map.annotations.Zone
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.service.DistanceMatrixManager
import uz.yarrow.map_sdk.service.GeocodingManager
import uz.yarrow.map_sdk.service.GeofenceTracker
import uz.yarrow.map_sdk.service.OfflineMapManager
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.service.SearchManager
import uz.yarrow.map_sdk.service.SearchOptions
import uz.yarrow.map_sdk.service.WeatherManager
import uz.yarrow.map_sdk.R as SdkR
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// Demo geometry around Guliston: routing and map data cover the Guliston / Syrdarya area,
// not Tashkent (a route between Tashkent points throws YarrowError.OutsideCoverage).
private val CENTER = Coordinate(40.4995, 68.7813)
private val ROUTE_A = Coordinate(40.4879, 68.7417)
private val ROUTE_B = Coordinate(40.5159, 68.7833)
private val LINE = listOf(
    Coordinate(40.493, 68.772), Coordinate(40.500, 68.782), Coordinate(40.508, 68.792),
)
private val POLY = listOf(
    Coordinate(40.488, 68.762), Coordinate(40.488, 68.777),
    Coordinate(40.498, 68.777), Coordinate(40.498, 68.762),
)
private val ZONE_RING = listOf(
    Coordinate(40.503, 68.797), Coordinate(40.503, 68.812),
    Coordinate(40.513, 68.812), Coordinate(40.513, 68.797),
)
private const val GEOJSON =
    """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":[[[69.24,41.29],[69.26,41.29],[69.26,41.31],[69.24,41.31],[69.24,41.29]]]}},
        {"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[69.25,41.30]}}
    ]}"""

/** A short drive used by track playback and the directional polyline. */
private val TRACK = listOf(
    Coordinate(40.483, 68.757), Coordinate(40.488, 68.764), Coordinate(40.491, 68.772),
    Coordinate(40.496, 68.776), Coordinate(40.499, 68.782), Coordinate(40.504, 68.788),
    Coordinate(40.509, 68.794),
)

/** Deterministic golden-angle spiral of weighted heatmap samples around the center. */
private val HEAT_POINTS: List<Heatmap.Point> = buildList {
    for (i in 0 until 40) {
        val angle = i * 137.5 * PI / 180.0
        val r = 0.004 * sqrt(i / 40.0)
        add(
            Heatmap.Point(
                Coordinate(CENTER.latitude + r * sin(angle), CENTER.longitude + r * cos(angle) * 1.3),
                weight = 1.0 + (i % 3),
            )
        )
    }
}

/** Delivery stops for the waypoint-order optimizer. */
private val STOPS = listOf(
    Coordinate(40.514, 68.730), Coordinate(40.488, 68.820),
    Coordinate(40.473, 68.757), Coordinate(40.526, 68.836),
)

/** The demo catalog over a map. [onStartNavigation] opens the turn-by-turn demo (NavigationDemo). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapDemoScreen(onStartNavigation: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scaffoldState = rememberBottomSheetScaffoldState()

    var controller by remember { mutableStateOf<YarrowMapController?>(null) }

    // Toggle-style demo state.
    var styleMode by remember { mutableStateOf(StyleMode.STANDARD) }
    var darkMap by remember { mutableStateOf(false) }
    var buildingsOn by remember { mutableStateOf(true) }
    var heatmapOn by remember { mutableStateOf(false) }
    var overlayOn by remember { mutableStateOf(false) }
    var dragPinOn by remember { mutableStateOf(false) }
    var geofenceOn by remember { mutableStateOf(false) }
    var geofenceTracker by remember { mutableStateOf<GeofenceTracker?>(null) }

    // One-shot demo state.
    var carAdded by remember { mutableStateOf(false) }
    var carAtB by remember { mutableStateOf(false) }
    var offlineProgress by remember { mutableStateOf<Int?>(null) }

    // Search state.
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<YPlace>>(emptyList()) }
    var showResults by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    // Catalog filter (null shows every section).
    var selectedSection by remember { mutableStateOf<String?>(null) }

    val pin = remember { PinFactory.disc(0xFF1E88E5.toInt()) }
    val carBitmap = remember {
        runCatching { BitmapFactory.decodeResource(context.resources, SdkR.drawable.on_way) }.getOrNull()
            ?.let { Bitmap.createScaledBitmap(it, 56, 56, true) }
            ?: PinFactory.disc(0xFF00897B.toInt())
    }

    // Request location permission up front so "My location" works.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { }
    LaunchedEffect(Unit) {
        permissionLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    // Snackbar feedback; each message replaces the current one instead of queueing.
    fun notify(message: String) {
        scope.launch {
            scaffoldState.snackbarHostState.currentSnackbarData?.dismiss()
            scaffoldState.snackbarHostState.showSnackbar(message, duration = SnackbarDuration.Short)
        }
    }

    fun withController(action: (YarrowMapController) -> Unit) {
        val c = controller
        if (c == null) notify("Map not ready yet.") else action(c)
    }

    fun runSearch() {
        val c = controller
        if (c == null) {
            notify("Map not ready yet.")
            return
        }
        val term = query.trim()
        if (term.isEmpty()) return
        // Cancel any in-flight search so a slow earlier request cannot
        // overwrite results or hide the spinner of this newer one.
        searchJob?.cancel()
        searchJob = scope.launch {
            searching = true
            try {
                val page = SearchManager().search(term, SearchOptions(near = c.camera.center))
                results = page.results
                showResults = page.results.isNotEmpty()
                c.showPlaces(page.results)
                if (page.results.isEmpty()) notify("No places found for \"$term\"")
            } catch (e: YarrowError) {
                notify("Search failed: ${e.message}")
            } finally {
                // Skip when cancelled: a replacement search owns the flag now.
                if (isActive) searching = false
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        searchJob = null
        searching = false
        query = ""
        results = emptyList()
        showResults = false
        controller?.clearPlaces()
    }

    fun openPlace(place: YPlace) {
        showResults = false
        val coordinate = place.coordinate
        if (coordinate == null) {
            notify("'${place.name}' has no coordinate")
            return
        }
        withController { it.animateCamera(to = coordinate, zoom = 16.0) }
    }

    val sections = listOf(
        DemoSection(
            "Markers",
            listOf(
                DemoItem("marker", "Add marker", "Pin with a label at Amir Temur square", Icons.Default.Place) {
                    withController {
                        it.addMarker(
                            Marker(
                                id = "demo", image = pin, coordinate = CENTER,
                                anchor = MarkerAnchor.BOTTOM, label = MarkerLabel("Amir Temur sq."), popIn = true,
                            ),
                        )
                        notify("Marker added at center")
                    }
                },
                DemoItem("car", "Animate car", "Glide a car marker between two points", Icons.Default.PlayArrow) {
                    withController { c ->
                        if (!carAdded) {
                            c.addMarker(Marker(id = "car", image = carBitmap, coordinate = ROUTE_A, rotatesWithMap = true))
                            carAdded = true
                        }
                        val target = if (carAtB) ROUTE_A else ROUTE_B
                        carAtB = !carAtB
                        notify("Car gliding...")
                        c.animateMarker("car", target, durationMs = 4_000, rotateAlongPath = true) {
                            notify("Car arrived")
                        }
                    }
                },
                DemoItem("drag-pin", "Draggable pin", "Long-press the blue pin, then drag it", Icons.Default.Edit, checked = dragPinOn) {
                    withController {
                        if (dragPinOn) {
                            it.removeMarker("drag-pin")
                            dragPinOn = false
                            notify("Draggable pin removed")
                        } else {
                            it.addMarker(
                                Marker(id = "drag-pin", image = pin, coordinate = CENTER, anchor = MarkerAnchor.BOTTOM, draggable = true)
                            )
                            dragPinOn = true
                            notify("Long-press the blue pin, then drag it")
                        }
                    }
                },
                DemoItem("callout", "Callout", "Text bubble anchored at the center", Icons.Default.Info) {
                    withController {
                        it.showCallout(at = CENTER, text = "Amir Temur Square")
                        notify("Callout shown")
                    }
                },
            ),
        ),
        DemoSection(
            "Shapes & overlays",
            listOf(
                DemoItem("polyline", "Polyline", "Blue line across the center") {
                    withController {
                        it.addPolyline(Polyline(id = "line", coordinates = LINE, color = "#1E88E5", width = 6.0))
                        notify("Polyline added")
                    }
                },
                DemoItem("polygon", "Polygon", "Green fill over a city block") {
                    withController {
                        it.addPolygon(Polygon(id = "poly", coordinates = POLY, fillColor = "#43A047", opacity = 0.3))
                        notify("Polygon added")
                    }
                },
                DemoItem("circle", "Circle", "800 m radius around the center") {
                    withController {
                        it.addCircle(Circle(id = "circle", center = CENTER, radius = 800.0))
                        notify("800 m circle added")
                    }
                },
                DemoItem("zone", "Restricted zone", "Hatched no-go area, tap it for events") {
                    withController { c ->
                        val zone = Zone(id = "zone", coordinates = ZONE_RING, name = "No-go area", style = Zone.Style.RESTRICTED)
                        if (zone != null) {
                            c.addZone(zone)
                            notify("Restricted zone added (tap it)")
                        } else {
                            notify("Zone needs at least 3 points")
                        }
                    }
                },
                DemoItem("geojson", "GeoJSON overlay", "Polygon and point from a raw document") {
                    withController {
                        try {
                            it.addGeoJson(GeoJsonOverlay(id = "geo", geoJson = GEOJSON))
                            notify("GeoJSON overlay added")
                        } catch (e: YarrowError) {
                            notify("GeoJSON failed: ${e.message}")
                        }
                    }
                },
                DemoItem("arrows", "Direction arrows", "Polyline with travel-direction arrows") {
                    withController {
                        it.addPolyline(
                            Polyline(id = "arrows", coordinates = TRACK, color = "#7E57C2", width = 6.0, directionArrows = true)
                        )
                        notify("Directional polyline added")
                    }
                },
                DemoItem("heatmap", "Heatmap", "40 weighted points around the center", checked = heatmapOn) {
                    withController {
                        if (heatmapOn) {
                            it.removeHeatmap("heat")
                            heatmapOn = false
                            notify("Heatmap removed")
                        } else {
                            it.addHeatmap(Heatmap(id = "heat", points = HEAT_POINTS, radius = 40.0, intensity = 1.2))
                            heatmapOn = true
                            notify("Heatmap: ${HEAT_POINTS.size} weighted points")
                        }
                    }
                },
                DemoItem("ground-overlay", "Ground overlay", "Parking scheme pinned to the map", checked = overlayOn) {
                    withController {
                        if (overlayOn) {
                            it.removeImageOverlay("scheme")
                            overlayOn = false
                            notify("Ground overlay removed")
                        } else {
                            it.addImageOverlay(
                                ImageOverlay.fromBounds(
                                    id = "scheme",
                                    image = PinFactory.schemeBitmap(),
                                    bounds = BBox(41.298, 69.263, 41.303, 69.272),
                                    opacity = 0.75,
                                )
                            )
                            overlayOn = true
                            notify("Ground overlay (lot scheme) added")
                        }
                    }
                },
            ),
        ),
        DemoSection(
            "Camera & style",
            listOf(
                DemoItem("camera-center", "Center camera", "Fly to Amir Temur square", Icons.Default.Place) {
                    withController { it.animateCamera(to = CENTER, zoom = 14.0) }
                },
                DemoItem("satellite", "Satellite style", "Swap the base map to imagery", checked = styleMode == StyleMode.SATELLITE) {
                    withController {
                        val next = if (styleMode == StyleMode.SATELLITE) StyleMode.STANDARD else StyleMode.SATELLITE
                        styleMode = next
                        it.setStyleMode(next)
                        notify(if (next == StyleMode.SATELLITE) "Satellite style" else "Standard style")
                    }
                },
                DemoItem("dark", "Dark map theme", "Base map only, app UI unchanged", checked = darkMap) {
                    withController {
                        darkMap = !darkMap
                        it.setTheme(if (darkMap) MapTheme.DARK else MapTheme.LIGHT)
                        notify(if (darkMap) "Dark map theme" else "Light map theme")
                    }
                },
                DemoItem("buildings", "3D buildings", "Show or hide building extrusions", Icons.Default.Home, checked = buildingsOn) {
                    withController {
                        buildingsOn = !buildingsOn
                        it.setBuildingsVisible(buildingsOn)
                        notify(if (buildingsOn) "3D buildings on" else "3D buildings off")
                    }
                },
            ),
        ),
        DemoSection(
            "Search & places",
            listOf(
                DemoItem("pois", "Cafes nearby", "Search cafes and cluster the results", Icons.Default.Search) {
                    withController { c ->
                        scope.launch {
                            try {
                                val page = SearchManager().search("кафе", SearchOptions(near = CENTER))
                                c.showPlaces(page.results)
                                notify("Showing ${page.results.size} POIs (total ${page.total})")
                            } catch (e: YarrowError) {
                                notify("Search failed: ${e.message}")
                            }
                        }
                    }
                },
                DemoItem("reverse-geocode", "Reverse geocode", "Address of the map center", Icons.Default.Info) {
                    scope.launch {
                        try {
                            val address = GeocodingManager().reverse(CENTER)
                            notify("Address: ${address.formatted.ifEmpty { "unknown" }}")
                        } catch (e: YarrowError) {
                            notify("Geocode failed: ${e.message}")
                        }
                    }
                },
            ),
        ),
        DemoSection(
            "Routing",
            listOf(
                DemoItem("route", "Route A to B", "Car route with distance and time", Icons.AutoMirrored.Filled.Send) {
                    withController { c ->
                        notify("Routing...")
                        c.addRoute(from = ROUTE_A, to = ROUTE_B, profile = RouteProfile.CAR) { result ->
                            result
                                .onSuccess { route ->
                                    c.fitRoute(route)
                                    val km = (route.primary?.distance ?: 0.0) / 1000.0
                                    val minutes = (route.primary?.duration ?: 0.0) / 60.0
                                    val steps = route.directions.firstOrNull()?.steps?.size ?: 0
                                    notify("Route: %.1f km / %.0f min / %d steps".format(km, minutes, steps))
                                }
                                .onFailure { notify("Route failed: ${it.message}") }
                        }
                    }
                },
                DemoItem("optimize-stops", "Optimize stops", "Best visiting order for four stops", Icons.AutoMirrored.Filled.List) {
                    scope.launch {
                        try {
                            notify("Optimizing stop order (matrix)...")
                            val order = DistanceMatrixManager().optimizeOrder(CENTER, STOPS)
                            notify("Best order: ${order.joinToString(" > ") { "S${it + 1}" }}")
                        } catch (e: YarrowError) {
                            notify("Optimize failed: ${e.message}")
                        }
                    }
                },
                DemoItem("along-route", "Search along route", "Pharmacies within 500 m of the route", Icons.Default.Search) {
                    withController { c ->
                        scope.launch {
                            try {
                                notify("Searching along the route...")
                                val route = RoutingManager().route(ROUTE_A, ROUTE_B)
                                c.drawRoute(route)
                                val places = SearchManager().searchAlongRoute("аптека", route, corridorKm = 0.5)
                                c.showPlaces(places)
                                notify("${places.size} places within 500 m of the route")
                            } catch (e: YarrowError) {
                                notify("Along-route failed: ${e.message}")
                            }
                        }
                    }
                },
            ),
        ),
        DemoSection(
            "Navigation",
            listOf(
                DemoItem("navigation", "Simulated trip", "Turn-by-turn drive across Guliston", Icons.Default.PlayArrow) {
                    onStartNavigation()
                },
            ),
        ),
        DemoSection(
            "Location & tracking",
            listOf(
                DemoItem("my-location", "My location", "Show the puck and follow the camera", Icons.Default.LocationOn) {
                    withController {
                        it.showUserLocation()
                        it.setUserTracking(UserTrackingMode.FOLLOW)
                        notify("Following your location (grant permission if prompted)")
                    }
                },
                DemoItem("play-track", "Play track", "Replay a recorded drive", Icons.Default.PlayArrow) {
                    withController { c ->
                        notify("Playing track...")
                        c.playTrack(TRACK, durationMs = 6_000) { notify("Track playback finished") }
                    }
                },
                DemoItem("geofence", "Geofence", "400 m fence with a simulated drive", Icons.Default.Warning, checked = geofenceOn) {
                    withController { c ->
                        if (geofenceOn) {
                            c.removeCircle("fence")
                            geofenceTracker?.clear()
                            geofenceTracker = null
                            geofenceOn = false
                            notify("Geofence removed")
                        } else {
                            c.addCircle(
                                Circle(id = "fence", center = CENTER, radius = 400.0, fillColor = "#7CB342", strokeColor = "#7CB342")
                            )
                            val fences = GeofenceTracker(dwellMillis = 2_000)
                            fences.addCircular("center-fence", CENTER, 400.0)
                            geofenceTracker = fences
                            geofenceOn = true
                            notify("Simulating a drive through the fence...")
                            scope.launch {
                                val outside = Coordinate(CENTER.latitude + 0.01, CENTER.longitude)
                                val log = StringBuilder()
                                fences.update(outside)
                                fences.update(CENTER).forEach { log.append(it.type).append(' ') }
                                delay(2_200)
                                fences.update(CENTER).forEach { log.append(it.type).append(' ') }
                                fences.update(outside).forEach { log.append(it.type).append(' ') }
                                notify("Geofence events: ${log.toString().trim()}")
                            }
                        }
                    }
                },
            ),
        ),
        DemoSection(
            "Data & offline",
            listOf(
                DemoItem("weather", "Weather", "Current temperature at the center", Icons.Default.Info) {
                    scope.launch {
                        try {
                            val forecast = WeatherManager().forecast(at = CENTER)
                            val t = forecast.current?.main?.temp
                            notify(if (t != null) "Weather: ${t.toInt()}°" else "No weather data")
                        } catch (e: YarrowError) {
                            notify("Weather failed: ${e.message}")
                        }
                    }
                },
                DemoItem("snapshot", "Snapshot", "Render the viewport to a bitmap") {
                    withController { c ->
                        c.snapshot { bitmap ->
                            notify(if (bitmap != null) "Snapshot ${bitmap.width} x ${bitmap.height}" else "Snapshot failed")
                        }
                    }
                },
                DemoItem("offline", "Offline region", "Download visible tiles for zoom 11-13") {
                    withController { c ->
                        notify("Downloading offline region...")
                        offlineProgress = 0
                        OfflineMapManager(context).download(
                            name = "sample-region",
                            bounds = c.visibleBounds,
                            minZoom = 11.0,
                            maxZoom = 13.0,
                            onProgress = { fraction -> offlineProgress = (fraction * 100).toInt() },
                        ) { result ->
                            offlineProgress = null
                            result.onSuccess { notify("Offline region #${it.id} saved") }
                                .onFailure { notify("Offline failed: ${it.message}") }
                        }
                    }
                },
            ),
        ),
    )

    val clearAllItem = DemoItem(
        id = "clear-all",
        title = "Clear all",
        description = "Remove every annotation from the map",
        icon = Icons.Default.Delete,
    ) {
        withController {
            it.clearAll()
            carAdded = false
            carAtB = false
            heatmapOn = false
            overlayOn = false
            dragPinOn = false
            geofenceOn = false
            geofenceTracker = null
            results = emptyList()
            showResults = false
            notify("Cleared all annotations")
        }
    }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    BottomSheetScaffold(
        scaffoldState = scaffoldState,
        sheetPeekHeight = 132.dp + navBarBottom,
        sheetContent = {
            DemoCatalogSheet(
                sections = sections,
                selectedSection = selectedSection,
                onChipClick = { title ->
                    selectedSection = if (selectedSection == title) null else title
                    scope.launch { scaffoldState.bottomSheetState.expand() }
                },
                footer = clearAllItem,
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize()) {
            YarrowMapView(
                modifier = Modifier.fillMaxSize(),
                initialCamera = CameraPosition(center = CENTER, zoom = 13.0),
            ) { c ->
                controller = c
                notify("Map ready. Pick a demo from the sheet below.")
                c.onTap { coord -> notify("Tapped ${fmt(coord)}") }
                c.onLongPress { coord -> notify("Long-press ${fmt(coord)}") }
                c.onMarkerTap { marker -> notify("Marker '${marker.id}'") }
                c.onGroupItemTap { _, item -> notify("POI '${item.title}' (id ${item.userInfo["placeID"]})") }
                c.onPlaceTap { _, place -> notify("Base POI '${place?.name ?: "?"}'") }
                c.onZoneTap { zone, _ -> notify("Zone '${zone.name}'") }
                c.onPolygonTap { poly -> notify("Polygon '${poly.id}'") }
                c.onCircleTap { circle -> notify("Circle '${circle.id}'") }
                c.onPolylineTap { line -> notify("Polyline '${line.id}'") }
                c.onMarkerDragStart { id, _ -> notify("Dragging '$id'...") }
                c.onMarkerDragEnd { id, coord -> notify("Dropped '$id' at ${fmt(coord)}") }
            }

            // Floating search + transient download progress, clear of the status bar.
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                MapSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    searching = searching,
                    results = results,
                    showResults = showResults,
                    onSearch = { runSearch() },
                    onClear = { clearSearch() },
                    onResultClick = { openPlace(it) },
                )
                val progress = offlineProgress
                if (progress != null) {
                    Spacer(Modifier.height(8.dp))
                    Card(elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = "Offline download: $progress%",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            // Quick map controls, kept above the peeked sheet.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = innerPadding.calculateBottomPadding() + 16.dp, end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SmallFloatingActionButton(onClick = {
                    withController {
                        it.showUserLocation()
                        it.recenterOnUser()
                    }
                }) {
                    Icon(Icons.Default.LocationOn, contentDescription = "My location")
                }
                SmallFloatingActionButton(onClick = { withController { it.zoomIn() } }) {
                    Text("+", style = MaterialTheme.typography.titleLarge)
                }
                SmallFloatingActionButton(onClick = { withController { it.zoomOut() } }) {
                    Text("-", style = MaterialTheme.typography.titleLarge)
                }
                SmallFloatingActionButton(onClick = {
                    withController {
                        val next = when (styleMode) {
                            StyleMode.STANDARD -> StyleMode.SATELLITE
                            StyleMode.SATELLITE -> StyleMode.HYBRID
                            StyleMode.HYBRID -> StyleMode.STANDARD
                        }
                        styleMode = next
                        it.setStyleMode(next)
                        notify("Style: ${next.name.lowercase()}")
                    }
                }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Cycle map style")
                }
            }
        }
    }
}

private fun fmt(c: Coordinate): String = "%.4f, %.4f".format(c.latitude, c.longitude)
