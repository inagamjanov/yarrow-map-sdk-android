// Hex -> ARGB color int for markers, lines, polygons and zones. Internal; the public annotation
// API takes hex strings, so callers never need this directly. Port of the iOS SDK's
// `UIColor(hex:opacity:)` (Support/Color+Hex.swift), malformed input included.

package uz.yarrow.map_sdk.support

import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

/**
 * Parses a `#RGB`, `#RRGGBB`, or `#RRGGBBAA` hex string into an Android ARGB color int.
 *
 * The alpha channel always comes from [opacity] (0..1); an `#RRGGBBAA` string's trailing alpha
 * byte is ignored, same as on iOS where opacity is controlled per-layer. Any other length renders
 * white.
 */
internal fun colorFromHex(hex: String, opacity: Double = 1.0): Int {
    val (r, g, b) = hexComponents(hex)
    val alpha = (max(0.0, min(1.0, opacity)) * 255.0).toInt()
    return Color.argb(alpha, r, g, b)
}

/**
 * The red, green and blue bytes (0..255) of a hex color, read the way iOS reads them:
 * non-alphanumeric characters are trimmed from both ends (`#`, spaces), the leading hex digits are
 * scanned (an optional `0x` prefix allowed; no digits reads as 0), and the trimmed length picks
 * the format. Pure Kotlin, so it is testable on the JVM.
 */
internal fun hexComponents(hex: String): Triple<Int, Int, Int> {
    val trimmed = hex.trim { !it.isLetterOrDigit() }
    val value = scanHex(trimmed)
    return when (trimmed.length) {
        3 -> Triple(
            ((value shr 8 and 0xF) * 17).toInt(),
            ((value shr 4 and 0xF) * 17).toInt(),
            ((value and 0xF) * 17).toInt(),
        )
        6 -> Triple((value shr 16 and 0xFF).toInt(), (value shr 8 and 0xFF).toInt(), (value and 0xFF).toInt())
        8 -> Triple((value shr 24 and 0xFF).toInt(), (value shr 16 and 0xFF).toInt(), (value shr 8 and 0xFF).toInt())
        else -> Triple(255, 255, 255)
    }
}

/** Foundation's `Scanner.scanHexInt64`: the leading hex digits (after an optional `0x`), or 0. */
private fun scanHex(text: String): Long {
    var index = 0
    if (text.length >= 2 && text[0] == '0' && (text[1] == 'x' || text[1] == 'X')) index = 2
    var value = 0L
    var digits = 0
    while (index < text.length && digits < 16) {
        val digit = Character.digit(text[index], 16)
        if (digit < 0) break
        value = (value shl 4) or digit.toLong()
        digits++
        index++
    }
    return value
}
