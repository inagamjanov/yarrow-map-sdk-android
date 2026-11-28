// Maneuver building: the backend's steps carry distances but no coordinates, so every maneuver
// is placed on the polyline by accumulating step distances. These tests pin the ordering,
// placement, parsing (gateway `modifier_key` and localized GIS `modifier`) and street cleaning.

package uz.yarrow.map_sdk.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.RouteStep
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.Maneuver.Direction
import uz.yarrow.map_sdk.navigation.models.Maneuver.Kind
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import kotlin.math.min

class NavigationRouteTests {

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    // --- Structure ---

    @Test
    fun testGatewayManeuvers() {
        val route = RouteFixtures.navigationRoute("route_gw")
        val maneuvers = route.maneuvers

        assertEquals(8, maneuvers.size)
        assertEquals((0 until 8).toList(), maneuvers.map { it.index })
        assertEquals(
            listOf(Kind.DEPART, Kind.TURN, Kind.TURN, Kind.TURN, Kind.TURN, Kind.TURN, Kind.TURN, Kind.ARRIVE),
            maneuvers.map { it.kind },
        )
        assertEquals(
            listOf(
                Direction.STRAIGHT, Direction.LEFT, Direction.LEFT, Direction.LEFT, Direction.LEFT,
                Direction.RIGHT, Direction.LEFT, Direction.STRAIGHT,
            ),
            maneuvers.map { it.direction },
        )

        val first = maneuvers.first()
        val last = maneuvers.last()
        assertEquals(0.0, first.distanceFromStart, 0.0)
        assertEquals(route.origin, first.coordinate)
        assertEquals(route.distance, last.distanceFromStart, 1e-6)
        assertEquals(route.destination, last.coordinate)
        assertEquals(0.0, last.distance, 0.0)
        assertEquals(0.0, last.expectedTravelTime, 0.0)

        // Geometry length (2576.8 m) rather than the rounded feature distance (2577.5 m).
        assertEquals(2576.8, route.distance, 0.5)
        assertEquals(232.1, route.expectedTravelTime, 0.5)
        assertEquals(232.1, maneuvers.sumOf { it.expectedTravelTime }, 0.5)
        assertEquals(RouteProfile.CAR, route.profile)
    }

    @Test
    fun testManeuversAreOrderedAndTileTheRoute() {
        for (name in listOf("route_gw", "route_gis", "route_foot_uz", "route_tash")) {
            val route = RouteFixtures.navigationRoute(name)
            val maneuvers = route.maneuvers
            assertEquals(name, Kind.DEPART, maneuvers.first().kind)
            assertEquals(name, Kind.ARRIVE, maneuvers.last().kind)
            for ((a, b) in maneuvers.zipWithNext()) {
                assertTrue("$name #${b.index}", a.distanceFromStart <= b.distanceFromStart)
                // Each stretch runs exactly to the next maneuver point.
                assertEquals("$name #${a.index}", b.distanceFromStart, a.distanceFromStart + a.distance, 1e-6)
            }
            assertEquals(name, route.distance, maneuvers.sumOf { it.distance }, 0.01)
        }
    }

    @Test
    fun testManeuverPointsLieOnThePolylineAtTheirDistance() {
        for (name in listOf("route_gw", "route_foot_uz")) {
            val route = RouteFixtures.navigationRoute(name)
            val steps = route.route.directions.first().steps
            var cumulative = 0.0
            for ((maneuver, step) in route.maneuvers.zip(steps)) {
                val projection = route.geometry.project(maneuver.coordinate)!!
                assertTrue("$name #${maneuver.index}", projection.distanceFromRoute < 0.5)
                assertCoordinate(
                    route.geometry.coordinate(maneuver.distanceFromStart), maneuver.coordinate,
                    within = 0.5, message = "$name #${maneuver.index}",
                )
                // Placed where the preceding step distances add up to (vertex snapping moves a
                // maneuver by at most the 12 m tolerance).
                assertEquals("$name #${maneuver.index}", min(cumulative, route.distance), maneuver.distanceFromStart, 12.5)
                cumulative += step.distance
            }
        }
    }

    @Test
    fun testTurnsSnapToIntersectionVertices() {
        val route = RouteFixtures.navigationRoute("route_gw")
        for (maneuver in route.maneuvers.filter { it.kind == Kind.TURN }) {
            assertTrue("turn #${maneuver.index} is not on a polyline vertex", route.coordinates.contains(maneuver.coordinate))
        }
    }

    @Test
    fun testCloselySpacedFootManeuversKeepTheirOrder() {
        val route = RouteFixtures.navigationRoute("route_foot_uz", profile = RouteProfile.FOOT)
        assertEquals(16, route.maneuvers.size)
        assertEquals(RouteProfile.FOOT, route.profile)
        // Steps 4 and 5 are only 4.5 m apart.
        val m4 = route.maneuvers[4]
        val m5 = route.maneuvers[5]
        assertEquals(Direction.LEFT, m4.direction)
        assertEquals(Direction.RIGHT, m5.direction)
        assertEquals(4.5, m5.distanceFromStart - m4.distanceFromStart, 1.0)
        assertEquals(Direction.SLIGHT_LEFT, route.maneuvers[2].direction)
        // The first step's modifier is "move" with no key: still the departure.
        assertEquals(Kind.DEPART, route.maneuvers[0].kind)
        assertEquals(1507.2, route.expectedTravelTime, 1.0)
    }

    // --- Parsing ---

    @Test
    fun testDirectionsFromLocalizedGISModifiers() {
        val gateway = RouteFixtures.navigationRoute("route_gw")
        val gis = RouteFixtures.route("route_gis")
        // Drop modifier_key so only the Russian `modifier` ("налево", "прямо") is left to parse.
        val localizedOnly = gis.directions.map { direction ->
            RouteDirection(
                identifier = direction.identifier,
                steps = direction.steps.map {
                    RouteStep(
                        instruction = it.instruction, toStreet = it.toStreet, modifier = it.modifier,
                        modifierKey = "", distance = it.distance, duration = it.duration,
                    )
                },
            )
        }
        val route = NavigationRoute(Route(legs = gis.legs, directions = localizedOnly))
        assertEquals(gateway.maneuvers.map { it.kind }, route.maneuvers.map { it.kind })
        assertEquals(gateway.maneuvers.map { it.direction }, route.maneuvers.map { it.direction })
        assertEquals(gateway.maneuvers.map { it.street }, route.maneuvers.map { it.street })
        for ((a, b) in route.maneuvers.zip(gateway.maneuvers)) {
            assertEquals(b.distanceFromStart, a.distanceFromStart, 1e-6)
        }
    }

    @Test
    fun testModifierParsing() {
        data class Case(val key: String, val modifier: String, val kind: Kind, val direction: Direction)
        val cases = listOf(
            Case("straight", "straight", Kind.CONTINUE, Direction.STRAIGHT),
            Case("", "move", Kind.CONTINUE, Direction.STRAIGHT),
            Case("", "", Kind.CONTINUE, Direction.STRAIGHT),
            Case("left", "left", Kind.TURN, Direction.LEFT),
            Case("right", "right", Kind.TURN, Direction.RIGHT),
            Case("slight left", "slight left", Kind.TURN, Direction.SLIGHT_LEFT),
            Case("slight_right", "", Kind.TURN, Direction.SLIGHT_RIGHT),
            Case("sharp left", "", Kind.TURN, Direction.SHARP_LEFT),
            Case("sharp-right", "", Kind.TURN, Direction.SHARP_RIGHT),
            Case("uturn", "", Kind.UTURN, Direction.UTURN),
            Case("u-turn", "", Kind.UTURN, Direction.UTURN),
            Case("roundabout", "", Kind.ROUNDABOUT, Direction.STRAIGHT),
            Case("roundabout right", "", Kind.ROUNDABOUT, Direction.RIGHT),
            // modifier_key wins over the localized modifier.
            Case("left", "направо", Kind.TURN, Direction.LEFT),
            // Localized fallbacks (legacy GIS host).
            Case("", "прямо", Kind.CONTINUE, Direction.STRAIGHT),
            Case("", "налево", Kind.TURN, Direction.LEFT),
            Case("", "направо", Kind.TURN, Direction.RIGHT),
            Case("", "плавно налево", Kind.TURN, Direction.SLIGHT_LEFT),
            Case("", "правее", Kind.TURN, Direction.SLIGHT_RIGHT),
            Case("", "резко направо", Kind.TURN, Direction.SHARP_RIGHT),
            Case("", "разворот", Kind.UTURN, Direction.UTURN),
            Case("", "Chapga", Kind.TURN, Direction.LEFT),
            Case("", "O‘ngga", Kind.TURN, Direction.RIGHT),
            Case("", "yengil chapga", Kind.TURN, Direction.SLIGHT_LEFT),
            Case("", "keskin o'ngga", Kind.TURN, Direction.SHARP_RIGHT),
        )
        for (c in cases) {
            val (kind, direction) = Maneuver.parse(modifierKey = c.key, modifier = c.modifier)
            assertEquals("key '${c.key}' modifier '${c.modifier}'", c.kind, kind)
            assertEquals("key '${c.key}' modifier '${c.modifier}'", c.direction, direction)
        }
    }

    @Test
    fun testStreetCleaning() {
        assertNull(Maneuver.cleanStreet(""))
        assertNull(Maneuver.cleanStreet("   "))
        assertNull(Maneuver.cleanStreet("the road"))
        assertNull(Maneuver.cleanStreet("The Road"))
        assertNull(Maneuver.cleanStreet("улице"))
        assertEquals("Sayxun shoh ko‘cha", Maneuver.cleanStreet(" Sayxun shoh ko‘cha "))

        val route = RouteFixtures.navigationRoute("route_gw")
        assertEquals(
            listOf(
                null, null, null, "Sayxun shoh ko‘cha", "Islom Karimov shoh ko‘cha",
                "Xondamir shoh ko‘cha", "Xondamir berk ko‘cha", "Xondamir berk ko‘cha",
            ),
            route.maneuvers.map { it.street },
        )
        // The raw server text is kept, placeholders and all.
        assertEquals("Поверните налево на the road", route.maneuvers[1].serverInstruction)
        assertEquals("Поверните налево", route.maneuvers[1].instruction(language = "ru"))
    }

    // --- Missing / partial directions ---

    @Test
    fun testRouteWithoutDirectionsYieldsDepartAndArrive() {
        val gateway = RouteFixtures.route("route_gw")
        val route = NavigationRoute(Route(legs = gateway.legs, directions = emptyList()))
        assertEquals(listOf(Kind.DEPART, Kind.ARRIVE), route.maneuvers.map { it.kind })
        assertEquals(route.distance, route.maneuvers[0].distance, 1e-6)
        assertEquals(gateway.legs[0].duration, route.maneuvers[0].expectedTravelTime, 0.0)
        assertEquals(route.distance, route.maneuvers[1].distanceFromStart, 1e-6)
        assertEquals(route.destination, route.maneuvers[1].coordinate)
        assertEquals(gateway.legs[0].duration, route.expectedTravelTime, 0.0)
    }

    @Test
    fun testRouteWithoutAnyDurationUsesProfileSpeed() {
        val coordinates = SyntheticRoute.polyline(legs = listOf(0.0 to 1400.0))
        val route = NavigationRoute(SyntheticRoute.route(coordinates), profile = RouteProfile.FOOT)
        assertEquals(listOf(Kind.DEPART, Kind.ARRIVE), route.maneuvers.map { it.kind })
        assertEquals(route.distance / 1.4, route.expectedTravelTime, 1.0)
    }

    @Test
    fun testStepListWithoutArrivalGetsSyntheticArrival() {
        // North 500 m, then east 500 m, and no zero-length closing step.
        val coordinates = SyntheticRoute.polyline(legs = listOf(0.0 to 500.0, 90.0 to 500.0))
        val steps = listOf(
            SyntheticRoute.step("straight", distance = 500.0, duration = 50.0),
            SyntheticRoute.step("right", street = "Test ko‘cha", distance = 500.0, duration = 40.0),
        )
        val route = NavigationRoute(SyntheticRoute.route(coordinates, steps = steps))
        assertEquals(listOf(Kind.DEPART, Kind.TURN, Kind.ARRIVE), route.maneuvers.map { it.kind })
        assertEquals(Direction.RIGHT, route.maneuvers[1].direction)
        assertEquals("Test ko‘cha", route.maneuvers[1].street)
        assertEquals(500.0, route.maneuvers[1].distanceFromStart, 1.0)
        assertEquals(route.distance, route.maneuvers[2].distanceFromStart, 1e-6)
        // No leg duration: the step durations are the estimate.
        assertEquals(90.0, route.expectedTravelTime, 1e-6)
    }

    @Test
    fun testDegenerateLegThrows() {
        val point = SyntheticRoute.origin
        val single = Route(
            legs = listOf(Route.Leg(id = 1, coordinates = listOf(point, point), distance = 0.0, duration = 0.0, summary = null)),
            directions = emptyList(),
        )
        assertThrowsNoResults { NavigationRoute(single) }
        assertThrowsNoResults { NavigationRoute(Route(legs = emptyList(), directions = emptyList())) }
    }

    private fun assertThrowsNoResults(block: () -> Unit) {
        try {
            block()
            fail("expected YarrowError.NoResults")
        } catch (e: YarrowError) {
            assertEquals(YarrowError.NoResults, e)
        }
    }

    @Test
    fun testIdentityAndSlices() {
        val a = RouteFixtures.navigationRoute("route_gw")
        val b = RouteFixtures.navigationRoute("route_gw")
        assertNotEquals("every prepared route gets its own id", a, b)
        assertEquals(a, a)
        assertNull(a.maneuver(at = 99))
        assertEquals("Sayxun shoh ko‘cha", a.maneuver(at = 3)?.street)

        val slice = a.coordinates(from = 100.0, to = 300.0)
        assertTrue(slice.size > 2)
        assertCoordinate(slice[0], a.geometry.coordinate(100.0), within = 0.01)
        assertCoordinate(slice[slice.size - 1], a.geometry.coordinate(300.0), within = 0.01)
    }
}
