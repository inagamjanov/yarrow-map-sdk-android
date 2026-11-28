// A route prepared for turn-by-turn guidance: one leg (alternative) of a Route, its geometry
// indexed for linear referencing, and its maneuvers placed on the line.
//
// The backend's steps carry distances but no coordinates. Step i's maneuver happens where the
// distances of steps 0 until i add up to (step 0 is the departure, the final zero-length step is
// the arrival), so each maneuver is placed by walking the polyline, after scaling the step total
// to the geometry length so rounding cannot drift the last turns off their intersections.
//
// Intermediate stops (Route.stops) are snapped onto the line in order, near where the step
// distances put their waypoint step, and become WAYPOINT maneuvers there.

package uz.yarrow.map_sdk.navigation.models

import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.RouteStep
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * One alternative of a routing response prepared for guidance. Equal (and hashed) by [id] only:
 * every prepared route, and every reroute, gets a new one.
 */
class NavigationRoute internal constructor(
    route: Route,
    leg: Route.Leg? = null,
    profile: RouteProfile,
    reachedStops: List<Coordinate>,
) {

    /** Unique per prepared route; a reroute produces a new id. */
    val id: UUID = UUID.randomUUID()

    /** The full routing response the route was prepared from (all alternatives). */
    val route: Route = route

    /** The alternative being navigated. */
    val leg: Route.Leg

    /** The travel mode, reused when rerouting. */
    val profile: RouteProfile = profile

    /**
     * Turn-by-turn maneuvers in route order. The first is [Maneuver.Kind.DEPART], the last
     * [Maneuver.Kind.ARRIVE]; each intermediate stop still ahead is a [Maneuver.Kind.WAYPOINT].
     */
    val maneuvers: List<Maneuver>

    /** Total length, in metres (measured on the geometry). */
    val distance: Double

    /** Expected travel time for the whole route, in seconds. */
    val expectedTravelTime: Double

    /**
     * The trip's intermediate stops, in order, as requested (`Route.stops`). A route computed by
     * a reroute keeps the stops already reached at the front, so a stop's index (its number on
     * the map and in prompts) stays the same for the whole trip; `NavigationManager.nextStopIndex`
     * tells which is next.
     */
    val stops: List<Coordinate>

    /**
     * Metres from the start of the route to where each of [stops] is reached (same order, never
     * decreasing): the stop snapped onto the polyline. A stop reached before this route began
     * (kept by a reroute) is at 0.
     */
    val stopDistances: List<Double>

    internal val geometry: RouteGeometry

    /** How many of [stops] were reached before this route began: 0, except after a reroute. */
    internal val reachedStopCount: Int

    /**
     * Prepares a route for navigation.
     *
     * @param route a routing response (from `RoutingManager` or `YarrowMapController.addRoute`).
     * @param leg the alternative to navigate; defaults to `route.primary`.
     * @param profile the travel mode, used for voice timing, the off-route threshold and rerouting.
     * @throws YarrowError.NoResults when the leg has fewer than two distinct points.
     */
    @Throws(YarrowError::class)
    @JvmOverloads
    constructor(route: Route, leg: Route.Leg? = null, profile: RouteProfile = RouteProfile.CAR) :
        this(route, leg, profile, emptyList())

    init {
        val selected = leg ?: route.primary ?: throw YarrowError.NoResults
        val geometry = RouteGeometry(selected.coordinates)
        if (geometry.coordinates.size < 2 || geometry.length <= 0) throw YarrowError.NoResults

        this.leg = selected
        this.geometry = geometry
        this.distance = geometry.length

        val ahead = route.stops
        val placement = StopPlacement(first = reachedStops.size, total = reachedStops.size + ahead.size)
        val built = buildManeuvers(
            steps = route.steps(selected), geometry = geometry, legDuration = selected.duration,
            stops = ahead, placement = placement,
        )
        this.maneuvers = built.first
        this.stops = reachedStops + ahead
        this.stopDistances = List(reachedStops.size) { 0.0 } + built.second
        this.reachedStopCount = reachedStops.size

        val stepTime = maneuvers.sumOf { it.expectedTravelTime }
        this.expectedTravelTime = when {
            selected.duration > 0 -> selected.duration
            stepTime > 0 -> stepTime
            else -> geometry.length / profile.defaultSpeed
        }
    }

    /** The route polyline. */
    val coordinates: List<Coordinate>
        get() = geometry.coordinates

    /** The first point of the route. */
    val origin: Coordinate
        get() = geometry.coordinates.first()

    /** The last point of the route. */
    val destination: Coordinate
        get() = geometry.coordinates.last()

    /** The maneuver at [index], if any. */
    fun maneuver(at: Int): Maneuver? = maneuvers.getOrNull(at)

    /** The route polyline between two distances along it (metres from the start). */
    fun coordinates(from: Double, to: Double): List<Coordinate> = geometry.slice(from, to)

    /** Where stop [at] of [stops] lies on the route polyline. */
    internal fun stopCoordinate(at: Int): Coordinate? = stopDistances.getOrNull(at)?.let { geometry.coordinate(it) }

    override fun equals(other: Any?): Boolean = other is NavigationRoute && other.id == id

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String =
        "NavigationRoute(id=$id, distance=$distance, maneuvers=${maneuvers.size}, stops=${stops.size})"

    /** How the stops of the route being built are numbered within the whole trip. */
    private class StopPlacement(
        /** Index in the trip's stops of the route's first stop. */
        val first: Int,
        /** How many stops the trip has. */
        val total: Int,
    ) {
        fun index(k: Int): Int = first + k

        /** The number instructions say: only when the trip has several stops. */
        fun number(k: Int): Int? = if (total > 1) first + k + 1 else null
    }

    internal companion object {

        /**
         * Where a route reaches each of its stops on [leg] (the primary by default), snapped onto
         * the line exactly as navigation places them, so the numbered markers of a planned route
         * and of the trip coincide. The requested points when the leg has no usable geometry.
         */
        fun stopPoints(of: Route, leg: Route.Leg? = null): List<Coordinate> {
            if (of.stops.isEmpty()) return emptyList()
            val prepared = try {
                NavigationRoute(of, leg)
            } catch (_: YarrowError) {
                return of.stops
            }
            return prepared.stops.indices.map { prepared.stopCoordinate(it) ?: prepared.stops[it] }
        }

        // --- Building ---

        private fun buildManeuvers(
            steps: List<RouteStep>,
            geometry: RouteGeometry,
            legDuration: Double,
            stops: List<Coordinate>,
            placement: StopPlacement,
        ): Pair<List<Maneuver>, List<Double>> {
            val length = geometry.length
            val origin = geometry.coordinates.first()
            val destination = geometry.coordinates.last()

            // No turn-by-turn from the backend: guide from departure straight to arrival.
            if (steps.size < 2) {
                val depart = Maneuver(
                    index = 0, kind = Maneuver.Kind.DEPART, direction = Maneuver.Direction.STRAIGHT,
                    street = steps.firstOrNull()?.let { Maneuver.cleanStreet(it.toStreet) },
                    serverInstruction = steps.firstOrNull()?.instruction ?: "",
                    coordinate = origin, distanceFromStart = 0.0, distance = length,
                    expectedTravelTime = legDuration,
                )
                val arrive = Maneuver(
                    index = 1, kind = Maneuver.Kind.ARRIVE, direction = Maneuver.Direction.STRAIGHT,
                    street = null, serverInstruction = "", coordinate = destination,
                    distanceFromStart = length, distance = 0.0, expectedTravelTime = 0.0,
                )
                val distances = locateStops(stops, geometry, hints = null)
                return insertingStops(distances, listOf(depart, arrive), geometry, placement) to distances
            }

            // The backend closes every step list with a zero-length arrival step. If a list ever
            // ends on a real stretch instead, a synthetic arrival is appended after it.
            val lastIsArrival = steps.last().distance < 1
            val stepTotal = steps.sumOf { max(it.distance, 0.0) }
            val scale = if (stepTotal > 0) length / stepTotal else 1.0

            // A merged multi-stop route marks each stop with a waypoint step: the step distances
            // say roughly where on the line the stop is reached. Without exactly one per stop (a
            // route from elsewhere), the stops are located on the line alone and inserted after.
            val hints = ArrayList<Double>()
            var hintCursor = 0.0
            steps.forEachIndexed { index, step ->
                if (step.isWaypoint && index > 0 && index < steps.size - 1) hints += min(hintCursor * scale, length)
                hintCursor += max(step.distance, 0.0)
            }
            val stepsMarkStops = stops.isNotEmpty() && hints.size == stops.size
            val stopDistances = locateStops(stops, geometry, if (stepsMarkStops) hints else null).toMutableList()

            val maneuvers = ArrayList<Maneuver>()
            var cursor = 0.0
            var stopCursor = 0
            steps.forEachIndexed { index, step ->
                val isFirst = index == 0
                val isArrival = lastIsArrival && index == steps.size - 1
                val stretch = max(step.distance, 0.0) * scale
                var along = min(cursor * scale, length)

                var (kind, direction) = Maneuver.parse(step.modifierKey, step.modifier)
                var stop: Int? = null
                val coordinate: Coordinate
                if (isFirst) {
                    kind = Maneuver.Kind.DEPART
                    direction = Maneuver.Direction.STRAIGHT
                    along = 0.0
                    coordinate = origin
                } else if (isArrival) {
                    // The arrival step's modifier is not a turn the user makes; the destination
                    // side it may encode is not reliable enough to announce.
                    kind = Maneuver.Kind.ARRIVE
                    direction = Maneuver.Direction.STRAIGHT
                    along = length
                    coordinate = destination
                } else if (kind == Maneuver.Kind.WAYPOINT && stepsMarkStops && stopCursor < stopDistances.size) {
                    // At the stop as snapped onto the line (never before the previous maneuver).
                    along = max(stopDistances[stopCursor], maneuvers.lastOrNull()?.distanceFromStart ?: 0.0)
                    stopDistances[stopCursor] = along
                    coordinate = geometry.coordinate(along)
                    stop = stopCursor
                    stopCursor += 1
                } else {
                    // A stray waypoint marker (the stops are inserted below instead) is plain road.
                    if (kind == Maneuver.Kind.WAYPOINT) kind = Maneuver.Kind.CONTINUE
                    // Turns happen at intersections, i.e. at polyline vertices: snap to one nearby,
                    // never before the previous maneuver (closely spaced steps keep their order).
                    val floor = maneuvers.lastOrNull()?.distanceFromStart ?: 0.0
                    val vertex = geometry.vertex(near = along, tolerance = 12.0)
                    if (vertex != null && vertex.distance >= floor) {
                        along = vertex.distance
                        coordinate = geometry.coordinates[vertex.index]
                    } else {
                        along = max(along, floor)
                        coordinate = geometry.coordinate(along)
                    }
                }

                maneuvers += Maneuver(
                    index = maneuvers.size, kind = kind, direction = direction,
                    street = Maneuver.cleanStreet(step.toStreet),
                    serverInstruction = step.instruction,
                    coordinate = coordinate, distanceFromStart = along,
                    distance = if (isArrival) 0.0 else stretch,
                    expectedTravelTime = if (isArrival) 0.0 else max(step.duration, 0.0),
                    stopIndex = stop?.let { placement.index(it) },
                    stopNumber = stop?.let { placement.number(it) },
                )
                cursor += max(step.distance, 0.0)
            }

            if (!lastIsArrival) {
                maneuvers += Maneuver(
                    index = maneuvers.size, kind = Maneuver.Kind.ARRIVE, direction = Maneuver.Direction.STRAIGHT,
                    street = null, serverInstruction = "", coordinate = destination,
                    distanceFromStart = length, distance = 0.0, expectedTravelTime = 0.0,
                )
            }
            if (!stepsMarkStops && stops.isNotEmpty()) {
                return insertingStops(stopDistances, maneuvers, geometry, placement) to stopDistances
            }
            return withStretchesToNext(maneuvers) to stopDistances
        }

        /** Keeps the stretch lengths consistent with the placed points (vertex snapping moves them by a few metres). */
        private fun withStretchesToNext(maneuvers: List<Maneuver>): List<Maneuver> =
            maneuvers.mapIndexed { index, maneuver ->
                val next = maneuvers.getOrNull(index + 1) ?: return@mapIndexed maneuver
                maneuver.with(distance = max(next.distanceFromStart - maneuver.distanceFromStart, 0.0))
            }

        // --- Stops ---

        /**
         * Snaps each stop onto the line, in order: each at or after the previous one. With
         * [hints] (where the step distances put each stop) a stop is looked for near its hint, so
         * a road driven twice (out to a stop and back) puts it on the right pass.
         */
        private fun locateStops(stops: List<Coordinate>, geometry: RouteGeometry, hints: List<Double>?): List<Double> {
            val length = geometry.length
            var floor = 0.0
            return stops.mapIndexed { index, stop ->
                var low = floor
                var high = length
                hints?.getOrNull(index)?.let { hint ->
                    // Step distances drift from the geometry by up to a few percent.
                    val window = max(150.0, length * 0.03)
                    val windowLow = max(floor, hint - window)
                    val windowHigh = min(length, hint + window)
                    if (windowLow <= windowHigh) {
                        low = windowLow
                        high = windowHigh
                    }
                }
                val along = geometry.project(stop, low..high)?.distanceAlong ?: low
                floor = min(max(along, low), high)
                floor
            }
        }

        /**
         * Adds a WAYPOINT maneuver at each stop distance to a maneuver list built without them.
         * The maneuver whose stretch a stop splits keeps the travel time of its part; the stop's
         * maneuver takes the rest, on the same street.
         */
        private fun insertingStops(
            distances: List<Double>,
            base: List<Maneuver>,
            geometry: RouteGeometry,
            placement: StopPlacement,
        ): List<Maneuver> {
            var maneuvers = withStretchesToNext(base).toMutableList()
            distances.forEachIndexed { k, along ->
                // The last maneuver at or before the stop, other than the arrival.
                val host = maneuvers.indexOfLast { it.kind != Maneuver.Kind.ARRIVE && it.distanceFromStart <= along }
                if (host < 0) return@forEachIndexed
                val split = maneuvers[host]
                val share = if (split.distance > 0) {
                    min(max((along - split.distanceFromStart) / split.distance, 0.0), 1.0)
                } else {
                    1.0
                }
                maneuvers[host] = split.with(expectedTravelTime = split.expectedTravelTime * share)
                val stop = Maneuver(
                    index = 0, kind = Maneuver.Kind.WAYPOINT, direction = Maneuver.Direction.STRAIGHT,
                    street = split.street, serverInstruction = "", coordinate = geometry.coordinate(along),
                    distanceFromStart = along, distance = 0.0,
                    expectedTravelTime = split.expectedTravelTime * (1 - share),
                    stopIndex = placement.index(k), stopNumber = placement.number(k),
                )
                maneuvers.add(host + 1, stop)
                maneuvers = withStretchesToNext(maneuvers).toMutableList()
            }
            return maneuvers.mapIndexed { index, maneuver -> maneuver.with(index = index) }
        }
    }
}

/**
 * A typical urban speed for the mode, in m/s. Used when the backend reports no durations and as
 * the simulation speed.
 */
internal val RouteProfile.defaultSpeed: Double
    get() = when (this) {
        RouteProfile.CAR -> 11.1 // 40 km/h
        RouteProfile.BICYCLE -> 4.2 // 15 km/h
        RouteProfile.FOOT -> 1.4 // 5 km/h
    }
