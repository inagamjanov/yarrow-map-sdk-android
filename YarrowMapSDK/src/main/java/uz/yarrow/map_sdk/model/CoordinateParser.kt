// A point typed into a search field instead of a name. Search boxes (the host app's home search,
// a route planner's point picker) offer the point itself when the text is one, rather than
// searching its digits as words.

package uz.yarrow.map_sdk.model

import uz.yarrow.map_sdk.support.cFixed
import uz.yarrow.map_sdk.support.swiftDouble
import uz.yarrow.map_sdk.support.swiftTrim
import kotlin.math.abs

/**
 * Reads a typed coordinate: "41.3111, 69.2797", "41.3111 69.2797", "41,3111 69,2797" (decimal
 * commas), "N41.3111 E69.2797", "N 41.3 E 69.2" or degrees-minutes-seconds `41°18'40"N 69°16'47"E`
 * (also with ″ ′ and the Cyrillic С/Ю/В/З of с.ш. / ю.ш. / в.д. / з.д.). Latitude first, as the
 * Yarrow web app's route planner reads it, unless the hemisphere letters say otherwise.
 *
 * Something must mark the text as a coordinate: a decimal fraction, a ° (or minutes / seconds),
 * or hemisphere letters on BOTH halves, one per axis. Two bare integers ("12 5") are more likely a
 * house and a flat, and a single letter isn't enough either: in Russian "25в 3" and "5 с 2" (дом 5,
 * строение 2) are addresses, not 25° E and 2° N.
 *
 * ```kotlin
 * CoordinateParser.parse(searchText)?.let { point ->
 *     // offer "Координаты ${CoordinateParser.display(point)}" instead of searching
 * }
 * ```
 */
object CoordinateParser {

    /**
     * The point [text] spells out, or `null` when it isn't one (or lies outside ±90 / ±180).
     * Cheap enough to run on every keystroke of a search field.
     */
    fun parse(text: String): Coordinate? {
        val trimmed = text.swiftTrim()
        // Cheap exits first: this runs on every keystroke of the search field.
        if (trimmed.length !in 3..80 || trimmed.none { it.isDigit() }) return null
        var s = normalized(trimmed)
        if (!s.contains('.')) rewriteDecimalCommas(s)?.let { s = it }
        val match = PAIR.find(s) ?: return null
        val group = { index: Int -> match.groups[index]?.value }
        val first = Component.from(group, 1) ?: return null
        val second = Component.from(group, 1 + Component.GROUP_COUNT) ?: return null
        // Hemisphere letters mark a coordinate only in pairs: one alone is a building letter.
        val lettered = first.hemisphere != null && second.hemisphere != null
        if (!(first.isMarked || second.isMarked || lettered)) return null

        var lat = first
        var lng = second
        if (first.hemisphere == 'E' || first.hemisphere == 'W' || second.hemisphere == 'N' || second.hemisphere == 'S') {
            lat = second   // written longitude first
            lng = first
        }
        // Both on one axis ("41N 69S") isn't a point.
        val a = lat.hemisphere
        val b = lng.hemisphere
        if (a != null && b != null && (a in "NS") == (b in "NS")) return null
        val latitude = lat.value
        val longitude = lng.value
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        return Coordinate(latitude, longitude)
    }

    /** "41.31110, 69.27970": five decimals (about a metre), always with a dot. */
    fun display(coordinate: Coordinate): String =
        cFixed(coordinate.latitude, 5) + ", " + cFixed(coordinate.longitude, 5)

    /**
     * One half of the pair: sign and degrees, optional ° / minutes / seconds, and a hemisphere
     * letter before OR after it.
     */
    private class Component(
        val magnitude: Double,
        val negative: Boolean,
        val hemisphere: Char?,
        /**
         * A fraction or a ° (minutes and seconds included) says it's a coordinate. A hemisphere
         * letter only does so together with the other half's (see [parse]).
         */
        val isMarked: Boolean,
    ) {
        /** A hemisphere letter wins over a sign ("-41 S" is still south). */
        val value: Double
            get() = hemisphere?.let { if (it in "SW") -magnitude else magnitude } ?: if (negative) -magnitude else magnitude

        companion object {
            /**
             * Groups per half in [PAIR]: prefix letter, the four `core` groups of the prefixed
             * branch, the four of the unprefixed one, suffix letter.
             */
            const val GROUP_COUNT = 10

            fun from(group: (Int) -> String?, start: Int): Component? {
                // Only one branch of the half matched: its core sits at +1...+4 (prefixed) or +5...+8.
                val core = if (group(start + 1) != null) start + 1 else start + 5
                val raw = group(core) ?: return null
                val degrees = swiftDouble(raw) ?: return null
                val minutes = group(core + 2)?.let { swiftDouble(it) } ?: 0.0
                val seconds = group(core + 3)?.let { swiftDouble(it) } ?: 0.0
                if (minutes >= 60 || seconds >= 60) return null
                return Component(
                    magnitude = abs(degrees) + minutes / 60 + seconds / 3600,
                    negative = raw.startsWith("-"),
                    hemisphere = (group(start) ?: group(start + 9))?.firstOrNull(),
                    isMarked = raw.contains('.') || group(core + 1) != null || group(core + 2) != null ||
                        group(core + 3) != null,
                )
            }
        }
    }

    /**
     * Typographic quotes, primes, degree look-alikes and minus signs as the pattern's ASCII; upper
     * case; Cyrillic hemisphere letters (с.ш. / ю.ш. / в.д. / з.д. written as bare letters) as N/S/E/W.
     */
    private fun normalized(text: String): String {
        var s = text.uppercase()
        for ((from, to) in REPLACEMENTS) s = s.replace(from, to)
        return s
    }

    /** "41,3111 69,2797" / "41,3111, 69,2797" / "41,3111; 69,2797" become "41.3111 69.2797". */
    private fun rewriteDecimalCommas(s: String): String? {
        val m = DECIMAL_COMMA_PAIR.find(s) ?: return null
        val parts = (1..4).mapNotNull { m.groups[it]?.value }
        if (parts.size != 4) return null
        return "${parts[0]}.${parts[1]} ${parts[2]}.${parts[3]}"
    }

    private val REPLACEMENTS = listOf(
        "″" to "\"", "”" to "\"", "“" to "\"", "„" to "\"", "''" to "\"", "′" to "'", "’" to "'",
        "‘" to "'", "`" to "'", "´" to "'", "º" to "°", "˚" to "°", "−" to "-", "–" to "-", "—" to "-",
        "С" to "N", "Ю" to "S", "В" to "E", "З" to "W",
    )

    // Compiled once: `parse` runs per keystroke. `WS` spells ICU's `\s` (iOS's regex engine), which
    // includes every Unicode space separator, so the JVM and the device match the same text.
    private const val WS = "[\\t\\n\\f\\r\\p{Z}]"

    /** Degrees, °, minutes ('), seconds ("). */
    private const val CORE = "([+-]?[0-9]{1,3}(?:\\.[0-9]+)?)" + WS + "*(°)?(?:" + WS + "*([0-9]{1,2}(?:\\.[0-9]+)?)" +
        WS + "*')?(?:" + WS + "*([0-9]{1,2}(?:\\.[0-9]+)?)" + WS + "*\")?"

    /**
     * The letter goes before OR after the degrees, never both: spelled as two branches (not two
     * optional letters) so the engine backtracks to the right split. In "N 41.3 E 69.2" the E could
     * otherwise be taken as the first half's suffix, leaving that half with two letters.
     */
    private const val HALF = "(?:([NSEW])" + WS + "*" + CORE + "|" + CORE + "(?:" + WS + "*([NSEW]))?)"

    private val PAIR = Regex("^" + HALF + "(?:" + WS + "*[,;]" + WS + "*|" + WS + "+)" + HALF + "$")

    private val DECIMAL_COMMA_PAIR =
        Regex("^([+-]?[0-9]{1,3}),([0-9]+)(?:" + WS + "*;" + WS + "*|,?" + WS + "+)([+-]?[0-9]{1,3}),([0-9]+)$")
}
