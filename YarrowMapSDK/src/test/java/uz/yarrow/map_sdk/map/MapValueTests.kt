// The map's small value logic that iOS covers through its types: the compass orientation, angle
// differences, hex colors (read exactly as iOS's UIColor(hex:) reads them), GeoJSON bytes and the
// legacy BuildingFeature shape.

package uz.yarrow.map_sdk.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.map.annotations.GeoJsonOverlay
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.hexComponents

class MapValueTests {

    @Test
    fun testOrientationIsNormalizedAndKnowsNorthUp() {
        assertEquals(350.0, CameraOrientation(bearing = -10.0, pitch = 0.0).bearing, 1e-9)
        assertEquals(10.0, CameraOrientation(bearing = 730.0, pitch = 0.0).bearing, 1e-9)
        assertTrue(CameraOrientation(bearing = 359.7, pitch = 0.2).isNorthUp)
        assertTrue(CameraOrientation(bearing = 0.4, pitch = 0.0).isNorthUp)
        assertFalse(CameraOrientation(bearing = 0.0, pitch = 30.0).isNorthUp)
        assertFalse(CameraOrientation(bearing = 2.0, pitch = 0.0).isNorthUp)
        assertEquals(CameraOrientation(bearing = -90.0, pitch = 10.0), CameraOrientation(bearing = 270.0, pitch = 10.0))
        assertEquals(15.0, CameraChange(Coordinate(0.0, 0.0), zoom = 3.0, heading = 15.0, pitch = 0.0).bearing, 0.0)
    }

    @Test
    fun testAngleDifferenceTakesTheShortWayRound() {
        assertEquals(2.0, angleDifference(359.0, 1.0), 1e-9)
        assertEquals(2.0, angleDifference(1.0, -1.0), 1e-9)
        assertEquals(180.0, angleDifference(0.0, 180.0), 1e-9)
        assertEquals(90.0, angleDifference(45.0, 315.0), 1e-9)
    }

    @Test
    fun testHexColorsReadAsOnIOS() {
        assertEquals(Triple(0xFE, 0x6D, 0x00), hexComponents("#FE6D00"))
        assertEquals(Triple(0xFE, 0x6D, 0x00), hexComponents("  #FE6D00CC "))   // alpha byte ignored
        assertEquals(Triple(0xFF, 0x00, 0xCC), hexComponents("#f0c"))           // #RGB, each digit x17
        assertEquals(Triple(255, 255, 255), hexComponents("#12345"))            // other lengths: white
        assertEquals(Triple(0, 0, 0), hexComponents("ZZZZZZ"))                  // no hex digits scan as 0
        assertEquals(Triple(0x00, 0x0F, 0xE0), hexComponents("FE0ZZZ"))         // the leading digits only (0xFE0)
    }

    @Test
    fun testGeoJsonOverlayFromBytes() {
        val json = """{"type":"Point","coordinates":[69.2,41.3]}"""
        val overlay = GeoJsonOverlay(id = "p", data = json.toByteArray(Charsets.UTF_8))
        assertEquals(json, overlay.geoJson)
        assertArrayEquals(json.toByteArray(Charsets.UTF_8), overlay.data)
    }

    /**
     * Never run: it only has to compile. The 2.0 two-argument `onMarkerDrag` and the phase-reporting
     * overloads resolve by the lambda's arity, and the 2.0 `resetNorth()` call still compiles.
     */
    @Suppress("unused", "UNUSED_ANONYMOUS_PARAMETER", "UNUSED_VARIABLE")
    private fun overloadsResolve(controller: YarrowMapController) {
        controller.onMarkerDrag { id, coordinate -> }
        controller.onMarkerDrag { _, _ -> }
        controller.onMarkerDrag { id, phase, coordinate -> }
        controller.onMarkerDrag(groupId = "plan") { itemId, phase, coordinate -> }
        controller.onRouteMarkerDrag { role, phase, coordinate -> }
        controller.resetNorth()
        controller.setMarkerDraggable("pin", true)
        val dragging: Boolean = controller.isDraggingMarker
    }

    @Test
    fun testTheIdentifierOnlyBuildingStillWorks() {
        val building = BuildingFeature("77")
        assertEquals("77", building.identifier)
        assertEquals(77, building.id)
        assertNull(building.kind)
        assertTrue(building.outline.isEmpty())
        assertEquals(building, BuildingInfo(identifier = "77"))
    }
}
