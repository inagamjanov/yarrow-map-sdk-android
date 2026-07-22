package uz.yarrow.sample

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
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

// Demo geometry around Tashkent.
private val CENTER = Coordinate(41.3111, 69.2797)
private val ROUTE_A = Coordinate(41.2995, 69.2401)
private val ROUTE_B = Coordinate(41.3275, 69.2817)
private val LINE = listOf(
    Coordinate(41.305, 69.270), Coordinate(41.312, 69.280), Coordinate(41.320, 69.290),
)
private val POLY = listOf(
    Coordinate(41.300, 69.260), Coordinate(41.300, 69.275),
    Coordinate(41.310, 69.275), Coordinate(41.310, 69.260),
)
private val ZONE_RING = listOf(
    Coordinate(41.315, 69.295), Coordinate(41.315, 69.310),
    Coordinate(41.325, 69.310), Coordinate(41.325, 69.295),
)
private const val GEOJSON =
    """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":[[[69.24,41.29],[69.26,41.29],[69.26,41.31],[69.24,41.31],[69.24,41.29]]]}},
        {"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[69.25,41.30]}}
    ]}"""

/** A short drive used by track playback and the directional polyline. */
private val TRACK = listOf(
    Coordinate(41.295, 69.255), Coordinate(41.300, 69.262), Coordinate(41.303, 69.270),
    Coordinate(41.308, 69.274), Coordinate(41.311, 69.280), Coordinate(41.316, 69.286),
    Coordinate(41.321, 69.292),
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
    Coordinate(41.326, 69.228), Coordinate(41.300, 69.318),
    Coordinate(41.285, 69.255), Coordinate(41.338, 69.334),
)

private data class Demo(val label: String, val run: () -> Unit)

@Composable
fun MapDemoScreen() {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<YarrowMapController?>(null) }
    var status by remember { mutableStateOf("Map loading… set your token in SampleApp, then tap a feature.") }
    var satellite by remember { mutableStateOf(false) }
    var dark by remember { mutableStateOf(false) }
    var buildings by remember { mutableStateOf(true) }
    var carAdded by remember { mutableStateOf(false) }
    var carAtB by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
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

    fun withController(action: (YarrowMapController) -> Unit) {
        val c = controller
        if (c == null) status = "Map not ready yet." else action(c)
    }

    val demos = listOf(
        Demo("Camera→Center") { withController { it.animateCamera(to = CENTER, zoom = 14.0) } },
        Demo("Marker") {
            withController {
                it.addMarker(
                    Marker(
                        id = "demo", image = pin, coordinate = CENTER,
                        anchor = MarkerAnchor.BOTTOM, label = MarkerLabel("Amir Temur sq."), popIn = true,
                    ),
                )
                status = "Marker added at center"
            }
        },
        Demo("POIs (search)") {
            withController { c ->
                scope.launch {
                    try {
                        val page = SearchManager().search("кафе", SearchOptions(near = CENTER))
                        c.showPlaces(page.results)
                        status = "Showing ${page.results.size} POIs (total ${page.total})"
                    } catch (e: YarrowError) {
                        status = "Search failed: ${e.message}"
                    }
                }
            }
        },
        Demo("Polyline") {
            withController {
                it.addPolyline(Polyline(id = "line", coordinates = LINE, color = "#1E88E5", width = 6.0))
                status = "Polyline added"
            }
        },
        Demo("Polygon") {
            withController {
                it.addPolygon(Polygon(id = "poly", coordinates = POLY, fillColor = "#43A047", opacity = 0.3))
                status = "Polygon added"
            }
        },
        Demo("Circle") {
            withController {
                it.addCircle(Circle(id = "circle", center = CENTER, radius = 800.0))
                status = "800 m circle added"
            }
        },
        Demo("Zone") {
            withController { c ->
                val zone = Zone(id = "zone", coordinates = ZONE_RING, name = "No-go area", style = Zone.Style.RESTRICTED)
                if (zone != null) {
                    c.addZone(zone)
                    status = "Restricted zone added (tap it)"
                } else {
                    status = "Zone needs ≥3 points"
                }
            }
        },
        Demo("GeoJSON") {
            withController {
                try {
                    it.addGeoJson(GeoJsonOverlay(id = "geo", geoJson = GEOJSON))
                    status = "GeoJSON overlay added"
                } catch (e: YarrowError) {
                    status = "GeoJSON failed: ${e.message}"
                }
            }
        },
        Demo("Route") {
            withController { c ->
                status = "Routing…"
                c.addRoute(from = ROUTE_A, to = ROUTE_B, profile = RouteProfile.CAR) { result ->
                    result
                        .onSuccess { route ->
                            c.fitRoute(route)
                            val km = (route.primary?.distance ?: 0.0) / 1000.0
                            val minutes = (route.primary?.duration ?: 0.0) / 60.0
                            val steps = route.directions.firstOrNull()?.steps?.size ?: 0
                            status = "Route: %.1f km · %.0f min · %d turn steps".format(km, minutes, steps)
                        }
                        .onFailure { status = "Route failed: ${it.message}" }
                }
            }
        },
        Demo("Reverse geocode") {
            scope.launch {
                try {
                    val address = GeocodingManager().reverse(CENTER)
                    status = "Address: ${address.formatted.ifEmpty { "—" }}"
                } catch (e: YarrowError) {
                    status = "Geocode failed: ${e.message}"
                }
            }
        },
        Demo("Weather") {
            scope.launch {
                try {
                    val forecast = WeatherManager().forecast(at = CENTER)
                    val t = forecast.current?.main?.temp
                    status = if (t != null) "Weather: ${t.toInt()}°" else "No weather data"
                } catch (e: YarrowError) {
                    status = "Weather failed: ${e.message}"
                }
            }
        },
        Demo("My location") {
            withController {
                it.showUserLocation()
                it.setUserTracking(UserTrackingMode.FOLLOW)
                status = "Following your location (grant permission if prompted)"
            }
        },
        Demo("Satellite") {
            withController {
                satellite = !satellite
                it.setStyleMode(if (satellite) StyleMode.SATELLITE else StyleMode.STANDARD)
                status = if (satellite) "Satellite style" else "Standard style"
            }
        },
        Demo("Dark") {
            withController {
                dark = !dark
                it.setTheme(if (dark) MapTheme.DARK else MapTheme.LIGHT)
                status = if (dark) "Dark theme" else "Light theme"
            }
        },
        Demo("Snapshot") {
            withController { c ->
                c.snapshot { bitmap ->
                    status = if (bitmap != null) "Snapshot ${bitmap.width}×${bitmap.height}" else "Snapshot failed"
                }
            }
        },
        Demo("Heatmap") {
            withController {
                it.addHeatmap(Heatmap(id = "heat", points = HEAT_POINTS, radius = 40.0, intensity = 1.2))
                status = "Heatmap: ${HEAT_POINTS.size} weighted points"
            }
        },
        Demo("Ground overlay") {
            withController {
                it.addImageOverlay(
                    ImageOverlay.fromBounds(
                        id = "scheme",
                        image = PinFactory.schemeBitmap(),
                        bounds = BBox(41.298, 69.263, 41.303, 69.272),
                        opacity = 0.75,
                    )
                )
                status = "Ground overlay (lot scheme) added"
            }
        },
        Demo("Animate car") {
            withController { c ->
                if (!carAdded) {
                    c.addMarker(Marker(id = "car", image = carBitmap, coordinate = ROUTE_A, rotatesWithMap = true))
                    carAdded = true
                }
                val target = if (carAtB) ROUTE_A else ROUTE_B
                carAtB = !carAtB
                status = "Car gliding…"
                c.animateMarker("car", target, durationMs = 4_000, rotateAlongPath = true) {
                    status = "Car arrived"
                }
            }
        },
        Demo("Play track") {
            withController { c ->
                status = "Playing track…"
                c.playTrack(TRACK, durationMs = 6_000) { status = "Track playback finished" }
            }
        },
        Demo("Arrows") {
            withController {
                it.addPolyline(
                    Polyline(id = "arrows", coordinates = TRACK, color = "#7E57C2", width = 6.0, directionArrows = true)
                )
                status = "Directional polyline added"
            }
        },
        Demo("Drag pin") {
            withController {
                it.addMarker(
                    Marker(id = "drag-pin", image = pin, coordinate = CENTER, anchor = MarkerAnchor.BOTTOM, draggable = true)
                )
                status = "Long-press the blue pin, then drag it"
            }
        },
        Demo("Callout") {
            withController {
                it.showCallout(at = CENTER, text = "Amir Temur Square")
                status = "Callout shown"
            }
        },
        Demo("Geofence") {
            withController { c ->
                c.addCircle(Circle(id = "fence", center = CENTER, radius = 400.0, fillColor = "#7CB342", strokeColor = "#7CB342"))
                val fences = GeofenceTracker(dwellMillis = 2_000)
                fences.addCircular("center-fence", CENTER, 400.0)
                status = "Simulating a drive through the fence…"
                scope.launch {
                    val outside = Coordinate(CENTER.latitude + 0.01, CENTER.longitude)
                    val log = StringBuilder()
                    fences.update(outside)
                    fences.update(CENTER).forEach { log.append(it.type).append(' ') }
                    delay(2_200)
                    fences.update(CENTER).forEach { log.append(it.type).append(' ') }
                    fences.update(outside).forEach { log.append(it.type).append(' ') }
                    status = "Geofence events: ${log.toString().trim()}"
                }
            }
        },
        Demo("Buildings") {
            withController {
                buildings = !buildings
                it.setBuildingsVisible(buildings)
                status = if (buildings) "3D buildings on" else "3D buildings off"
            }
        },
        Demo("Offline DL") {
            withController { c ->
                status = "Downloading offline region…"
                OfflineMapManager(context).download(
                    name = "sample-region",
                    bounds = c.visibleBounds,
                    minZoom = 11.0,
                    maxZoom = 13.0,
                    onProgress = { fraction -> status = "Offline: ${(fraction * 100).toInt()}%" },
                ) { result ->
                    result.onSuccess { status = "Offline region #${it.id} saved" }
                        .onFailure { status = "Offline failed: ${it.message}" }
                }
            }
        },
        Demo("Optimize stops") {
            scope.launch {
                try {
                    status = "Optimizing stop order (matrix)…"
                    val order = DistanceMatrixManager().optimizeOrder(CENTER, STOPS)
                    status = "Best order: ${order.joinToString(" → ") { "S${it + 1}" }}"
                } catch (e: YarrowError) {
                    status = "Optimize failed: ${e.message}"
                }
            }
        },
        Demo("Along route") {
            withController { c ->
                scope.launch {
                    try {
                        status = "Searching along the route…"
                        val route = RoutingManager().route(ROUTE_A, ROUTE_B)
                        c.drawRoute(route)
                        val places = SearchManager().searchAlongRoute("аптека", route, corridorKm = 0.5)
                        c.showPlaces(places)
                        status = "${places.size} places within 500 m of the route"
                    } catch (e: YarrowError) {
                        status = "Along-route failed: ${e.message}"
                    }
                }
            }
        },
        Demo("Clear all") {
            withController {
                it.clearAll()
                carAdded = false
                carAtB = false
                status = "Cleared all annotations"
            }
        },
    )

    Box(Modifier.fillMaxSize()) {
        YarrowMapView(
            modifier = Modifier.fillMaxSize(),
            initialCamera = CameraPosition(center = CENTER, zoom = 13.0),
        ) { c ->
            controller = c
            status = "Map ready — tap a feature below."
            c.onTap { coord -> status = "Tapped ${fmt(coord)}" }
            c.onLongPress { coord -> status = "Long-press ${fmt(coord)}" }
            c.onMarkerTap { marker -> status = "Marker '${marker.id}'" }
            c.onGroupItemTap { _, item -> status = "POI '${item.title}' (id ${item.userInfo["placeID"]})" }
            c.onPlaceTap { _, place -> status = "Base POI '${place?.name ?: "?"}'" }
            c.onZoneTap { zone, _ -> status = "Zone '${zone.name}'" }
            c.onPolygonTap { poly -> status = "Polygon '${poly.id}'" }
            c.onCircleTap { circle -> status = "Circle '${circle.id}'" }
            c.onPolylineTap { line -> status = "Polyline '${line.id}'" }
            c.onMarkerDragStart { id, _ -> status = "Dragging '$id'…" }
            c.onMarkerDragEnd { id, coord -> status = "Dropped '$id' at ${fmt(coord)}" }
        }

        // Floating status pill, kept clear of the system status bar (edge-to-edge insets).
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            color = Color(0xEE000000),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                text = status,
                color = Color.White,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        // Button row, lifted above the system navigation bar.
        LazyRow(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(vertical = 10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(demos) { demo ->
                Button(onClick = demo.run, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    Text(demo.label, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

private fun fmt(c: Coordinate): String = "%.4f, %.4f".format(c.latitude, c.longitude)
