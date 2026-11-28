// Linear referencing: point / bearing at a distance, projection of a fix onto the line (with the
// search window and the direction-of-travel penalty the engine relies on to pick the right pass
// of a road driven twice), MapLibre line-progress fractions and vertex lookup.

package uz.yarrow.map_sdk.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.navigation.models.RouteGeometry

class RouteGeometryTests {

    /** North 1000 m, then east 1000 m, with a vertex every 100 m. */
    private val lShape = RouteGeometry(SyntheticRoute.polyline(legs = listOf(0.0 to 1000.0, 90.0 to 1000.0)))

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    // --- Construction ---

    @Test
    fun testLengthAndCleaning() {
        assertEquals(21, lShape.coordinates.size)
        assertEquals(21, lShape.cumulative.size)
        assertEquals(2000.0, lShape.length, 0.5)
        assertEquals(1000.0, lShape.cumulative[10], 0.5)

        // Invalid points and consecutive duplicates are dropped (zero-length segments have no bearing).
        val a = SyntheticRoute.origin
        val b = a.destination(meters = 100.0, bearing = 0.0)
        val messy = RouteGeometry(listOf(a, a, Coordinate(latitude = 200.0, longitude = 0.0), b, b))
        assertEquals(listOf(a, b), messy.coordinates)
        assertEquals(100.0, messy.length, 0.1)

        val empty = RouteGeometry(emptyList())
        assertEquals(0.0, empty.length, 0.0)
        assertNull(empty.project(a))
        assertNull(empty.vertex(near = 0.0, tolerance = 10.0))
        assertEquals(0.0, empty.lineProgress(10.0), 0.0)
    }

    // --- Point / bearing at a distance ---

    @Test
    fun testCoordinateAtDistance() {
        val first = lShape.coordinates[0]
        val last = lShape.coordinates[20]
        assertEquals(first, lShape.coordinate(0.0))
        assertEquals(first, lShape.coordinate(-50.0))
        assertCoordinate(lShape.coordinate(lShape.length), last, within = 1e-6)
        assertCoordinate(lShape.coordinate(lShape.length + 500), last, within = 1e-6)

        assertCoordinate(lShape.coordinate(550.0), first.destination(meters = 550.0, bearing = 0.0), within = 0.5)
        assertCoordinate(lShape.coordinate(1000.0), lShape.coordinates[10], within = 0.5)
        val corner = lShape.coordinates[10]
        assertCoordinate(lShape.coordinate(1250.0), corner.destination(meters = 250.0, bearing = 90.0), within = 0.5)
    }

    @Test
    fun testBearingAtDistance() {
        assertEquals(0.0, lShape.bearing(500.0), 0.5)
        assertEquals(90.0, lShape.bearing(1500.0), 0.5)
        // The look-ahead chord rounds the corner off: halfway between north and east.
        assertEquals(45.0, lShape.bearing(990.0, lookAhead = 20.0), 3.0)
    }

    @Test
    fun testSegmentIndex() {
        assertEquals(0, lShape.segmentIndex(-1.0))
        assertEquals(1, lShape.segmentIndex(150.0))
        assertEquals(19, lShape.segmentIndex(lShape.length))
        assertEquals(19, lShape.segmentIndex(lShape.length + 1))
    }

    @Test
    fun testSlice() {
        val slice = lShape.slice(950.0, 1150.0)
        // 950 (interpolated), vertices at 1000 and 1100, 1150 (interpolated).
        assertEquals(4, slice.size)
        assertCoordinate(slice[0], lShape.coordinate(950.0), within = 1e-6)
        assertCoordinate(slice[1], lShape.coordinates[10], within = 1e-6)
        assertCoordinate(slice[3], lShape.coordinate(1150.0), within = 1e-6)
        assertTrue(lShape.slice(500.0, 400.0).isEmpty())
        assertEquals(2, lShape.slice(-100.0, 50.0).size)
    }

    // --- Projection ---

    @Test
    fun testProjectOffsetPoints() {
        // Mid-segment (a vertex would tie between its two segments).
        val onLine = lShape.coordinate(550.0)
        for (offset in listOf(10.0, 60.0)) {
            for (side in listOf(90.0, 270.0)) {
                val point = onLine.destination(meters = offset, bearing = side)
                val projection = lShape.project(point)!!
                assertEquals("offset $offset side $side", offset, projection.distanceFromRoute, 0.2)
                assertEquals("offset $offset side $side", 550.0, projection.distanceAlong, 0.5)
                assertEquals(5, projection.segmentIndex)
                assertEquals(0.0, projection.segmentBearing, 0.5)
                assertCoordinate(projection.coordinate, onLine, within = 0.5)
            }
        }

        // Beyond the ends: clamped to the end points.
        val beforeStart = lShape.coordinates[0].destination(meters = 30.0, bearing = 180.0)
        val start = lShape.project(beforeStart)!!
        assertEquals(0.0, start.distanceAlong, 1e-6)
        assertEquals(30.0, start.distanceFromRoute, 0.2)

        val afterEnd = lShape.coordinates[20].destination(meters = 40.0, bearing = 90.0)
        val end = lShape.project(afterEnd)!!
        assertEquals(lShape.length, end.distanceAlong, 1e-6)
        assertEquals(40.0, end.distanceFromRoute, 0.2)
    }

    /** A route that drives 1 km north and comes back south on a parallel carriageway 20 m east. */
    private val outAndBack: RouteGeometry
        get() {
            val out = SyntheticRoute.polyline(legs = listOf(0.0 to 1000.0))
            val turnaround = out.last().destination(meters = 20.0, bearing = 90.0)
            val back = SyntheticRoute.polyline(from = turnaround, legs = listOf(180.0 to 1000.0))
            return RouteGeometry(out + back)
        }

    @Test
    fun testWindowSearchPicksTheRightPass() {
        val geometry = outAndBack
        // 300 m up the outbound pass, 8 m east of it: 12 m from the return pass.
        val point = geometry.coordinate(300.0).destination(meters = 8.0, bearing = 90.0)

        val global = geometry.project(point)!!
        assertEquals(300.0, global.distanceAlong, 1.0)

        // Restricted to the return trip, the same fix snaps to the return pass (~1720 m along).
        val returning = geometry.project(point, 1100.0..geometry.length)!!
        assertTrue(returning.distanceAlong > 1100)
        assertEquals(1020.0 + 700.0, returning.distanceAlong, 2.0)
        assertEquals(12.0, returning.distanceFromRoute, 0.5)

        val outbound = geometry.project(point, 0.0..900.0)!!
        assertEquals(300.0, outbound.distanceAlong, 1.0)
    }

    @Test
    fun testCoursePenaltyDisambiguatesDirection() {
        val geometry = outAndBack
        val point = geometry.coordinate(300.0).destination(meters = 8.0, bearing = 90.0)

        // Heading north: the outbound pass (closer anyway).
        val north = geometry.project(point, course = 2.0)!!
        assertEquals(0.0, north.segmentBearing, 1.0)
        assertTrue(north.distanceAlong < 1000)

        // Heading south: the outbound pass points the wrong way (+30 penalty), so the return
        // pass wins despite being 4 m farther.
        val south = geometry.project(point, course = 178.0)!!
        assertEquals(180.0, south.segmentBearing, 1.0)
        assertTrue(south.distanceAlong > 1000)
        assertEquals(12.0, south.distanceFromRoute, 0.5)

        // A perpendicular course (90 degrees off both) is not penalised: the nearest pass wins.
        val east = geometry.project(point, course = 90.0)!!
        assertTrue(east.distanceAlong < 1000)
    }

    // --- line-progress ---

    @Test
    fun testLineProgressIsMonotonicFromZeroToOne() {
        for (geometry in listOf(lShape, RouteFixtures.navigationRoute("route_gw").geometry)) {
            assertEquals(0.0, geometry.lineProgress(0.0), 0.0)
            assertEquals(1.0, geometry.lineProgress(geometry.length), 1e-12)
            assertEquals(0.0, geometry.lineProgress(-10.0), 0.0)
            assertEquals(1.0, geometry.lineProgress(geometry.length + 10), 1e-12)
            var previous = 0.0
            for (distance in strideThrough(0.0, geometry.length, 5.0)) {
                val fraction = geometry.lineProgress(distance)
                assertTrue("at $distance m", fraction >= previous)
                assertTrue(fraction <= 1)
                previous = fraction
            }
        }
        // Both legs of the L-shape stretch by ~1/cos(lat) in Mercator, so the corner stays at
        // about half the projected length.
        assertEquals(0.5, lShape.lineProgress(1000.0), 1e-3)
    }

    // --- Vertices ---

    @Test
    fun testVertexNearDistance() {
        val corner = lShape.vertex(near = 1005.0, tolerance = 12.0)!!
        assertEquals(10, corner.index)
        assertEquals(lShape.cumulative[10], corner.distance, 0.0)

        val before = lShape.vertex(near = 994.0, tolerance = 12.0)!!
        assertEquals(10, before.index)

        assertNull(lShape.vertex(near = 1050.0, tolerance = 12.0))
        assertEquals(0, lShape.vertex(near = -3.0, tolerance = 12.0)?.index)
        assertEquals(20, lShape.vertex(near = lShape.length + 5, tolerance = 12.0)?.index)
        assertNull(lShape.vertex(near = lShape.length + 50, tolerance = 12.0))
        // Nearest of two neighbours.
        assertEquals(11, lShape.vertex(near = 1140.0, tolerance = 50.0)?.index)
        assertEquals(12, lShape.vertex(near = 1160.0, tolerance = 50.0)?.index)
    }

    // --- Spherical helpers ---

    @Test
    fun testSphericalHelpers() {
        val a = Coordinate(latitude = 40.0, longitude = 68.0)
        assertEquals(111_195.0, RouteGeometry.distance(a, Coordinate(latitude = 41.0, longitude = 68.0)), 5.0)
        assertEquals(0.0, RouteGeometry.distance(a, a), 0.0)
        assertEquals(0.0, RouteGeometry.bearing(a, Coordinate(latitude = 41.0, longitude = 68.0)), 1e-9)
        assertEquals(90.0, RouteGeometry.bearing(a, Coordinate(latitude = 40.0, longitude = 68.01)), 0.01)
        assertEquals(180.0, RouteGeometry.bearing(a, Coordinate(latitude = 39.0, longitude = 68.0)), 1e-9)
        assertEquals(270.0, RouteGeometry.bearing(a, Coordinate(latitude = 40.0, longitude = 67.99)), 0.01)

        assertEquals(20.0, RouteGeometry.angleDifference(350.0, 10.0), 0.0)
        assertEquals(20.0, RouteGeometry.angleDifference(10.0, 350.0), 0.0)
        assertEquals(180.0, RouteGeometry.angleDifference(0.0, 180.0), 0.0)
        assertEquals(0.0, RouteGeometry.angleDifference(-90.0, 270.0), 0.0)
        assertEquals(270.0, RouteGeometry.normalized(-90.0), 0.0)
        assertEquals(0.0, RouteGeometry.normalized(720.0), 0.0)
        assertEquals(359.5, RouteGeometry.normalized(359.5), 0.0)

        val mid = RouteGeometry.interpolate(a, Coordinate(latitude = 41.0, longitude = 69.0), 0.5)
        assertEquals(Coordinate(latitude = 40.5, longitude = 68.5), mid)
    }
}
