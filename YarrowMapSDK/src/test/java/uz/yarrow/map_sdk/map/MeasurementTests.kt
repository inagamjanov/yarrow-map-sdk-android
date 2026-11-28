// The ruler's numbers: geodesic lengths on the WGS-84 ellipsoid (Vincenty's inverse formula, checked
// against the reference values of his 1975 paper and the ellipsoid's own arcs), path lengths, and the
// per-vertex labels setMeasurement draws. Port of the iOS SDK's MeasurementTests.

package uz.yarrow.map_sdk.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.PI

class MeasurementTests {

    // --- Geodesic distance ---

    @Test
    fun testVincentyReferenceLine() {
        // Flinders Peak -> Buninyong (Vincenty 1975): 54 972.271 m.
        val flinders = Coordinate(latitude = -(37 + 57 / 60.0 + 3.72030 / 3600), longitude = 144 + 25 / 60.0 + 29.52440 / 3600)
        val buninyong = Coordinate(latitude = -(37 + 39 / 60.0 + 10.15610 / 3600), longitude = 143 + 55 / 60.0 + 35.38390 / 3600)
        assertEquals(54_972.271, YarrowMapController.geodesicDistance(flinders, buninyong), 0.001)
        assertEquals(54_972.271, YarrowMapController.geodesicDistance(buninyong, flinders), 0.001)
    }

    @Test
    fun testArcsOfTheEllipsoid() {
        val origin = Coordinate(latitude = 0.0, longitude = 0.0)
        // A degree of the equator is a / 57.29...; a degree of the meridian at the equator is shorter.
        assertEquals(6_378_137 * PI / 180, YarrowMapController.geodesicDistance(origin, Coordinate(0.0, 1.0)), 0.001)
        assertEquals(110_574.389, YarrowMapController.geodesicDistance(origin, Coordinate(1.0, 0.0)), 0.01)
        assertEquals(0.0, YarrowMapController.geodesicDistance(origin, origin), 0.0)
    }

    @Test
    fun testNearlyAntipodalPointsFallBackToTheSphere() {
        // Vincenty does not converge here; the spherical distance stands in, never NaN.
        val a = Coordinate(latitude = 0.0, longitude = 0.0)
        val b = Coordinate(latitude = 0.5, longitude = 179.7)
        val distance = YarrowMapController.geodesicDistance(a, b)
        assertTrue(distance.isFinite())
        assertEquals(Geodesy.sphericalDistance(a, b), distance, 0.0)
        assertTrue(distance > 19_900_000)
    }

    @Test
    fun testAgreesWithCoreLocationAtCityScale() {
        val tashkent = Coordinate(latitude = 41.3111, longitude = 69.2797)
        val guliston = Coordinate(latitude = 40.4897, longitude = 68.7842)
        val geodesic = YarrowMapController.geodesicDistance(tashkent, guliston)
        assertEquals(100_318.706, geodesic, 0.01)
        // The SDK's own spherical distance (iOS: CoreLocation's) is within half a percent.
        assertEquals(geodesic, tashkent.distance(guliston), geodesic * 0.005)
    }

    // --- Path length ---

    @Test
    fun testPathLengthSumsTheSegments() {
        val a = syntheticOrigin
        val b = a.destination(meters = 300.0, bearing = 0.0)
        val c = b.destination(meters = 400.0, bearing = 90.0)
        val expected = YarrowMapController.geodesicDistance(a, b) + YarrowMapController.geodesicDistance(b, c)
        assertEquals(expected, YarrowMapController.pathLength(listOf(a, b, c)), 1e-9)
        // The spherical `destination` is within a few meters of the ellipsoid here.
        assertEquals(700.0, YarrowMapController.pathLength(listOf(a, b, c)), 3.0)
        // Back and forth adds up rather than cancelling out.
        assertEquals(2 * YarrowMapController.geodesicDistance(a, b), YarrowMapController.pathLength(listOf(a, b, a)), 1e-9)
    }

    @Test
    fun testPathLengthOfTooFewOrInvalidPoints() {
        val a = syntheticOrigin
        val b = a.destination(meters = 250.0, bearing = 45.0)
        assertEquals(0.0, YarrowMapController.pathLength(emptyList()), 0.0)
        assertEquals(0.0, YarrowMapController.pathLength(listOf(a)), 0.0)
        assertEquals(0.0, YarrowMapController.pathLength(listOf(a, a)), 0.0)
        val invalid = Coordinate(latitude = 200.0, longitude = 0.0)
        assertEquals(YarrowMapController.geodesicDistance(a, b), YarrowMapController.pathLength(listOf(a, invalid, b)), 1e-9)
    }

    // --- Labels ---

    @Test
    fun testVertexLabels() {
        val a = Coordinate(latitude = 0.0, longitude = 0.0)
        val b = Coordinate(latitude = 0.0, longitude = 0.001)      // 111.3 m along the equator
        val c = Coordinate(latitude = 0.0, longitude = 0.004)      // + 333.96 m
        var style = MeasurementStyle(labels = MeasurementStyle.Labels.CUMULATIVE, language = "ru")
        assertEquals(listOf("", "110 м", "450 м"), YarrowMapController.measurementLabels(listOf(a, b, c), style))
        style = style.copy(labels = MeasurementStyle.Labels.SEGMENT)
        assertEquals(listOf("", "110 м", "330 м"), YarrowMapController.measurementLabels(listOf(a, b, c), style))
        style = style.copy(labels = MeasurementStyle.Labels.NONE)
        assertEquals(listOf("", "", ""), YarrowMapController.measurementLabels(listOf(a, b, c), style))
        style = MeasurementStyle(labels = MeasurementStyle.Labels.CUMULATIVE, language = "en")
        val far = Coordinate(latitude = 0.0, longitude = 0.02)     // 2.2 km
        assertEquals(listOf("", "2.2 km"), YarrowMapController.measurementLabels(listOf(a, far), style))
        assertEquals(listOf(""), YarrowMapController.measurementLabels(listOf(a), style))
        assertEquals(emptyList<String>(), YarrowMapController.measurementLabels(emptyList(), style))
    }

    @Test
    fun testStylePresets() {
        assertEquals(MeasurementStyle.Labels.NONE, MeasurementStyle.STANDARD.labels)
        assertEquals(MeasurementStyle.Labels.CUMULATIVE, MeasurementStyle.LABELED.labels)
        assertEquals(MeasurementStyle.STANDARD.color, MeasurementStyle.LABELED.color)
        assertFalse("the ruler is dashed by default", MeasurementStyle.STANDARD.dashPattern.isEmpty())
    }

    // --- Android: the label distances (iOS NavigationFormatter.distance, tested with the navigation suite) ---

    @Test
    fun testLabelDistancesAreRoundedLikeTheNavigationFormatter() {
        assertEquals("0 м", MeasurementFormat.distance(-4.0, "ru"))
        assertEquals("45 m", MeasurementFormat.distance(47.4, "uz"))
        assertEquals("990 m", MeasurementFormat.distance(994.9, "en"))
        assertEquals("1 км", MeasurementFormat.distance(995.0, "ru"))
        assertEquals("1,2 км", MeasurementFormat.distance(1_234.0, "ru-RU"))
        assertEquals("1,2 km", MeasurementFormat.distance(1_234.0, "uz"))
        assertEquals("12 km", MeasurementFormat.distance(12_345.0, "en"))
        assertEquals("1,2 км", MeasurementFormat.distance(1_234.0, "de"))
    }
}
