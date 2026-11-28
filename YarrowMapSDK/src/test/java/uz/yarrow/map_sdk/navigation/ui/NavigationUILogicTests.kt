// The pure logic behind the drop-in UI's composables: what the banner shows for each engine state
// and its two text lines, the rolling-digit slots of numeric text, the pull gesture on the banner
// and the maneuver panel, and the speed gauge's full scale. Android-only extracts of what iOS keeps
// inside its views.

package uz.yarrow.map_sdk.navigation.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.NavigationTestSupport
import uz.yarrow.map_sdk.navigation.RouteFixtures
import uz.yarrow.map_sdk.navigation.core.NavigationLocationIssue
import uz.yarrow.map_sdk.navigation.core.NavigationManager.RerouteFailure
import uz.yarrow.map_sdk.navigation.core.NavigationManager.State
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationLocation
import uz.yarrow.map_sdk.navigation.models.RouteProgress
import uz.yarrow.map_sdk.navigation.ui.BannerContent.Phase
import java.util.Date

class NavigationUILogicTests {

    private val ru = NavigationLocalizer(NavigationLocalizer.Language.RU)

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    private fun progress(at: Int, upcoming: Maneuver?, following: Maneuver? = null): RouteProgress {
        val route = RouteFixtures.navigationRoute("route_gw")
        val maneuver = route.maneuvers[at]
        val location = NavigationLocation(
            coordinate = maneuver.coordinate, rawCoordinate = maneuver.coordinate, course = 0.0, speed = 10.0,
            horizontalAccuracy = 5.0, timestamp = Date(), isOnRoute = true, distanceFromRoute = 0.0,
            distanceAlongRoute = maneuver.distanceFromStart,
        )
        return RouteProgress(
            route = route, location = location, distanceTraveled = maneuver.distanceFromStart,
            distanceRemaining = route.distance - maneuver.distanceFromStart, durationRemaining = 60.0,
            expectedArrival = Date(), stepIndex = at, upcomingManeuver = upcoming,
            distanceToUpcomingManeuver = 120.0, followingManeuver = following,
        )
    }

    // --- Banner ---

    @Test
    fun testBannerPhaseFollowsTheEngineState() {
        val route = RouteFixtures.navigationRoute("route_gw")
        val guiding = progress(at = 1, upcoming = route.maneuvers[2], following = route.maneuvers[3])
        fun content(
            state: State,
            unavailable: Boolean = false,
            issue: NavigationLocationIssue? = null,
            offRoute: Boolean = false,
            failure: RerouteFailure? = null,
            progress: RouteProgress? = guiding,
        ) = BannerContent.of(state, unavailable, issue, offRoute, failure, progress)

        assertEquals(BannerContent(Phase.Maneuver(route.maneuvers[2]), 120.0, route.maneuvers[3]), content(State.NAVIGATING))
        assertEquals(Phase.Arrived, content(State.ARRIVED, unavailable = true, offRoute = true).phase)
        assertEquals(Phase.Rerouting, content(State.REROUTING, offRoute = true, failure = RerouteFailure.OFFLINE).phase)
        // Lost locations come first: the last progress would read as live guidance.
        assertEquals(
            Phase.LocationUnavailable(NavigationLocationIssue.ACCESS_DENIED),
            content(State.NAVIGATING, unavailable = true, issue = NavigationLocationIssue.ACCESS_DENIED, offRoute = true).phase,
        )
        assertEquals(Phase.OffRoute, content(State.NAVIGATING, offRoute = true).phase)
        assertEquals(Phase.RerouteFailed(RerouteFailure.NO_ROUTE), content(State.NAVIGATING, offRoute = true, failure = RerouteFailure.NO_ROUTE).phase)
        assertEquals("a failure on the route keeps the guidance", Phase.Maneuver(route.maneuvers[2]), content(State.NAVIGATING, failure = RerouteFailure.OTHER).phase)
        assertEquals(Phase.Empty, content(State.IDLE, progress = null).phase)
        assertEquals(BannerContent(Phase.Empty, 0.0, null), content(State.NAVIGATING, progress = null))

        // Past the arrival point, before the engine arrives: the arrival, with no distance or hint.
        val past = BannerContent.of(State.NAVIGATING, false, null, false, null, progress(at = route.maneuvers.size - 1, upcoming = null))
        assertEquals(BannerContent(Phase.Maneuver(route.maneuvers.last()), 0.0, null), past)
        assertTrue(past.phase.isManeuver)
        assertFalse(past.phase.isLocationUnavailable)
    }

    /** The street on the first line and what to do under it; a stop and the arrival are named instead. */
    @Test
    fun testBannerLines() {
        val route = RouteFixtures.navigationRoute("route_gw")
        // Left onto Sayxun shoh ko‘cha.
        val turn = route.maneuvers[3]
        assertEquals(BannerContent.Lines("Sayxun shoh ko‘cha", "Поверните налево"), BannerContent.lines(turn, null, ru))
        // An unnamed road: the instruction alone.
        val unnamed = turn.copy(street = null)
        assertEquals(BannerContent.Lines("Поверните налево", null), BannerContent.lines(unnamed, null, ru))
        val arrival = route.maneuvers.last()
        assertEquals(BannerContent.Lines("Прибытие в пункт назначения", "Chorsu"), BannerContent.lines(arrival, "Chorsu", ru))
        assertEquals(BannerContent.Lines("Прибытие в пункт назначения", null), BannerContent.lines(arrival, "", ru))
        val stop = turn.copy(kind = Maneuver.Kind.WAYPOINT, stopIndex = 1, stopNumber = 2)
        assertEquals(BannerContent.Lines("Промежуточная точка 2", null), BannerContent.lines(stop, "Chorsu", ru))
    }

    // --- Rolling digits ---

    @Test
    fun testNumericTextRollsDigitByDigit() {
        assertEquals(
            listOf(NumericSlot("1", true), NumericSlot(",", false), NumericSlot("2", true), NumericSlot(" км", false)),
            numericSlots("1,2 км"),
        )
        assertEquals(listOf(NumericSlot("1", true), NumericSlot("4", true), NumericSlot(":", false), NumericSlot("3", true), NumericSlot("5", true)), numericSlots("14:35"))
        assertEquals(listOf(NumericSlot("--:--", false)), numericSlots("--:--"))
        assertEquals(emptyList<NumericSlot>(), numericSlots(""))

        assertTrue(rollsInPlace("350 м", "340 м"))
        assertTrue(rollsInPlace("1,2 км", "1,3 км"))
        assertTrue(rollsInPlace("14:35", "14:36"))
        assertFalse("a digit more cross-fades", rollsInPlace("9 мин", "10 мин"))
        assertFalse("another unit cross-fades", rollsInPlace("990 м", "1 км"))
        assertFalse(rollsInPlace("1 км", "1 km"))
    }

    // --- Pull gesture ---

    @Test
    fun testPullOpensAndCloses() {
        val down = ManeuverListHandle.Direction.DOWN
        val up = ManeuverListHandle.Direction.UP
        assertTrue(ManeuverListHandle.isPull(down, translationX = 0f, translationY = 30f, velocityY = 0f))
        assertFalse(ManeuverListHandle.isPull(down, translationX = 0f, translationY = 20f, velocityY = 0f))
        // A flick: half of the projected travel counts.
        assertTrue(ManeuverListHandle.isPull(down, translationX = 0f, translationY = 20f, velocityY = 200f))
        assertFalse("more sideways than down", ManeuverListHandle.isPull(down, translationX = 40f, translationY = 30f, velocityY = 0f))
        assertFalse("the wrong way", ManeuverListHandle.isPull(down, translationX = 0f, translationY = -60f, velocityY = 0f))
        assertTrue(ManeuverListHandle.isPull(up, translationX = 5f, translationY = -40f, velocityY = -100f))
        assertFalse(ManeuverListHandle.isPull(up, translationX = 0f, translationY = 40f, velocityY = 0f))
    }

    // --- Speed ---

    @Test
    fun testSpeedGaugeScaleFollowsTheTravelMode() {
        assertEquals(120.0, SpeedIndicator.fullScale(RouteProfile.CAR), 0.0)
        assertEquals(40.0, SpeedIndicator.fullScale(RouteProfile.BICYCLE), 0.0)
        assertEquals(12.0, SpeedIndicator.fullScale(RouteProfile.FOOT), 0.0)
        assertEquals(SpeedBadge.DEFAULT_MAX_SPEED, SpeedIndicator.fullScale(null), 0.0)
        // The badge reads whole km/h, 0 below walking pace.
        assertEquals(0, NavigationLocalizer.speedValue(0.8))
        assertEquals(52, NavigationLocalizer.speedValue(14.45))
    }
}
