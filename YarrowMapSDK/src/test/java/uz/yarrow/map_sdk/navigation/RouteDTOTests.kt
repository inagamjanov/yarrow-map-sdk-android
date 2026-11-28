// Decoding of real routing responses: the gateway shape (`directions: {"routes": [...]}`,
// `{lat,lng}` geometry) and the legacy GIS shape (`directions: [...]`, `[lng,lat]` arrays,
// localized modifiers) must map to the same public Route, with leg durations in seconds.

package uz.yarrow.map_sdk.navigation

import com.google.gson.Gson
import com.google.gson.JsonParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.dto.RouteResponseDTO
import uz.yarrow.map_sdk.model.dto.StepDTO
import uz.yarrow.map_sdk.model.dto.WireCoordinate
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.testing.Fixtures

class RouteDTOTests {

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    // --- Gateway ---

    @Test
    fun testGatewayDecodesWrappedDirections() {
        val route = RouteFixtures.route("route_gw")

        assertEquals(1, route.legs.size)
        assertEquals(1, route.directions.size)
        val direction = route.directions.first()
        assertEquals("Route 1", direction.identifier)
        assertEquals(8, direction.steps.size)

        val leg = route.primary!!
        assertEquals(1, leg.id)
        assertEquals("Route 1", leg.summary)
        assertEquals(2577.5, leg.distance, 0.01)
        assertEquals(70, leg.coordinates.size)
        assertEquals(40.500097, leg.coordinates.first().latitude, 1e-9)
        assertEquals(68.781319, leg.coordinates.first().longitude, 1e-9)
        assertEquals(40.489131, leg.coordinates.last().latitude, 1e-9)
        assertEquals(68.770269, leg.coordinates.last().longitude, 1e-9)

        // Steps: modifier_key / to_street / distances survive; missing fields default.
        val steps = direction.steps
        assertEquals(listOf("straight", "left", "left", "left", "left", "right", "left", "right"), steps.map { it.modifierKey })
        assertEquals("", steps[0].toStreet)
        assertEquals("Sayxun shoh ko‘cha", steps[3].toStreet)
        assertEquals(588.3, steps[3].distance, 0.001)
        assertEquals(58.6, steps[3].duration, 0.001)
        // The arrival step carries no distance / duration at all.
        assertEquals(0.0, steps[7].distance, 0.0)
        assertEquals(0.0, steps[7].duration, 0.0)
        assertEquals(2577.4, steps.sumOf { it.distance }, 0.01)
    }

    @Test
    fun testGatewayLegDurationIsInSeconds() {
        val leg = RouteFixtures.route("route_gw").primary!!
        // The backend reports 3.868 (minutes); the steps add up to 232.1 s.
        assertEquals(232.1, leg.duration, 0.5)
        assertTrue("leg duration must not be the raw minute value", leg.duration > 60)
    }

    @Test
    fun testFootRouteDecodesMissingModifierKeyAndDuration() {
        val route = RouteFixtures.route("route_foot_uz")
        val steps = route.directions.first().steps
        assertEquals(16, steps.size)
        // Step 0 has only `modifier: "move"`: no modifier_key, no to_street.
        assertEquals("", steps[0].modifierKey)
        assertEquals("move", steps[0].modifier)
        assertEquals("Alisher Navoiy ko‘cha", steps[6].toStreet)
        // Leg duration 25.12 min == the 1507.2 s the steps add up to.
        assertEquals(1507.2, route.primary!!.duration, 1.0)
    }

    // --- Legacy GIS ---

    @Test
    fun testGISDecodesArrayDirectionsAndLngLatGeometry() {
        val gis = RouteFixtures.route("route_gis")
        val gateway = RouteFixtures.route("route_gw")

        assertEquals(1, gis.directions.size)
        val steps = gis.directions.first().steps
        assertEquals(8, steps.size)
        assertEquals("налево", steps[1].modifier)
        assertEquals("left", steps[1].modifierKey)
        assertEquals("", steps[0].toStreet)

        // `[lng, lat]` arrays must decode to exactly the gateway's `{lat, lng}` points.
        val gisCoordinates = gis.primary!!.coordinates
        val gatewayCoordinates = gateway.primary!!.coordinates
        assertEquals(gatewayCoordinates.size, gisCoordinates.size)
        for ((a, b) in gisCoordinates.zip(gatewayCoordinates)) {
            assertEquals(b.latitude, a.latitude, 1e-9)
            assertEquals(b.longitude, a.longitude, 1e-9)
        }
        // Guliston is at ~40.5 N / 68.8 E; a lat/lng swap would put it in the Arctic.
        assertEquals(40.500097, gisCoordinates[0].latitude, 1e-9)

        assertEquals(232.1, gis.primary!!.duration, 0.5)
    }

    // --- Degenerate / error responses ---

    @Test
    fun testDegenerateTwoPointRouteDecodes() {
        val route = RouteFixtures.route("route_tash")
        val leg = route.primary!!
        assertEquals(2, leg.coordinates.size)
        assertEquals(10.4, leg.distance, 0.01)
        assertEquals(1.5, leg.duration, 0.01) // 0.025 min == the 1.5 s step
        assertEquals(2, route.directions.first().steps.size)

        val navigation = NavigationRoute(route)
        assertEquals(listOf(Maneuver.Kind.DEPART, Maneuver.Kind.ARRIVE), navigation.maneuvers.map { it.kind })
        assertEquals(10.38, navigation.distance, 0.1)
        assertEquals(1.5, navigation.expectedTravelTime, 0.01)
    }

    /**
     * Outside its coverage routing snaps the request to a covered road tens of kilometres away
     * instead of failing: `RoutingManager` measures the returned ends against the request.
     */
    @Test
    fun testRouteEndsFarFromTheRequestAreOutsideCoverage() {
        val guliston = RouteFixtures.route("route_gw").primary!!
        val start = guliston.coordinates.first()
        val end = guliston.coordinates.last()
        // Requested a few metres off the road: snapped, not out of coverage.
        val near = start.destination(meters = 150.0, bearing = 90.0)
        val gap = RoutingManager.endpointGap(guliston, near, end)!!
        assertTrue(gap < RoutingManager.DEFAULT_MAX_ENDPOINT_GAP)

        // A Tashkent request answered with the stub near Guliston (`route_tash`).
        val stub = RouteFixtures.route("route_tash").primary!!
        val tashkent = Coordinate(latitude = 41.311, longitude = 69.279)
        val far = RoutingManager.endpointGap(stub, tashkent, tashkent)!!
        assertTrue(far > 40_000)

        // Starting 50 km away (the device in Tashkent, a route snapped to Syrdarya) is caught too.
        val away = start.destination(meters = 50_000.0, bearing = 20.0)
        val startGap = RoutingManager.endpointGap(guliston, away, end)!!
        assertTrue(startGap > RoutingManager.DEFAULT_MAX_ENDPOINT_GAP)

        val empty = Route.Leg(id = 1, coordinates = emptyList(), distance = 0.0, duration = 0.0, summary = null)
        assertNull(RoutingManager.endpointGap(empty, tashkent, tashkent))
    }

    @Test
    fun testErrorBodyIsNotARoute() {
        // `{"detail": "Routing service unavailable"}`: what the gateway returns when the router is
        // down. It must fail to decode rather than produce an empty route.
        val data = Fixtures.text("route_multi_en")
        try {
            Gson().fromJson(data, RouteResponseDTO::class.java)
            fail("an error body must not decode as a route")
        } catch (_: JsonParseException) {
        }
    }

    @Test
    fun testUnknownDirectionsShapeDegradesToNoSteps() {
        val json = """
            {"path": {"features": [{"geometry": {"coordinates": [[68.78, 40.50], [68.79, 40.51]]},
                                    "properties": {"id": 1, "description": "Route 1",
                                                   "distance": 1400, "duration": 2}}]},
             "directions": "unavailable"}
        """.trimIndent()
        val dto = Gson().fromJson(json, RouteResponseDTO::class.java)
        val route = dto.mapped()
        assertTrue(route.directions.isEmpty())
        assertEquals(1, route.legs.size)
        assertEquals(40.50, route.primary!!.coordinates.first().latitude, 1e-9)
        // No steps: 2 minutes -> 120 s.
        assertEquals(120.0, route.primary!!.duration, 0.001)
    }

    // --- Units ---

    @Test
    fun testLegDurationNormalization() {
        val step = StepDTO(toStreet = null, instruction = null, modifier = null, modifierKey = null, distance = 100.0, duration = 12.0)
        // Steps win when they carry durations.
        assertEquals(24.0, RouteResponseDTO.legDurationSeconds(reported = 3.87, distance = 2577.0, steps = listOf(step, step)), 0.0)
        // Otherwise minutes are converted...
        assertEquals(232.2, RouteResponseDTO.legDurationSeconds(reported = 3.87, distance = 2577.0, steps = emptyList()), 0.001)
        // ...unless that would mean crawling under 1 km/h, i.e. the value already is seconds.
        assertEquals(232.0, RouteResponseDTO.legDurationSeconds(reported = 232.0, distance = 2577.0, steps = emptyList()), 0.0)
        assertEquals(0.0, RouteResponseDTO.legDurationSeconds(reported = null, distance = 2577.0, steps = emptyList()), 0.0)
        assertEquals(0.0, RouteResponseDTO.legDurationSeconds(reported = 0.0, distance = 2577.0, steps = emptyList()), 0.0)
    }

    @Test
    fun testWireCoordinateDecodesBothShapes() {
        val gson = Gson()
        val obj = gson.fromJson("""{"lat": 40.5, "lng": 68.7}""", WireCoordinate::class.java)
        val array = gson.fromJson("[68.7, 40.5]", WireCoordinate::class.java)
        assertEquals(Coordinate(latitude = 40.5, longitude = 68.7), obj.coordinate)
        assertEquals(Coordinate(latitude = 40.5, longitude = 68.7), array.coordinate)
        try {
            gson.fromJson("[68.7]", WireCoordinate::class.java)
            fail("a one-element array is no coordinate")
        } catch (_: JsonParseException) {
        }
    }
}
