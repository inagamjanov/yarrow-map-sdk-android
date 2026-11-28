// Live navigation state published by NavigationManager on every location update: where the
// user is on the route (snapped), how far / how long remains, and which maneuver comes next.

package uz.yarrow.map_sdk.navigation.models

import uz.yarrow.map_sdk.model.Coordinate
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/** A device location matched against the route. */
data class NavigationLocation(
    /** The position to display: snapped onto the route while on it, the raw fix otherwise. */
    val coordinate: Coordinate,
    /** The raw device fix. */
    val rawCoordinate: Coordinate,
    /**
     * Direction of travel in degrees clockwise from north: the route's bearing while snapped,
     * the device course otherwise.
     */
    val course: Double,
    /** Ground speed in m/s (0 when unknown). */
    val speed: Double,
    /** Horizontal accuracy of the raw fix, in metres. */
    val horizontalAccuracy: Double,
    val timestamp: Date,
    /** Whether [coordinate] is snapped onto the route. */
    val isOnRoute: Boolean,
    /** Metres between the raw fix and the route. */
    val distanceFromRoute: Double,
    /** Metres from the route start to the snapped position (the last on-route value while off it). */
    val distanceAlongRoute: Double,
)

data class RouteProgress(
    /** The route being navigated. */
    val route: NavigationRoute,
    /** The matched location this progress was computed from. */
    val location: NavigationLocation,
    /** Metres traveled along the route. */
    val distanceTraveled: Double,
    /** Metres left to the destination. */
    val distanceRemaining: Double,
    /** Seconds left to the destination. */
    val durationRemaining: Double,
    /** Expected arrival time. */
    val expectedArrival: Date,
    /** Index of the maneuver most recently passed: the stretch currently being traveled. */
    val stepIndex: Int,
    /** The next maneuver ahead (the arrival once every turn is behind). `null` only after arrival. */
    val upcomingManeuver: Maneuver?,
    /** Metres to [upcomingManeuver]. */
    val distanceToUpcomingManeuver: Double,
    /**
     * The maneuver after [upcomingManeuver], set only when it follows closely enough to announce
     * together ("...then turn right").
     */
    val followingManeuver: Maneuver?,
) {
    /** The maneuver that began the current stretch. */
    val currentStep: Maneuver
        get() = route.maneuvers[min(stepIndex, route.maneuvers.size - 1)]

    /** Share of the route traveled, 0..1. */
    val fractionTraveled: Double
        get() = if (route.distance > 0) min(max(distanceTraveled / route.distance, 0.0), 1.0) else 0.0

    /** The street currently being driven on, when known. */
    val currentStreet: String?
        get() = currentStep.street
}
