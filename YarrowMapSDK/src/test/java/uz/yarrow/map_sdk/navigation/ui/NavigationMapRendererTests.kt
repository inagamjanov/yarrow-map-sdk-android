// The navigation map renderer's math (navigation/map/NavigationMapMath.kt): the puck's glide
// between fixes, the following camera's speed-adaptive zoom, where the traveled part of the route
// line ends, the overview's flat fit, the camera transitions' interpolation, and the default
// paddings of NavigationMapOptions. Android-only: on iOS this logic sits inside the renderer.

package uz.yarrow.map_sdk.navigation.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.map.MapPadding
import uz.yarrow.map_sdk.map.NavigationCameraMode
import uz.yarrow.map_sdk.map.NavigationMapOptions
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.SyntheticRoute
import uz.yarrow.map_sdk.navigation.assertCoordinate
import uz.yarrow.map_sdk.navigation.map.CameraValues
import uz.yarrow.map_sdk.navigation.map.EdgeInsets
import uz.yarrow.map_sdk.navigation.map.FlatCameraFit
import uz.yarrow.map_sdk.navigation.map.FollowCameraMath
import uz.yarrow.map_sdk.navigation.map.NavigationTuning
import uz.yarrow.map_sdk.navigation.map.PuckAnimation
import uz.yarrow.map_sdk.navigation.map.PuckMotion
import uz.yarrow.map_sdk.navigation.map.PuckState
import uz.yarrow.map_sdk.navigation.map.TraveledGradient
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import java.util.UUID
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

class NavigationMapRendererTests {

    /** 1 km north, then 1 km east, from Guliston. */
    private val route = NavigationRoute(SyntheticRoute.route(SyntheticRoute.polyline(legs = listOf(0.0 to 1000.0, 90.0 to 1000.0))))

    private fun puck(along: Double, onRoute: Boolean = true, routeId: UUID? = route.id, course: Double = 0.0) =
        PuckState(route.geometry.coordinate(along), course, along, onRoute, routeId)

    // --- Puck ---

    @Test
    fun testShortestRotation() {
        assertEquals(20.0, PuckMotion.shortestDelta(350.0, 10.0), 1e-9)
        assertEquals(-20.0, PuckMotion.shortestDelta(10.0, 350.0), 1e-9)
        assertEquals(180.0, PuckMotion.shortestDelta(90.0, 270.0), 1e-9)
        assertEquals(-90.0, PuckMotion.shortestDelta(720.0, 270.0), 1e-9)
    }

    /** Between two fixes on the route the puck follows its geometry: round the corner, not across it. */
    @Test
    fun testThePuckRoundsCornersAlongTheRoute() {
        val a = puck(900.0, course = 0.0)
        val b = puck(1100.0, course = 90.0)
        val halfway = PuckMotion.interpolate(a, b, 0.5, route)
        assertCoordinate(halfway.coordinate, route.geometry.coordinate(1000.0), within = 0.01)
        assertEquals(1000.0, halfway.distanceAlong, 1e-9)
        assertEquals(45.0, halfway.course, 1e-9)
        assertTrue(halfway.isOnRoute)
        // The straight line would cut the corner by ~70 m.
        val chord = RouteGeometry.interpolate(a.coordinate, b.coordinate, 0.5)
        assertTrue(RouteGeometry.distance(chord, halfway.coordinate) > 60)
    }

    /** Off the route, or across a reroute, the puck moves in a straight line. */
    @Test
    fun testOffTheRouteThePuckMovesInAStraightLine() {
        val a = puck(900.0)
        val off = PuckState(Coordinate(40.51, 68.79), 45.0, 950.0, isOnRoute = false, routeId = route.id)
        val midway = PuckMotion.interpolate(a, off, 0.5, route)
        assertCoordinate(midway.coordinate, RouteGeometry.interpolate(a.coordinate, off.coordinate, 0.5), within = 0.01)
        assertFalse("a point part-way through a straight move is not on the route", midway.isOnRoute)

        val other = puck(100.0, routeId = UUID.randomUUID())
        val rerouted = PuckMotion.interpolate(a, other, 0.25, route)
        assertEquals("a new route's distance, not a blend", 100.0, rerouted.distanceAlong, 0.0)
        assertCoordinate(rerouted.coordinate, RouteGeometry.interpolate(a.coordinate, other.coordinate, 0.25), within = 0.01)
        assertEquals(other.routeId, rerouted.routeId)
    }

    @Test
    fun testTheGlideLastsAboutTheIntervalBetweenFixes() {
        assertEquals(0.3, PuckMotion.animationDuration(0.0), 0.0)
        assertEquals(1.0, PuckMotion.animationDuration(1.0), 0.0)
        assertEquals(1.5, PuckMotion.animationDuration(4.0), 0.0)

        val animation = PuckAnimation()
        assertNull(animation.state(0.0, route))
        animation.from = puck(100.0)
        animation.to = puck(112.0)
        animation.start = 10.0
        animation.duration = 1.0
        assertEquals(100.0, animation.state(9.0, route)!!.distanceAlong, 1e-9)
        assertEquals(106.0, animation.state(10.5, route)!!.distanceAlong, 1e-9)
        assertEquals(112.0, animation.state(12.0, route)!!.distanceAlong, 1e-9)
        assertTrue(animation.isRunning(10.9))
        assertFalse(animation.isRunning(11.0))
        // Standing still: no glide, the fix at once.
        animation.from = null
        animation.duration = 0.0
        assertEquals(112.0, animation.state(10.1, route)!!.distanceAlong, 0.0)
        assertFalse(animation.isRunning(10.1))
    }

    @Test
    fun testSameSpot() {
        val a = puck(500.0, course = 10.0)
        assertTrue(PuckMotion.isSameSpot(a, a.copy(course = 10.04)))
        assertFalse(PuckMotion.isSameSpot(a, a.copy(course = 10.1)))
        assertFalse(PuckMotion.isSameSpot(a, puck(500.5, course = 10.0)))
    }

    @Test
    fun testTheRouteStartStandsInBeforeTheFirstFix() {
        val start = PuckMotion.routeStart(route)
        assertEquals(route.origin, start.coordinate)
        assertEquals(0.0, start.course, 1e-6)
        assertEquals(route.id, start.routeId)
        assertTrue(start.isOnRoute)
    }

    // --- Following camera ---

    @Test
    fun testFollowingZoomAdaptsToSpeed() {
        assertEquals(17.5, FollowCameraMath.preferredZoom(null, RouteProfile.CAR, 0.0), 1e-9)
        assertEquals(17.5, FollowCameraMath.preferredZoom(null, RouteProfile.CAR, 4.0), 1e-9)
        assertEquals(16.65, FollowCameraMath.preferredZoom(null, RouteProfile.CAR, 14.5), 1e-9)
        assertEquals(15.8, FollowCameraMath.preferredZoom(null, RouteProfile.CAR, 25.0), 1e-9)
        assertEquals(15.8, FollowCameraMath.preferredZoom(null, RouteProfile.BICYCLE, 40.0), 1e-9)
        assertEquals("walking routes always close", 17.8, FollowCameraMath.preferredZoom(null, RouteProfile.FOOT, 3.0), 1e-9)
        assertEquals("a fixed zoom wins", 15.0, FollowCameraMath.preferredZoom(15.0, RouteProfile.FOOT, 3.0), 1e-9)
    }

    @Test
    fun testFollowingZoomDriftsAndSettles() {
        val first = FollowCameraMath.smoothZoom(null, 16.0, dt = 0.0, isFixed = false)
        assertEquals(16.0, first.zoom, 0.0)
        assertTrue(first.converged)
        // One 1/30 s frame moves a small step towards the speed's zoom.
        val step = FollowCameraMath.smoothZoom(17.5, 15.8, dt = 1.0 / 30, isFixed = false)
        assertEquals(17.5 + (15.8 - 17.5) * (1 - kotlin.math.exp(-(1.0 / 30) / 1.5)), step.zoom, 1e-12)
        assertFalse(step.converged)
        // Within the epsilon it lands, so frames can stop.
        val settled = FollowCameraMath.smoothZoom(15.8002, 15.8, dt = 1.0 / 30, isFixed = false)
        assertEquals(15.8, settled.zoom, 0.0)
        assertTrue(settled.converged)
        assertEquals(15.0, FollowCameraMath.smoothZoom(17.0, 15.0, dt = 0.0, isFixed = true).zoom, 0.0)
        assertEquals(0.0, FollowCameraMath.smoothstep(0.0), 0.0)
        assertEquals(0.5, FollowCameraMath.smoothstep(0.5), 1e-12)
        assertEquals(1.0, FollowCameraMath.smoothstep(2.0), 0.0)
    }

    // --- Traveled gradient ---

    @Test
    fun testTheTraveledPartEndsJustBehindThePuck() {
        assertEquals(0.0, TraveledGradient.stop(null, 500.0), 0.0)
        assertEquals(0.0, TraveledGradient.stop(route, 0.0), 0.0)
        // A 2 km route: a texel is 7.8 m, so the stop is pulled back half a texel.
        val stop = TraveledGradient.stop(route, 1000.0)
        assertEquals(route.geometry.lineProgress(1000.0) - 0.5 / 256, stop, 1e-12)
        assertEquals(0.5, stop, 0.01)
        // A long route (texel over 12 m): 1.5 texels, so the blend stays behind the puck.
        val long = NavigationRoute(SyntheticRoute.route(SyntheticRoute.polyline(legs = listOf(0.0 to 10_000.0))))
        assertEquals(long.geometry.lineProgress(5000.0) - 1.5 / 256, TraveledGradient.stop(long, 5000.0), 1e-12)
        assertEquals(0.0, TraveledGradient.stop(long, 1.0), 0.0)
        assertTrue(TraveledGradient.needsWrite(null, 0.0))
        assertFalse(TraveledGradient.needsWrite(0.5, 0.5 + 0.5 / 1024))
        assertTrue(TraveledGradient.needsWrite(0.5, 0.5 + 1.0 / 1024))
    }

    // --- Overview ---

    /** The remaining route fills the view inside the padding on its longer axis, flat and north up. */
    @Test
    fun testOverviewFitsTheRouteInsideThePadding() {
        val points = route.coordinates
        val insets = EdgeInsets(top = 180.0, left = 48.0, bottom = 230.0, right = 48.0)
        val fit = FlatCameraFit.fit(points, width = 402.0, height = 874.0, insets = insets, minZoom = 4.0, maxZoom = 19.0)!!
        val world = 512 * 2.0.pow(fit.zoom)
        val spanX = (points.maxOf { it.longitude } - points.minOf { it.longitude }) / 360 * world
        val spanY = (worldY(points.minOf { it.latitude }) - worldY(points.maxOf { it.latitude })) * world
        // Limited by the narrower axis: here the width (306 dp for ~1 km east-west).
        assertEquals(402.0 - 96, spanX, 1e-6)
        assertTrue(spanY <= 874.0 - 410 + 1e-6)
        assertEquals((points.minOf { it.longitude } + points.maxOf { it.longitude }) / 2, fit.center.longitude, 1e-9)

        // A single point (or no span) gets the closest zoom; padding larger than the view stays finite.
        assertEquals(19.0, FlatCameraFit.fit(listOf(route.origin, route.origin), 402.0, 874.0, insets, 4.0, 19.0)!!.zoom, 0.0)
        val cramped = FlatCameraFit.fit(points, 300.0, 300.0, EdgeInsets(top = 400.0, bottom = 400.0), 4.0, 19.0)!!
        assertTrue(cramped.zoom.isFinite())
        assertNull(FlatCameraFit.fit(emptyList(), 402.0, 874.0, insets, 4.0, 19.0))
    }

    private fun worldY(latitude: Double): Double {
        val s = sin(latitude * PI / 180)
        return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
    }

    // --- Camera transitions ---

    @Test
    fun testCameraMovesInterpolateEveryPart() {
        val a = CameraValues(Coordinate(40.49, 68.78), zoom = 14.0, bearing = 350.0, tilt = 0.0, padding = listOf(0.0, 0.0, 0.0, 0.0))
        val b = CameraValues(Coordinate(40.51, 68.80), zoom = 17.0, bearing = 10.0, tilt = 45.0, padding = listOf(0.0, 900.0, 0.0, 120.0))
        val start = CameraValues.interpolate(a, b, 0.0)
        assertCoordinate(start.center, a.center, within = 0.01)
        assertEquals(350.0, start.bearing, 1e-9)
        val mid = CameraValues.interpolate(a, b, 0.5)
        assertEquals(15.5, mid.zoom, 1e-9)
        assertEquals("the short way round north", 0.0, mid.bearing, 1e-9)
        assertEquals(22.5, mid.tilt, 1e-9)
        assertEquals(listOf(0.0, 450.0, 0.0, 60.0), mid.padding)
        assertEquals(68.79, mid.center.longitude, 1e-9)
        val end = CameraValues.interpolate(a, b, 1.0)
        assertCoordinate(end.center, b.center, within = 0.01)
        assertEquals(10.0, end.bearing, 1e-9)
    }

    // --- Options ---

    /** Paddings are pixels like every MapPadding; unset, they are the iOS defaults in dp. */
    @Test
    fun testDefaultPaddingsAreDensityIndependent() {
        val options = NavigationMapOptions()
        assertEquals(MapPadding(top = 900, leading = 0, bottom = 120, trailing = 0), options.resolvedFollowingPadding(3f))
        assertEquals(MapPadding(top = 540, leading = 144, bottom = 690, trailing = 144), options.resolvedOverviewPadding(3f))
        assertEquals(MapPadding(top = 300, leading = 0, bottom = 40, trailing = 0), options.resolvedFollowingPadding(1f))
        val custom = options.copy(followingPadding = MapPadding(top = 100), overviewPadding = MapPadding(all = 10))
        assertEquals(MapPadding(top = 100), custom.resolvedFollowingPadding(3f))
        assertEquals(MapPadding(all = 10), custom.resolvedOverviewPadding(3f))
        assertEquals(options, NavigationMapOptions())
        assertEquals("following", NavigationCameraMode.FOLLOWING.rawValue)
        assertEquals(NavigationTuning.TRANSITION_DURATION, 0.8, 0.0)
    }
}
