// A maneuver as plain values, for UI that cannot draw the SDK's maneuver icon: a widget, an
// ongoing notification, a watch app. `Maneuver.symbolName` is the SF Symbol the iOS SDK uses
// (for payloads shared with an iOS app); `Maneuver.materialSymbolName` is the closest Material
// Symbols icon. Right-hand traffic, like the drawn icon: a U-turn loops to the left and a
// roundabout is driven counter-clockwise.

package uz.yarrow.map_sdk.navigation.models

/** The symbol tables behind `Maneuver.symbolName` and `Maneuver.materialSymbolName`. */
internal object ManeuverSymbols {

    /** The kind decides first; the direction only matters for a turn. */
    fun sfSymbol(kind: Maneuver.Kind, direction: Maneuver.Direction): String = when (kind) {
        Maneuver.Kind.ARRIVE -> "flag.checkered"
        Maneuver.Kind.WAYPOINT -> "mappin.and.ellipse"
        Maneuver.Kind.UTURN -> "arrow.uturn.down"
        Maneuver.Kind.ROUNDABOUT -> "arrow.counterclockwise"
        Maneuver.Kind.DEPART, Maneuver.Kind.CONTINUE -> "arrow.up"
        Maneuver.Kind.TURN -> when (direction) {
            Maneuver.Direction.STRAIGHT -> "arrow.up"
            Maneuver.Direction.SLIGHT_LEFT -> "arrow.up.left"
            Maneuver.Direction.LEFT -> "arrow.turn.up.left"
            Maneuver.Direction.SHARP_LEFT -> "arrow.down.left"
            Maneuver.Direction.SLIGHT_RIGHT -> "arrow.up.right"
            Maneuver.Direction.RIGHT -> "arrow.turn.up.right"
            Maneuver.Direction.SHARP_RIGHT -> "arrow.down.right"
            Maneuver.Direction.UTURN -> "arrow.uturn.down"
        }
    }

    /** The Material Symbols counterpart of [sfSymbol], case for case. */
    fun materialSymbol(kind: Maneuver.Kind, direction: Maneuver.Direction): String = when (kind) {
        Maneuver.Kind.ARRIVE -> "sports_score"
        Maneuver.Kind.WAYPOINT -> "pin_drop"
        Maneuver.Kind.UTURN -> "u_turn_left"
        Maneuver.Kind.ROUNDABOUT -> "replay"
        Maneuver.Kind.DEPART, Maneuver.Kind.CONTINUE -> "arrow_upward"
        Maneuver.Kind.TURN -> when (direction) {
            Maneuver.Direction.STRAIGHT -> "arrow_upward"
            Maneuver.Direction.SLIGHT_LEFT -> "north_west"
            Maneuver.Direction.LEFT -> "turn_left"
            Maneuver.Direction.SHARP_LEFT -> "south_west"
            Maneuver.Direction.SLIGHT_RIGHT -> "north_east"
            Maneuver.Direction.RIGHT -> "turn_right"
            Maneuver.Direction.SHARP_RIGHT -> "south_east"
            Maneuver.Direction.UTURN -> "u_turn_left"
        }
    }
}
