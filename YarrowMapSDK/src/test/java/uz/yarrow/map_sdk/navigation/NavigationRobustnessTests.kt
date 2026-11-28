// Regression tests for the review findings on the navigation engine: approaching the route start
// from off-road, coarse fixes, a drifting fix on a U-turn route, the reroute rate limit across a
// SUCCESSFUL reroute, why a reroute failed (and saying so once), the out-of-coverage stub route
// not taken for a route, a typed "precise location is off", and cancelling an in-flight
// start(to).
//
// Successful reroutes need a routing response, so routing requests go to a stub host
// (RoutingStub) serving the captured `route_gw` response, or, per test, a failure. The trips that
// reroute drive `route_gw` itself, so the stub's answer is a route from the user's position to
// the trip's destination.
//
// The iOS suite also checks the drop-in banner (BannerContent) and trip bar (TripProgressBar)
// for these states; those assertions belong to the navigation UI and are not ported here.

package uz.yarrow.map_sdk.navigation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.navigation.core.NavigationLocationIssue
import uz.yarrow.map_sdk.navigation.core.NavigationLocationProvider
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.core.NavigationManager.RerouteFailure
import uz.yarrow.map_sdk.navigation.core.NavigationManager.State
import uz.yarrow.map_sdk.navigation.core.SimulatedLocationProvider
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NavigationRobustnessTests {

    private val speed = 12.0
    private lateinit var stub: RoutingStub
    private val navigators = mutableListOf<NavigationManager>()

    @Before
    fun setUp() {
        NavigationTestSupport.install()
        stub = RoutingStub()
    }

    @After
    fun tearDown() {
        runMain { navigators.forEach { it.stop() } }
        stub.close()
    }

    private fun makeNavigator(
        rerouteEnabled: Boolean = true,
        locationSource: LocationSource = LocationSource.Manual,
    ): NavigationManager = NavigationManager(
        NavigationManager.Options(
            locationSource = locationSource, voiceGuidanceEnabled = false,
            rerouteEnabled = rerouteEnabled, keepsScreenOn = false,
        )
    ).also { navigators += it }

    // --- Joining the route ---

    /**
     * Routing snaps the origin to the road: the captured car route was requested from
     * 40.4995, 68.7813 but starts 66 m away. Driving from there to the road is not a detour.
     */
    @Test
    fun testApproachingTheRouteStartDoesNotReroute() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val requested = SyntheticRoute.origin
        assertEquals(66.0, RouteGeometry.distance(requested, route.origin), 2.0)

        val navigator = makeNavigator()
        val states = mutableListOf<State>()
        var offRouteEvents = 0
        navigator.onStateChange { states += it }
        navigator.onOffRoute { offRouteEvents += 1 }
        navigator.start(route)

        val driver = RouteDriver(route)
        val heading = RouteGeometry.bearing(requested, route.origin)
        for (metres in strideThrough(0.0, 40.0, 8.0)) {
            navigator.update(driver.fix(at = requested.destination(meters = metres, bearing = heading), course = heading, speed = 4.0))
            assertFalse("approaching the start at $metres m", navigator.isOffRoute.value)
        }
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(0, offRouteEvents)
        assertEquals(0, stub.requestCount)

        // Joining the road: guidance proceeds normally.
        navigator.update(driver.fix(at = 10.0, speed = speed))
        assertEquals(true, navigator.progress.value?.location?.isOnRoute)
        assertEquals(listOf(State.NAVIGATING), states)
    }

    /** Before joining, moving AWAY from the route start is still leaving the route. */
    @Test
    fun testMovingAwayFromTheStartBeforeJoiningIsOffRoute() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator(rerouteEnabled = false)
        var offRouteEvents = 0
        navigator.onOffRoute { offRouteEvents += 1 }
        navigator.start(route)

        val driver = RouteDriver(route)
        val away = RouteGeometry.bearing(route.origin, SyntheticRoute.origin)
        for (metres in strideThrough(66.0, 400.0, 40.0)) {
            navigator.update(driver.fix(at = route.origin.destination(meters = metres, bearing = away), course = away, speed = 10.0, interval = 4.0))
        }
        assertTrue(navigator.isOffRoute.value)
        assertEquals(1, offRouteEvents)
    }

    // --- Fix quality ---

    @Test
    fun testCoarseFixesDoNotDriveGuidance() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        for (distance in strideThrough(speed, 300.0, speed)) navigator.update(driver.fix(at = distance, speed = speed))
        val before = navigator.progress.value!!

        // A 1 km cell fix far off the route (underground car park, approximate location).
        driver.horizontalAccuracy = 1000.0
        val far = driver.offRoutePoint(at = 300.0, offset = 600.0, minimum = 500.0)!!
        repeat(3) { navigator.update(driver.fix(at = far.coordinate, course = 0.0, speed = speed)) }
        assertFalse(navigator.isOffRoute.value)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(before.distanceTraveled, navigator.progress.value?.distanceTraveled)
        assertEquals(true, navigator.progress.value?.location?.isOnRoute)
        assertEquals(0, stub.requestCount)
    }

    // --- Doubled-back routes ---

    /**
     * North 100 m, a U-turn through the median, south 60 m to a destination level with the 40 m
     * mark on the other carriageway, 15 m away. A car waiting at the 40 m mark reports a fix
     * that drifts 8 m toward the other carriageway: nearer to it than to its own.
     */
    @Test
    fun testDriftTowardTheOppositeCarriagewayDoesNotSkipOrArrive() = runMain {
        val out = SyntheticRoute.polyline(legs = listOf(0.0 to 100.0), vertexSpacing = 20.0)
        val turn = out.last().destination(meters = 15.0, bearing = 90.0)
        val back = SyntheticRoute.polyline(from = turn, legs = listOf(180.0 to 60.0), vertexSpacing = 20.0)
        val route = NavigationRoute(SyntheticRoute.route(out + back, duration = 40.0))

        val navigator = makeNavigator()
        var arrivals = 0
        val states = mutableListOf<State>()
        navigator.onArrive { arrivals += 1 }
        navigator.onStateChange { states += it }
        navigator.start(route)

        val driver = RouteDriver(route)
        for (distance in strideThrough(10.0, 40.0, 10.0)) navigator.update(driver.fix(at = distance, speed = 10.0))
        // Waiting: no speed, no course.
        val waiting = route.geometry.coordinate(40.0)
        navigator.update(driver.fix(at = waiting, course = -1.0, speed = 0.0))
        navigator.update(driver.fix(at = waiting.destination(meters = 8.0, bearing = 90.0), course = -1.0, speed = 0.0))
        assertEquals(40.0, navigator.progress.value?.distanceTraveled ?: 0.0, 2.0)
        assertEquals(0, arrivals)

        // Back on its own carriageway: no "driving against the route" reroute either.
        repeat(5) { navigator.update(driver.fix(at = waiting, course = -1.0, speed = 0.0)) }
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertEquals(listOf(State.NAVIGATING), states)
        assertEquals(0, stub.requestCount)
    }

    // --- Arrival right after the last turn ---

    /**
     * The last turn is 6 m before the destination: at 12 m/s one fix lands before the turn and
     * the next already at the destination, so the arrival never was the "upcoming" maneuver.
     */
    @Test
    fun testArrivesWhenTheLastTurnIsSkippedBetweenFixes() = runMain {
        val coordinates = SyntheticRoute.polyline(legs = listOf(0.0 to 500.0, 270.0 to 6.0))
        val steps = listOf(
            SyntheticRoute.step("straight", distance = 500.0, duration = 45.0),
            SyntheticRoute.step("left", distance = 6.0, duration = 2.0),
            SyntheticRoute.step("left", distance = 0.0, duration = 0.0),
        )
        val route = NavigationRoute(SyntheticRoute.route(coordinates, steps = steps))
        assertEquals(listOf(Maneuver.Kind.DEPART, Maneuver.Kind.TURN, Maneuver.Kind.ARRIVE), route.maneuvers.map { it.kind })

        val navigator = makeNavigator(rerouteEnabled = false)
        var arrivals = 0
        navigator.onArrive { arrivals += 1 }
        navigator.start(route)
        val driver = RouteDriver(route)
        for (distance in strideThrough(speed, 492.0, speed)) navigator.update(driver.fix(at = distance, speed = speed))
        assertEquals(Maneuver.Kind.TURN, navigator.progress.value?.upcomingManeuver?.kind)

        // Parked at the destination.
        repeat(3) { navigator.update(driver.fix(at = route.distance, speed = 0.0)) }
        assertEquals(State.ARRIVED, navigator.state.value)
        assertEquals(1, arrivals)
    }

    // --- Sources without speed ---

    /** A host feeding its own fixes without speed (speed -1), every 4 s at ~90 km/h. */
    @Test
    fun testSparseFixesWithoutSpeedKeepProgressing() = runMain {
        val road = SyntheticRoute.polyline(legs = listOf(0.0 to 3000.0))
        val route = NavigationRoute(SyntheticRoute.route(road, duration = 150.0))
        val navigator = makeNavigator(rerouteEnabled = false)
        navigator.start(route)
        val driver = RouteDriver(route)
        for (distance in strideThrough(100.0, 2800.0, 100.0)) {
            navigator.update(driver.fix(at = distance, speed = -1.0, course = -1.0, interval = 4.0))
            assertEquals("at $distance m", distance, navigator.progress.value?.distanceTraveled ?: 0.0, 1.0)
            assertFalse(navigator.isOffRoute.value)
        }
    }

    // --- Reroute rate limit ---

    /**
     * After a successful reroute the user is still off the new route (and far from its start).
     * Without a rate limit every following fix would request, and announce, another route.
     */
    @Test
    fun testRerouteRateLimitSurvivesASuccessfulReroute() = runMain {
        val navigator = makeNavigator()
        val rerouted = Expectation("rerouted")
        var reroutes = 0
        navigator.onReroute { reroutes += 1; rerouted.fulfill() }

        val trip = driveOffTheRoad(navigator)
        assertEquals(State.REROUTING, navigator.state.value)

        rerouted.await(timeoutSeconds = 10)
        assertEquals(1, stub.requestCount)

        // Still off the new route, fix after fix.
        for (step in 1..5) {
            navigator.update(
                trip.driver.fix(at = trip.off.destination(meters = step * 12.0, bearing = trip.away), course = trip.away, speed = speed)
            )
        }
        delay(300)
        assertEquals("at most one request every 8 s", 1, stub.requestCount)
        assertEquals(1, reroutes)
    }

    // --- Failed reroutes ---

    private class OffTheRoad(val driver: RouteDriver, val off: Coordinate, val away: Double)

    /**
     * `route_gw` driven 600 m, then a fix 400 m off it (heading `away` from the road). The stub
     * serves this same road, so the user stays off route whatever it answers; and the fix is
     * ~450 m from the road's start, so a served route counts as one from here.
     */
    private fun driveOffTheRoad(navigator: NavigationManager): OffTheRoad {
        val route = RouteFixtures.navigationRoute("route_gw")
        navigator.start(route)
        val driver = RouteDriver(route)
        for (distance in strideThrough(speed, 600.0, speed)) navigator.update(driver.fix(at = distance, speed = speed))
        val off = driver.offRoutePoint(at = 600.0, offset = 400.0, minimum = 300.0)!!
        val away = (route.geometry.bearing(600.0) + off.side + 360) % 360
        navigator.update(driver.fix(at = off.coordinate, course = away, speed = speed))
        return OffTheRoad(driver, off.coordinate, away)
    }

    /**
     * An expectation fulfilled by the next onRerouteFailed, registered before the request is
     * triggered, so a fast failure cannot slip past it.
     */
    private fun rerouteFailure(of: NavigationManager): Expectation {
        val failed = Expectation("reroute failed")
        of.onRerouteFailed { failed.fulfill() }
        return failed
    }

    /** The failure prompt in every language: the voice may fall back from Russian. */
    private val failurePrompts = everyLanguage { it.rerouteFailedPrompt }

    /** A navigator speaking (muted: prompts still reach onPrompt) into [prompts]. */
    private fun makeSpeakingNavigator(prompts: (String) -> Unit): NavigationManager {
        val navigator = NavigationManager(
            NavigationManager.Options(locationSource = LocationSource.Manual, voiceGuidanceEnabled = true, keepsScreenOn = false)
        ).also { navigators += it }
        navigator.setVoiceMuted(true)
        navigator.voice.onPrompt = prompts
        return navigator
    }

    /**
     * Offline, then outside coverage: the failure is explained, spoken once for the whole streak
     * (not on every retry), and a successful reroute clears it.
     */
    @Test
    fun testFailedRerouteExplainsWhyAndIsAnnouncedOnce() = runMain {
        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }
        fun failurePromptCount() = prompts.count { it in failurePrompts }
        val reasonsAtStateChange = mutableListOf<RerouteFailure?>()
        navigator.onStateChange { reasonsAtStateChange += navigator.rerouteFailure.value }

        stub.response = RoutingStub.Response.OFFLINE
        var failed = rerouteFailure(navigator)
        driveOffTheRoad(navigator)
        assertEquals(State.REROUTING, navigator.state.value)
        assertNull(navigator.rerouteFailure.value)

        failed.await(timeoutSeconds = 10)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertTrue(navigator.isOffRoute.value)
        assertEquals(RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        assertEquals("the reason is set before the state changes", RerouteFailure.OFFLINE, reasonsAtStateChange.last())
        assertEquals(1, failurePromptCount())

        // The retry (reroute() skips the 8 s wait) is the normal rerouting state while in
        // flight, then the new reason, without a second prompt.
        stub.response = RoutingStub.Response.NO_ROUTE
        failed = rerouteFailure(navigator)
        navigator.reroute()
        assertEquals(State.REROUTING, navigator.state.value)
        assertEquals("kept while the retry is in flight", RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        failed.await(timeoutSeconds = 10)
        assertEquals(RerouteFailure.NO_ROUTE, navigator.rerouteFailure.value)

        stub.response = RoutingStub.Response.SERVER_ERROR
        failed = rerouteFailure(navigator)
        navigator.reroute()
        failed.await(timeoutSeconds = 10)
        assertEquals(RerouteFailure.OTHER, navigator.rerouteFailure.value)
        assertEquals("one prompt per failure streak", 1, failurePromptCount())
        assertEquals(3, stub.requestCount)

        // A successful reroute ends the streak.
        stub.response = RoutingStub.Response.ROUTE
        val rerouted = Expectation("rerouted")
        navigator.onReroute { rerouted.fulfill() }
        navigator.reroute()
        rerouted.await(timeoutSeconds = 10)
        assertNull(navigator.rerouteFailure.value)
    }

    /**
     * Back on the route before any retry succeeds: the failure is over, and a new excursion that
     * fails again is announced again.
     */
    @Test
    fun testRerouteFailureClearsBackOnTheRoute() = runMain {
        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }

        stub.response = RoutingStub.Response.OFFLINE
        var failed = rerouteFailure(navigator)
        val trip = driveOffTheRoad(navigator)
        failed.await(timeoutSeconds = 10)
        assertEquals(RerouteFailure.OFFLINE, navigator.rerouteFailure.value)

        navigator.update(trip.driver.fix(at = 636.0, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        assertNull(navigator.rerouteFailure.value)
        assertEquals(State.NAVIGATING, navigator.state.value)

        // Off again: a new streak. reroute() stands in for the retry due 8 s after the first.
        val off = trip.driver.offRoutePoint(at = 648.0, offset = 400.0, minimum = 300.0)!!
        val away = trip.driver.route.geometry.bearing(648.0) + off.side
        navigator.update(trip.driver.fix(at = off.coordinate, course = (away + 360) % 360, speed = speed))
        assertTrue(navigator.isOffRoute.value)
        // Rate-limited: no request yet.
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertNull(navigator.rerouteFailure.value)
        failed = rerouteFailure(navigator)
        navigator.reroute()
        failed.await(timeoutSeconds = 10)
        assertEquals(RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        assertEquals(2, prompts.count { it in failurePrompts })

        navigator.stop()
        assertNull(navigator.rerouteFailure.value)
    }

    /** A reroute that fails while the user drives the route (a requested one here) is moot once they keep driving it. */
    @Test
    fun testRerouteFailureOnTheRouteClearsWhenDrivingOn() = runMain {
        stub.response = RoutingStub.Response.OFFLINE
        val route = NavigationRoute(SyntheticRoute.route(SyntheticRoute.polyline(legs = listOf(0.0 to 2000.0)), duration = 180.0))
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        for (distance in strideThrough(speed, 300.0, speed)) navigator.update(driver.fix(at = distance, speed = speed))
        val failed = rerouteFailure(navigator)
        navigator.reroute()
        failed.await(timeoutSeconds = 10)
        assertEquals(RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        assertFalse(navigator.isOffRoute.value)
        // On the route guidance goes on.
        assertEquals(State.NAVIGATING, navigator.state.value)

        navigator.update(driver.fix(at = 312.0, speed = speed))
        assertNull(navigator.rerouteFailure.value)
    }

    /**
     * Outside its coverage routing answers with a stub a few metres long somewhere else
     * (`route_tash`, 44 km north of Guliston) instead of an error. RoutingManager rejects it as
     * OutsideCoverage, so the reroute fails as "no route", and the current route (with its
     * destination) is kept.
     */
    @Test
    fun testOutOfCoverageStubRouteIsNoRoute() = runMain {
        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }
        var rerouted = false
        navigator.onReroute { rerouted = true }

        stub.response = RoutingStub.Response.OUT_OF_COVERAGE_STUB
        val failed = rerouteFailure(navigator)
        driveOffTheRoad(navigator)
        val route = navigator.route.value!!
        failed.await(timeoutSeconds = 10)

        assertFalse("the stub is not a route to take", rerouted)
        assertEquals(1, stub.requestCount)
        assertTrue("expected OutsideCoverage, got ${navigator.lastError.value}", navigator.lastError.value is YarrowError.OutsideCoverage)
        assertEquals(RerouteFailure.NO_ROUTE, navigator.rerouteFailure.value)
        assertEquals(route.id, navigator.route.value?.id)
        assertEquals(route.destination, navigator.route.value?.destination)
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertTrue(navigator.isOffRoute.value)
        assertEquals(1, prompts.count { it in failurePrompts })
    }

    /** A reroute response is taken only when it runs from the position to the destination; snapped ends are fine. */
    @Test
    fun testRerouteResponseMustRunFromHereToTheDestination() {
        val route = RouteFixtures.navigationRoute("route_gw")
        // Requested from 66 m off the road it starts on.
        assertTrue(NavigationManager.isRoute(route, from = SyntheticRoute.origin, to = route.destination))
        val far = SyntheticRoute.origin.destination(meters = 5000.0, bearing = 0.0)
        assertFalse("starts far away", NavigationManager.isRoute(route, from = far, to = route.destination))
        assertFalse("ends elsewhere", NavigationManager.isRoute(route, from = SyntheticRoute.origin, to = far))
        val stub = RouteFixtures.navigationRoute("route_tash")
        assertFalse(NavigationManager.isRoute(stub, from = SyntheticRoute.origin, to = route.destination))
    }

    @Test
    fun testRerouteFailureClassification() {
        // What Transport throws for any transport-level failure (connection refused, offline, timeout ...).
        assertEquals(RerouteFailure.OFFLINE, RerouteFailure.from(YarrowError.Network("The Internet connection appears to be offline.")))
        // Bare IOExceptions of a custom routing call (iOS: URLError codes).
        assertEquals(RerouteFailure.OFFLINE, RerouteFailure.from(UnknownHostException("api.yarrow.uz"))) // not connected / cannot find host
        assertEquals(RerouteFailure.OFFLINE, RerouteFailure.from(SocketException("Connection reset"))) // connection lost
        assertEquals(RerouteFailure.OFFLINE, RerouteFailure.from(SocketTimeoutException())) // timed out
        assertEquals(RerouteFailure.OFFLINE, RerouteFailure.from(ConnectException())) // cannot connect to host
        assertEquals(RerouteFailure.OFFLINE, RerouteFailure.from(NoRouteToHostException())) // data not allowed
        assertEquals(RerouteFailure.OTHER, RerouteFailure.from(ProtocolException())) // bad server response
        // No usable route in the response (outside coverage), or a degenerate one.
        assertEquals(RerouteFailure.NO_ROUTE, RerouteFailure.from(YarrowError.NoResults))
        assertEquals(RerouteFailure.NO_ROUTE, RerouteFailure.from(YarrowError.OutsideCoverage("far")))
        assertEquals(RerouteFailure.OTHER, RerouteFailure.from(YarrowError.Http(502, null)))
        assertEquals(RerouteFailure.OTHER, RerouteFailure.from(YarrowError.Decoding("x")))
        assertEquals(RerouteFailure.OTHER, RerouteFailure.from(CancellationException()))
    }

    // --- Location issues ---

    /**
     * Precise location off is reported as such (typed, not by the error message) and clears with
     * the error once a usable fix arrives.
     */
    @Test
    fun testPreciseLocationOffIsReportedTyped() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val provider = StubLocationProvider()
        val navigator = makeNavigator(locationSource = LocationSource.Custom(provider))
        navigator.start(route)
        assertNull(navigator.locationIssue.value)

        provider.fail(NavigationLocationIssue.PRECISE_LOCATION_OFF)
        assertEquals(NavigationLocationIssue.PRECISE_LOCATION_OFF, navigator.locationIssue.value)
        assertTrue(navigator.lastError.value is YarrowError.LocationUnavailable)

        provider.fail(NavigationLocationIssue.ACCESS_DENIED)
        assertEquals(NavigationLocationIssue.ACCESS_DENIED, navigator.locationIssue.value)

        // A usable fix: locations flow again.
        val driver = RouteDriver(route)
        navigator.update(driver.fix(at = speed, speed = speed))
        assertNull(navigator.lastError.value)
        assertNull(navigator.locationIssue.value)
    }

    /** A provider that cannot tell why (the interface's default) keeps the generic state. */
    @Test
    fun testLocationFailureWithoutAReasonStaysGeneric() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val provider = StubLocationProvider()
        val navigator = makeNavigator(locationSource = LocationSource.Custom(provider))
        navigator.start(route)
        provider.fail(null)
        assertNull(navigator.locationIssue.value)
        // What the drop-in banner shows as "location unavailable": navigating with that error.
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertTrue(navigator.lastError.value is YarrowError.LocationUnavailable)
        assertNull((SimulatedLocationProvider() as NavigationLocationProvider).locationIssue)
    }

    // --- Cancelling start(to) ---

    @Test
    fun testStopCancelsAPendingStartTo() = runMain {
        stub.delayMs = 500
        val navigator = makeNavigator()
        val task = async {
            navigator.start(to = Coordinate(latitude = 40.4891, longitude = 68.7703), from = SyntheticRoute.origin)
        }
        delay(100)
        navigator.stop()

        try {
            task.await()
            fail("start(to) must not complete after stop()")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(State.IDLE, navigator.state.value)
        assertNull(navigator.route.value)
        assertEquals(1, stub.requestCount)
    }
}
