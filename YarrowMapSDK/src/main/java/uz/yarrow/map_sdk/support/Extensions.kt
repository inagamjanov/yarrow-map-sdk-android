// Small internal helpers (bounds-checked list indexing, bitmap resizing, Foundation-compatible
// text and number parsing, the SDK language) plus YarrowResult, the completion-handler side of
// the service API.
//
// The text helpers reproduce the Foundation behaviour the iOS parsers rely on, so tolerant
// decoding, link parsing and coordinate parsing answer the same on both platforms: Swift's
// `.whitespacesAndNewlines` trimming, `Int(String)` / `Double(String)` (strict: ASCII digits, no
// surrounding whitespace, no `d` / `f` suffix), C `%.Nf` formatting and `removingPercentEncoding`.

package uz.yarrow.map_sdk.support

import android.graphics.Bitmap
import uz.yarrow.map_sdk.core.YarrowMaps
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.abs
import kotlin.math.floor

/** Bounds-checked list access; `null` instead of an out-of-range crash. */
internal fun <T> List<T>.getOrNullAt(index: Int): T? = if (index in indices) this[index] else null

/** Returns a copy of the bitmap scaled to [width] x [height]. */
internal fun Bitmap.resizedTo(width: Int, height: Int): Bitmap =
    Bitmap.createScaledBitmap(this, width, height, true)

/**
 * Result of a service call in the callback-style API: [Success] with a value or [Failure] with
 * a [uz.yarrow.map_sdk.core.YarrowError]. Mirrors the suspend API for callers that prefer
 * completion handlers.
 */
sealed class YarrowResult<out T> {
    data class Success<T>(val value: T) : YarrowResult<T>()
    data class Failure(val error: uz.yarrow.map_sdk.core.YarrowError) : YarrowResult<Nothing>()

    inline fun onSuccess(action: (T) -> Unit): YarrowResult<T> {
        if (this is Success) action(value)
        return this
    }

    inline fun onFailure(action: (uz.yarrow.map_sdk.core.YarrowError) -> Unit): YarrowResult<T> {
        if (this is Failure) action(error)
        return this
    }
}

// --- SDK language ---

/** The languages the SDK's own strings come in. */
internal enum class SdkLanguage(val code: String) {
    RU("ru"), UZ("uz"), EN("en");

    companion object {
        /**
         * Resolves "ru", "ru-RU", "uz_Latn", "en-GB", ... onto a supported language; `null` uses
         * `YarrowMaps.language`. Unknown languages fall back to Russian, the SDK default.
         */
        fun resolve(code: String?): SdkLanguage {
            val prefix = (code ?: YarrowMaps.language).lowercase().take(2)
            return entries.firstOrNull { it.code == prefix } ?: RU
        }
    }
}

// --- Characters and trimming ---

internal val Char.isAsciiDigit: Boolean get() = this in '0'..'9'

internal val Char.isAsciiLetterOrDigit: Boolean
    get() = isAsciiDigit || this in 'a'..'z' || this in 'A'..'Z'

/** Swift `.whitespaces`: tab and the Unicode space separators (NBSP included); not newlines. */
internal fun Char.isSwiftWhitespace(): Boolean =
    this == '\t' || Character.getType(this) == Character.SPACE_SEPARATOR.toInt()

/** Swift `.whitespacesAndNewlines`: tab...CR, NEL and the Unicode space, line and paragraph separators. */
internal fun Char.isSwiftWhitespaceOrNewline(): Boolean {
    if (this in '\u0009'..'\u000D' || this == '\u0085') return true
    val type = Character.getType(this)
    return type == Character.SPACE_SEPARATOR.toInt() ||
        type == Character.LINE_SEPARATOR.toInt() ||
        type == Character.PARAGRAPH_SEPARATOR.toInt()
}

/** `trimmingCharacters(in: .whitespacesAndNewlines)`. */
internal fun String.swiftTrim(): String = trim { it.isSwiftWhitespaceOrNewline() }

/** `trimmingCharacters(in: .whitespaces)`: keeps newlines. */
internal fun String.swiftTrimWhitespaces(): String = trim { it.isSwiftWhitespace() }

// --- Numbers ---

private val SWIFT_INT = Regex("^[+-]?[0-9]+$")
private val SWIFT_DECIMAL = Regex("^[+-]?(?:[0-9]+\\.?[0-9]*|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?$")
private val SWIFT_HEX = Regex("^[+-]?0[xX](?:[0-9a-fA-F]+\\.?[0-9a-fA-F]*|\\.[0-9a-fA-F]+)(?:[pP][+-]?[0-9]+)?$")

/** Swift `Int(String)`: an optional sign and ASCII digits, within `Int`; no whitespace. */
internal fun swiftInt(text: String): Int? = if (SWIFT_INT.matches(text)) text.toIntOrNull() else null

/**
 * Swift `Double(String)`: a decimal or hexadecimal literal, or inf / infinity / nan, with no
 * surrounding whitespace and no `d` / `f` suffix (both of which `toDouble()` accepts).
 */
internal fun swiftDouble(text: String): Double? {
    if (SWIFT_DECIMAL.matches(text)) return text.toDoubleOrNull()
    val negative = text.startsWith("-")
    when (text.removePrefix("+").removePrefix("-").lowercase()) {
        "inf", "infinity" -> return if (negative) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
        "nan" -> return Double.NaN
    }
    if (SWIFT_HEX.matches(text)) {
        val literal = if (text.contains('p') || text.contains('P')) text else text + "p0"
        return runCatching { java.lang.Double.parseDouble(literal) }.getOrNull()
    }
    return null
}

/** A whole number within `Int` (Swift `Int(exactly:)`); `null` for fractions, non-finite and out-of-range values. */
internal fun Double.exactInt(): Int? =
    if (isFinite() && this == floor(this) && this >= Int.MIN_VALUE && this <= Int.MAX_VALUE) toInt() else null

/** A whole number within `Long` (Swift's 64-bit `Int(exactly:)`); `null` otherwise. */
internal fun Double.exactLong(): Long? =
    if (isFinite() && this == floor(this) && abs(this) < 9.223372036854775E18) toLong() else null

/**
 * C `printf("%.Nf")`: the exact binary value rounded half-even, a `.` decimal point whatever the
 * locale, and a `-` for negative values that round to zero (C prints "-0.000000").
 */
internal fun cFixed(value: Double, digits: Int): String {
    if (value.isNaN()) return "nan"
    if (value.isInfinite()) return if (value > 0) "inf" else "-inf"
    val body = BigDecimal(abs(value)).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()
    val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
    return if (negative) "-$body" else body
}

// --- Percent encoding ---

/**
 * Swift `removingPercentEncoding`: `%XX` escapes decoded as UTF-8. `null` when a `%` is not
 * followed by two hex digits or the bytes are not valid UTF-8. `+` is left as it is.
 */
internal fun percentDecodeOrNull(text: String): String? {
    if ('%' !in text) return text
    val bytes = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        if (text[i] == '%') {
            if (i + 2 >= text.length || !text[i + 1].isHexDigit() || !text[i + 2].isHexDigit()) return null
            bytes.write(Character.digit(text[i + 1], 16) * 16 + Character.digit(text[i + 2], 16))
            i += 3
        } else {
            // The literal run up to the next escape, as UTF-8.
            var end = i
            while (end < text.length && text[end] != '%') end++
            val run = text.substring(i, end).toByteArray(Charsets.UTF_8)
            bytes.write(run, 0, run.size)
            i = end
        }
    }
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    } catch (e: CharacterCodingException) {
        null
    }
}

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

private const val HEX_DIGITS = "0123456789ABCDEF"

/** Percent-encodes, as UTF-8 with uppercase hex, every byte that is not an ASCII character [keep] accepts. */
internal fun percentEncode(text: String, keep: (Char) -> Boolean): String {
    val out = StringBuilder(text.length)
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        val value = byte.toInt() and 0xFF
        val char = value.toChar()
        if (value < 0x80 && keep(char)) {
            out.append(char)
        } else {
            out.append('%').append(HEX_DIGITS[value shr 4]).append(HEX_DIGITS[value and 0xF])
        }
    }
    return out.toString()
}
