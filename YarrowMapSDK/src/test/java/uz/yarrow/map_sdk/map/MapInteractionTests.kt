// The model side of two map interactions (the gestures themselves need a live map view):
//  - building taps: what a tapped footprint's tile attributes become (BuildingInfo), which polygons
//    count as buildings, and where the house number comes from;
//  - marker drags: which drawn-route marker a drag moves, moving one item of a group or a single
//    marker without touching anything else, and a press lifted on the spot being no drop.
// Port of the iOS SDK's MapInteractionTests.

package uz.yarrow.map_sdk.map

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Feature
import uz.yarrow.map_sdk.map.annotations.AnnotationId
import uz.yarrow.map_sdk.map.annotations.Marker
import uz.yarrow.map_sdk.map.annotations.MarkerAnchor
import uz.yarrow.map_sdk.map.annotations.MarkerGroup
import uz.yarrow.map_sdk.map.annotations.MarkerLabel
import uz.yarrow.map_sdk.map.annotations.moved
import uz.yarrow.map_sdk.map.annotations.movingItem
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.JsonValue
import org.maplibre.geojson.Polygon as GeoPolygon

class MapInteractionTests {

    // --- Buildings ---

    @Test
    fun testBuildingAttributesFromTiles() {
        val building = BuildingFeature.fromAttributes(
            identifier = null,
            attributes = mapOf(
                "id" to JsonValue.Num(123.0),
                "polygon_type" to JsonValue.Str("apartments"),
                "name" to JsonValue.Str("Tower"),
                "addr:street" to JsonValue.Str("Amir Temur shoh ko'chasi"),
                "addr:housenumber" to JsonValue.Str("15A"),
                "building:levels" to JsonValue.Str("9"),
                "height" to JsonValue.Num(27.5),
                "is_new" to JsonValue.Bool(true),
                "note" to JsonValue.Str("null"),
            ),
            houseNumber = "99",
            outline = emptyList(),
        )

        assertEquals("123", building.identifier)
        assertEquals(123, building.id)
        assertEquals("apartments", building.kind)
        assertEquals("Tower", building.name)
        assertEquals("Amir Temur shoh ko'chasi", building.street)
        assertEquals("the footprint's own number beats the label", "15A", building.houseNumber)
        assertEquals(9, building.levels)
        assertEquals(27.5, building.height!!, 0.0)
        assertEquals("Amir Temur shoh ko'chasi, 15A", building.formattedAddress)
        assertEquals("27.5", building.attributes["height"])
        assertEquals("true", building.attributes["is_new"])
        assertNull("placeholders read as absent", building.attributes["note"])
    }

    @Test
    fun testBuildingNumberFallsBackToTheLabelDrawnOnIt() {
        val building = BuildingFeature.fromAttributes(
            identifier = "b-7",
            attributes = mapOf("polygon_type" to JsonValue.Str("building"), "levels" to JsonValue.Num(4.6)),
            houseNumber = "7",
            outline = emptyList(),
        )
        assertEquals("b-7", building.identifier)
        assertNull(building.id)
        assertEquals("7", building.houseNumber)
        assertEquals(5, building.levels)
        assertEquals("7", building.formattedAddress)
        assertNull(BuildingInfo(identifier = null).formattedAddress)
        assertEquals("Guliston, Navoiy 3", BuildingInfo(identifier = null, address = "Guliston, Navoiy 3").formattedAddress)
    }

    @Test
    fun testOnlyBuildingPolygonsAreBuildings() {
        val ring = square(around = syntheticOrigin, meters = 20.0)
        fun feature(attributes: Map<String, Any>, identifier: String? = null): Feature {
            val properties = JsonObject()
            for ((key, value) in attributes) {
                when (value) {
                    is String -> properties.addProperty(key, value)
                    is Number -> properties.addProperty(key, value)
                    is Boolean -> properties.addProperty(key, value)
                }
            }
            return Feature.fromGeometry(GeoPolygon.fromLngLats(listOf(ring.map { it.toPoint() })), properties, identifier)
        }
        var asked = 0
        val label: (List<Coordinate>) -> String? = { outline ->
            asked += 1
            assertEquals(ring.size, outline.size)
            "12"
        }

        val house = BuildingFeature.from(feature(mapOf("polygon_type" to "building"), identifier = "42"), label)
        assertEquals("42", house?.identifier)
        assertEquals("12", house?.houseNumber)
        assertEquals(ring.size, house?.outline?.size)
        assertEquals(1, asked)

        val numbered = BuildingFeature.from(feature(mapOf("polygon_type" to "retail", "number" to 3)), label)
        assertEquals("3", numbered?.houseNumber)
        assertEquals("the label is looked up only for a footprint without a number", 1, asked)

        assertNull("a park", BuildingFeature.from(feature(mapOf("polygon_type" to "green_zone")), label))
        assertNull(
            "an SDK shape",
            BuildingFeature.from(feature(mapOf("polygon_type" to "building"), identifier = "yarrow-zone:a"), label),
        )
        assertNotNull(
            "a polygon that doesn't say what it is (another style's buildings)",
            BuildingFeature.from(feature(emptyMap()), label),
        )
        val point = Feature.fromGeometry(syntheticOrigin.toPoint())
        assertNull(BuildingFeature.from(point, label))
    }

    @Test
    fun testPointInFootprint() {
        val ring = square(around = syntheticOrigin, meters = 20.0)
        assertTrue(BuildingFeature.contains(syntheticOrigin, ring))
        assertTrue(BuildingFeature.contains(syntheticOrigin.destination(meters = 15.0, bearing = 45.0), ring))
        assertFalse(BuildingFeature.contains(syntheticOrigin.destination(meters = 30.0, bearing = 0.0), ring))
        assertFalse(BuildingFeature.contains(syntheticOrigin, ring.take(2)))
    }

    @Test
    fun testTileAttributeValues() {
        val properties = JsonObject().apply {
            addProperty("a", "text")
            addProperty("b", 5)
            addProperty("c", true)
            add("d", JsonNull.INSTANCE)
        }
        val attributes = BuildingFeature.jsonAttributes(properties)
        assertEquals(JsonValue.Str("text"), attributes["a"])
        assertEquals(JsonValue.Num(5.0), attributes["b"])
        assertEquals(JsonValue.Bool(true), attributes["c"])
        assertNull(attributes["d"])
    }

    // --- Marker drags ---

    @Test
    fun testRouteMarkerRoles() {
        assertEquals(RouteMarkerRole.Origin, YarrowMapController.routeMarkerRole(AnnotationId.ROUTE_ORIGIN_MARKER))
        assertEquals(RouteMarkerRole.Destination, YarrowMapController.routeMarkerRole(AnnotationId.ROUTE_DESTINATION_MARKER))
        assertEquals(RouteMarkerRole.Stop(0), YarrowMapController.routeMarkerRole(AnnotationId.routeStopMarker(1)))
        assertEquals(RouteMarkerRole.Stop(11), YarrowMapController.routeMarkerRole(AnnotationId.routeStopMarker(12)))
        assertNull(YarrowMapController.routeMarkerRole(AnnotationId.routeStopMarker(0)))
        assertNull(YarrowMapController.routeMarkerRole("yarrow-route-stop-x"))
        assertNull(YarrowMapController.routeMarkerRole("planner-point-1"))
    }

    @Test
    fun testMovingOneItemOfAGroup() {
        val a = syntheticOrigin
        val b = a.destination(meters = 100.0, bearing = 90.0)
        val group = MarkerGroup(
            id = "plan",
            items = listOf(
                MarkerGroup.Item(id = "start", coordinate = a, title = "Start", icon = "origin", userInfo = mapOf("role" to "origin")),
                MarkerGroup.Item(id = "end", coordinate = b, title = "End"),
            ),
            icon = placeholderBitmap(),
            icons = mapOf("origin" to placeholderBitmap()),
            anchor = MarkerAnchor.CENTER,
            titleStyle = null,
            clustering = null,
        )

        val dropped = a.destination(meters = 50.0, bearing = 0.0)
        val moved = group.movingItem("start", dropped)
        assertEquals(listOf("start", "end"), moved.items.map { it.id })
        assertEquals(dropped, moved.items[0].coordinate)
        assertEquals("Start", moved.items[0].title)
        assertEquals("origin", moved.items[0].icon)
        assertEquals(mapOf("role" to "origin"), moved.items[0].userInfo)
        assertEquals(b, moved.items[1].coordinate)
        assertEquals(group.id, moved.id)
        assertEquals(group.anchor, moved.anchor)
        assertNull(moved.clustering)
        assertNull(moved.titleStyle)
        assertEquals(listOf(a, b), group.movingItem("missing", dropped).items.map { it.coordinate })
    }

    @Test
    fun testMovingASingleMarkerKeepsItsLook() {
        val marker = Marker(
            id = "pin", image = placeholderBitmap(), coordinate = syntheticOrigin, rotation = 30f,
            anchor = MarkerAnchor.BOTTOM, rotatesWithMap = true, allowsOverlap = false,
            label = MarkerLabel("Here"), popIn = true,
        )
        val target = syntheticOrigin.destination(meters = 80.0, bearing = 200.0)
        val moved = marker.moved(target)
        assertEquals("pin", moved.id)
        assertEquals(target, moved.coordinate)
        assertEquals(30f, moved.rotation, 0f)
        assertEquals(MarkerAnchor.BOTTOM, moved.anchor)
        assertTrue(moved.rotatesWithMap)
        assertFalse(moved.allowsOverlap)
        assertEquals(MarkerLabel("Here"), moved.label)
        assertFalse("a moved marker doesn't spring in again", moved.popIn)
    }

    @Test
    fun testDragStateTracksOptIns() {
        val state = MarkerDragState()
        assertFalse(state.hasDraggables)
        state.draggableGroups.add("plan")
        assertTrue(state.hasDraggables)
        state.draggableGroups.clear()
        state.routeMarkersDraggable = true
        assertTrue(state.hasDraggables)
        state.routeMarkersDraggable = false
        state.draggableMarkers.add("pin")
        assertTrue(state.hasDraggables)
    }

    @Test
    fun testAPressLiftedOnTheSpotIsNoDrop() {
        val origin = syntheticOrigin
        val drag = MarkerDragState.ActiveDrag(
            target = MarkerDragState.Target.RoutePoint(id = AnnotationId.ROUTE_DESTINATION_MARKER, role = RouteMarkerRole.Destination),
            grabOffset = ScreenPoint(2f, -6f),
            origin = origin,
            startPoint = ScreenPoint(100f, 200f),
            current = origin,
        )
        assertFalse(drag.moved)
        // A resting finger's jitter: the marker stays, and a release now ends CANCELLED.
        assertFalse(drag.track(ScreenPoint(101.5f, 201f)))
        assertFalse(drag.track(ScreenPoint(98f, 199f)))
        assertFalse(drag.moved)
        // Past the slop the drag moves, and stays moving even back on the pick-up spot.
        assertTrue(drag.track(ScreenPoint(100f, 200f + MarkerDragState.MOVE_SLOP_DP + 0.5f)))
        assertTrue(drag.moved)
        assertTrue(drag.track(ScreenPoint(100f, 200f)))
    }
}
