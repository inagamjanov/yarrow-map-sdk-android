// The rows of ManeuverList: a preview reads like an itinerary (distances from maneuver to
// maneuver, stops and the arrival as rows of their own); a live list follows the drive (the
// maneuvers behind are passed, the banner's maneuver is next with the banner's distance, the rest
// count down from the position) and ends with the arrival as next. Port of the iOS
// ManeuverListTests.swift.

package uz.yarrow.map_sdk.navigation.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.navigation.NavigationTestSupport
import uz.yarrow.map_sdk.navigation.RouteDriver
import uz.yarrow.map_sdk.navigation.RouteFixtures
import uz.yarrow.map_sdk.navigation.SyntheticRoute
import uz.yarrow.map_sdk.navigation.runMain
import uz.yarrow.map_sdk.navigation.strideThrough
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.ui.ManeuverListItem.Status

class ManeuverListTests {

    private val ru = NavigationLocalizer(NavigationLocalizer.Language.RU)
    private val navigators = mutableListOf<NavigationManager>()

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    @org.junit.After
    fun tearDown() {
        runMain { navigators.forEach { it.stop() } }
    }

    private fun makeNavigator(): NavigationManager = NavigationManager(
        NavigationManager.Options(
            locationSource = LocationSource.Manual, voiceGuidanceEnabled = false,
            rerouteEnabled = false, keepsScreenOn = false,
        )
    ).also { navigators += it }

    /** Guliston: 1 km north on Navoiy, then 1 km east on Mustaqillik, with a stop half way along each street. */
    private fun routeWithStops(): NavigationRoute {
        val origin = SyntheticRoute.origin
        val coordinates = SyntheticRoute.polyline(legs = listOf(0.0 to 1000.0, 90.0 to 1000.0))
        val steps = listOf(
            SyntheticRoute.step("straight", street = "Navoiy ko'chasi", distance = 1000.0, duration = 90.0),
            SyntheticRoute.step("right", street = "Mustaqillik ko'chasi", distance = 1000.0, duration = 90.0),
            SyntheticRoute.step("arrive", distance = 0.0, duration = 0.0),
        )
        val base = SyntheticRoute.route(coordinates, steps = steps, duration = 180.0)
        val stop1 = origin.destination(meters = 500.0, bearing = 0.0)
        val stop2 = coordinates[10].destination(meters = 500.0, bearing = 90.0)
        val route = Route(
            legs = base.legs, directions = base.directions,
            waypoints = listOf(origin, stop1, stop2, coordinates[coordinates.size - 1]),
        )
        return NavigationRoute(route)
    }

    // --- Preview ---

    @Test
    fun testPreviewRowsReadLikeAnItinerary() {
        val route = RouteFixtures.navigationRoute("route_gw")
        val items = ManeuverListModel.items(route, destinationName = "Chorsu", localizer = ru)

        assertEquals(route.maneuvers.map { it.index }, items.map { it.id })
        assertTrue(items.all { it.status == Status.AHEAD })
        // Each row: the stretch from the previous maneuver; together, the whole route.
        assertEquals(0.0, items[0].distance, 0.0)
        assertFalse("the departure is where the route starts", items[0].showsDistance)
        for (index in 1 until items.size) {
            assertEquals(
                route.maneuvers[index].distanceFromStart - route.maneuvers[index - 1].distanceFromStart,
                items[index].distance, 1e-9,
            )
            assertTrue(items[index].showsDistance)
        }
        assertEquals(route.distance, items.sumOf { it.distance }, 1e-6)

        // A turn: what to do on the first line, the street under it.
        val turn = items[1]
        assertEquals("Поверните налево", turn.title)
        assertEquals(route.maneuvers[1].street, turn.detail)
        val arrival = items.last()
        assertEquals("Прибытие в пункт назначения", arrival.title)
        assertEquals("Chorsu", arrival.detail)
    }

    @Test
    fun testStopsAreRowsOfTheirOwn() {
        val route = routeWithStops()
        val items = ManeuverListModel.items(route, destinationName = null, localizer = ru)
        assertEquals(
            listOf(Maneuver.Kind.DEPART, Maneuver.Kind.WAYPOINT, Maneuver.Kind.TURN, Maneuver.Kind.WAYPOINT, Maneuver.Kind.ARRIVE),
            items.map { it.maneuver.kind },
        )
        assertEquals(
            listOf(
                "Начните движение по маршруту", "Промежуточная точка 1", "Поверните направо",
                "Промежуточная точка 2", "Прибытие в пункт назначения",
            ),
            items.map { it.title },
        )
        assertEquals(listOf("Navoiy ko'chasi", null, "Mustaqillik ko'chasi", null, null), items.map { it.detail })
        assertEquals(500.0, items[1].distance, 1.0)
        assertEquals(500.0, items[2].distance, 1.0)
        assertEquals(500.0, items[3].distance, 1.0)
        assertEquals(500.0, items[4].distance, 1.0)
    }

    @Test
    fun testPublicHelpersMatchTheList() {
        val response = RouteFixtures.route("route_gw")
        val prepared = NavigationRoute(response)
        val items = prepared.maneuverListItems(destinationName = "Home", language = "en")
        assertEquals(
            ManeuverListModel.items(prepared, destinationName = "Home", localizer = NavigationLocalizer(NavigationLocalizer.Language.EN)),
            items,
        )
        assertEquals("Turn left", items[1].title)
        assertEquals("Home", items.last().detail)
        assertEquals(items, response.maneuverListItems(destinationName = "Home", language = "en"))

        val degenerate = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = listOf(SyntheticRoute.origin), distance = 0.0, duration = 0.0, summary = null)),
            directions = emptyList(),
        )
        assertEquals(emptyList<ManeuverListItem>(), degenerate.maneuverListItems())
    }

    // --- Live ---

    @Test
    fun testLiveRowsFollowTheDrive() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        // Half way between the second and the third maneuver.
        val target = (route.maneuvers[2].distanceFromStart + route.maneuvers[3].distanceFromStart) / 2
        for (distance in strideThrough(12.0, target, 12.0)) navigator.update(driver.fix(at = distance, speed = 12.0))
        val progress = navigator.progress.value!!
        val next = progress.upcomingManeuver!!
        assertEquals(3, next.index)

        val items = ManeuverListModel.items(route, progress, arrived = false, destinationName = null, localizer = ru)
        assertEquals(
            listOf(Status.PASSED, Status.PASSED, Status.PASSED, Status.NEXT, Status.AHEAD, Status.AHEAD, Status.AHEAD, Status.AHEAD),
            items.map { it.status },
        )
        assertEquals("the banner's own figure", progress.distanceToUpcomingManeuver, items[3].distance, 0.0)
        for (item in items.drop(4)) {
            assertEquals(item.maneuver.distanceFromStart - progress.distanceTraveled, item.distance, 1e-9)
        }
        assertTrue(items.take(3).all { !it.showsDistance })
        assertTrue(items.drop(3).all { it.showsDistance })
    }

    @Test
    fun testBeforeTheFirstFixEveryRowIsAheadFromTheStart() {
        val route = RouteFixtures.navigationRoute("route_gw")
        val items = ManeuverListModel.items(route, progress = null, arrived = false, destinationName = null, localizer = ru)
        assertTrue(items.all { it.status == Status.AHEAD })
        assertEquals(route.maneuvers.map { it.distanceFromStart }, items.map { it.distance })
    }

    @Test
    fun testArrivalIsNextOnceArrived() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator()
        navigator.start(route)
        val driver = RouteDriver(route)
        for (distance in strideThrough(12.0, route.distance, 12.0)) navigator.update(driver.fix(at = distance, speed = 12.0))
        navigator.update(driver.fix(at = route.distance, speed = 0.0))
        assertEquals(NavigationManager.State.ARRIVED, navigator.state.value)

        val items = ManeuverListModel.items(route, navigator.progress.value, arrived = true, destinationName = "Chorsu", localizer = ru)
        assertEquals(Status.NEXT, items.last().status)
        assertEquals(0.0, items.last().distance, 0.0)
        assertEquals("Chorsu", items.last().detail)
        assertTrue(items.dropLast(1).all { it.status == Status.PASSED })
    }

    // --- Strings ---

    @Test
    fun testListStringsInEveryLanguage() {
        assertEquals("Маршрут по шагам", NavigationLocalizer(NavigationLocalizer.Language.RU).string(NavigationLocalizer.Key.MANEUVER_LIST))
        assertEquals("Qadamma-qadam marshrut", NavigationLocalizer(NavigationLocalizer.Language.UZ).string(NavigationLocalizer.Key.MANEUVER_LIST))
        assertEquals("Directions", NavigationLocalizer(NavigationLocalizer.Language.EN).string(NavigationLocalizer.Key.MANEUVER_LIST))
        for (language in NavigationLocalizer.Language.entries) {
            val localizer = NavigationLocalizer(language)
            val keys = listOf(
                NavigationLocalizer.Key.MANEUVER_LIST, NavigationLocalizer.Key.CLOSE, NavigationLocalizer.Key.SHOW_MANEUVER_LIST,
                NavigationLocalizer.Key.NEXT_MANEUVER, NavigationLocalizer.Key.PASSED_MANEUVER,
            )
            assertEquals("$language: distinct strings", keys.size, keys.map { localizer.string(it) }.toSet().size)
        }
    }

    // --- Android-only ---

    /** Swift's `.whitespaces`: a name of spaces (or tabs) is no name; one with a newline is kept as given. */
    @Test
    fun testArrivalDetailDropsANameOfSpacesOnly() {
        val route = RouteFixtures.navigationRoute("route_gw")
        assertEquals(null, ManeuverListModel.items(route, destinationName = " \t ", localizer = ru).last().detail)
        assertEquals(null, ManeuverListModel.items(route, destinationName = "", localizer = ru).last().detail)
        assertEquals(" Chorsu ", ManeuverListModel.items(route, destinationName = " Chorsu ", localizer = ru).last().detail)
    }
}
