// Typed coordinates in a search field: the spellings people paste or type (decimal, decimal
// commas, degrees-minutes-seconds, hemisphere letters before or after, Cyrillic letters), and the
// texts that must stay a search: bare integers and Russian house / building fragments.
// Port of the iOS CoordinateParserTests.

package uz.yarrow.map_sdk.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.CoordinateParser

class CoordinateParserTest {

    private fun assertPoint(text: String, latitude: Double, longitude: Double) {
        val point = CoordinateParser.parse(text) ?: throw AssertionError("\"$text\" should be a point")
        assertEquals("\"$text\" latitude", latitude, point.latitude, 1e-5)
        assertEquals("\"$text\" longitude", longitude, point.longitude, 1e-5)
    }

    private fun assertNotPoint(text: String) {
        assertNull("\"$text\" should stay a search", CoordinateParser.parse(text))
    }

    // --- Decimal ---

    @Test
    fun decimalPairs() {
        assertPoint("41.3111, 69.2797", 41.3111, 69.2797)
        assertPoint("41.3111 69.2797", 41.3111, 69.2797)
        assertPoint("41.3111;69.2797", 41.3111, 69.2797)
        assertPoint("  41.3111 , 69.2797  ", 41.3111, 69.2797)
        assertPoint("-33.86, 151.2", -33.86, 151.2)
        assertPoint("41.3 −69.2", 41.3, -69.2)                  // typographic minus
    }

    @Test
    fun decimalCommas() {
        assertPoint("41,3111 69,2797", 41.3111, 69.2797)
        assertPoint("41,3111, 69,2797", 41.3111, 69.2797)
        assertPoint("41,3111; 69,2797", 41.3111, 69.2797)
    }

    // --- Degrees, minutes, seconds ---

    @Test
    fun degreesMinutesSeconds() {
        val lat = 41 + 18 / 60.0 + 40 / 3600.0
        val lng = 69 + 16 / 60.0 + 47 / 3600.0
        assertPoint("41°18'40\"N 69°16'47\"E", lat, lng)
        assertPoint("41°18′40″N 69°16′47″E", lat, lng)
        assertPoint("41º18’40”N, 69º16’47”E", lat, lng)
        assertPoint("41°18'40\"С 69°16'47\"В", lat, lng)        // с.ш. / в.д.
        assertPoint("41° 69°", 41.0, 69.0)
    }

    // --- Hemisphere letters ---

    @Test
    fun prefixHemispheres() {
        assertPoint("N41.3 E69.2", 41.3, 69.2)
        assertPoint("N 41.3 E 69.2", 41.3, 69.2)                // the E is the second half's prefix
        assertPoint("N41.3 E 69.2", 41.3, 69.2)
        assertPoint("N 41.3, E 69.2", 41.3, 69.2)
        assertPoint("С 41.3 В 69.2", 41.3, 69.2)
    }

    @Test
    fun suffixHemispheres() {
        assertPoint("41.3 N 69.2 E", 41.3, 69.2)
        assertPoint("41.3N, 69.2E", 41.3, 69.2)
        assertPoint("41N 69E", 41.0, 69.0)
        assertPoint("33.86 S, 151.2 E", -33.86, 151.2)
        assertPoint("-41 S 69.5", -41.0, 69.5)                  // the letter wins over the sign
        assertPoint("41.3N 69.2", 41.3, 69.2)                   // one letter, but a fraction
    }

    @Test
    fun longitudeFirstWhenTheLettersSaySo() {
        assertPoint("E69.2 N41.3", 41.3, 69.2)
        assertPoint("69.2E 41.3N", 41.3, 69.2)
        assertPoint("N41 E69", 41.0, 69.0)
    }

    // --- Not a point ---

    @Test
    fun bareIntegersStayASearch() {
        assertNotPoint("12 5")
        assertNotPoint("41 69")
    }

    @Test
    fun russianHouseAndBuildingFragmentsStayASearch() {
        // A single Cyrillic letter reads like a hemisphere after normalization: alone it isn't one.
        assertNotPoint("25в 3")
        assertNotPoint("5 с 2")
        assertNotPoint("5с 2")
        assertNotPoint("12 5с")
        assertNotPoint("41N 69")
    }

    @Test
    fun impossiblePointsAreRejected() {
        assertNotPoint("41N 69S")                               // both on one axis
        assertNotPoint("N41.3 N69.2")
        assertNotPoint("N41N 69.2")                             // two letters on one half
        assertNotPoint("91.0, 69.2")
        assertNotPoint("41.3, 181.0")
        assertNotPoint("41°61' 69°")                            // 61 minutes
    }

    @Test
    fun ordinaryTextStaysASearch() {
        assertNotPoint("")
        assertNotPoint("аптека")
        assertNotPoint("1.5")
        assertNotPoint("41.3111")
        assertNotPoint("41.3.1 69")
        assertNotPoint("улица 5.2 3")
    }

    // --- Display ---

    @Test
    fun displayUsesFiveDecimalsAndADot() {
        assertEquals("41.31110, 69.27970", CoordinateParser.display(Coordinate(latitude = 41.3111, longitude = 69.2797)))
    }
}
