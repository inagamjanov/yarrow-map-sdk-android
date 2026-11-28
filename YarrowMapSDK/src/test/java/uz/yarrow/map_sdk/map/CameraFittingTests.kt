// The center shift behind fitBounds with an uneven padding (YarrowMapController.center): MapLibre
// fits the zoom to the padding but centers the bounds on the screen, so the SDK moves the camera by
// half the padding's imbalance; the bounds then sit in the middle of the part of the screen the
// padding leaves clear (above a bottom sheet). Port of the iOS SDK's CameraFittingTests, plus the
// Android logo placement that rides on the same padding.

package uz.yarrow.map_sdk.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

class CameraFittingTests {

    private val guliston = Coordinate(latitude = 40.4897, longitude = 68.7842)

    /** World points per degree of longitude at [zoom] (512-point tiles). */
    private fun pointsPerDegree(zoom: Double): Double = 512 * 2.0.pow(zoom) / 360

    @Test
    fun testEvenPaddingKeepsTheCentre() {
        val center = YarrowMapController.center(guliston, offsetX = 0.0, offsetY = 0.0, zoom = 14.0, heading = 0.0)
        assertEquals(guliston.latitude, center.latitude, 1e-12)
        assertEquals(guliston.longitude, center.longitude, 1e-12)
    }

    /**
     * A taller bottom padding (a sheet) puts the target ABOVE the screen's center: the camera center
     * moves south of it, on the same meridian.
     */
    @Test
    fun testBottomHeavyPaddingMovesTheCameraSouth() {
        val offsetY = (140.0 - 529.0) / 2                     // top 140, bottom 529 -> -194.5 pt
        val center = YarrowMapController.center(guliston, offsetX = 0.0, offsetY = offsetY, zoom = 14.0, heading = 0.0)
        assertTrue(center.latitude < guliston.latitude)
        assertEquals(guliston.longitude, center.longitude, 1e-12)
        // 194.5 pt at zoom 14, shrunk by cos(latitude) in degrees of latitude (Mercator).
        val expected = 194.5 / pointsPerDegree(14.0) * cos(guliston.latitude * PI / 180)
        assertEquals(expected, guliston.latitude - center.latitude, expected * 0.01)
    }

    /** A wider leading padding puts the target right of center: the camera moves west. */
    @Test
    fun testLeadingHeavyPaddingMovesTheCameraWest() {
        val center = YarrowMapController.center(guliston, offsetX = 40.0, offsetY = 0.0, zoom = 15.0, heading = 0.0)
        assertEquals(guliston.latitude, center.latitude, 1e-9)
        assertEquals(40 / pointsPerDegree(15.0), guliston.longitude - center.longitude, 1e-9)
    }

    /** With the map turned east-up (heading 90 degrees), "above the center" is east: the camera moves west. */
    @Test
    fun testHeadingTurnsTheOffset() {
        val center = YarrowMapController.center(guliston, offsetX = 0.0, offsetY = -100.0, zoom = 14.0, heading = 90.0)
        assertEquals(guliston.latitude, center.latitude, 1e-9)
        assertEquals(100 / pointsPerDegree(14.0), guliston.longitude - center.longitude, 1e-9)
    }

    /** Shifting by an offset and back by its opposite lands on the target again. */
    @Test
    fun testShiftRoundTrips() {
        val there = YarrowMapController.center(guliston, offsetX = 33.0, offsetY = -120.0, zoom = 13.4, heading = 27.0)
        val back = YarrowMapController.center(there, offsetX = -33.0, offsetY = 120.0, zoom = 13.4, heading = 27.0)
        assertEquals(guliston.latitude, back.latitude, 1e-9)
        assertEquals(guliston.longitude, back.longitude, 1e-9)
    }

    // --- Android: the logo rides on the content inset (iOS pinOrnamentsToScreenEdges / logoMargins) ---

    @Test
    fun testLogoSitsAboveTheSafeAreaWithTheAutomaticInset() {
        val safeArea = MapPadding(top = 72, bottom = 48)
        val layout = YarrowMapController.logoLayout(LogoPlacement.Standard, safeArea, safeArea, automatic = true, density = 3f)
        assertEquals(LogoLayout(start = 24, bottom = 48 + 24), layout)
    }

    @Test
    fun testCameraPaddingDoesNotLiftTheLogo() {
        val padding = MapPadding(bottom = 840, leading = 30)
        val layout = YarrowMapController.logoLayout(LogoPlacement.Standard, padding, MapPadding(bottom = 48), automatic = false, density = 3f)
        assertEquals("pinned to the bottom corner while sheets slide over it", LogoLayout(start = 30 + 24, bottom = 24), layout)
    }

    @Test
    fun testLogoBelowAFloatingCard() {
        // A 34 dp gesture inset and a card 6 dp above it: the 23 dp logo is centered in the 40 dp strip.
        val safeArea = MapPadding(bottom = 102)
        val card = LogoPlacement.BelowFloatingCard(cardGap = 18, leading = 84)
        val layout = YarrowMapController.logoLayout(card, safeArea, safeArea, automatic = true, density = 3f)
        assertEquals(LogoLayout(start = 84, bottom = 26), layout)
        // No room under the card (no gesture inset): the standard spot.
        val short = YarrowMapController.logoLayout(card, MapPadding.ZERO, MapPadding.ZERO, automatic = true, density = 3f)
        assertEquals(LogoLayout(start = 24, bottom = 24), short)
    }
}
