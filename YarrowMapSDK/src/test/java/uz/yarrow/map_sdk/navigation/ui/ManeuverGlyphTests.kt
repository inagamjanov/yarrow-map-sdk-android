// The maneuver arrow's geometry (ManeuverIcon.kt): the bounds every glyph is fitted by, against the
// values the iOS geometry produces (SwiftUI `Path.boundingRect` excludes Bezier control points, so
// a sharp turn's bounds start at its curve's apex, not at the control point). Android-only: iOS
// draws the glyphs straight into SwiftUI shapes.

package uz.yarrow.map_sdk.navigation.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import uz.yarrow.map_sdk.navigation.models.Maneuver.Direction
import uz.yarrow.map_sdk.navigation.models.Maneuver.Kind
import kotlin.math.max

class ManeuverGlyphTests {

    private val tolerance = 1e-3

    private fun assertRect(expected: List<Double>, actual: GlyphRect?, message: String) {
        val rect = actual ?: throw AssertionError("$message: no bounds")
        assertEquals("$message left", expected[0], rect.left, tolerance)
        assertEquals("$message right", expected[1], rect.right, tolerance)
        assertEquals("$message top", expected[2], rect.top, tolerance)
        assertEquals("$message bottom", expected[3], rect.bottom, tolerance)
    }

    /** Glyph bounds as (x from, x to, y from, y to), the extent it is fitted by, and its centre. */
    private fun assertGlyph(kind: Kind, direction: Direction, bounds: List<Double>, extent: Double, center: Pair<Double, Double>) {
        val glyph = ManeuverGlyph(kind, direction)
        val message = "$kind $direction"
        assertRect(bounds, glyph.bounds, message)
        assertEquals("$message extent", extent, maxOf(glyph.bounds.width, glyph.bounds.height, ManeuverGlyph.REFERENCE_EXTENT), tolerance)
        assertEquals("$message centre x", center.first, glyph.bounds.center.x, tolerance)
        assertEquals("$message centre y", center.second, glyph.bounds.center.y, tolerance)
    }

    @Test
    fun testStraightGlyphs() {
        for (kind in listOf(Kind.DEPART, Kind.CONTINUE)) {
            assertGlyph(kind, Direction.STRAIGHT, listOf(-0.275, 0.275, 0.015, 1.085), 1.3, 0.0 to 0.55)
        }
        assertGlyph(Kind.TURN, Direction.STRAIGHT, listOf(-0.275, 0.275, 0.015, 1.085), 1.3, 0.0 to 0.55)
        val straight = ManeuverGlyph(Kind.DEPART, Direction.STRAIGHT)
        assertRect(listOf(0.0, 0.0, 0.34, 1.0), straight.stem.tightBounds(), "stem")
        assertRect(listOf(-0.25, 0.25, 0.04, 0.34), straight.head.tightBounds(), "head")
    }

    @Test
    fun testTurnGlyphs() {
        assertGlyph(Kind.TURN, Direction.SLIGHT_LEFT, listOf(-0.52, 0.085, 0.06, 1.085), 1.3, -0.2175 to 0.5725)
        assertGlyph(Kind.TURN, Direction.LEFT, listOf(-0.725, 0.085, 0.225, 1.085), 1.3, -0.32 to 0.655)
        assertGlyph(Kind.TURN, Direction.SHARP_LEFT, listOf(-0.626, 0.085, 0.3661, 1.085), 1.3, -0.2705 to 0.7256)
        // Right turns mirror the left ones.
        assertGlyph(Kind.TURN, Direction.SLIGHT_RIGHT, listOf(-0.085, 0.52, 0.06, 1.085), 1.3, 0.2175 to 0.5725)
        assertGlyph(Kind.TURN, Direction.RIGHT, listOf(-0.085, 0.725, 0.225, 1.085), 1.3, 0.32 to 0.655)
        assertGlyph(Kind.TURN, Direction.SHARP_RIGHT, listOf(-0.085, 0.626, 0.3661, 1.085), 1.3, 0.2705 to 0.7256)

        // The sharp turn's curve: its tight top is the apex (0.4511), not the control point (0.36).
        val sharp = ManeuverGlyph(Kind.TURN, Direction.SHARP_LEFT)
        assertRect(listOf(-0.3889, 0.0, 0.4511, 1.0), sharp.stem.tightBounds(), "sharp stem")
        assertRect(listOf(-0.601, -0.2121, 0.5721, 0.961), sharp.head.tightBounds(), "sharp head")
        val left = ManeuverGlyph(Kind.TURN, Direction.LEFT)
        assertRect(listOf(-0.4, 0.0, 0.5, 1.0), left.stem.tightBounds(), "left stem")
        assertRect(listOf(-0.7, -0.4, 0.25, 0.75), left.head.tightBounds(), "left head")
    }

    @Test
    fun testUTurnGlyphs() {
        // A U-turn loops left whatever drew it: the kind, or a turn's direction.
        for ((kind, direction) in listOf(Kind.UTURN to Direction.UTURN, Kind.UTURN to Direction.LEFT, Kind.TURN to Direction.UTURN)) {
            assertGlyph(kind, direction, listOf(-0.795, 0.085, 0.155, 1.085), 1.3, -0.355 to 0.62)
        }
        val uturn = ManeuverGlyph(Kind.UTURN, Direction.UTURN)
        assertRect(listOf(-0.52, 0.0, 0.24, 1.0), uturn.stem.tightBounds(), "uturn stem")
        assertRect(listOf(-0.77, -0.27, 0.62, 0.92), uturn.head.tightBounds(), "uturn head")
    }

    @Test
    fun testRoundaboutGlyphs() {
        // Straight across is the one glyph taller than the reference extent: it shrinks to fit.
        assertGlyph(Kind.ROUNDABOUT, Direction.STRAIGHT, listOf(-0.33, 0.365, -0.265, 1.085), 1.35, 0.0175 to 0.41)
        assertGlyph(Kind.ROUNDABOUT, Direction.SLIGHT_LEFT, listOf(-0.4917, 0.3649, -0.0717, 1.085), 1.3, -0.0634 to 0.5067)
        assertGlyph(Kind.ROUNDABOUT, Direction.LEFT, listOf(-0.685, 0.3644, 0.0551, 1.085), 1.3, -0.1603 to 0.5701)
        assertGlyph(Kind.ROUNDABOUT, Direction.SHARP_LEFT, listOf(-0.4917, 0.3647, 0.0556, 1.085), 1.3, -0.0635 to 0.5703)
        assertGlyph(Kind.ROUNDABOUT, Direction.SLIGHT_RIGHT, listOf(-0.33, 0.4917, -0.0717, 1.085), 1.3, 0.0808 to 0.5067)
        assertGlyph(Kind.ROUNDABOUT, Direction.RIGHT, listOf(-0.33, 0.685, 0.09, 1.085), 1.3, 0.1775 to 0.5875)
        assertGlyph(Kind.ROUNDABOUT, Direction.SHARP_RIGHT, listOf(-0.33, 0.4917, 0.09, 1.085), 1.3, 0.0808 to 0.5875)
        // A roundabout U-turn (-180) clamps to -135: the sharp-left exit.
        assertGlyph(Kind.ROUNDABOUT, Direction.UTURN, listOf(-0.4917, 0.3647, 0.0556, 1.085), 1.3, -0.0635 to 0.5703)

        val straight = ManeuverGlyph(Kind.ROUNDABOUT, Direction.STRAIGHT)
        assertRect(listOf(0.0, 0.28, 0.06, 1.0), straight.stem.tightBounds(), "roundabout stem")
        assertRect(listOf(-0.25, 0.25, -0.24, 0.06), straight.head.tightBounds(), "roundabout head")
        // The ring: the secondary line, around (0, 0.42) at 0.28.
        assertRect(listOf(-0.28, 0.28, 0.14, 0.7), straight.secondary.tightBounds(), "ring")
    }

    /** Every glyph shares the line weight: one scale for the reference extent, a smaller one only beyond it. */
    @Test
    fun testPlacementKeepsTheLineWeight() {
        val straight = ManeuverGlyph(Kind.DEPART, Direction.STRAIGHT).placement(44.0, 44.0)
        val sharp = ManeuverGlyph(Kind.TURN, Direction.SHARP_RIGHT).placement(44.0, 44.0)
        assertEquals(44.0 / 1.3, straight.scale, 1e-9)
        assertEquals(straight.scale, sharp.scale, 1e-9)
        assertEquals(44.0 / 1.35, ManeuverGlyph(Kind.ROUNDABOUT, Direction.STRAIGHT).placement(44.0, 44.0).scale, 1e-9)
        // Square and centred in a wider area: the glyph's centre lands on the area's.
        val wide = ManeuverGlyph(Kind.TURN, Direction.LEFT).placement(100.0, 44.0)
        assertEquals(44.0 / 1.3, wide.scale, 1e-9)
        val centre = wide.map(ManeuverGlyph(Kind.TURN, Direction.LEFT).bounds.center)
        assertEquals(50f, centre.x, 1e-4f)
        assertEquals(22f, centre.y, 1e-4f)
        // The fitted glyph stays inside its square.
        val glyph = ManeuverGlyph(Kind.ROUNDABOUT, Direction.LEFT)
        val placement = glyph.placement(44.0, 44.0)
        assertEquals(true, max(glyph.bounds.width, glyph.bounds.height) * placement.scale <= 44.0 + 1e-9)
    }
}
