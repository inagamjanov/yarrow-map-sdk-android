package uz.yarrow.sample

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.RouteStep
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.ui.YarrowNavigationView
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// The demo drive: across Guliston, inside the area routing covers (the Guliston / Syrdarya area,
// not Tashkent). The same two points as the "Route A to B" demo.
private val TRIP_FROM = Coordinate(40.4879, 68.7417)
private val TRIP_TO = Coordinate(40.5159, 68.7833)

/**
 * A simulated turn-by-turn trip on the SDK's drop-in navigation screen (`YarrowNavigationView`):
 * a route from Routing, driven by the simulated location source at twice the expected speed, with
 * voice prompts. Without routing (no access token, offline) it drives a built-in route instead, so
 * the screen can still be tried. End (or Back) closes it.
 */
@Composable
fun NavigationDemo(onClose: () -> Unit) {
    val context = LocalContext.current
    val navigator = remember {
        NavigationManager(
            context,
            NavigationManager.Options(locationSource = NavigationManager.LocationSource.Simulation(speedMultiplier = 2.0)),
        ).apply { destinationName = "Guliston" }
    }

    LaunchedEffect(navigator) {
        try {
            navigator.start(to = TRIP_TO, from = TRIP_FROM, profile = RouteProfile.CAR)
        } catch (e: CancellationException) {
            throw e
        } catch (e: YarrowError) {
            Toast.makeText(context, "Routing unavailable (${e.message}): driving a built-in route", Toast.LENGTH_LONG).show()
            navigator.start(fallbackRoute(), profile = RouteProfile.CAR)
        }
    }
    // Always stop the session when the screen goes away: GPS (here the simulation) and voice end with it.
    DisposableEffect(navigator) { onDispose { navigator.stop() } }
    BackHandler(onBack = onClose)

    // The cards follow the system's light / dark mode; the base map too.
    YarrowNavigationView(
        navigator = navigator,
        theme = if (isSystemInDarkTheme()) MapTheme.DARK else MapTheme.LIGHT,
        onEnd = onClose,
    )
}

/** A hand-made route between the trip's points (north, then east), for when routing is unavailable. */
private fun fallbackRoute(): Route {
    val corner = Coordinate(TRIP_TO.latitude, TRIP_FROM.longitude)
    val north = distance(TRIP_FROM, corner)
    val east = distance(corner, TRIP_TO)
    val coordinates = listOf(TRIP_FROM, corner, TRIP_TO)
    val steps = listOf(
        RouteStep(instruction = "", toStreet = "Demo shimol ko'chasi", modifier = "straight", modifierKey = "straight", distance = north, duration = north / 11),
        RouteStep(instruction = "", toStreet = "Demo sharq ko'chasi", modifier = "right", modifierKey = "right", distance = east, duration = east / 11),
        RouteStep(instruction = "", toStreet = "", modifier = "right", modifierKey = "right", distance = 0.0, duration = 0.0),
    )
    val leg = Route.Leg(id = 1, coordinates = coordinates, distance = north + east, duration = (north + east) / 11, summary = "Route 1")
    return Route(legs = listOf(leg), directions = listOf(RouteDirection(identifier = "Route 1", steps = steps)))
}

/** Great-circle distance in metres. */
private fun distance(a: Coordinate, b: Coordinate): Double {
    val lat1 = a.latitude * PI / 180
    val lat2 = b.latitude * PI / 180
    val dLat = lat2 - lat1
    val dLng = (b.longitude - a.longitude) * PI / 180
    val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
    return 2 * 6_371_008.8 * asin(minOf(1.0, sqrt(h)))
}
