// One turn-by-turn maneuver of a NavigationRoute: what to do (kind + direction), onto which
// street, and where on the route it happens. Built from the routing response's RouteSteps, which
// carry text and distances but no location: NavigationRoute places each one on the polyline by
// accumulating the step distances.

package uz.yarrow.map_sdk.navigation.models

import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.RouteStep
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer

data class Maneuver(
    /** Position in `NavigationRoute.maneuvers`. */
    val index: Int,
    val kind: Kind,
    val direction: Direction,
    /** The street the maneuver leads onto, or `null` when the road is unnamed. */
    val street: String?,
    /**
     * The backend's own instruction text, unmodified. It can contain placeholder street names
     * (e.g. "the road") and mixed languages, so UI should prefer [instruction].
     */
    val serverInstruction: String,
    /** Where on the route the maneuver happens. */
    val coordinate: Coordinate,
    /** Metres from the start of the route to the maneuver point. */
    val distanceFromStart: Double,
    /** Length of the stretch that follows the maneuver (up to the next one), in metres. */
    val distance: Double,
    /** Expected travel time of that stretch, in seconds. */
    val expectedTravelTime: Double,
    /**
     * For a [Kind.WAYPOINT] maneuver, the stop it reaches: its index in `NavigationRoute.stops`.
     * `null` for every other kind.
     */
    val stopIndex: Int? = null,
    /**
     * The stop's number as instructions say it ("Промежуточная точка 2"): `stopIndex + 1` when
     * the trip has several stops, `null` when it has just one (or for any other kind).
     */
    val stopNumber: Int? = null,
) {

    /** What the maneuver asks the user to do. [rawValue] is the iOS SDK's raw value. */
    enum class Kind(val rawValue: String) {
        /** Leave the origin (always the first maneuver). */
        DEPART("depart"),

        /** Turn at an intersection; [Maneuver.direction] tells which way. */
        TURN("turn"),

        /** Keep going along the road ([Maneuver.direction] is [Direction.STRAIGHT]). */
        CONTINUE("continue"),

        /** Enter a roundabout. */
        ROUNDABOUT("roundabout"),

        /** Turn around. */
        UTURN("uturn"),

        /**
         * Reach an intermediate stop of a multi-stop route and drive on from it
         * ([Maneuver.stopIndex] tells which stop). The trip continues; only [ARRIVE] ends it.
         */
        WAYPOINT("waypoint"),

        /** Reach the destination (always the last maneuver). */
        ARRIVE("arrive"),
    }

    /**
     * Which way the maneuver turns. [angle] is the turn angle in degrees: negative is left,
     * positive is right, 0 is straight ahead (it drives the maneuver arrow drawing).
     */
    enum class Direction(val rawValue: String, val angle: Double) {
        STRAIGHT("straight", 0.0),
        SLIGHT_LEFT("slightLeft", -45.0),
        LEFT("left", -90.0),
        SHARP_LEFT("sharpLeft", -135.0),
        SLIGHT_RIGHT("slightRight", 45.0),
        RIGHT("right", 90.0),
        SHARP_RIGHT("sharpRight", 135.0),
        UTURN("uturn", -180.0),
    }

    /** The same as [index]: a maneuver is identified by its position in the route. */
    val id: Int
        get() = index

    /**
     * The SDK-generated instruction in the current `YarrowMaps.language`, e.g.
     * "Поверните налево на Sayxun shoh ko‘cha".
     */
    val instruction: String
        get() = instruction(language = null)

    /** The SDK-generated instruction in a specific language ("ru" / "uz" / "en"); `null` uses `YarrowMaps.language`. */
    fun instruction(language: String?): String = NavigationLocalizer(language).instruction(this)

    /**
     * The instruction without the street, in the current `YarrowMaps.language`, e.g.
     * "Поверните налево": for a line under the street name, or a compact "Then ..." hint. An
     * intermediate stop is named ("Промежуточная точка 2").
     */
    val shortInstruction: String
        get() = shortInstruction(language = null)

    /** The instruction without the street in a specific language ("ru" / "uz" / "en"); `null` uses `YarrowMaps.language`. */
    fun shortInstruction(language: String?): String = NavigationLocalizer(language).shortInstruction(this)

    /**
     * The SF Symbol name the iOS SDK uses for this maneuver, e.g. "arrow.turn.up.left". Kept for
     * parity (a shared Live Activity / widget payload); see [materialSymbolName] for Android.
     */
    val symbolName: String
        get() = symbolName(kind, direction)

    /**
     * The Material Symbols name closest to this maneuver's arrow, e.g. "turn_left": for UI that
     * cannot draw the SDK's maneuver icon, such as a notification or a widget.
     */
    val materialSymbolName: String
        get() = materialSymbolName(kind, direction)

    /** This maneuver with a new position in the list, stretch length or travel time. */
    internal fun with(index: Int? = null, distance: Double? = null, expectedTravelTime: Double? = null): Maneuver =
        copy(
            index = index ?: this.index,
            distance = distance ?: this.distance,
            expectedTravelTime = expectedTravelTime ?: this.expectedTravelTime,
        )

    companion object {

        /**
         * The SF Symbol name for a maneuver kind and direction (right-hand traffic: a U-turn
         * loops left, a roundabout runs counter-clockwise):
         *
         * | Maneuver | Symbol |
         * |---|---|
         * | depart, continue, straight | `arrow.up` |
         * | slight left / right | `arrow.up.left` / `arrow.up.right` |
         * | left / right | `arrow.turn.up.left` / `arrow.turn.up.right` |
         * | sharp left / right | `arrow.down.left` / `arrow.down.right` |
         * | U-turn | `arrow.uturn.down` |
         * | roundabout | `arrow.counterclockwise` |
         * | intermediate stop | `mappin.and.ellipse` |
         * | arrival | `flag.checkered` |
         */
        @JvmStatic
        fun symbolName(kind: Kind, direction: Direction): String = ManeuverSymbols.sfSymbol(kind, direction)

        /**
         * The Material Symbols name for a maneuver kind and direction (right-hand traffic, like
         * [symbolName]):
         *
         * | Maneuver | Symbol |
         * |---|---|
         * | depart, continue, straight | `arrow_upward` |
         * | slight left / right | `north_west` / `north_east` |
         * | left / right | `turn_left` / `turn_right` |
         * | sharp left / right | `south_west` / `south_east` |
         * | U-turn | `u_turn_left` |
         * | roundabout | `replay` (counter-clockwise) |
         * | intermediate stop | `pin_drop` |
         * | arrival | `sports_score` |
         */
        @JvmStatic
        fun materialSymbolName(kind: Kind, direction: Direction): String = ManeuverSymbols.materialSymbol(kind, direction)

        // --- Parsing backend steps ---

        /**
         * Maps a backend step's modifier onto a kind and direction. `modifier_key` is the stable
         * English token ("left", "slight right", "straight"); `modifier` is the same token on the
         * gateway but localized on the legacy GIS host ("налево"), and is only a fallback.
         */
        internal fun parse(modifierKey: String, modifier: String): Pair<Kind, Direction> {
            val key = normalizeToken(modifierKey.ifEmpty { modifier })

            // The stop marker RoutingManager puts into a merged multi-stop route.
            if (key == RouteStep.WAYPOINT_MODIFIER_KEY) return Kind.WAYPOINT to Direction.STRAIGHT

            if ("uturn" in key || "u turn" in key || "разворот" in key || "qayril" in key) {
                return Kind.UTURN to Direction.UTURN
            }
            if ("roundabout" in key || "rotary" in key || "кругов" in key || "aylanma" in key) {
                return Kind.ROUNDABOUT to (turnDirection(key) ?: Direction.STRAIGHT)
            }
            turnDirection(key)?.let { return Kind.TURN to it }
            // "straight", "move", "continue", "прямо", "depart", or no modifier at all.
            return Kind.CONTINUE to Direction.STRAIGHT
        }

        /** The left/right family of a normalised modifier, with its slight / sharp grade. */
        private fun turnDirection(key: String): Direction? {
            val isLeft = "left" in key || "налево" in key || "левее" in key || "лево" in key || "chap" in key
            val isRight = "right" in key || "направо" in key || "правее" in key || "право" in key || "o'ng" in key
            if (!isLeft && !isRight) return null
            val isSlight = "slight" in key || "keep" in key || "bear" in key || "плавно" in key ||
                "слегка" in key || "держитесь" in key || "левее" in key || "правее" in key || "yengil" in key
            val isSharp = "sharp" in key || "резко" in key || "keskin" in key
            if (isLeft) {
                return if (isSharp) Direction.SHARP_LEFT else if (isSlight) Direction.SLIGHT_LEFT else Direction.LEFT
            }
            return if (isSharp) Direction.SHARP_RIGHT else if (isSlight) Direction.SLIGHT_RIGHT else Direction.RIGHT
        }

        private fun normalizeToken(raw: String): String = raw.lowercase()
            .replace("_", " ")
            .replace("-", " ")
            .replace("‘", "'")
            .replace("’", "'")
            .replace("ʻ", "'")
            .replace("ʼ", "'")
            .trim()

        /** Placeholders the routing engine emits for unnamed roads (compared lowercased). */
        private val streetPlaceholders = setOf(
            "the road", "road", "unnamed road", "улице", "улица", "дорога", "дороге",
            "yo'l", "yo‘l", "ko'cha", "ko‘cha",
        )

        /**
         * The backend's `to_street`, or `null` when it is empty or one of the placeholders the
         * routing engine emits for unnamed roads.
         */
        internal fun cleanStreet(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return if (trimmed.lowercase() in streetPlaceholders) null else trimmed
        }
    }
}
