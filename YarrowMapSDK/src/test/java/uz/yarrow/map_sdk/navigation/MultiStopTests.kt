// Routes through intermediate stops, end to end. The gateway answers 502 to a routing request
// with more than two coordinates, so RoutingManager requests one stretch per pair of waypoints
// and merges them; NavigationRoute places each stop on the line as a WAYPOINT maneuver;
// NavigationManager announces each stop and drives on, reroutes through the stops not reached
// yet, and arrives only at the destination.
//
// Stretch responses are synthesized from each request (StretchStubServer): an L from the
// stretch's start north / south to the end's latitude, then east / west to the end, with depart /
// turn / arrive steps like the gateway's, so a reroute from anywhere gets a route that really
// starts there, and a test can tell every request apart by its two coordinates.
//
// The iOS suite reads the drop-in banner (BannerContent) for the upcoming maneuver and its
// "then" hint; here the same values are read from RouteProgress. Its map-marker checks
// (RouteMarkerStyle, marker images) belong to the map slice; only the stop points are ported.

package uz.yarrow.map_sdk.navigation

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.RouteStep
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.core.NavigationManager.State
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.Maneuver.Direction
import uz.yarrow.map_sdk.navigation.models.Maneuver.Kind
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.support.YarrowResult

class MultiStopTests {

    /** A car at 12 m/s (~43 km/h), one fix per second. */
    private val speed = 12.0

    private lateinit var stub: StretchStubServer
    private val navigators = mutableListOf<NavigationManager>()

    @Before
    fun setUp() {
        NavigationTestSupport.install()
        stub = StretchStubServer()
    }

    @After
    fun tearDown() {
        runMain { navigators.forEach { it.stop() } }
        stub.close()
    }

    companion object {
        // Guliston, two stops and the destination to the north-east: every stretch is an L, north
        // then east, and each stop is the corner-free joint of two stretches.
        private val origin = SyntheticRoute.origin
        private val stop1 = origin.destination(meters = 600.0, bearing = 0.0).destination(meters = 400.0, bearing = 90.0)
        private val stop2 = stop1.destination(meters = 500.0, bearing = 0.0).destination(meters = 300.0, bearing = 90.0)
        private val destination = stop2.destination(meters = 400.0, bearing = 0.0).destination(meters = 500.0, bearing = 90.0)
        private val trip = listOf(origin, stop1, stop2, destination)

        /** The stretches of [waypoints] merged the way RoutingManager merges them. */
        private fun merged(waypoints: List<Coordinate> = trip): Route {
            val stretches = waypoints.zipWithNext().map { (a, b) -> StretchStub.route(a, b) }
            return RoutingManager.merge(stretches, waypoints)
        }

        private fun navigationRoute(waypoints: List<Coordinate> = trip): NavigationRoute = NavigationRoute(merged(waypoints))

        private fun assertRequests(requests: List<List<Coordinate>>, expected: List<List<Coordinate>>) {
            assertEquals("requests: $requests", expected.size, requests.size)
            for (stretch in expected) {
                assertTrue("no request for $stretch in $requests", requests.any { StretchStubServer.request(it, isEqualTo = stretch) })
            }
        }
    }

    private fun makeNavigator(): NavigationManager = NavigationManager(
        NavigationManager.Options(locationSource = LocationSource.Manual, voiceGuidanceEnabled = false, keepsScreenOn = false)
    ).also { navigators += it }

    /** A navigator speaking (muted: prompts still reach onPrompt) into [prompts]. */
    private fun makeSpeakingNavigator(prompts: (String) -> Unit): NavigationManager {
        val navigator = NavigationManager(
            NavigationManager.Options(locationSource = LocationSource.Manual, voiceGuidanceEnabled = true, keepsScreenOn = false)
        ).also { navigators += it }
        navigator.setVoiceMuted(true)
        navigator.voice.onPrompt = prompts
        return navigator
    }

    /** On-route fixes from [from] up to (excluding) [to], [step] metres apart. */
    private fun drive(navigator: NavigationManager, driver: RouteDriver, from: Double, to: Double, step: Double = speed) {
        for (distance in stride(from, to, step)) navigator.update(driver.fix(at = distance, speed = step))
    }

    // --- Routing: merging stretches ---

    @Test
    fun testStretchesMergeIntoOneLegThroughTheStops() {
        val first = StretchStub.route(origin, stop1)
        val second = StretchStub.route(stop1, stop2)
        val route = RoutingManager.merge(listOf(first, second), listOf(origin, stop1, stop2))
        val a = first.primary!!
        val b = second.primary!!
        val leg = route.primary!!

        assertEquals(1, route.legs.size)
        assertEquals(listOf(origin, stop1, stop2), route.waypoints)
        assertEquals(listOf(stop1), route.stops)

        // The joint once: the first stretch ends where the second starts.
        assertEquals(a.coordinates.size + b.coordinates.size - 1, leg.coordinates.size)
        assertEquals(a.coordinates, leg.coordinates.take(a.coordinates.size))
        assertEquals(b.coordinates.drop(1), leg.coordinates.takeLast(b.coordinates.size - 1))
        assertEquals(1, leg.coordinates.count { it == stop1 })
        assertEquals(a.distance + b.distance, leg.distance, 1e-9)
        assertEquals(a.duration + b.duration, leg.duration, 1e-9)
        assertEquals("Route 1", leg.summary)

        // One step list: the first stretch's steps, then its arrival and the second's departure
        // as one waypoint step describing the stretch after the stop, then the second's steps.
        assertEquals(1, route.directions.size)
        assertEquals("Route 1", route.directions.first().identifier)
        val steps = route.directions.first().steps
        val firstSteps = first.steps(a)
        val secondSteps = second.steps(b)
        assertEquals(firstSteps.size + secondSteps.size - 1, steps.size)
        assertEquals(firstSteps.take(2), steps.take(2))
        assertEquals(secondSteps.takeLast(2), steps.takeLast(2))
        val waypoint = steps[2]
        assertTrue(waypoint.isWaypoint)
        assertEquals(RouteStep.WAYPOINT_MODIFIER_KEY, waypoint.modifierKey)
        assertEquals(secondSteps[0].toStreet, waypoint.toStreet)
        assertEquals(secondSteps[0].distance, waypoint.distance, 0.0)
        assertEquals(secondSteps[0].duration, waypoint.duration, 0.0)
        assertEquals(1, steps.count { it.isWaypoint })
        // Step distances still add up to the leg (navigation places maneuvers by them).
        assertEquals(leg.distance, steps.sumOf { it.distance }, 0.5)
    }

    @Test
    fun testStretchesThatDoNotMeetAreJoinedWithoutDroppingPoints() {
        // Routing snapped the stop to another road point as the start of the second stretch.
        val first = StretchStub.route(origin, stop1)
        val second = StretchStub.route(stop1.destination(meters = 30.0, bearing = 90.0), stop2, summary = "Route 2")
        val route = RoutingManager.merge(listOf(first, second), listOf(origin, stop1, stop2))
        val leg = route.primary!!
        assertEquals(first.primary!!.coordinates.size + second.primary!!.coordinates.size, leg.coordinates.size)
        assertEquals("Route 1 · Route 2", leg.summary)
        assertEquals("Route 1 · Route 2", route.directions.first().identifier)
        // The direction is still found for the leg.
        assertEquals(5, route.steps(leg).size)
    }

    @Test
    fun testStretchesWithoutTurnByTurn() {
        val first = StretchStub.route(origin, stop1)
        val second = StretchStub.route(stop1, stop2)
        val bare = Route(legs = first.legs, directions = emptyList())

        // One stretch without steps: a plain departure over its whole length keeps the stop's
        // waypoint step where it belongs.
        val mixed = RoutingManager.merge(listOf(bare, second), listOf(origin, stop1, stop2))
        val steps = mixed.directions.first().steps
        assertEquals(4, steps.size)
        assertEquals(first.primary!!.distance, steps[0].distance, 0.0)
        assertTrue(steps[1].isWaypoint)
        assertEquals(mixed.primary!!.distance, steps.sumOf { it.distance }, 0.5)

        // None has steps: no turn-by-turn is made up.
        val none = RoutingManager.merge(listOf(bare, Route(legs = second.legs, directions = emptyList())), listOf(origin, stop1, stop2))
        assertTrue(none.directions.isEmpty())
        assertEquals(listOf(stop1), none.stops)
    }

    // --- Routing: requests ---

    @Test
    fun testEveryStretchIsItsOwnTwoPointRequest() = runMain {
        val route = RoutingManager().route(trip, RouteProfile.CAR)

        assertRequests(stub.requests, listOf(listOf(origin, stop1), listOf(stop1, stop2), listOf(stop2, destination)))
        assertEquals(trip, route.waypoints)
        assertEquals(listOf(stop1, stop2), route.stops)
        assertEquals(1, route.legs.size)
        assertEquals(origin, route.primary?.coordinates?.first())
        assertEquals(destination, route.primary?.coordinates?.last())
        val steps = route.directions.first().steps
        assertEquals(listOf("straight", "right", "waypoint", "right", "waypoint", "right", "right"), steps.map { it.modifierKey })

        // The same through the `via` convenience and its callback twin.
        val via = RoutingManager().route(origin, via = listOf(stop1, stop2), to = destination)
        assertEquals(route, via)
        val delivered = Expectation("callback")
        var stops: List<Coordinate>? = null
        RoutingManager().route(origin, via = listOf(stop1, stop2), to = destination) { result ->
            stops = (result as? YarrowResult.Success)?.value?.stops
            delivered.fulfill()
        }
        delivered.await(timeoutSeconds = 10)
        assertEquals(listOf(stop1, stop2), stops)
    }

    @Test
    fun testTwoWaypointsStayOneRequest() = runMain {
        val route = RoutingManager().route(origin, via = emptyList(), to = stop1)
        assertRequests(stub.requests, listOf(listOf(origin, stop1)))
        assertEquals(listOf(origin, stop1), route.waypoints)
        assertEquals(emptyList<Coordinate>(), route.stops)
        assertFalse(route.directions.first().steps.any { it.isWaypoint })
    }

    @Test
    fun testAFailingStretchFailsTheWholeRoute() = runMain {
        // The stretch that leaves the first stop fails; the others would succeed.
        fun failing(reply: StretchStubServer.Reply) {
            stub.handler = { request -> if (RouteGeometry.distance(request[0], stop1) < 1) reply else StretchStubServer.Reply.Route }
        }

        failing(StretchStubServer.Reply.NoRoute)
        assertRouteThrows { it is YarrowError.NoResults }
        failing(StretchStubServer.Reply.FarAway)
        assertRouteThrows { it is YarrowError.OutsideCoverage }
        failing(StretchStubServer.Reply.Status(502))
        assertRouteThrows { it is YarrowError.Http && it.status == 502 }
        failing(StretchStubServer.Reply.Offline)
        assertRouteThrows { it is YarrowError.Network }
    }

    private suspend fun assertRouteThrows(matches: (YarrowError) -> Boolean) {
        try {
            RoutingManager().route(trip, RouteProfile.CAR)
            fail("the route must fail with its failing stretch")
        } catch (error: YarrowError) {
            assertTrue("unexpected $error", matches(error))
        }
    }

    @Test
    fun testAtMostTenWaypoints() = runMain {
        val points = (0 until 11).map {
            origin.destination(meters = it * 300.0, bearing = 0.0).destination(meters = it * 200.0, bearing = 90.0)
        }
        try {
            RoutingManager().route(points, RouteProfile.CAR)
            fail("11 waypoints must be rejected")
        } catch (error: YarrowError.Unsupported) {
            assertTrue(error.detail, error.detail.contains("10"))
        }
        assertTrue("nothing is sent", stub.requests.isEmpty())
        assertEquals(10, RoutingManager.MAX_WAYPOINTS)

        val route = RoutingManager().route(points.take(10), RouteProfile.CAR)
        assertEquals(9, stub.requests.size)
        assertEquals(8, route.stops.size)
        assertEquals(8, route.directions.first().steps.count { it.isWaypoint })
    }

    @Test
    fun testAnInvalidStopSendsNothing() = runMain {
        val bad = Coordinate(latitude = Double.NaN, longitude = 68.78)
        try {
            RoutingManager().route(listOf(origin, stop1, bad, destination), RouteProfile.CAR)
            fail("an invalid stop must be rejected")
        } catch (error: YarrowError.Unsupported) {
            assertTrue(error.detail, error.detail.contains("Waypoint 2"))
        }
        assertTrue(stub.requests.isEmpty())
    }

    // --- NavigationRoute ---

    @Test
    fun testStopsBecomeWaypointManeuversWhereTheRouteReachesThem() {
        val route = navigationRoute()
        val firstStretch = StretchStub.route(origin, stop1)
        val secondStretch = StretchStub.route(stop1, stop2)
        val toStop1 = RouteGeometry(firstStretch.primary!!.coordinates).length
        val toStop2 = toStop1 + RouteGeometry(secondStretch.primary!!.coordinates).length

        assertEquals(listOf(stop1, stop2), route.stops)
        assertEquals(2, route.stopDistances.size)
        assertEquals(toStop1, route.stopDistances[0], 0.01)
        assertEquals(toStop2, route.stopDistances[1], 0.01)
        assertEquals(
            listOf(Kind.DEPART, Kind.TURN, Kind.WAYPOINT, Kind.TURN, Kind.WAYPOINT, Kind.TURN, Kind.ARRIVE),
            route.maneuvers.map { it.kind },
        )

        val stops = route.maneuvers.filter { it.kind == Kind.WAYPOINT }
        assertEquals(listOf(0, 1), stops.map { it.stopIndex })
        assertEquals(listOf(1, 2), stops.map { it.stopNumber })
        assertEquals(route.stopDistances, stops.map { it.distanceFromStart })
        assertCoordinate(stops[0].coordinate, stop1, within = 0.01)
        assertCoordinate(stops[1].coordinate, stop2, within = 0.01)
        assertEquals("Промежуточная точка 1", stops[0].instruction(language = "ru"))
        assertEquals("Stopover 2", stops[1].instruction(language = "en"))
        // The stretch after a stop is the next stretch's departure: its street and length.
        assertEquals(secondStretch.steps(secondStretch.primary!!).first().toStreet, stops[0].street)
        for (maneuver in route.maneuvers.filter { it.kind != Kind.WAYPOINT }) {
            assertNull(maneuver.stopIndex)
            assertNull(maneuver.stopNumber)
        }

        // Maneuvers still tile the route, and the time adds up.
        for ((a, b) in route.maneuvers.zipWithNext()) {
            assertEquals(b.distanceFromStart, a.distanceFromStart + a.distance, 1e-6)
        }
        assertEquals(route.expectedTravelTime, route.maneuvers.sumOf { it.expectedTravelTime }, 0.5)

        // A single stop is not numbered.
        val single = navigationRoute(listOf(origin, stop1, stop2))
        val only = single.maneuvers.first { it.kind == Kind.WAYPOINT }
        assertEquals(0, only.stopIndex)
        assertNull(only.stopNumber)
        assertEquals("Промежуточная точка", only.instruction(language = "ru"))
    }

    @Test
    fun testStopsWithoutWaypointStepsAreInserted() {
        // One L from the origin to the destination's corner, requested through a point 300 m up
        // its first leg: steps from routing, but none marks the stop.
        val end = origin.destination(meters = 600.0, bearing = 0.0).destination(meters = 400.0, bearing = 90.0)
        val stretch = StretchStub.route(origin, end)
        val midway = origin.destination(meters = 300.0, bearing = 0.0)
        val route = NavigationRoute(Route(legs = stretch.legs, directions = stretch.directions, waypoints = listOf(origin, midway, end)))
        assertEquals(listOf(Kind.DEPART, Kind.WAYPOINT, Kind.TURN, Kind.ARRIVE), route.maneuvers.map { it.kind })
        assertEquals(listOf(0, 1, 2, 3), route.maneuvers.map { it.index })
        assertEquals(300.0, route.stopDistances[0], 1.0)
        assertEquals(route.stopDistances[0], route.maneuvers[1].distanceFromStart, 0.0)
        assertEquals(0, route.maneuvers[1].stopIndex)
        // The departure's stretch is split, its time shared by length.
        val depart = route.maneuvers[0]
        val stop = route.maneuvers[1]
        assertEquals(route.stopDistances[0], depart.distance, 1e-6)
        assertEquals(60.0, depart.expectedTravelTime + stop.expectedTravelTime, 0.5)
        assertEquals(30.0, depart.expectedTravelTime, 0.5)

        // Without any turn-by-turn: depart, stop, arrive.
        val bare = NavigationRoute(Route(legs = stretch.legs, directions = emptyList(), waypoints = listOf(origin, midway, end)))
        assertEquals(listOf(Kind.DEPART, Kind.WAYPOINT, Kind.ARRIVE), bare.maneuvers.map { it.kind })
        assertEquals(bare.expectedTravelTime, bare.maneuvers.sumOf { it.expectedTravelTime }, 0.5)
    }

    /**
     * Out 500 m north and back south on the opposite carriageway (10 m east) to a stop level with
     * the 200 m mark, then east. The stop lies between the two passes, nearer the outbound one,
     * but the route reaches it on the way back, where the waypoint step puts it.
     */
    @Test
    fun testAStopOnARoadDrivenTwiceIsPlacedByItsStep() {
        val out = SyntheticRoute.polyline(legs = listOf(0.0 to 500.0), vertexSpacing = 50.0)
        val turnaround = out.last().destination(meters = 10.0, bearing = 90.0)
        val back = SyntheticRoute.polyline(from = turnaround, legs = listOf(180.0 to 300.0), vertexSpacing = 50.0)
        val joint = back.last()
        val onward = SyntheticRoute.polyline(from = joint, legs = listOf(90.0 to 300.0), vertexSpacing = 50.0)
        val stop = out[4].destination(meters = 4.0, bearing = 90.0) // 4 m from the outbound pass

        val first = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = out + back, distance = 810.0, duration = 81.0, summary = "Route 1")),
            directions = listOf(
                RouteDirection(
                    identifier = "Route 1",
                    steps = listOf(
                        SyntheticRoute.step("straight", distance = 500.0, duration = 50.0),
                        SyntheticRoute.step("uturn", distance = 310.0, duration = 31.0),
                        SyntheticRoute.step("right", distance = 0.0, duration = 0.0),
                    ),
                )
            ),
        )
        val second = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = onward, distance = 300.0, duration = 30.0, summary = "Route 1")),
            directions = listOf(
                RouteDirection(
                    identifier = "Route 1",
                    steps = listOf(
                        SyntheticRoute.step("straight", distance = 300.0, duration = 30.0),
                        SyntheticRoute.step("left", distance = 0.0, duration = 0.0),
                    ),
                )
            ),
        )
        val merged = RoutingManager.merge(listOf(first, second), listOf(SyntheticRoute.origin, stop, onward.last()))

        val route = NavigationRoute(merged)
        assertEquals("reached on the way back", 810.0, route.stopDistances[0], 15.0)
        val waypoint = route.maneuvers.first { it.kind == Kind.WAYPOINT }
        assertCoordinate(waypoint.coordinate, joint, within = 15.0)

        // Without the step, the nearest road decides: the outbound pass.
        val unmarked = NavigationRoute(Route(legs = merged.legs, directions = emptyList(), waypoints = merged.waypoints))
        assertEquals(200.0, unmarked.stopDistances[0], 15.0)
    }

    /**
     * Each stretch is routed without a heading, so the one after a stop may leave it back the way
     * the previous one came. The stop is then followed by a U-turn at the same point: the "then"
     * hint before the stop, and said when the stop is reached.
     */
    @Test
    fun testAStopTheRouteTurnsBackAtGetsAUTurn() = runMain {
        val stop = origin.destination(meters = 500.0, bearing = 0.0)
        val end = stop.destination(meters = 200.0, bearing = 180.0).destination(meters = 300.0, bearing = 90.0)
        val first = StretchStub.route(origin, stop) // north
        val second = StretchStub.route(stop, end) // south, then east
        val a = first.primary!!
        val b = second.primary!!
        assertTrue(RoutingManager.turnsBack(a, b))
        assertFalse(
            "a right-angle turn at the stop is not a U-turn",
            RoutingManager.turnsBack(StretchStub.route(origin, stop1).primary!!, StretchStub.route(stop1, stop2).primary!!),
        )

        val merged = RoutingManager.merge(listOf(first, second), listOf(origin, stop, end))
        val steps = merged.directions.first().steps
        assertEquals(listOf("straight", "waypoint", "uturn", "left", "right"), steps.map { it.modifierKey })
        val departure = second.steps(b).first()
        assertEquals(0.0, steps[1].distance, 0.0)
        assertEquals(0.0, steps[1].duration, 0.0)
        assertEquals(departure.toStreet, steps[2].toStreet)
        assertEquals(departure.distance, steps[2].distance, 0.0)
        assertEquals(departure.duration, steps[2].duration, 0.0)
        assertEquals(merged.primary!!.distance, steps.sumOf { it.distance }, 0.5)

        val route = NavigationRoute(merged)
        assertEquals(listOf(Kind.DEPART, Kind.WAYPOINT, Kind.UTURN, Kind.TURN, Kind.ARRIVE), route.maneuvers.map { it.kind })
        val uturn = route.maneuvers[2]
        assertEquals(500.0, route.stopDistances[0], 1.0)
        assertEquals(route.stopDistances[0], uturn.distanceFromStart, 1.0)
        assertEquals(200.0, uturn.distance, 1.0)
        assertCoordinate(uturn.coordinate, stop, within = 1.0)

        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }
        val reached = mutableListOf<Int>()
        navigator.onStopReached { reached += it }
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.stopDistances[0] - 40)
        val progress = navigator.progress.value!!
        assertEquals(Kind.WAYPOINT, progress.upcomingManeuver?.kind)
        assertEquals(Kind.UTURN, progress.followingManeuver?.kind)

        drive(navigator, driver, from = route.stopDistances[0] - 36, to = route.stopDistances[0], step = 6.0)
        assertEquals(listOf(0), reached)
        val turnAround = everyLanguage { it.stopReachedPrompt(null, then = uturn) }
        assertEquals("$prompts", 1, prompts.count { it in turnAround })

        // Turned around and on to the destination: the U-turn is not announced again.
        drive(navigator, driver, from = route.stopDistances[0] + 6, to = route.distance - 25)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertFalse(navigator.isOffRoute.value)
        val alone = everyLanguage { it.spokenInstruction(uturn, distance = null) }
        assertFalse("$prompts", prompts.any { it in alone })
    }

    // --- Navigation ---

    @Test
    fun testDrivingPastStopsAnnouncesEachOnceAndArrivesOnlyAtTheDestination() = runMain {
        val route = navigationRoute()
        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }
        val reached = mutableListOf<Pair<Int, Double>>()
        var arrivals = 0
        val states = mutableListOf<State>()
        navigator.onStopReached { index -> reached += index to (navigator.progress.value?.distanceTraveled ?: -1.0) }
        navigator.onArrive { arrivals += 1 }
        navigator.onStateChange { states += it }
        navigator.start(route)

        assertEquals(0, navigator.nextStopIndex.value)
        assertEquals(listOf(stop1, stop2), navigator.remainingStops)
        assertEquals(route.stopDistances[0], navigator.distanceToNextStop!!, 1e-6)

        // Up to the first stop: guided to it by name.
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.stopDistances[0] - 40)
        assertTrue(reached.isEmpty())
        val upcoming = navigator.progress.value!!.upcomingManeuver!!
        assertEquals(Kind.WAYPOINT, upcoming.kind)
        assertEquals("Промежуточная точка 1", NavigationLocalizer(NavigationLocalizer.Language.RU).instruction(upcoming))

        // Past it, then standing at it: reached once, and the trip goes on to stop 2.
        drive(navigator, driver, from = route.stopDistances[0] - 36, to = route.stopDistances[0] + 6, step = 6.0)
        repeat(5) { navigator.update(driver.fix(at = route.stopDistances[0] + 5, speed = 0.0)) }
        assertEquals(listOf(0), reached.map { it.first })
        assertTrue(reached[0].second >= route.stopDistances[0] - navigator.options.arrivalThreshold)
        assertTrue(reached[0].second < route.stopDistances[0] - navigator.options.arrivalThreshold + 6)
        assertEquals(1, navigator.nextStopIndex.value)
        assertEquals(listOf(stop2), navigator.remainingStops)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(Kind.TURN, navigator.progress.value?.upcomingManeuver?.kind)

        // On past stop 2 to just short of the destination.
        drive(navigator, driver, from = route.stopDistances[0] + 12, to = route.distance - 25)
        assertEquals(listOf(0, 1), reached.map { it.first })
        assertNull(navigator.nextStopIndex.value)
        assertEquals(emptyList<Coordinate>(), navigator.remainingStops)
        assertNull(navigator.distanceToNextStop)
        assertEquals(0, arrivals)
        assertEquals(State.NAVIGATING, navigator.state.value)

        drive(navigator, driver, from = route.distance - 18, to = route.distance + 1, step = 6.0)
        assertEquals(1, arrivals)
        assertEquals(listOf(State.NAVIGATING, State.ARRIVED), states)

        val first = everyLanguage { it.stopReachedPrompt(1) }
        val second = everyLanguage { it.stopReachedPrompt(2) }
        val arrived = everyLanguage { it.arrivedPrompt }
        assertEquals("$prompts", 1, prompts.count { it in first })
        assertEquals("$prompts", 1, prompts.count { it in second })
        assertEquals("$prompts", 1, prompts.count { it in arrived })
        assertTrue("arrival is the last prompt", prompts.lastOrNull() in arrived)
    }

    /** Home -> shop -> home: the destination is the origin. A fix beside home at the start must not end the trip before the shop. */
    @Test
    fun testARoundTripDoesNotArriveBeforeItsStops() = runMain {
        val shop = origin.destination(meters = 500.0, bearing = 0.0).destination(meters = 400.0, bearing = 90.0)
        val route = navigationRoute(listOf(origin, shop, origin))
        assertEquals(origin, route.destination)
        val options = NavigationManager.Options(
            locationSource = LocationSource.Manual, voiceGuidanceEnabled = false,
            rerouteEnabled = false, offRouteThreshold = 10.0, keepsScreenOn = false,
        )
        val navigator = NavigationManager(options).also { navigators += it }
        var arrivals = 0
        val reached = mutableListOf<Int>()
        navigator.onArrive { arrivals += 1 }
        navigator.onStopReached { reached += it }
        navigator.start(route)

        val driver = RouteDriver(route)
        // 15 m beside home, off the road: within the arrival radius of the destination.
        navigator.update(driver.fix(at = origin.destination(meters = 15.0, bearing = 225.0), course = 0.0, speed = 1.0))
        assertEquals(false, navigator.progress.value?.location?.isOnRoute)
        assertEquals(0, arrivals)
        assertEquals(State.NAVIGATING, navigator.state.value)

        drive(navigator, driver, from = speed, to = route.distance - 25)
        assertEquals(listOf(0), reached)
        assertEquals(0, arrivals)
        drive(navigator, driver, from = route.distance - 18, to = route.distance + 1, step = 6.0)
        assertEquals(1, arrivals)
        assertEquals(State.ARRIVED, navigator.state.value)
    }

    @Test
    fun testRerouteAfterAStopGoesThroughTheStopsLeft() = runMain {
        val route = navigationRoute()
        val navigator = makeNavigator()
        val rerouted = Expectation("rerouted")
        navigator.onReroute { rerouted.fulfill() }
        navigator.start(route)

        val driver = RouteDriver(route)
        val leaveAt = route.stopDistances[0] + 100
        drive(navigator, driver, from = speed, to = leaveAt)
        assertEquals(1, navigator.nextStopIndex.value)
        val off = driver.offRoutePoint(at = leaveAt, offset = 400.0, minimum = 300.0)!!
        navigator.update(driver.fix(at = off.coordinate, course = 0.0, speed = speed))
        assertEquals(State.REROUTING, navigator.state.value)
        rerouted.await(timeoutSeconds = 10)

        // From here through stop 2 (stop 1 is behind) to the destination.
        assertRequests(stub.requests, listOf(listOf(off.coordinate, stop2), listOf(stop2, destination)))
        val fresh = navigator.route.value!!
        assertNotEquals(route.id, fresh.id)
        assertEquals(listOf(off.coordinate, stop2, destination), fresh.route.waypoints)
        // The trip's stops keep their numbers.
        assertEquals(listOf(stop1, stop2), fresh.stops)
        assertEquals(0.0, fresh.stopDistances.first(), 0.0)
        assertEquals(1, navigator.nextStopIndex.value)
        assertEquals(listOf(stop2), navigator.remainingStops)
        val stops = fresh.maneuvers.filter { it.kind == Kind.WAYPOINT }
        assertEquals(listOf(1), stops.map { it.stopIndex })
        assertEquals(listOf(2), stops.map { it.stopNumber })
        assertEquals(State.NAVIGATING, navigator.state.value)

        // And the new route is driven to its stop and the destination.
        val reached = mutableListOf<Int>()
        var arrivals = 0
        navigator.onStopReached { reached += it }
        navigator.onArrive { arrivals += 1 }
        val onward = RouteDriver(fresh, clock = driver.clock)
        drive(navigator, onward, from = speed, to = fresh.distance - 25)
        drive(navigator, onward, from = fresh.distance - 18, to = fresh.distance + 1, step = 6.0)
        assertEquals(listOf(1), reached)
        assertEquals(1, arrivals)
    }

    /**
     * The map keeps the trip's start marked for the whole trip: `tripOrigin` is the first
     * route's start (not the start of a route from a reroute, which begins where the user left
     * the road), and stop() clears it.
     */
    @Test
    fun testTripOriginIsKeptAcrossARerouteAndClearedOnStop() = runMain {
        val route = navigationRoute()
        val navigator = makeNavigator()
        assertNull(navigator.tripOrigin.value)
        val rerouted = Expectation("rerouted")
        navigator.onReroute { rerouted.fulfill() }
        navigator.start(route)
        assertEquals(route.origin, navigator.tripOrigin.value)

        val driver = RouteDriver(route)
        val leaveAt = route.stopDistances[0] + 100
        drive(navigator, driver, from = speed, to = leaveAt)
        val off = driver.offRoutePoint(at = leaveAt, offset = 400.0, minimum = 300.0)!!
        navigator.update(driver.fix(at = off.coordinate, course = 0.0, speed = speed))
        rerouted.await(timeoutSeconds = 10)

        val fresh = navigator.route.value!!
        assertTrue(RouteGeometry.distance(fresh.origin, route.origin) > 100)
        assertEquals("a reroute keeps where the trip began", route.origin, navigator.tripOrigin.value)

        navigator.stop()
        assertNull(navigator.tripOrigin.value)
    }

    @Test
    fun testRerouteBeforeTheFirstStopKeepsEveryStop() = runMain {
        val route = navigationRoute()
        val navigator = makeNavigator()
        val rerouted = Expectation("rerouted")
        navigator.onReroute { rerouted.fulfill() }
        navigator.start(route)

        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 300.0)
        val off = driver.offRoutePoint(at = 300.0, offset = 400.0, minimum = 300.0)!!
        navigator.update(driver.fix(at = off.coordinate, course = 270.0, speed = speed))
        rerouted.await(timeoutSeconds = 10)

        assertRequests(stub.requests, listOf(listOf(off.coordinate, stop1), listOf(stop1, stop2), listOf(stop2, destination)))
        val fresh = navigator.route.value!!
        assertEquals(listOf(stop1, stop2), fresh.stops)
        assertEquals(0, fresh.reachedStopCount)
        assertEquals(0, navigator.nextStopIndex.value)
        assertEquals(listOf(1, 2), fresh.maneuvers.filter { it.kind == Kind.WAYPOINT }.map { it.stopNumber })
    }

    /**
     * A reroute requested before a stop lands after the user reached it: that route leads back to
     * the stop, so it is asked for again from the new position, through the stops left.
     */
    @Test
    fun testAStopReachedWhileARerouteIsInFlightIsNotRoutedBackTo() = runMain {
        stub.delayMs = 300
        val route = navigationRoute()
        val navigator = makeNavigator()
        val rerouted = Expectation("rerouted")
        var reroutes = 0
        navigator.onReroute { reroutes += 1; rerouted.fulfill() }
        navigator.start(route)

        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.stopDistances[0] - 50)
        navigator.reroute() // on the route: guidance goes on meanwhile
        assertEquals(State.REROUTING, navigator.state.value)
        drive(navigator, driver, from = route.stopDistances[0] - 48, to = route.stopDistances[0] + 30)
        assertEquals(1, navigator.nextStopIndex.value)
        val lastFix = navigator.location.value!!.rawCoordinate

        rerouted.await(timeoutSeconds = 10)
        val requests = stub.requests
        assertEquals("three for the first request, two for the second", 5, requests.size)
        assertEquals("only the first request led through stop 1", 1, requests.count { StretchStubServer.request(it, isEqualTo = listOf(stop1, stop2)) })
        assertTrue(requests.any { StretchStubServer.request(it, isEqualTo = listOf(lastFix, stop2)) })
        assertEquals(1, reroutes)
        assertEquals(listOf(stop2), navigator.route.value?.route?.stops)
        assertEquals(1, navigator.route.value?.reachedStopCount)
        assertEquals(1, navigator.nextStopIndex.value)
        assertEquals(State.NAVIGATING, navigator.state.value)
    }

    @Test
    fun testStartToViaStopsRoutesThroughThem() = runMain {
        val navigator = makeNavigator()
        val route = navigator.start(to = destination, via = listOf(stop1, stop2), from = origin)
        assertRequests(stub.requests, listOf(listOf(origin, stop1), listOf(stop1, stop2), listOf(stop2, destination)))
        assertEquals(route, navigator.route.value)
        assertEquals(listOf(stop1, stop2), route.stops)
        assertEquals(0, navigator.nextStopIndex.value)
        assertEquals(State.NAVIGATING, navigator.state.value)

        navigator.stop()
        assertNull(navigator.nextStopIndex.value)
        assertEquals(emptyList<Coordinate>(), navigator.remainingStops)
    }

    /** A reroute response is taken only when it also runs by each stop still ahead, where the route it replaces reaches the stop. */
    @Test
    fun testRerouteResponseMustPassTheStopsAhead() {
        val merged = merged()
        val route = NavigationRoute(merged)
        val reachedAt = listOf(stop1, stop2) // where the current route reaches them
        assertTrue(NavigationManager.isRoute(route, from = origin, via = reachedAt, to = destination))
        // The first stop snapped somewhere else entirely: this route does not run by it.
        val far = stop1.destination(meters = 5000.0, bearing = 90.0)
        val elsewhere = NavigationRoute(merged(listOf(origin, far, stop2, destination)))
        assertFalse(NavigationManager.isRoute(elsewhere, from = origin, via = reachedAt, to = destination))
        // Every stop ahead is checked.
        assertFalse(NavigationManager.isRoute(route, from = origin, via = listOf(stop1), to = destination))
        assertFalse(NavigationManager.isRoute(route, from = origin, to = destination))
        // A stop reached before the route began is not on it, and need not be.
        val continued = NavigationRoute(
            Route(legs = merged.legs, directions = emptyList(), waypoints = listOf(origin, stop2, destination)),
            profile = RouteProfile.CAR, reachedStops = listOf(far),
        )
        assertEquals(listOf(far, stop2), continued.stops)
        assertTrue(NavigationManager.isRoute(continued, from = origin, via = listOf(stop2), to = destination))
    }

    /**
     * A stop 1.2 km from the nearest road (inside a park): routing snaps it onto the road (the
     * trip is planned that way) and a reroute snaps it there again. That route is taken,
     * although it reaches the stop more than MAX_REROUTE_ENDPOINT_GAP from the requested point.
     */
    @Test
    fun testARerouteThroughAStopFarFromTheRoadIsTaken() = runMain {
        val road = origin.destination(meters = 1000.0, bearing = 0.0)
        val park = road.destination(meters = 1200.0, bearing = 90.0)
        val end = road.destination(meters = 800.0, bearing = 0.0)
        stub.handler = { request ->
            val snapped = request.map { if (RouteGeometry.distance(it, park) < 1) road else it }
            StretchStubServer.Reply.Between(snapped[0], snapped[1])
        }
        val route = NavigationRoute(RoutingManager().route(origin, via = listOf(park), to = end))
        assertEquals(listOf(park), route.stops)
        assertCoordinate(route.stopCoordinate(0)!!, road, within = 1.0)

        val navigator = makeNavigator()
        val rerouted = Expectation("rerouted")
        val failures = mutableListOf<YarrowError>()
        navigator.onReroute { rerouted.fulfill() }
        navigator.onRerouteFailed { failures += it }
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 300.0)
        // 400 m west, away from the park: the new route reaches the road point from the west.
        val off = route.geometry.coordinate(300.0).destination(meters = 400.0, bearing = 270.0)
        navigator.update(driver.fix(at = off, course = 0.0, speed = speed))
        assertEquals(State.REROUTING, navigator.state.value)
        rerouted.await(timeoutSeconds = 10)

        assertTrue("$failures", failures.isEmpty())
        val fresh = navigator.route.value!!
        assertEquals(listOf(park), fresh.route.stops)
        val reachedAt = fresh.stopCoordinate(0)!!
        assertTrue(RouteGeometry.distance(reachedAt, park) > NavigationManager.MAX_REROUTE_ENDPOINT_GAP)
        assertCoordinate(reachedAt, road, within = 1.0)
        assertEquals(0, navigator.nextStopIndex.value)
        assertEquals(State.NAVIGATING, navigator.state.value)
    }

    /**
     * O -> junction (500 m east) -> a stop 300 m up a side street -> back to the junction -> 500 m
     * on east. A driver who misses the side street and goes on east is matched onto the route
     * after the stop: that must not reach it, but lead back to it.
     */
    @Test
    fun testGoingOnPastAMissedStopReroutesBackToIt() = runMain {
        val (route, junction, stop) = sideStreetTrip()
        assertEquals(800.0, route.stopDistances[0], 1.0)
        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }
        val reached = mutableListOf<Int>()
        navigator.onStopReached { reached += it }
        val rerouted = Expectation("rerouted")
        navigator.onReroute { rerouted.fulfill() }
        navigator.start(route)

        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 500.0) // up to the junction
        // Straight on east: the fixes lie on the route's last stretch, 1100 m on.
        drive(navigator, driver, from = 1100 + speed, to = 1100.0 + 40)
        val beforeJump = prompts.size
        drive(navigator, driver, from = 1100.0 + 48, to = 1100.0 + 90)
        assertEquals(emptyList<Int>(), reached)
        assertEquals(0, navigator.nextStopIndex.value)
        assertEquals(State.REROUTING, navigator.state.value)
        // Nothing of the route ahead is said: it leaves the stop out.
        assertEquals(emptyList<String>(), prompts.drop(beforeJump))

        rerouted.await(timeoutSeconds = 10)
        val requests = stub.requests
        assertEquals("$requests", 2, requests.size)
        // From the fix that confirmed the jump (60 m past the junction) back to the stop.
        val confirmed = route.geometry.coordinate(1100.0 + 60)
        assertTrue(RouteGeometry.distance(confirmed, junction) > 50)
        assertTrue("$requests", requests.any { StretchStubServer.request(it, isEqualTo = listOf(confirmed, stop)) })
        assertTrue(requests.any { StretchStubServer.request(it, isEqualTo = listOf(stop, route.destination)) })
        val fresh = navigator.route.value!!
        assertEquals(listOf(stop), fresh.stops)
        assertEquals(0, fresh.reachedStopCount)
        assertEquals(0, navigator.nextStopIndex.value)

        // The new route is driven to the stop (reached now) and on to the destination.
        var arrivals = 0
        navigator.onArrive { arrivals += 1 }
        val onward = RouteDriver(fresh, clock = driver.clock)
        drive(navigator, onward, from = speed, to = fresh.distance - 25)
        drive(navigator, onward, from = fresh.distance - 18, to = fresh.distance + 1, step = 6.0)
        assertEquals(listOf(0), reached)
        assertEquals(1, arrivals)
        val reachedPrompts = everyLanguage { it.stopReachedPrompt(null) }
        assertEquals("$prompts", 1, prompts.count { prompt -> reachedPrompts.any { prompt.startsWith(it) } })
    }

    private data class SideStreetTrip(val route: NavigationRoute, val junction: Coordinate, val stop: Coordinate)

    /** The side-street trip of testGoingOnPastAMissedStopReroutesBackToIt, merged as routing gives it: two stretches meeting at the stop. */
    private fun sideStreetTrip(): SideStreetTrip {
        val east = SyntheticRoute.polyline(legs = listOf(90.0 to 500.0), vertexSpacing = 50.0)
        val junction = east.last()
        val up = SyntheticRoute.polyline(from = junction, legs = listOf(0.0 to 300.0), vertexSpacing = 50.0)
        val stop = up.last()
        val down = SyntheticRoute.polyline(from = stop, legs = listOf(180.0 to 300.0), vertexSpacing = 50.0)
        val onward = SyntheticRoute.polyline(from = down.last(), legs = listOf(90.0 to 500.0), vertexSpacing = 50.0)
        val first = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = east + up.drop(1), distance = 800.0, duration = 80.0, summary = "Route 1")),
            directions = listOf(
                RouteDirection(
                    identifier = "Route 1",
                    steps = listOf(
                        SyntheticRoute.step("straight", distance = 500.0, duration = 50.0),
                        SyntheticRoute.step("left", distance = 300.0, duration = 30.0),
                        SyntheticRoute.step("right", distance = 0.0, duration = 0.0),
                    ),
                )
            ),
        )
        val second = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = down + onward.drop(1), distance = 800.0, duration = 80.0, summary = "Route 1")),
            directions = listOf(
                RouteDirection(
                    identifier = "Route 1",
                    steps = listOf(
                        SyntheticRoute.step("straight", distance = 300.0, duration = 30.0),
                        SyntheticRoute.step("left", distance = 500.0, duration = 50.0),
                        SyntheticRoute.step("right", distance = 0.0, duration = 0.0),
                    ),
                )
            ),
        )
        val merged = RoutingManager.merge(listOf(first, second), listOf(SyntheticRoute.origin, stop, onward.last()))
        return SideStreetTrip(NavigationRoute(merged), junction, stop)
    }

    /**
     * An onStopReached handler may end the session or start another one: nothing of the old
     * session goes on after it (no prompt, no stop of the new route reached by the old position).
     */
    @Test
    fun testAStopHandlerMayEndOrReplaceTheSession() = runMain {
        val route = navigationRoute()
        val navigator = makeSpeakingNavigator { }
        val spoken = mutableListOf<Pair<String, State>>()
        navigator.voice.onPrompt = { spoken += it to navigator.state.value }
        navigator.onStopReached { navigator.stop() }
        navigator.start(route)
        var driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.stopDistances[0] + 30)
        assertEquals(State.IDLE, navigator.state.value)
        // Announced before the handler ran; nothing is said once the session is over.
        val announcement = everyLanguage { it.stopReachedPrompt(1) }
        assertEquals(listOf(State.NAVIGATING), spoken.filter { it.first in announcement }.map { it.second })
        assertFalse("$spoken", spoken.any { it.second == State.IDLE })

        // Replaced by a trip from the first stop through the second: its stop is 800 m on.
        val replacement = navigationRoute(listOf(stop1, stop2, destination))
        val reached = mutableListOf<Int>()
        var replaced = false
        navigator.onStopReached { index ->
            reached += index
            if (!replaced) {
                replaced = true
                navigator.start(replacement)
            }
        }
        navigator.start(route)
        driver = RouteDriver(route, clock = driver.clock)
        drive(navigator, driver, from = speed, to = route.stopDistances[0])
        assertEquals(listOf(0), reached)
        assertEquals(replacement, navigator.route.value)
        assertEquals(0, navigator.nextStopIndex.value)
        assertEquals(State.NAVIGATING, navigator.state.value)
    }

    // --- Guidance text ---

    @Test
    fun testStopInstructionsAndPrompts() {
        fun stop(index: Int, number: Int?) = Maneuver(
            index = 2, kind = Kind.WAYPOINT, direction = Direction.STRAIGHT, street = "Sayxun shoh ko‘cha",
            serverInstruction = "", coordinate = stop1, distanceFromStart = 1000.0, distance = 500.0,
            expectedTravelTime = 50.0, stopIndex = index, stopNumber = number,
        )
        val only = stop(0, number = null)
        val second = stop(1, number = 2)
        val ru = NavigationLocalizer(NavigationLocalizer.Language.RU)
        val uz = NavigationLocalizer(NavigationLocalizer.Language.UZ)
        val en = NavigationLocalizer(NavigationLocalizer.Language.EN)

        assertEquals("Промежуточная точка", ru.instruction(only))
        assertEquals("Промежуточная точка 2", ru.instruction(second))
        assertEquals("Oraliq nuqta", uz.instruction(only))
        assertEquals("2-oraliq nuqta", uz.instruction(second))
        assertEquals("Stopover", en.instruction(only))
        assertEquals("Stopover 2", en.shortInstruction(second))

        assertEquals("Через 300 метров вы прибудете в промежуточную точку 2", ru.spokenInstruction(second, distance = 300.0))
        assertEquals("300 metrdan so'ng 2-oraliq nuqtaga yetib borasiz", uz.spokenInstruction(second, distance = 300.0))
        assertEquals("In 300 meters, you will reach your stopover", en.spokenInstruction(only, distance = 300.0))
        assertEquals("Вы прибыли в промежуточную точку 2", ru.spokenInstruction(second, distance = null))
        assertEquals("Вы прибыли в промежуточную точку", ru.stopReachedPrompt(null))
        assertEquals("Siz 3-oraliq nuqtaga yetib keldingiz", uz.stopReachedPrompt(3))
        assertEquals("You have reached your stopover", en.stopReachedPrompt(null))

        val turn = Maneuver(
            index = 1, kind = Kind.TURN, direction = Direction.LEFT, street = null, serverInstruction = "",
            coordinate = origin, distanceFromStart = 950.0, distance = 50.0, expectedTravelTime = 5.0,
        )
        assertEquals("Поверните налево, затем вы прибудете в промежуточную точку 2", ru.spokenInstruction(turn, distance = null, then = second))
        assertEquals("Turn left, then you will reach your stopover", en.spokenInstruction(turn, distance = null, then = only))

        // A U-turn right at the stop is said with it.
        val uturn = Maneuver(
            index = 3, kind = Kind.UTURN, direction = Direction.UTURN, street = null, serverInstruction = "",
            coordinate = stop1, distanceFromStart = 1000.0, distance = 500.0, expectedTravelTime = 50.0,
        )
        assertEquals("Вы прибыли в промежуточную точку 2, затем развернитесь", ru.stopReachedPrompt(2, then = uturn))
        assertEquals("Siz oraliq nuqtaga yetib keldingiz, so'ng orqaga qayriling", uz.stopReachedPrompt(null, then = uturn))
        assertEquals("You have reached stopover 2, then make a U-turn", en.stopReachedPrompt(2, then = uturn))

        for ((key, modifier) in listOf("waypoint" to "waypoint", "" to "waypoint")) {
            val (kind, direction) = Maneuver.parse(modifierKey = key, modifier = modifier)
            assertEquals(Kind.WAYPOINT, kind)
            assertEquals(Direction.STRAIGHT, direction)
        }
        // Every kind reads in every language.
        for (language in NavigationLocalizer.Language.entries) {
            for (kind in Kind.entries) {
                assertFalse(NavigationLocalizer(language).instruction(kind, Direction.STRAIGHT, street = null).isEmpty())
            }
        }
    }

    // --- Stop points (for the map's numbered markers) ---

    @Test
    fun testStopMarkersSitWhereTheRouteReachesTheStops() {
        val points = NavigationRoute.stopPoints(merged())
        assertEquals(2, points.size)
        assertCoordinate(points[0], stop1, within = 0.01)
        assertCoordinate(points[1], stop2, within = 0.01)
        assertEquals(emptyList<Coordinate>(), NavigationRoute.stopPoints(RouteFixtures.route("route_gw")))
        // No usable geometry: the requested points.
        val degenerate = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = listOf(origin), distance = 0.0, duration = 0.0, summary = null)),
            directions = emptyList(), waypoints = listOf(origin, stop1, destination),
        )
        assertEquals(listOf(stop1), NavigationRoute.stopPoints(degenerate))
    }
}
