// The camera padding YarrowNavigationView fits to the overlay (NavigationCameraLayout), with the
// iOS layout's own numbers: an iPhone 17 Pro in portrait (402 x 874 pt, safe area 62 / 34) and in
// landscape with the side column. Android-only: iOS computes it inside the SwiftUI view.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uz.yarrow.map_sdk.map.MapPadding

class NavigationCameraLayoutTests {

    private val portrait = NavigationViewport(
        width = 402.0, height = 874.0 - 62 - 34,
        safeArea = LayoutInsets(top = 62.0, bottom = 34.0),
    )
    private val portraitChrome = NavigationChromeSizes(
        banner = DpSize(378.dp, 124.4.dp),
        controls = DpSize(48.dp, 108.dp),
        tripBar = DpSize(378.dp, 69.1.dp),
        usesSideColumn = false,
    )

    @Test
    fun testPortraitPaddingClearsTheBannerAndTheTripBar() {
        val padding = NavigationCameraLayout(portrait, portraitChrome, bannerHeight = 124.4, rightToLeft = false).padding(1f)!!
        // The puck 65 % down the band between the banner and the trip bar.
        assertEquals(MapPadding(top = 361, leading = 0, bottom = 123, trailing = 0), padding.following)
        // The overview clears the banner, the Recenter row over the trip bar and the controls.
        assertEquals(MapPadding(top = 214, leading = 20, bottom = 187, trailing = 80), padding.overview)
    }

    @Test
    fun testSideColumnPaddingFramesBesideTheColumn() {
        val landscape = NavigationViewport(
            width = 874.0 - 62 - 62, height = 402.0 - 21,
            safeArea = LayoutInsets(top = 0.0, leading = 62.0, bottom = 21.0, trailing = 62.0),
        )
        val chrome = NavigationChromeSizes(
            banner = DpSize(400.dp, 124.4.dp),
            controls = DpSize(48.dp, 108.dp),
            tripBar = DpSize(400.dp, 69.1.dp),
            usesSideColumn = true,
        )
        val padding = NavigationCameraLayout(landscape, chrome, bannerHeight = 124.4, rightToLeft = false).padding(1f)!!
        // 117.50000000000001 before rounding (2 x 0.65 - 1 is 0.30000000000000004): 118 either way.
        assertEquals(MapPadding(top = 118, leading = 486, bottom = 29, trailing = 74), padding.following)
        assertEquals(MapPadding(top = 28, leading = 494, bottom = 49, trailing = 142), padding.overview)
    }

    @Test
    fun testPaddingIsInPixelsAndMirroredRightToLeft() {
        val padding = NavigationCameraLayout(portrait, portraitChrome, bannerHeight = 124.4, rightToLeft = false).padding(3f)!!
        assertEquals(MapPadding(top = 1084, leading = 0, bottom = 369, trailing = 0), padding.following)
        assertEquals(MapPadding(top = 643, leading = 60, bottom = 561, trailing = 240), padding.overview)
        // MapPadding is physical (leading = left); the overlay mirrors right-to-left.
        val rtl = NavigationCameraLayout(portrait, portraitChrome, bannerHeight = 124.4, rightToLeft = true).padding(1f)!!
        assertEquals(MapPadding(top = 214, leading = 80, bottom = 187, trailing = 20), rtl.overview)
    }

    @Test
    fun testNoPaddingUntilTheOverlayIsLaidOut() {
        assertNull(NavigationCameraLayout(portrait, portraitChrome.copy(tripBar = null), 124.4, false).padding(1f))
        assertNull(NavigationCameraLayout(NavigationViewport(), portraitChrome, 124.4, false).padding(1f))
        // Without controls (no camera yet) the overview only clears the screen edge.
        val padding = NavigationCameraLayout(portrait, portraitChrome.copy(controls = null), 124.4, false).padding(1f)!!
        assertEquals(20, padding.overview.trailing)
    }

    @Test
    fun testInsetsLeaveAUsableSpan() {
        val fitted = LayoutInsets(top = 300.0, leading = 10.0, bottom = 100.0, trailing = 10.0).fitted(width = 400.0, height = 200.0, minimumSpan = 64.0)
        assertEquals(136.0, fitted.top + fitted.bottom, 1e-9)
        assertEquals(3.0, fitted.top / fitted.bottom, 1e-9)
        assertEquals(10.0, fitted.leading, 0.0)
        // A view smaller than the span: no inverted inset.
        val tiny = LayoutInsets(top = 50.0, bottom = 50.0).fitted(width = 40.0, height = 40.0, minimumSpan = 64.0)
        assertEquals(0.0, tiny.top + tiny.bottom, 0.0)
    }

    @Test
    fun testRoundingIsHalfAwayFromZero() {
        assertEquals(118, NavigationCameraLayout.roundHalfAwayFromZero(117.5))
        assertEquals(3, NavigationCameraLayout.roundHalfAwayFromZero(2.5))
        assertEquals(1, NavigationCameraLayout.roundHalfAwayFromZero(0.5))
        assertEquals(-3, NavigationCameraLayout.roundHalfAwayFromZero(-2.5))
        assertEquals(2, NavigationCameraLayout.roundHalfAwayFromZero(2.4999))
    }

    @Test
    fun testViewportFromTheMeasuredBounds() {
        // The map fills a 3x screen; the safe area leaves 62 dp on top, 34 dp at the bottom.
        val viewport = NavigationViewport.of(
            map = Rect(0f, 0f, 1206f, 2622f), safe = Rect(0f, 186f, 1206f, 2520f),
            density = 3f, layoutDirection = LayoutDirection.Ltr,
        )
        assertEquals(402.0, viewport.width, 1e-9)
        assertEquals(778.0, viewport.height, 1e-9)
        assertEquals(LayoutInsets(top = 62.0, leading = 0.0, bottom = 34.0, trailing = 0.0), viewport.safeArea)
        // Landscape with a cutout on the left: leading is the left inset, trailing in RTL.
        val landscape = NavigationViewport.of(Rect(0f, 0f, 2622f, 1206f), Rect(186f, 0f, 2436f, 1143f), 3f, LayoutDirection.Ltr)
        assertEquals(LayoutInsets(top = 0.0, leading = 62.0, bottom = 21.0, trailing = 62.0), landscape.safeArea)
        val rtl = NavigationViewport.of(Rect(0f, 0f, 2622f, 1206f), Rect(186f, 0f, 2556f, 1143f), 3f, LayoutDirection.Rtl)
        assertEquals(22.0, rtl.safeArea.leading, 1e-9)
        assertEquals(62.0, rtl.safeArea.trailing, 1e-9)
        assertEquals(NavigationViewport(), NavigationViewport.of(Rect.Zero, Rect.Zero, 3f, LayoutDirection.Ltr))
    }

    /** The padding follows the banner only as it grows at one width; a new width starts over. */
    @Test
    fun testTheTallestBannerIsKeptPerWidth() {
        var tallest = DpSize.Zero
        tallest = noteBanner(tallest, DpSize(378.dp, 124.4.dp))
        assertEquals(DpSize(378.dp, 124.4.dp), tallest)
        tallest = noteBanner(tallest, DpSize(378.dp, 143.5.dp))
        assertEquals(143.5.dp, tallest.height)
        tallest = noteBanner(tallest, DpSize(378.dp, 124.4.dp))
        assertEquals("not shrunk at the same width", 143.5.dp, tallest.height)
        tallest = noteBanner(tallest, null)
        assertEquals(143.5.dp, tallest.height)
        tallest = noteBanner(tallest, DpSize(400.dp, 110.dp))
        assertEquals("a new width starts over", DpSize(400.dp, 110.dp), tallest)
        assertEquals(tallest, noteBanner(tallest, DpSize(400.dp, 0.5.dp)))
    }
}
