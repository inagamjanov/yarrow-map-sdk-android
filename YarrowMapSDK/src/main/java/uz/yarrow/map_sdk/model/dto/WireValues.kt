// Scalar readers shared by the tolerant map-service and transit decoders: exact integers from JSON
// numbers or numeric strings (the gateway relays protobuf int64 values as strings), finite
// doubles, and the conversion of free-form JsonValue trees into values ApiRequest.sortedJsonBody
// can encode. The string grammars follow Swift's Int(String) / Double(String), which the iOS
// decoders use, so both SDKs accept the same spellings.

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import uz.yarrow.map_sdk.support.JsonValue
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.abs
import kotlin.math.floor

internal object WireValues {

    private val integerText = Regex("^[+-]?[0-9]+$")
    private val decimalText = Regex("^[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?$")

    /** The largest magnitude a Double holds every integer up to (2^53). */
    private const val EXACT_DOUBLE_LIMIT = 9_007_199_254_740_992.0

    /** The primitive under [element] when it is a JSON number. */
    fun number(element: JsonElement?): JsonPrimitive? =
        element?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf { it.isNumber }

    /** The primitive under [element] when it is a JSON string. */
    fun string(element: JsonElement?): String? =
        element?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf { it.isString }?.asString

    /** The primitive under [element] when it is a JSON boolean. */
    fun boolean(element: JsonElement?): Boolean? =
        element?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.takeIf { it.isBoolean }?.asBoolean

    /** A JSON number that is a whole value within `Long` (`5`, `5.0`, `1e3`), or `null`. */
    fun exactLong(number: JsonPrimitive): Long? {
        val text = number.asString
        text.toLongOrNull()?.let { return it }
        val decimal = runCatching { BigDecimal(text) }.getOrNull() ?: return null
        return runCatching { decimal.longValueExact() }.getOrNull()
    }

    /** A JSON number that is a whole value within `Int`, or `null`. */
    fun exactInt(number: JsonPrimitive): Int? =
        exactLong(number)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    /** A finite JSON number, or `null` (`1e999` overflows to infinity and is rejected). */
    fun finiteDouble(number: JsonPrimitive): Double? =
        runCatching { number.asDouble }.getOrNull()?.takeIf { it.isFinite() }

    /** Swift `Int(String)`: an optional sign and ASCII digits, nothing else. */
    fun parseLong(text: String): Long? = if (integerText.matches(text)) text.toLongOrNull() else null

    /** [parseLong] within `Int`. */
    fun parseInt(text: String): Int? = parseLong(text)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    /** Swift `Double(String)` for decimal notation, finite values only (`"nan"`, `"inf"` are not). */
    fun parseFiniteDouble(text: String): Double? =
        if (decimalText.matches(text)) text.toDoubleOrNull()?.takeIf { it.isFinite() } else null

    /** Trims spaces and tabs (Swift `.whitespaces`), keeping line breaks. */
    fun trimSpaces(text: String): String = text.trim { it == '\t' || Character.isSpaceChar(it) }

    /** Rounds half away from zero, like Swift's `rounded()`. */
    fun roundHalfAwayFromZero(value: Double): Double =
        if (value >= 0) floor(value + 0.5) else -floor(-value + 0.5)

    /** Epoch seconds (fractional) as an [Instant]. */
    fun instantOfSeconds(seconds: Double): Instant {
        val whole = floor(seconds)
        val nanos = ((seconds - whole) * 1_000_000_000.0).toLong().coerceIn(0L, 999_999_999L)
        return Instant.ofEpochSecond(whole.toLong(), nanos)
    }

    /** Up to nine fraction digits (`"123456"`) as nanoseconds. */
    fun fractionNanos(digits: String): Long {
        val ascii = digits.filter { it in '0'..'9' }
        if (ascii.isEmpty()) return 0
        return ascii.take(9).padEnd(9, '0').toLong()
    }

    /**
     * A wire value for [uz.yarrow.map_sdk.core.ApiRequest.sortedJsonBody]: whole numbers become
     * `Long` so they are written as integers (`2`, not `2.0`), the way iOS's encoder writes them.
     * `JsonValue.Null` becomes an explicit JSON `null`, as iOS encodes `JSONValue.null`. NaN and
     * infinity stay `Double` so the encoder rejects them with `YarrowError.Unsupported`.
     */
    fun wire(value: JsonValue): Any? = when (value) {
        JsonValue.Null -> com.google.gson.JsonNull.INSTANCE
        is JsonValue.Bool -> value.value
        is JsonValue.Num -> value.value.let { number ->
            if (number.isFinite() && number == floor(number) && abs(number) < EXACT_DOUBLE_LIMIT) number.toLong() else number
        }
        is JsonValue.Str -> value.value
        is JsonValue.Arr -> value.value.map { wire(it) }
        is JsonValue.Obj -> value.value.mapValues { wire(it.value) }
    }
}
