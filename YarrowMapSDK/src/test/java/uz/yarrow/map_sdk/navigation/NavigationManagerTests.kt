// The navigation engine driven with manual fixes along real routes: progress, maneuver
// sequencing, GPS jitter, off-route detection and rerouting (against the unreachable test host,
// so the request fails deterministically), wrong-way driving, arrival and stop.

package uz.yarrow.map_sdk.navigation

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.core.NavigationManager.RerouteFailure
import uz.yarrow.map_sdk.navigation.core.NavigationManager.State
import uz.yarrow.map_sdk.navigation.core.RawFix
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationLocation
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry

class NavigationManagerTests {

    /** A car drives the fixtures at 12 m/s (~43 km/h), one fix per second. */
    private val speed = 12.0

    private val navigators = mutableListOf<NavigationManager>()

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    @After
    fun tearDown() {
        runMain { navigators.forEach { it.stop() } }
    }

    private fun makeNavigator(rerouteEnabled: Boolean = true): NavigationManager =
        NavigationManager(
            NavigationManager.Options(
                locationSource = LocationSource.Manual, voiceGuidanceEnabled = false,
                rerouteEnabled = rerouteEnabled, keepsScreenOn = false,
            )
        ).also { navigators += it }

    /** Feeds on-route fixes from [from] up to (excluding) [to], [step] metres apart. */
    private fun drive(navigator: NavigationManager, driver: RouteDriver, from: Double, to: Double, step: Double = speed) {
        for (distance in stride(from, to, step)) navigator.update(driver.fix(at = distance, speed = step))
    }

    // --- Start ---

    @Test
    fun testStartPublishesInitialProgress() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        val states = mutableListOf<State>()
        val maneuvers = mutableListOf<Int>()
        navigator.onStateChange { states += it }
        navigator.onManeuverChange { maneuvers += it.index }

        navigator.start(route)

        assertEquals(State.NAVIGATING, navigator.state.value)
        assertTrue(navigator.isActive)
        assertEquals(route, navigator.route.value)
        assertEquals(listOf(State.NAVIGATING), states)
        assertEquals(listOf(1), maneuvers)
        val progress = navigator.progress.value!!
        assertEquals(0.0, progress.distanceTraveled, 0.0)
        assertEquals(route.distance, progress.distanceRemaining, 1e-6)
        assertEquals(route.expectedTravelTime, progress.durationRemaining, 0.5)
        assertEquals(0, progress.stepIndex)
        assertEquals(Maneuver.Kind.DEPART, progress.currentStep.kind)
        assertEquals(1, progress.upcomingManeuver?.index)
        assertEquals(route.maneuvers[1].distanceFromStart, progress.distanceToUpcomingManeuver, 1e-6)
        assertEquals(0.0, progress.fractionTraveled, 0.0)
        assertEquals(route.origin, navigator.location.value?.coordinate)
        assertFalse(navigator.isOffRoute.value)
        assertNull(navigator.lastError.value)
    }

    @Test
    fun testStartFromRouteResponse() = runMain {
        val navigator = makeNavigator()
        navigator.start(RouteFixtures.route("route_foot_uz"), profile = RouteProfile.FOOT)
        assertEquals(RouteProfile.FOOT, navigator.route.value?.profile)
        assertEquals(16, navigator.route.value?.maneuvers?.size)

        val degenerate = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = listOf(SyntheticRoute.origin), distance = 0.0, duration = 0.0, summary = null)),
            directions = emptyList(),
        )
        try {
            navigator.start(degenerate)
            fail("a degenerate route must be rejected")
        } catch (_: YarrowError) {
        }
    }

    // --- Driving the route ---

    @Test
    fun testDrivingTheRouteAdvancesProgressAndManeuvers() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        val maneuverChanges = mutableListOf<Int>()
        var progressUpdates = 0
        navigator.onManeuverChange { maneuverChanges += it.index }
        navigator.onProgress { progressUpdates += 1 }
        navigator.start(route)

        val driver = RouteDriver(route)
        var previous = navigator.progress.value!!
        // Stop short of the arrival radius; arrival has its own test.
        for (distance in stride(speed, route.distance - 30, speed)) {
            navigator.update(driver.fix(at = distance, speed = speed))
            val progress = navigator.progress.value!!
            val label = "at $distance m"

            assertTrue(label, progress.location.isOnRoute)
            assertEquals(label, distance, progress.distanceTraveled, 1.0)
            assertTrue(label, progress.distanceTraveled >= previous.distanceTraveled)
            assertEquals(route.distance - progress.distanceTraveled, progress.distanceRemaining, 1e-6)
            assertTrue(label, progress.durationRemaining <= previous.durationRemaining + 0.01)
            assertTrue(label, progress.location.distanceFromRoute < 0.5)
            assertEquals(speed, progress.location.speed, 0.0)

            val upcoming = progress.upcomingManeuver!!
            assertTrue(label, upcoming.distanceFromStart > progress.distanceTraveled)
            assertTrue(label, upcoming.index >= previous.upcomingManeuver!!.index)
            assertEquals(label, upcoming.index - 1, progress.stepIndex)
            assertEquals(label, upcoming.distanceFromStart - progress.distanceTraveled, progress.distanceToUpcomingManeuver, 1e-6)
            progress.followingManeuver?.let { following ->
                assertEquals(upcoming.index + 1, following.index)
                assertTrue(following.distanceFromStart - upcoming.distanceFromStart <= 120)
            }
            previous = progress
        }

        assertEquals(State.NAVIGATING, navigator.state.value)
        // Every maneuver after the departure became "upcoming" once, in route order.
        assertEquals((1 until route.maneuvers.size).toList(), maneuverChanges)
        assertEquals(Maneuver.Kind.ARRIVE, previous.upcomingManeuver?.kind)
        assertEquals(((route.distance - 30) / speed).toInt() + 1, progressUpdates)
        assertTrue(previous.durationRemaining < 10)
        assertTrue(previous.fractionTraveled > 0.98)
        assertEquals("Xondamir berk ko‘cha", previous.currentStreet)
    }

    @Test
    fun testWalkingRouteWithCloselySpacedManeuvers() = runMain {
        val route = RouteFixtures.navigationRoute("route_foot_uz", profile = RouteProfile.FOOT)
        val navigator = makeNavigator()
        val maneuverChanges = mutableListOf<Int>()
        navigator.onManeuverChange { maneuverChanges += it.index }
        navigator.start(route)

        val driver = RouteDriver(route)
        drive(navigator, driver, from = 1.4, to = route.distance - 25, step = 1.4)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals((1 until route.maneuvers.size).toList(), maneuverChanges)
        assertEquals(route.distance - 25, navigator.progress.value?.distanceTraveled ?: 0.0, 2.0)
    }

    @Test
    fun testGPSJitterDoesNotMoveProgressBackward() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 601.0)
        val reached = navigator.progress.value!!.distanceTraveled
        assertEquals(600.0, reached, 1.0)
        val upcoming = navigator.progress.value?.upcomingManeuver?.index

        // Fixes that land a few metres behind the last position (noise, or a stop at a light).
        for (back in listOf(8.0, 15.0, 4.0, 20.0)) {
            navigator.update(driver.fix(at = reached - back, speed = 1.0))
            val progress = navigator.progress.value!!
            assertEquals("jitter -$back m", reached, progress.distanceTraveled, 1e-6)
            assertEquals(upcoming, progress.upcomingManeuver?.index)
            assertTrue(progress.location.isOnRoute)
        }
        assertEquals(State.NAVIGATING, navigator.state.value)

        // Moving on resumes normally.
        navigator.update(driver.fix(at = reached + 12, speed = speed))
        assertEquals(reached + 12, navigator.progress.value?.distanceTraveled ?: 0.0, 1.0)
    }

    @Test
    fun testStationaryFixesBehindThePositionDoNotTriggerWrongWayReroute() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 1201.0)
        val states = mutableListOf<State>()
        navigator.onStateChange { states += it }

        // Waiting 30 s at a red light while the GPS settles 5 m behind the last position: the
        // car is not driving against the route.
        repeat(30) { navigator.update(driver.fix(at = 1195.0, speed = 0.0)) }
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(emptyList<State>(), states)
        assertEquals(1200.0, navigator.progress.value?.distanceTraveled ?: 0.0, 1.0)
    }

    @Test
    fun testOutOfOrderFixesAreIgnored() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 301.0)
        val reached = navigator.progress.value!!.distanceTraveled

        val stale = RouteDriver.location(
            route.geometry.coordinate(500.0), course = route.geometry.bearing(500.0), speed = speed,
            timeMs = driver.clock - 10_000,
        )
        navigator.update(stale)
        assertEquals(reached, navigator.progress.value?.distanceTraveled)

        val invalid = RawFix(
            coordinate = route.geometry.coordinate(500.0), horizontalAccuracy = -1.0, course = 0.0, speed = 0.0,
            timestampMs = driver.clock + 1_000,
        )
        navigator.update(invalid)
        assertEquals(reached, navigator.progress.value?.distanceTraveled)
    }

    // --- Off route ---

    @Test
    fun testFarOffRouteReroutesAndRecoversWhenTheRequestFails() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 1201.0)

        val states = mutableListOf<State>()
        val offRouteEvents = mutableListOf<NavigationLocation>()
        val failures = mutableListOf<YarrowError>()
        val offRoute = Expectation("off route")
        val failed = Expectation("reroute failed")
        var rerouted = false
        navigator.onStateChange { states += it }
        navigator.onOffRoute { offRouteEvents += it; offRoute.fulfill() }
        navigator.onRerouteFailed { failures += it; failed.fulfill() }
        navigator.onReroute { rerouted = true }

        // 150 m to the side of the Islom Karimov stretch (nothing else of the route is near).
        val away = driver.offRoutePoint(at = 1212.0, offset = 150.0, minimum = 140.0)!!
        val course = route.geometry.bearing(1212.0)
        navigator.update(driver.fix(at = away.coordinate, course = course, speed = speed))
        navigator.update(driver.fix(at = away.coordinate.destination(meters = 12.0, bearing = course), course = course, speed = speed))

        assertTrue(navigator.isOffRoute.value)
        assertEquals(State.REROUTING, navigator.state.value)
        val progress = navigator.progress.value!!
        assertFalse(progress.location.isOnRoute)
        assertTrue(progress.location.distanceFromRoute > 140)
        assertEquals(progress.location.rawCoordinate, progress.location.coordinate)
        // Progress holds at the last on-route position.
        assertEquals(1200.0, progress.distanceTraveled, 1.0)
        assertEquals(1200.0, progress.location.distanceAlongRoute, 1.0)

        offRoute.await()
        failed.await()

        assertFalse("the reroute request cannot succeed", rerouted)
        assertEquals("one event per excursion", 1, offRouteEvents.size)
        assertEquals(1, failures.size)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertNotNull(navigator.lastError.value)
        assertTrue("still off route until a fix lands back on it", navigator.isOffRoute.value)
        // The unreachable test host refuses the connection: the service cannot be reached.
        assertEquals(RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        assertEquals("the failed request keeps the current route", route, navigator.route.value)
        assertEquals(listOf(State.REROUTING, State.NAVIGATING), states)

        // Back on the route: guidance resumes on the same route.
        navigator.update(driver.fix(at = 1236.0, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        assertNull(navigator.rerouteFailure.value)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(true, navigator.progress.value?.location?.isOnRoute)
        assertEquals(1236.0, navigator.progress.value?.distanceTraveled ?: 0.0, 1.0)
    }

    @Test
    fun testModerateDeviationNeedsConsecutiveFixes() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        // Off-route detection only; no network.
        val navigator = makeNavigator(rerouteEnabled = false)
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 1201.0)
        var offRouteEvents = 0
        navigator.onOffRoute { offRouteEvents += 1 }

        // 80 m off (beyond the 45 m car threshold, under the 135 m "at once" distance).
        val away = driver.offRoutePoint(at = 1200.0, offset = 80.0, minimum = 75.0)!!
        val course = route.geometry.bearing(1200.0)

        // A single spike followed by a good fix is ignored.
        navigator.update(driver.fix(at = away.coordinate, course = course, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        assertEquals(false, navigator.progress.value?.location?.isOnRoute)
        navigator.update(driver.fix(at = 1212.0, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        assertEquals(0, offRouteEvents)

        // Sustained: confirmed on the fix that makes it two seconds off the route.
        val base = route.geometry.coordinate(1224.0)
        val offset = base.destination(meters = 80.0, bearing = route.geometry.bearing(1224.0) + away.side)
        navigator.update(driver.fix(at = offset, course = course, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        navigator.update(driver.fix(at = offset.destination(meters = 12.0, bearing = course), course = course, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        navigator.update(driver.fix(at = offset.destination(meters = 24.0, bearing = course), course = course, speed = speed))
        assertTrue(navigator.isOffRoute.value)
        assertEquals(1, offRouteEvents)
        // Rerouting disabled: the session keeps navigating the current route.
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertNull(navigator.lastError.value)
    }

    @Test
    fun testDrivingAgainstTheRouteRequestsAReroute() = runMain {
        // A straight 2 km road north.
        val coordinates = SyntheticRoute.polyline(legs = listOf(0.0 to 2000.0))
        val route = NavigationRoute(SyntheticRoute.route(coordinates, duration = 180.0))
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 1001.0)

        val states = mutableListOf<State>()
        val failed = Expectation("reroute failed")
        navigator.onStateChange { states += it }
        navigator.onRerouteFailed { failed.fulfill() }

        // U-turn: drive back south on the same road.
        var distance = 1000.0
        while (navigator.state.value == State.NAVIGATING && distance > 800) {
            distance -= speed
            navigator.update(driver.fix(at = distance, speed = speed, course = 180.0))
        }
        assertEquals(State.REROUTING, navigator.state.value)
        assertTrue("a 50 m wrong-way run should be enough", distance > 900)
        assertFalse("wrong-way is on the road, not off it", navigator.isOffRoute.value)

        // The driver keeps going the wrong way while the request is in flight. Those fixes are
        // on the road, and must not cancel the reroute as "back on the route".
        repeat(3) {
            distance -= speed
            navigator.update(driver.fix(at = distance, speed = speed, course = 180.0))
            assertEquals(State.REROUTING, navigator.state.value)
        }

        failed.await()
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertNotNull(navigator.lastError.value)
        assertEquals(listOf(State.REROUTING, State.NAVIGATING), states)
    }

    @Test
    fun testRequestedRerouteIsNotCancelledByTheNextFix() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 301.0)
        val failed = Expectation("reroute failed")
        navigator.onRerouteFailed { failed.fulfill() }

        navigator.reroute()
        assertEquals(State.REROUTING, navigator.state.value)
        navigator.update(driver.fix(at = 312.0, speed = speed))
        assertEquals("an on-route fix must not cancel a requested reroute", State.REROUTING, navigator.state.value)
        // Progress keeps updating meanwhile.
        assertEquals(312.0, navigator.progress.value?.distanceTraveled ?: 0.0, 1.0)

        failed.await()
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertNotNull(navigator.lastError.value)
        assertEquals(route, navigator.route.value)
    }

    // --- Arrival ---

    @Test
    fun testArrivalWithinThresholdFiresOnce() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        var arrivals = 0
        var remainingAtArrival: Double? = null
        navigator.onArrive {
            arrivals += 1
            remainingAtArrival = navigator.progress.value?.distanceRemaining
        }
        val states = mutableListOf<State>()
        navigator.onStateChange { states += it }
        navigator.start(route)

        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.distance - 25)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(0, arrivals)

        drive(navigator, driver, from = route.distance - 18, to = route.distance + 1, step = 6.0)
        assertEquals(State.ARRIVED, navigator.state.value)
        assertEquals(1, arrivals)
        assertTrue(remainingAtArrival!! <= navigator.options.arrivalThreshold)

        // Locations keep updating after arrival, without arriving again.
        repeat(5) { navigator.update(driver.fix(at = route.distance, speed = 0.0)) }
        assertEquals(1, arrivals)
        assertEquals(State.ARRIVED, navigator.state.value)
        assertEquals(0.0, navigator.progress.value?.distanceRemaining ?: -1.0, 1e-6)
        assertNull(navigator.progress.value?.upcomingManeuver)
        assertEquals(listOf(State.NAVIGATING, State.ARRIVED), states)
    }

    @Test
    fun testArrivalFromBesideTheDestination() = runMain {
        // The fix comes from 18 m beside the destination (e.g. a parking lot): off the polyline
        // for a tight 10 m threshold, but within the 20 m arrival radius.
        val route = RouteFixtures.navigationRoute("route_gw")
        val options = NavigationManager.Options(
            locationSource = LocationSource.Manual, voiceGuidanceEnabled = false,
            rerouteEnabled = false, offRouteThreshold = 10.0, keepsScreenOn = false,
        )
        val navigator = NavigationManager(options).also { navigators += it }
        var arrivals = 0
        navigator.onArrive { arrivals += 1 }
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.distance - 60)
        assertEquals(State.NAVIGATING, navigator.state.value)

        navigator.update(driver.fix(at = route.destination.destination(meters = 18.0, bearing = 90.0), course = 90.0, speed = 2.0))
        assertEquals(false, navigator.progress.value?.location?.isOnRoute)
        assertEquals(State.ARRIVED, navigator.state.value)
        assertEquals(1, arrivals)
    }

    @Test
    fun testPassingNearTheDestinationEarlyDoesNotArrive() = runMain {
        // Out 1 km north, then back south on the opposite carriageway (15 m east) to a
        // destination level with the 300 m mark: the outbound pass goes by the destination 15 m
        // away with 1.4 km still to drive.
        val out = SyntheticRoute.polyline(legs = listOf(0.0 to 1000.0))
        val turnaround = out.last().destination(meters = 15.0, bearing = 90.0)
        val back = SyntheticRoute.polyline(from = turnaround, legs = listOf(180.0 to 700.0))
        val route = NavigationRoute(SyntheticRoute.route(out + back, duration = 150.0))
        assertEquals(15.0, RouteGeometry.distance(route.destination, out[3]), 0.5)

        val navigator = makeNavigator(rerouteEnabled = false)
        var arrivals = 0
        navigator.onArrive { arrivals += 1 }
        navigator.start(route)
        val driver = RouteDriver(route)

        drive(navigator, driver, from = speed, to = 400.0)
        assertEquals("arrived on the outbound pass", 0, arrivals)
        assertEquals(State.NAVIGATING, navigator.state.value)

        drive(navigator, driver, from = 408.0, to = route.distance + 1)
        assertEquals(1, arrivals)
        assertEquals(State.ARRIVED, navigator.state.value)
        assertTrue((navigator.progress.value?.distanceRemaining ?: Double.POSITIVE_INFINITY) <= 20)
    }

    // --- Stop ---

    @Test
    fun testStopReturnsToIdleAndClearsState() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        val states = mutableListOf<State>()
        navigator.onStateChange { states += it }
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = 200.0)

        navigator.stop()
        assertEquals(State.IDLE, navigator.state.value)
        assertFalse(navigator.isActive)
        assertNull(navigator.route.value)
        assertNull(navigator.progress.value)
        assertNull(navigator.location.value)
        assertFalse(navigator.isOffRoute.value)
        assertEquals(listOf(State.NAVIGATING, State.IDLE), states)

        // Fixes after stop are ignored; a second stop is a no-op.
        navigator.update(driver.fix(at = 250.0, speed = speed))
        assertNull(navigator.progress.value)
        navigator.stop()
        assertEquals(listOf(State.NAVIGATING, State.IDLE), states)

        // A new session starts from scratch.
        navigator.start(route)
        assertEquals(0.0, navigator.progress.value?.distanceTraveled)
        navigator.update(driver.fix(at = 12.0, speed = speed))
        assertEquals(12.0, navigator.progress.value?.distanceTraveled ?: 0.0, 1.0)
    }

    @Test
    fun testRestartReplacesTheSession() = runMain {
        val first = RouteFixtures.navigationRoute("route_gw")
        val second = RouteFixtures.navigationRoute("route_foot_uz", profile = RouteProfile.FOOT)
        val navigator = makeNavigator()
        val maneuvers = mutableListOf<Int>()
        navigator.onManeuverChange { maneuvers += it.index }
        navigator.start(first)
        val driver = RouteDriver(first)
        drive(navigator, driver, from = speed, to = 400.0)
        assertEquals(listOf(1, 2, 3, 4), maneuvers)

        navigator.start(second)
        assertEquals(second, navigator.route.value)
        assertEquals(0.0, navigator.progress.value?.distanceTraveled)
        assertEquals(State.NAVIGATING, navigator.state.value)
        // The new route announces its first maneuver again.
        assertEquals(1, maneuvers.last())
    }
}
