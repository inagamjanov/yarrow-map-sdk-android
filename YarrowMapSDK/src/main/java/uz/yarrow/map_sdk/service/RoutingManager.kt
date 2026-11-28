// Route requests via POST /api/routing/route. The request is exactly the spec's RoutingRequest
// (profile + 2 {lat,lng} coordinates); the transport encodes coordinates in the order each host
// expects and RouteDTO normalises the geometry, so a lat/lng swap can't reach the renderer.
//
// Multi-stop routes are built client-side: the gateway answers 502 to a request with more than
// two coordinates, so a route through stops is one two-point request per stretch (concurrent),
// merged into a single leg whose steps mark each stop with a waypoint step.

package uz.yarrow.map_sdk.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.RouteStep
import uz.yarrow.map_sdk.model.dto.RouteResponseDTO
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import uz.yarrow.map_sdk.support.YarrowResult
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Fetches routes.
 *
 * @param maxEndpointGap a route whose first leg starts farther than this (metres) from the
 *   origin, or ends farther from the destination, is rejected with
 *   [YarrowError.OutsideCoverage]: routing snaps a point outside its coverage to the nearest
 *   covered road, tens of kilometres away, without an error. `null` returns whatever routing
 *   answers.
 */
class RoutingManager(
    private val maxEndpointGap: Double? = DEFAULT_MAX_ENDPOINT_GAP,
) {

    private val transport = Transport()

    // --- Point-to-point ---

    suspend fun route(from: Coordinate, to: Coordinate, profile: RouteProfile = RouteProfile.CAR): Route =
        route(listOf(from, to), profile)

    // --- Via stops ---

    /**
     * A route from [from] through [via], in order, to [to]. The same as
     * `route(listOf(from) + via + listOf(to), profile)`.
     */
    suspend fun route(
        from: Coordinate,
        via: List<Coordinate>,
        to: Coordinate,
        profile: RouteProfile = RouteProfile.CAR,
    ): Route = route(listOf(from) + via + listOf(to), profile)

    // --- Multi-waypoint ---

    /**
     * A route through [waypoints], in order (origin, intermediate stops..., destination); its
     * `waypoints` are the ones requested.
     *
     * Two waypoints are one request, and the route keeps every alternative routing returns. With
     * three or more, every consecutive pair is requested concurrently and the primary alternative
     * of each stretch is merged into a single leg: the geometries joined, distances and durations
     * summed, and one step list in which each stop's "arrive" step becomes a waypoint step
     * ([RouteStep.isWaypoint]) that navigation announces and drives on from. (Routing answers 502
     * to more than two coordinates in one request.)
     *
     * @throws YarrowError.Unsupported for fewer than 2 or more than [MAX_WAYPOINTS] waypoints, or
     *   an invalid coordinate (nothing is sent then); otherwise the error of the first stretch
     *   that fails: [YarrowError.OutsideCoverage] when routing snapped one of its ends farther
     *   than `maxEndpointGap`, [YarrowError.NoResults], [YarrowError.Network], ...
     */
    suspend fun route(waypoints: List<Coordinate>, profile: RouteProfile = RouteProfile.CAR): Route {
        if (waypoints.size < 2) {
            throw YarrowError.Unsupported("A route needs at least two waypoints.")
        }
        if (waypoints.size > MAX_WAYPOINTS) {
            throw YarrowError.Unsupported(
                "A route can have at most $MAX_WAYPOINTS waypoints (origin, ${MAX_WAYPOINTS - 2} stops " +
                    "and destination); got ${waypoints.size}."
            )
        }
        // Checked client-side: the spec bounds `lat` to +-90 and `lng` to +-180 (the gateway
        // answers 422 otherwise), and a NaN or infinite value (an uninitialised location fix)
        // cannot be encoded as JSON. All of them before any request, so a bad stop sends nothing.
        val invalid = waypoints.indexOfFirst { !isRoutable(it) }
        if (invalid >= 0) {
            val bad = waypoints[invalid]
            throw YarrowError.Unsupported(
                "Waypoint $invalid (${swiftDescription(bad.latitude)}, ${swiftDescription(bad.longitude)}) " +
                    "is not a valid coordinate."
            )
        }

        if (waypoints.size == 2) {
            val route = stretch(waypoints[0], waypoints[1], profile)
            return Route(legs = route.legs, directions = route.directions, waypoints = waypoints)
        }

        // One request per stretch, concurrently; the first failure cancels the rest and is thrown.
        val pairs = waypoints.zipWithNext()
        val stretches = coroutineScope {
            pairs.map { (start, end) -> async { stretch(start, end, profile) } }.awaitAll()
        }
        if (stretches.size != pairs.size) throw YarrowError.NoResults
        return merge(stretches, waypoints)
    }

    /** String-profile overload (maps legacy "driving"/"walking"/... onto [RouteProfile]). */
    suspend fun route(waypoints: List<Coordinate>, profile: String): Route =
        route(waypoints, RouteProfile.fromString(profile))

    /**
     * One two-point request, validated: a route with a leg whose ends lie within
     * `maxEndpointGap` of [origin] and [destination].
     */
    private suspend fun stretch(origin: Coordinate, destination: Coordinate, profile: RouteProfile): Route {
        val coords = listOf(origin, destination).map { it.latitude to it.longitude }
        val dto: RouteResponseDTO = transport.send(Endpoint.route(profile.wireValue, coords))
        val route = dto.mapped()
        if (route.legs.isEmpty()) throw YarrowError.NoResults
        val limit = maxEndpointGap ?: return route
        val leg = route.primary ?: return route
        val gap = endpointGap(leg, origin, destination) ?: return route
        if (gap > limit) {
            throw YarrowError.OutsideCoverage(
                "The route ends ${cFixed(gap / 1000, 1)} km from a requested point: it lies outside " +
                    "the area routing covers."
            )
        }
        return route
    }

    // --- Callback overloads ---

    fun route(
        from: Coordinate,
        to: Coordinate,
        profile: RouteProfile = RouteProfile.CAR,
        callback: (YarrowResult<Route>) -> Unit,
    ) {
        runCallback(callback) { route(from, to, profile) }
    }

    fun route(
        from: Coordinate,
        via: List<Coordinate>,
        to: Coordinate,
        profile: RouteProfile = RouteProfile.CAR,
        callback: (YarrowResult<Route>) -> Unit,
    ) {
        runCallback(callback) { route(from, via, to, profile) }
    }

    fun route(waypoints: List<Coordinate>, profile: RouteProfile, callback: (YarrowResult<Route>) -> Unit) {
        runCallback(callback) { route(waypoints, profile) }
    }

    companion object {

        /**
         * How far (metres) a returned route may start from the requested origin, or end from the
         * destination, by default. Routing snaps both ends to the nearest road (metres to tens
         * of metres in town, a few hundred off-road), but a point outside its coverage is snapped
         * to the nearest covered road, tens of kilometres away, with no error.
         */
        const val DEFAULT_MAX_ENDPOINT_GAP: Double = 2_000.0

        /**
         * The most waypoints (origin, stops and destination) a route may have: at most 8 stops.
         * Every stretch between two of them is a request of its own.
         */
        const val MAX_WAYPOINTS: Int = 10

        /**
         * Beyond this angle (degrees) between the direction a stretch arrives at a stop in and
         * the one the next stretch leaves it in, the route turns back at the stop.
         */
        private const val TURN_BACK_ANGLE = 150.0

        // --- Merging stretches ---

        /**
         * Joins the primary alternatives of consecutive stretches into one single-leg route
         * through [waypoints].
         *
         * The geometry is the stretches' polylines end to end, a stop's point once (routing snaps
         * a stop to the same road point as the end of one stretch and the start of the next).
         * The step list keeps every stretch's steps in order, except that where one stretch
         * arrives at a stop and the next departs from it, both steps become one waypoint step:
         * `toStreet`, `distance`, `duration` and `instruction` of the departure (a step describes
         * the stretch after its maneuver), so the step distances still add up to the geometry,
         * which is how navigation places maneuvers. Where the next stretch leaves the stop back
         * the way the previous one came ([turnsBack]), the waypoint step is zero-length and a
         * "uturn" step with the departure's fields follows it.
         */
        internal fun merge(stretches: List<Route>, waypoints: List<Coordinate>): Route {
            val legs = stretches.mapNotNull { it.primary }
            val first = legs.firstOrNull()
            if (legs.size != stretches.size || first == null) throw YarrowError.NoResults

            val coordinates = ArrayList<Coordinate>()
            for (leg in legs) {
                var points = leg.coordinates
                // The joint: a stretch starting (within a metre) where the previous one ended.
                val last = coordinates.lastOrNull()
                val start = points.firstOrNull()
                if (last != null && start != null && RouteGeometry.distance(last, start) < 1) {
                    points = points.drop(1)
                }
                coordinates += points
            }

            val distinct = LinkedHashSet<String>()
            for (leg in legs) leg.summary?.takeIf { it.isNotEmpty() }?.let { distinct += it }
            val summary = if (distinct.isEmpty()) null else distinct.joinToString(" · ")

            val leg = Route.Leg(
                id = first.id, coordinates = coordinates,
                distance = legs.sumOf { it.distance }, duration = legs.sumOf { it.duration },
                summary = summary,
            )

            // Turn-by-turn only when routing gave some: a stretch without steps then gets a plain
            // depart / arrive pair, so its stop is still marked where it belongs.
            val stepLists = stretches.zip(legs).map { (route, stretchLeg) -> route.steps(stretchLeg) }
            var directions: List<RouteDirection> = emptyList()
            if (stepLists.any { it.isNotEmpty() }) {
                val normalized = stepLists.zip(legs).map { (steps, stretchLeg) -> normalizedSteps(steps, stretchLeg) }
                val steps = ArrayList<RouteStep>()
                normalized.forEachIndexed { index, list ->
                    var body = list
                    if (index > 0) body = body.drop(1) // merged into the waypoint step
                    if (index < normalized.size - 1) body = body.dropLast(1) // its arrival: the stop
                    steps += body
                    val next = normalized.getOrNull(index + 1)?.firstOrNull() ?: return@forEachIndexed
                    if (turnsBack(legs[index], legs[index + 1])) {
                        // Each stretch is routed on its own, with no heading to keep, so the next
                        // one may leave the stop back the way this one came. Guidance must say
                        // so: the stop becomes a zero-length waypoint step, and a U-turn step at
                        // the same point takes the stretch after it.
                        steps += RouteStep(
                            instruction = "", toStreet = next.toStreet,
                            modifier = RouteStep.WAYPOINT_MODIFIER_KEY, modifierKey = RouteStep.WAYPOINT_MODIFIER_KEY,
                            distance = 0.0, duration = 0.0,
                        )
                        steps += RouteStep(
                            instruction = next.instruction, toStreet = next.toStreet,
                            modifier = "uturn", modifierKey = "uturn",
                            distance = next.distance, duration = next.duration,
                        )
                    } else {
                        steps += RouteStep(
                            instruction = next.instruction, toStreet = next.toStreet,
                            modifier = RouteStep.WAYPOINT_MODIFIER_KEY, modifierKey = RouteStep.WAYPOINT_MODIFIER_KEY,
                            distance = next.distance, duration = next.duration,
                        )
                    }
                }
                directions = listOf(RouteDirection(identifier = summary ?: "", steps = steps))
            }
            return Route(legs = listOf(leg), directions = directions, waypoints = waypoints)
        }

        /**
         * Whether the route turns back at the stop between two stretches. Each direction is taken
         * over ~15 m of its stretch, so a kink of the geometry right at the stop does not decide it.
         */
        internal fun turnsBack(arriving: Route.Leg, leaving: Route.Leg): Boolean {
            val inbound = arriving.coordinates.asReversed()
            val end = inbound.firstOrNull() ?: return false
            val before = pointAway(inbound) ?: return false
            val start = leaving.coordinates.firstOrNull() ?: return false
            val after = pointAway(leaving.coordinates) ?: return false
            return RouteGeometry.angleDifference(
                RouteGeometry.bearing(before, end),
                RouteGeometry.bearing(start, after),
            ) > TURN_BACK_ANGLE
        }

        /**
         * The first of [points] at least 15 m from the first one, or the farthest when none is
         * that far; `null` when all of them lie within a metre of it.
         */
        private fun pointAway(points: List<Coordinate>): Coordinate? {
            val first = points.firstOrNull() ?: return null
            var farthest: Coordinate? = null
            var farthestDistance = 1.0
            for (point in points.drop(1)) {
                val distance = RouteGeometry.distance(first, point)
                if (distance >= 15) return point
                if (distance > farthestDistance) {
                    farthest = point
                    farthestDistance = distance
                }
            }
            return farthest
        }

        /**
         * A stretch's steps as departure ... arrival: at least two, closed by a zero-length
         * arrival step (the backend's lists already are; a missing or one-step list is completed).
         */
        private fun normalizedSteps(steps: List<RouteStep>, leg: Route.Leg): List<RouteStep> {
            var result = steps
            if (result.isEmpty()) {
                result = listOf(
                    RouteStep(
                        instruction = "", toStreet = "", modifier = "straight", modifierKey = "straight",
                        distance = leg.distance, duration = leg.duration,
                    )
                )
            }
            if (result.size < 2 || (result.lastOrNull()?.distance ?: 0.0) >= 1) {
                result = result + RouteStep(
                    instruction = "", toStreet = "", modifier = "", modifierKey = "", distance = 0.0, duration = 0.0,
                )
            }
            return result
        }

        /**
         * The larger of the leg's start -> [origin] and end -> [destination] distances (metres),
         * or `null` for a leg without geometry.
         */
        internal fun endpointGap(leg: Route.Leg, origin: Coordinate, destination: Coordinate): Double? {
            val start = leg.coordinates.firstOrNull() ?: return null
            val end = leg.coordinates.lastOrNull() ?: return null
            return maxOf(RouteGeometry.distance(start, origin), RouteGeometry.distance(end, destination))
        }

        /** Whether the gateway's `Coordinates` schema accepts the point: finite, |lat| <= 90, |lng| <= 180. */
        internal fun isRoutable(coordinate: Coordinate): Boolean =
            coordinate.latitude.isFinite() && coordinate.longitude.isFinite() &&
                coordinate.latitude in -90.0..90.0 && coordinate.longitude in -180.0..180.0

        /** A double as Swift prints it in messages: `nan`, `inf`, `-inf`, otherwise as usual. */
        private fun swiftDescription(value: Double): String = when {
            value.isNaN() -> "nan"
            value == Double.POSITIVE_INFINITY -> "inf"
            value == Double.NEGATIVE_INFINITY -> "-inf"
            else -> value.toString()
        }

        /** C `printf("%.Nf")`: always a `.`, the exact binary value rounded half-even. */
        private fun cFixed(value: Double, digits: Int): String =
            BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()
    }
}
