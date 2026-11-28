// What the drop-in UI shows for the engine states of the iOS NavigationRobustnessTests: the
// banner (BannerContent) while a reroute fails and is retried, back on the route, outside routing
// coverage and without usable locations; the failure detail line; and when the trip bar's End asks
// first. The engine assertions of those scenarios live in navigation/NavigationRobustnessTests.kt;
// these are the BannerContent / TripProgressBar assertions the iOS tests interleave with them, and
// the two pure UI tests (testFailureDetailPromisesARetryOnlyWhenOneIsDue,
// testEndAsksOnlyWhileTheTripIsUnderWay).
//
// Reroutes go to a stub host (RoutingStub) serving the captured `route_gw` response, or, per test,
// a failure.

package uz.yarrow.map_sdk.navigation.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.navigation.Expectation
import uz.yarrow.map_sdk.navigation.NavigationTestSupport
import uz.yarrow.map_sdk.navigation.RouteDriver
import uz.yarrow.map_sdk.navigation.RouteFixtures
import uz.yarrow.map_sdk.navigation.RoutingStub
import uz.yarrow.map_sdk.navigation.StubLocationProvider
import uz.yarrow.map_sdk.navigation.SyntheticRoute
import uz.yarrow.map_sdk.navigation.everyLanguage
import uz.yarrow.map_sdk.navigation.runMain
import uz.yarrow.map_sdk.navigation.strideThrough
import uz.yarrow.map_sdk.navigation.core.NavigationLocationIssue
import uz.yarrow.map_sdk.navigation.core.NavigationLocationProvider
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.core.NavigationManager.RerouteFailure
import uz.yarrow.map_sdk.navigation.core.NavigationManager.State
import uz.yarrow.map_sdk.navigation.core.SimulatedLocationProvider
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer.Key
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.ui.BannerContent.Phase

class NavigationRobustnessUITests {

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

    /** A navigator speaking (muted: prompts still reach onPrompt) into [prompts]. */
    private fun makeSpeakingNavigator(prompts: (String) -> Unit): NavigationManager {
        val navigator = NavigationManager(
            NavigationManager.Options(locationSource = LocationSource.Manual, voiceGuidanceEnabled = true, keepsScreenOn = false)
        ).also { navigators += it }
        navigator.setVoiceMuted(true)
        navigator.voice.onPrompt = prompts
        return navigator
    }

    private fun banner(navigator: NavigationManager): Phase = BannerContent(navigator).phase

    private class OffTheRoad(val driver: RouteDriver, val off: Coordinate, val away: Double)

    /** `route_gw` driven 600 m, then a fix 400 m off it (heading away from the road). */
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

    /** Fulfilled by the next onRerouteFailed, registered before the request is triggered. */
    private fun rerouteFailure(of: NavigationManager): Expectation {
        val failed = Expectation("reroute failed")
        of.onRerouteFailed { failed.fulfill() }
        return failed
    }

    private val failurePrompts = everyLanguage { it.rerouteFailedPrompt }

    // --- Failed reroutes ---

    /** Offline, then outside coverage: the banner explains each failure; a successful reroute clears it. */
    @Test
    fun testFailedRerouteExplainsWhyAndIsAnnouncedOnce() = runMain {
        val prompts = mutableListOf<String>()
        val navigator = makeSpeakingNavigator { prompts += it }

        stub.response = RoutingStub.Response.OFFLINE
        var failed = rerouteFailure(navigator)
        driveOffTheRoad(navigator)
        assertEquals(State.REROUTING, navigator.state.value)
        assertEquals(Phase.Rerouting, banner(navigator))

        failed.await(timeoutSeconds = 10)
        assertEquals(RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        assertEquals(Phase.RerouteFailed(RerouteFailure.OFFLINE), banner(navigator))

        // The retry shows the normal rerouting state while in flight, then the new reason.
        stub.response = RoutingStub.Response.NO_ROUTE
        failed = rerouteFailure(navigator)
        navigator.reroute()
        assertEquals(Phase.Rerouting, banner(navigator))
        assertEquals("kept while the retry is in flight", RerouteFailure.OFFLINE, navigator.rerouteFailure.value)
        failed.await(timeoutSeconds = 10)
        assertEquals(Phase.RerouteFailed(RerouteFailure.NO_ROUTE), banner(navigator))

        stub.response = RoutingStub.Response.SERVER_ERROR
        failed = rerouteFailure(navigator)
        navigator.reroute()
        failed.await(timeoutSeconds = 10)
        assertEquals(Phase.RerouteFailed(RerouteFailure.OTHER), banner(navigator))
        assertEquals("one prompt per failure streak", 1, prompts.count { it in failurePrompts })

        // A successful reroute ends the streak.
        stub.response = RoutingStub.Response.ROUTE
        val rerouted = Expectation("rerouted")
        navigator.onReroute { rerouted.fulfill() }
        navigator.reroute()
        rerouted.await(timeoutSeconds = 10)
        assertNull(navigator.rerouteFailure.value)
        assertNotEquals(Phase.RerouteFailed(RerouteFailure.OTHER), banner(navigator))
    }

    /** Back on the route before any retry succeeds: guidance again; a new excursion is plain off route until a request fails. */
    @Test
    fun testRerouteFailureClearsBackOnTheRoute() = runMain {
        val navigator = makeSpeakingNavigator { }

        stub.response = RoutingStub.Response.OFFLINE
        var failed = rerouteFailure(navigator)
        val trip = driveOffTheRoad(navigator)
        failed.await(timeoutSeconds = 10)
        assertEquals(Phase.RerouteFailed(RerouteFailure.OFFLINE), banner(navigator))

        navigator.update(trip.driver.fix(at = 636.0, speed = speed))
        assertFalse(navigator.isOffRoute.value)
        assertNull(navigator.rerouteFailure.value)
        assertTrue(banner(navigator).isManeuver)

        // Off again: a new streak. reroute() stands in for the retry due 8 s after the first.
        val off = trip.driver.offRoutePoint(at = 648.0, offset = 400.0, minimum = 300.0)!!
        val away = trip.driver.route.geometry.bearing(648.0) + off.side
        navigator.update(trip.driver.fix(at = off.coordinate, course = (away + 360) % 360, speed = speed))
        assertTrue(navigator.isOffRoute.value)
        assertEquals("rate-limited: no request yet", Phase.OffRoute, banner(navigator))
        failed = rerouteFailure(navigator)
        navigator.reroute()
        failed.await(timeoutSeconds = 10)
        assertEquals(Phase.RerouteFailed(RerouteFailure.OFFLINE), banner(navigator))
    }

    /** A reroute that fails while the user drives the route is moot: on the route the banner keeps guiding. */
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
        assertTrue("on the route the banner keeps guiding", banner(navigator).isManeuver)

        navigator.update(driver.fix(at = 312.0, speed = speed))
        assertNull(navigator.rerouteFailure.value)
        assertTrue(banner(navigator).isManeuver)
    }

    /** Outside its coverage routing answers with a stub route elsewhere: the reroute fails as no route. */
    @Test
    fun testOutOfCoverageStubRouteIsNoRoute() = runMain {
        val navigator = makeSpeakingNavigator { }
        stub.response = RoutingStub.Response.OUT_OF_COVERAGE_STUB
        val failed = rerouteFailure(navigator)
        driveOffTheRoad(navigator)
        failed.await(timeoutSeconds = 10)

        assertTrue(navigator.lastError.value is YarrowError.OutsideCoverage)
        assertEquals(RerouteFailure.NO_ROUTE, navigator.rerouteFailure.value)
        assertTrue(navigator.isOffRoute.value)
        assertEquals(Phase.RerouteFailed(RerouteFailure.NO_ROUTE), banner(navigator))
    }

    /**
     * "Trying again in a few seconds" only when a retry is due: with automatic rerouting off the
     * host decides, and an unexplained failure just names the service.
     */
    @Test
    fun testFailureDetailPromisesARetryOnlyWhenOneIsDue() {
        assertEquals(Key.REROUTE_FAILED_RETRY, BannerContent.detailKey(RerouteFailure.OTHER, retries = true))
        assertEquals(Key.REROUTE_FAILED_SERVER, BannerContent.detailKey(RerouteFailure.OTHER, retries = false))
        for (retries in listOf(true, false)) {
            assertEquals(Key.REROUTE_FAILED_OFFLINE, BannerContent.detailKey(RerouteFailure.OFFLINE, retries))
            assertEquals(Key.REROUTE_FAILED_NO_ROUTE, BannerContent.detailKey(RerouteFailure.NO_ROUTE, retries))
        }
    }

    // --- Location issues ---

    /** Precise location off is shown as such (typed), and guidance comes back with a usable fix. */
    @Test
    fun testPreciseLocationOffIsReportedTyped() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val provider = StubLocationProvider()
        val navigator = makeNavigator(locationSource = LocationSource.Custom(provider))
        navigator.start(route)
        assertTrue(banner(navigator).isManeuver)

        provider.fail(NavigationLocationIssue.PRECISE_LOCATION_OFF)
        assertEquals(Phase.LocationUnavailable(NavigationLocationIssue.PRECISE_LOCATION_OFF), banner(navigator))
        assertTrue(banner(navigator).isLocationUnavailable)

        provider.fail(NavigationLocationIssue.ACCESS_DENIED)
        assertEquals(Phase.LocationUnavailable(NavigationLocationIssue.ACCESS_DENIED), banner(navigator))

        // A usable fix: locations flow again.
        val driver = RouteDriver(route)
        navigator.update(driver.fix(at = speed, speed = speed))
        assertNull(navigator.lastError.value)
        assertTrue(banner(navigator).isManeuver)
    }

    /** A provider that cannot tell why keeps the generic state. */
    @Test
    fun testLocationFailureWithoutAReasonStaysGeneric() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val provider = StubLocationProvider()
        val navigator = makeNavigator(locationSource = LocationSource.Custom(provider))
        navigator.start(route)
        provider.fail(null)
        assertNull(navigator.locationIssue.value)
        assertTrue(navigator.isLocationUnavailable)
        assertEquals(Phase.LocationUnavailable(null), banner(navigator))
        assertNull((SimulatedLocationProvider() as NavigationLocationProvider).locationIssue)

        // Stopped: a stale error must not show on a screen being dismissed.
        navigator.stop()
        assertFalse(navigator.isLocationUnavailable)
        assertEquals(Phase.Empty, banner(navigator))
    }

    // --- Ending the trip ---

    @Test
    fun testEndAsksOnlyWhileTheTripIsUnderWay() {
        assertTrue(TripProgressBar.asksBeforeEnding(State.NAVIGATING, confirmsEnd = true))
        assertTrue(TripProgressBar.asksBeforeEnding(State.REROUTING, confirmsEnd = true))
        assertFalse("Done ends at once", TripProgressBar.asksBeforeEnding(State.ARRIVED, confirmsEnd = true))
        assertFalse(TripProgressBar.asksBeforeEnding(State.IDLE, confirmsEnd = true))
        assertFalse(TripProgressBar.asksBeforeEnding(State.NAVIGATING, confirmsEnd = false))
    }
}
