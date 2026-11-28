// The routing cases of the iOS CoreAPIAlignmentTests: the routing surface pinned to the gateway's
// OpenAPI spec. Requests run through the real Transport against a stub host, so each test checks
// both halves of the contract: what the SDK sends (path, query, headers, JSON body) and how it
// decodes what the backend returns.

package uz.yarrow.map_sdk.navigation

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.service.RoutingManager
import uz.yarrow.map_sdk.testing.StubServer

class RoutingAlignmentTests {

    private val guliston = Coordinate(latitude = 40.4995, longitude = 68.7813)

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    @After
    fun tearDown() {
        NavigationTestSupport.configureUnreachableHosts()
    }

    private fun stub() = StubServer(accessToken = "test-key", language = "ru", fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY)

    private fun RecordedRequest.coordinates(): List<Pair<Double, Double>> {
        val body = JsonParser.parseString(body.readUtf8()).asJsonObject
        assertEquals("FOOT", body["profile"].asString)
        return body["coordinates"].asJsonArray.map { it.asJsonObject["lat"].asDouble to it.asJsonObject["lng"].asDouble }
    }

    @Test
    fun testRouteRequestIsExactlyTheSpecRoutingRequest() = runBlocking {
        stub().use { stub ->
            stub.enqueueFixture("route_gw")
            val end = Coordinate(latitude = 40.489131, longitude = 68.770269)

            val route = RoutingManager().route(listOf(guliston, end), RouteProfile.FOOT)

            assertEquals(1, stub.requestCount)
            val request = stub.takeRequest()
            assertEquals("POST", request.method)
            val url = request.requestUrl!!
            assertEquals("/api/routing/route", url.encodedPath)
            assertEquals(setOf("api_key"), url.queryParameterNames)
            assertEquals("test-key", url.queryParameter("api_key"))
            assertEquals("the route language rides the header", "ru", request.getHeader("Accept-Language"))
            assertEquals("application/json", request.getHeader("Content-Type"))

            val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
            assertEquals("RoutingRequest has no other fields", setOf("profile", "coordinates"), body.keySet())
            assertEquals("FOOT", body["profile"].asString)
            val coordinates = body["coordinates"].asJsonArray
            assertEquals(2, coordinates.size())
            assertEquals(List(2) { setOf("lat", "lng") }, coordinates.map { it.asJsonObject.keySet() })
            assertEquals(40.4995, coordinates[0].asJsonObject["lat"].asDouble, 0.0)
            assertEquals(68.7813, coordinates[0].asJsonObject["lng"].asDouble, 0.0)
            assertEquals(40.489131, coordinates[1].asJsonObject["lat"].asDouble, 0.0)

            assertEquals(1, route.legs.size)
            assertEquals(2577.5, route.primary!!.distance, 0.01)
            assertEquals(listOf(guliston, end), route.waypoints)
            assertEquals(emptyList<Coordinate>(), route.stops)
        }
    }

    /**
     * Routing answers 502 to more than two coordinates: a route through a stop is one spec request
     * per stretch, each with exactly two coordinates.
     */
    @Test
    fun testStopsAreRequestedAsTwoPointStretches() = runBlocking {
        stub().use { stub ->
            stub.enqueueFixture("route_gw").enqueueFixture("route_gw")
            val via = Coordinate(latitude = 40.495, longitude = 68.776)
            val end = Coordinate(latitude = 40.489131, longitude = 68.770269)

            val route = RoutingManager().route(listOf(guliston, via, end), RouteProfile.FOOT)

            assertEquals(2, stub.requestCount)
            val requests = List(2) { stub.takeRequest() }
            for (request in requests) assertEquals("/api/routing/route", request.requestUrl!!.encodedPath)
            val pairs = requests.map { request ->
                request.coordinates().joinToString(" → ") { (lat, lng) -> "$lat,$lng" }
            }.toSet()
            assertEquals(setOf("40.4995,68.7813 → 40.495,68.776", "40.495,68.776 → 40.489131,68.770269"), pairs)
            assertEquals(1, route.legs.size)
            assertEquals(listOf(guliston, via, end), route.waypoints)
            assertEquals(listOf(via), route.stops)
        }
    }

    @Test
    fun testProfilesAreTheSpecEnum() {
        assertEquals(listOf("CAR", "FOOT", "BICYCLE"), RouteProfile.entries.map { it.wireValue })
    }

    @Test
    fun testInvalidWaypointsThrowInsteadOfCrashingOrSending() = runBlocking {
        stub().use { stub ->
            val invalid = listOf(
                Coordinate(latitude = Double.NaN, longitude = 68.78),
                Coordinate(latitude = 40.5, longitude = Double.POSITIVE_INFINITY),
                Coordinate(latitude = 91.0, longitude = 68.78),
                Coordinate(latitude = 40.5, longitude = -180.5),
            )
            for (bad in invalid) {
                try {
                    RoutingManager().route(listOf(guliston, bad), RouteProfile.CAR)
                    fail("$bad must be rejected")
                } catch (error: YarrowError.Unsupported) {
                    assertTrue(error.detail, error.detail.contains("Waypoint 1"))
                }
            }
            assertEquals(0, stub.requestCount)
            assertTrue(RoutingManager.isRoutable(Coordinate(latitude = -90.0, longitude = 180.0)))
        }
    }

    /**
     * Android addition, from the iOS README ("Coverage"): outside its coverage routing snaps the
     * request to a covered road far away; the default check rejects it, `maxEndpointGap = null`
     * returns the raw answer.
     */
    @Test
    fun testOutsideCoverageIsDetectedUnlessDisabled() = runBlocking {
        stub().use { stub ->
            val tashkent = Coordinate(latitude = 41.311, longitude = 69.279)
            val chorsu = Coordinate(latitude = 41.326, longitude = 69.228)
            stub.enqueueFixture("route_tash")
            try {
                RoutingManager().route(tashkent, chorsu)
                fail("a stub 44 km away is no route")
            } catch (error: YarrowError.OutsideCoverage) {
                assertTrue(error.detail, error.detail.matches(Regex("The route ends \\d+\\.\\d km from a requested point: .*")))
            }
            stub.enqueueFixture("route_tash")
            val raw = RoutingManager(maxEndpointGap = null).route(tashkent, chorsu)
            assertEquals(2, raw.primary!!.coordinates.size)
            assertEquals(listOf(tashkent, chorsu), raw.waypoints)
        }
    }
}
