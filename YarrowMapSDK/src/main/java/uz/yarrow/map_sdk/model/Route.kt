//
//  Route.kt
//  YarrowMapSDK
//
//  Public routing models. RoutingManager returns a Route (one or more Legs plus optional turn-by-turn
//  directions); YarrowMapController.drawRoute renders it. Profiles map onto the gateway's
//  CAR / FOOT / BICYCLE enum and tolerate the legacy "driving"/"walking" strings.
//

package uz.yarrow.map_sdk.model

// MARK: - RouteProfile
enum class RouteProfile(val wireValue: String) {
    CAR("CAR"),
    FOOT("FOOT"),
    BICYCLE("BICYCLE");

    companion object {
        /** Maps a free-form string (legacy "driving"/"walking"/"cycling", or a raw enum value). */
        fun fromString(string: String): RouteProfile = when (string.lowercase()) {
            "foot", "walk", "walking", "pedestrian" -> FOOT
            "bicycle", "bike", "cycling", "cycle" -> BICYCLE
            else -> CAR // car / driving / auto
        }
    }
}

// MARK: - Route
data class Route(
    val legs: List<Leg>,
    val directions: List<RouteDirection>,
) {
    /** The first leg's polyline, the one usually highlighted. */
    val primary: Leg?
        get() = legs.firstOrNull()

    // MARK: Leg
    data class Leg(
        val id: Int,
        val coordinates: List<Coordinate>,
        /** Metres. */
        val distance: Double,
        /** Seconds. */
        val duration: Double,
        val summary: String?,
    )
}

// MARK: - Turn-by-turn
data class RouteDirection(
    val identifier: String,
    val steps: List<RouteStep>,
)

data class RouteStep(
    val instruction: String,
    val toStreet: String,
    val modifier: String,
    val modifierKey: String,
    val distance: Double,
    val duration: Double,
)

// MARK: - DistanceMatrix
/**
 * `distances[i][j]` (km) and `durations[i][j]` (s) from `sources[i]` to `destinations[j]`. Derived
 * client-side from pairwise routing until a real matrix endpoint ships, so a missing pair is `null`
 * rather than a hard failure of the whole matrix.
 */
data class DistanceMatrix(
    val distances: List<List<Double?>>,
    val durations: List<List<Double?>>,
)
