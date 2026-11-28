// The Foundation-compatible helpers the search slice's parsers rely on (support/Extensions.kt,
// support/JsonValue.kt): strict JSON text, Swift number parsing, C fixed-point formatting and
// percent decoding. Android-only: iOS gets these from Foundation.

package uz.yarrow.map_sdk.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.cFixed
import uz.yarrow.map_sdk.support.percentDecodeOrNull
import uz.yarrow.map_sdk.support.swiftDouble
import uz.yarrow.map_sdk.support.swiftInt
import uz.yarrow.map_sdk.support.swiftTrim

class SearchSupportTest {

    @Test
    fun jsonTextIsReadStrictly() {
        assertEquals(JsonValue.Obj(mapOf("a" to JsonValue.Num(1.0))), JsonValue.parse("""{"a":1}"""))
        assertEquals(JsonValue.Arr(listOf(JsonValue.Str("x"))), JsonValue.parse(""" ["x"] """))
        assertEquals(JsonValue.Null, JsonValue.parse("null"))
        assertNull("unquoted names", JsonValue.parse("{a:1}"))
        assertNull("trailing text", JsonValue.parse("""{"a":1} x"""))
        assertNull("not JSON", JsonValue.parse("not json"))
        assertNull("an empty text is not a value", JsonValue.parse(""))
        assertNull(JsonValue.parse("  \n"))
    }

    @Test
    fun intValueIsAWholeNumberThatFits() {
        assertEquals(12, JsonValue.Num(12.0).intValue)
        assertNull(JsonValue.Num(1.5).intValue)
        assertNull("outside Int", JsonValue.Num(1e20).intValue)
        assertNull(JsonValue.Num(Double.POSITIVE_INFINITY).intValue)
        assertNull(JsonValue.Str("12").intValue)
    }

    @Test
    fun numbersParseLikeSwift() {
        assertEquals(36979, swiftInt("36979"))
        assertEquals(-5, swiftInt("-5"))
        assertNull("no whitespace", swiftInt(" 5"))
        assertNull("ASCII digits only", swiftInt("٣"))
        assertNull(swiftInt("5.0"))

        assertEquals(4.5, swiftDouble("4.5")!!, 0.0)
        assertEquals(0.5, swiftDouble(".5")!!, 0.0)
        assertEquals(16.0, swiftDouble("0x10")!!, 0.0)
        assertEquals(Double.POSITIVE_INFINITY, swiftDouble("inf")!!, 0.0)
        assertNull("no Java suffixes", swiftDouble("4.5d"))
        assertNull("no whitespace", swiftDouble(" 4.5"))
        assertNull(swiftDouble("4,5"))
    }

    @Test
    fun fixedPointFormattingMatchesC() {
        assertEquals("41.31110", cFixed(41.3111, 5))
        assertEquals("exact ties round half-even", "0.12", cFixed(0.125, 2))
        assertEquals("the binary value decides", "2.67", cFixed(2.675, 2))
        assertEquals("-0.000000", cFixed(-0.0000001, 6))
        assertEquals("nan", cFixed(Double.NaN, 2))
    }

    @Test
    fun percentDecodingIsStrict() {
        assertEquals("аптека 24/7", percentDecodeOrNull("%D0%B0%D0%BF%D1%82%D0%B5%D0%BA%D0%B0%2024%2F7"))
        assertEquals("a+b", percentDecodeOrNull("a+b"))
        assertNull("a malformed escape", percentDecodeOrNull("100%"))
        assertNull(percentDecodeOrNull("%zz"))
        assertNull("invalid UTF-8", percentDecodeOrNull("%FF"))
    }

    @Test
    fun trimmingFollowsFoundation() {
        assertEquals("a", " \t a \n ".swiftTrim())
        assertEquals("keeps FS, which Foundation does not trim", "\u001Ca", "\u001Ca ".swiftTrim())
    }
}
