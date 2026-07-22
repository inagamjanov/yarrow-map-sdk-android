//
//  ColorHex.kt
//  YarrowMapSDK
//
//  Hex → ARGB color int, used to colour markers, lines, polygons and zones. Internal — the public
//  annotation API takes hex strings, so callers never need this directly.
//

package uz.yarrow.map_sdk.support

import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

/**
 * Parses a `#RGB`, `#RRGGBB`, or `#RRGGBBAA` hex string into an Android ARGB color int.
 *
 * The alpha channel always comes from [opacity] (0…1); an `#RRGGBBAA` string's trailing alpha byte
 * is ignored, matching the SDK's iOS behaviour where opacity is controlled per-layer.
 */
internal fun colorFromHex(hex: String, opacity: Double = 1.0): Int {
    val cleaned = hex.trim().trimStart('#').filter { it.isLetterOrDigit() }
    val value = cleaned.toLongOrNull(16) ?: 0xFFFFFFL
    val alpha = (max(0.0, min(1.0, opacity)) * 255.0).toInt()

    val r: Int
    val g: Int
    val b: Int
    when (cleaned.length) {
        3 -> {
            r = ((value shr 8 and 0xF) * 17).toInt()
            g = ((value shr 4 and 0xF) * 17).toInt()
            b = ((value and 0xF) * 17).toInt()
        }
        6 -> {
            r = (value shr 16 and 0xFF).toInt()
            g = (value shr 8 and 0xFF).toInt()
            b = (value and 0xFF).toInt()
        }
        8 -> {
            r = (value shr 24 and 0xFF).toInt()
            g = (value shr 16 and 0xFF).toInt()
            b = (value shr 8 and 0xFF).toInt()
        }
        else -> {
            r = 255; g = 255; b = 255
        }
    }
    return Color.argb(alpha, r, g, b)
}
