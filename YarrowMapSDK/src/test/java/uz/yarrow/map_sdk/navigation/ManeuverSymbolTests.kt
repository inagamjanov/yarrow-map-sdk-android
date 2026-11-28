// A maneuver as plain values (Maneuver+Symbol): every kind / direction maps onto a symbol that
// points the way the drawn maneuver arrow does, and `shortInstruction` drops the street in each
// language. (The iOS check that each SF Symbol exists needs UIKit; on Android every kind and
// direction is checked to have a symbol in both tables instead.)

package uz.yarrow.map_sdk.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.Maneuver.Direction
import uz.yarrow.map_sdk.navigation.models.Maneuver.Kind

class ManeuverSymbolTests {

    private val street = "Sayxun shoh ko‘cha"

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    private fun maneuver(
        kind: Kind,
        direction: Direction = Direction.STRAIGHT,
        street: String? = null,
        stopNumber: Int? = null,
    ) = Maneuver(
        index = 1, kind = kind, direction = direction, street = street, serverInstruction = "",
        coordinate = SyntheticRoute.origin, distanceFromStart = 100.0, distance = 50.0, expectedTravelTime = 5.0,
        stopIndex = stopNumber?.let { it - 1 }, stopNumber = stopNumber,
    )

    @Test
    fun testEveryKindAndDirectionHasASymbol() {
        val sfSymbols = setOf(
            "arrow.up", "arrow.up.left", "arrow.turn.up.left", "arrow.down.left", "arrow.up.right",
            "arrow.turn.up.right", "arrow.down.right", "arrow.uturn.down", "arrow.counterclockwise",
            "mappin.and.ellipse", "flag.checkered",
        )
        val materialSymbols = setOf(
            "arrow_upward", "north_west", "turn_left", "south_west", "north_east", "turn_right",
            "south_east", "u_turn_left", "replay", "pin_drop", "sports_score",
        )
        for (kind in Kind.entries) {
            for (direction in Direction.entries) {
                val label = "$kind / $direction"
                assertTrue(label, Maneuver.symbolName(kind, direction) in sfSymbols)
                assertTrue(label, Maneuver.materialSymbolName(kind, direction) in materialSymbols)
            }
        }
    }

    @Test
    fun testSymbolsPointTheWay() {
        assertEquals("arrow.up", maneuver(Kind.DEPART).symbolName)
        assertEquals("arrow.up", maneuver(Kind.CONTINUE).symbolName)
        assertEquals("arrow.up", maneuver(Kind.TURN, Direction.STRAIGHT).symbolName)
        assertEquals("arrow.up.left", maneuver(Kind.TURN, Direction.SLIGHT_LEFT).symbolName)
        assertEquals("arrow.turn.up.left", maneuver(Kind.TURN, Direction.LEFT).symbolName)
        assertEquals("arrow.down.left", maneuver(Kind.TURN, Direction.SHARP_LEFT).symbolName)
        assertEquals("arrow.up.right", maneuver(Kind.TURN, Direction.SLIGHT_RIGHT).symbolName)
        assertEquals("arrow.turn.up.right", maneuver(Kind.TURN, Direction.RIGHT).symbolName)
        assertEquals("arrow.down.right", maneuver(Kind.TURN, Direction.SHARP_RIGHT).symbolName)
        // Right-hand traffic: U-turns loop left, roundabouts run counter-clockwise.
        assertEquals("arrow.uturn.down", maneuver(Kind.UTURN, Direction.UTURN).symbolName)
        assertEquals("arrow.uturn.down", maneuver(Kind.TURN, Direction.UTURN).symbolName)
        assertEquals("arrow.counterclockwise", maneuver(Kind.ROUNDABOUT, Direction.RIGHT).symbolName)
        assertEquals("mappin.and.ellipse", maneuver(Kind.WAYPOINT).symbolName)
        assertEquals("flag.checkered", maneuver(Kind.ARRIVE).symbolName)
    }

    @Test
    fun testMaterialSymbolsPointTheWay() {
        assertEquals("arrow_upward", maneuver(Kind.DEPART).materialSymbolName)
        assertEquals("arrow_upward", maneuver(Kind.TURN, Direction.STRAIGHT).materialSymbolName)
        assertEquals("north_west", maneuver(Kind.TURN, Direction.SLIGHT_LEFT).materialSymbolName)
        assertEquals("turn_left", maneuver(Kind.TURN, Direction.LEFT).materialSymbolName)
        assertEquals("south_west", maneuver(Kind.TURN, Direction.SHARP_LEFT).materialSymbolName)
        assertEquals("north_east", maneuver(Kind.TURN, Direction.SLIGHT_RIGHT).materialSymbolName)
        assertEquals("turn_right", maneuver(Kind.TURN, Direction.RIGHT).materialSymbolName)
        assertEquals("south_east", maneuver(Kind.TURN, Direction.SHARP_RIGHT).materialSymbolName)
        assertEquals("u_turn_left", maneuver(Kind.UTURN, Direction.UTURN).materialSymbolName)
        assertEquals("replay", maneuver(Kind.ROUNDABOUT, Direction.RIGHT).materialSymbolName)
        assertEquals("pin_drop", maneuver(Kind.WAYPOINT).materialSymbolName)
        assertEquals("sports_score", maneuver(Kind.ARRIVE).materialSymbolName)
    }

    @Test
    fun testShortInstructionDropsTheStreet() {
        val turn = maneuver(Kind.TURN, Direction.LEFT, street = street)
        assertEquals("Поверните налево", turn.shortInstruction)
        assertEquals("Chapga buriling", turn.shortInstruction(language = "uz"))
        assertEquals("Turn left", turn.shortInstruction(language = "en"))
        assertEquals("Turn left onto $street", turn.instruction(language = "en"))
        // A stop is named, not a street.
        assertEquals("Stopover 2", maneuver(Kind.WAYPOINT, street = street, stopNumber = 2).shortInstruction(language = "en"))
        // It follows the SDK language.
        YarrowMaps.language = "en"
        assertEquals("Turn left", turn.shortInstruction)
    }

    @Test
    fun testDirectionAnglesAndRawValues() {
        assertEquals(
            listOf(0.0, -45.0, -90.0, -135.0, 45.0, 90.0, 135.0, -180.0),
            Direction.entries.map { it.angle },
        )
        assertEquals(
            listOf("straight", "slightLeft", "left", "sharpLeft", "slightRight", "right", "sharpRight", "uturn"),
            Direction.entries.map { it.rawValue },
        )
        assertEquals(
            listOf("depart", "turn", "continue", "roundabout", "uturn", "waypoint", "arrive"),
            Kind.entries.map { it.rawValue },
        )
    }
}
