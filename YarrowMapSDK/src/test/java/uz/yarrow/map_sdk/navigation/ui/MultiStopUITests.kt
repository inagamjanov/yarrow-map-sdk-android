// What the drop-in UI and the map show on a multi-stop trip, from the iOS MultiStopTests: the
// banner (BannerContent) guiding to a stop by name and hinting at the U-turn a stop is followed
// by, and the stop markers' style. The engine assertions of those scenarios live in
// navigation/MultiStopTests.kt.
//
// Stretch responses are synthesized from each request (StretchStubServer), as there.

package uz.yarrow.map_sdk.navigation.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.map.RouteMarkerStyle
import uz.yarrow.map_sdk.map.annotations.AnnotationId
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.navigation.NavigationTestSupport
import uz.yarrow.map_sdk.navigation.RouteDriver
import uz.yarrow.map_sdk.navigation.RouteFixtures
import uz.yarrow.map_sdk.navigation.StretchStub
import uz.yarrow.map_sdk.navigation.StretchStubServer
import uz.yarrow.map_sdk.navigation.SyntheticRoute
import uz.yarrow.map_sdk.navigation.assertCoordinate
import uz.yarrow.map_sdk.navigation.runMain
import uz.yarrow.map_sdk.navigation.stride
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.Maneuver.Kind
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.service.RoutingManager

class MultiStopUITests {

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
        // Guliston, two stops and the destination to the north-east (as in MultiStopTests).
        private val origin = SyntheticRoute.origin
        private val stop1 = origin.destination(meters = 600.0, bearing = 0.0).destination(meters = 400.0, bearing = 90.0)
        private val stop2 = stop1.destination(meters = 500.0, bearing = 0.0).destination(meters = 300.0, bearing = 90.0)
        private val destination = stop2.destination(meters = 400.0, bearing = 0.0).destination(meters = 500.0, bearing = 90.0)
        private val trip = listOf(origin, stop1, stop2, destination)

        private fun merged(waypoints: List<Coordinate> = trip): Route {
            val stretches = waypoints.zipWithNext().map { (a, b) -> StretchStub.route(a, b) }
            return RoutingManager.merge(stretches, waypoints)
        }
    }

    private fun makeNavigator(): NavigationManager = NavigationManager(
        NavigationManager.Options(locationSource = LocationSource.Manual, voiceGuidanceEnabled = false, keepsScreenOn = false)
    ).also { navigators += it }

    /** On-route fixes from [from] up to (excluding) [to], [step] metres apart. */
    private fun drive(navigator: NavigationManager, driver: RouteDriver, from: Double, to: Double, step: Double = speed) {
        for (distance in stride(from, to, step)) navigator.update(driver.fix(at = distance, speed = step))
    }

    /**
     * A stop the route turns back at: the stop is followed by a U-turn at the same point, shown as
     * the banner's "then" before the stop.
     */
    @Test
    fun testAStopTheRouteTurnsBackAtGetsAUTurn() = runMain {
        val stop = origin.destination(meters = 500.0, bearing = 0.0)
        val end = stop.destination(meters = 200.0, bearing = 180.0).destination(meters = 300.0, bearing = 90.0)
        val route = NavigationRoute(
            RoutingManager.merge(listOf(StretchStub.route(origin, stop), StretchStub.route(stop, end)), listOf(origin, stop, end))
        )
        assertEquals(listOf(Kind.DEPART, Kind.WAYPOINT, Kind.UTURN, Kind.TURN, Kind.ARRIVE), route.maneuvers.map { it.kind })

        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.stopDistances[0] - 40)
        val banner = BannerContent(navigator)
        val upcoming = (banner.phase as? BannerContent.Phase.Maneuver)?.maneuver ?: run {
            fail("expected guidance, got ${banner.phase}")
            return@runMain
        }
        assertEquals(Kind.WAYPOINT, upcoming.kind)
        assertEquals(Kind.UTURN, banner.following?.kind)
    }

    /** Up to the first stop the banner guides to it by name. */
    @Test
    fun testDrivingPastStopsAnnouncesEachOnceAndArrivesOnlyAtTheDestination() = runMain {
        val route = NavigationRoute(merged())
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        drive(navigator, driver, from = speed, to = route.stopDistances[0] - 40)
        val upcoming = (BannerContent(navigator).phase as? BannerContent.Phase.Maneuver)?.maneuver ?: run {
            fail("expected guidance")
            return@runMain
        }
        assertEquals(Kind.WAYPOINT, upcoming.kind)
        assertEquals("Промежуточная точка 1", NavigationLocalizer(NavigationLocalizer.Language.RU).instruction(upcoming))
        // A stop is named, not a street: no secondary line.
        assertEquals(
            BannerContent.Lines("Промежуточная точка 1", null),
            BannerContent.lines(upcoming, destinationName = "Home", localizer = NavigationLocalizer(NavigationLocalizer.Language.RU)),
        )

        // Past both stops, to the destination: the banner shows the arrival, then "arrived".
        drive(navigator, driver, from = route.stopDistances[0] - 36, to = route.distance + 1, step = 6.0)
        assertEquals(NavigationManager.State.ARRIVED, navigator.state.value)
        assertEquals(BannerContent.Phase.Arrived, BannerContent(navigator).phase)
    }

    // --- Map markers ---

    /**
     * The stop markers: numbered, and where the route reaches the stops. (The marker images
     * themselves are Bitmaps, drawn only on a device.)
     */
    @Test
    fun testStopMarkersAreNumberedAndSitWhereTheRouteReachesTheStops() {
        assertTrue(RouteMarkerStyle().showsStops)
        assertEquals("yarrow-route-stop-2", AnnotationId.routeStopMarker(2))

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
