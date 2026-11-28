// Public routing models. RoutingManager returns a Route (legs plus optional turn-by-turn
// directions, and the waypoints it was requested through); YarrowMapController.drawRoute
// renders it. Profiles map onto the gateway's CAR/FOOT/BICYCLE enum and tolerate the legacy
// "driving"/"walking" strings.

package uz.yarrow.map_sdk.model

/**
 * The travel mode. Wire values are exactly the gateway spec's `Profile` enum (`CAR`, `FOOT`,
 * `BICYCLE`), the only values `POST /api/routing/route` accepts.
 */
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

data class Route(
    val legs: List<Leg>,
    val directions: List<RouteDirection>,
    /**
     * The points the route was requested through, in order: origin, intermediate stops,
     * destination, as requested (before routing snapped them to the road). Empty when unknown,
     * e.g. for a `Route` built by hand without them.
     */
    val waypoints: List<Coordinate> = emptyList(),
) {
    /** A route without [waypoints] (the v2.0 constructor). */
    constructor(legs: List<Leg>, directions: List<RouteDirection>) : this(legs, directions, emptyList())

    /** The first leg's polyline, the one usually highlighted. */
    val primary: Leg?
        get() = legs.firstOrNull()

    /**
     * The intermediate stops: [waypoints] without the origin and the destination. Empty for a
     * point-to-point route (or unknown waypoints).
     */
    val stops: List<Coordinate>
        get() = if (waypoints.size > 2) waypoints.subList(1, waypoints.size - 1) else emptyList()

    /**
     * The turn-by-turn steps of one of this route's legs: the direction whose identifier is the
     * leg's summary (`"Route 1"` on both), falling back to the leg's position.
     */
    internal fun steps(of: Leg): List<RouteStep> {
        val name = of.summary
        if (name != null) {
            directions.firstOrNull { it.identifier == name }?.let { return it.steps }
        }
        val index = legs.indexOfFirst { it.id == of.id }.let { if (it < 0) 0 else it }
        return directions.getOrNull(index)?.steps ?: emptyList()
    }

    /** The v2.0 `copy`, kept for binary compatibility (it predates [waypoints]). */
    @Deprecated("Kept for binary compatibility", level = DeprecationLevel.HIDDEN)
    fun copy(legs: List<Leg> = this.legs, directions: List<RouteDirection> = this.directions): Route =
        Route(legs, directions, waypoints)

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
) {
    /**
     * Whether this step arrives at an intermediate stop and continues from it. Its [toStreet],
     * [distance] and [duration] describe the stretch that follows the stop.
     */
    val isWaypoint: Boolean
        get() = modifierKey == WAYPOINT_MODIFIER_KEY

    companion object {
        /**
         * The [modifierKey] (and [modifier]) of the step `RoutingManager` puts where a multi-stop
         * route reaches an intermediate stop. Routing itself never emits it: a multi-stop route
         * is merged client-side from one request per stretch, and each stretch's closing
         * "arrive" step is replaced by this marker (see `RoutingManager.route(waypoints, profile)`).
         */
        const val WAYPOINT_MODIFIER_KEY = "waypoint"
    }
}

/**
 * `distances[i][j]` (m) and `durations[i][j]` (s) from `sources[i]` to `destinations[j]`. Derived
 * client-side from pairwise routing until a real matrix endpoint ships, so a missing pair is `null`
 * rather than a hard failure of the whole matrix.
 */
data class DistanceMatrix(
    val distances: List<List<Double?>>,
    val durations: List<List<Double?>>,
)
