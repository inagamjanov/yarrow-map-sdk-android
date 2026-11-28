// The map side of administrative areas, on the JVM (the taps and the drawing need a live map view):
//  - a tapped label's hit matches its own tile feature only;
//  - the name pill's size: it fits its name and caps long ones;
//  - base-map areas: the boundary tiles per level, the id filter, the tile pieces turned into
//    polygons; and the area names the SDK adds to imagery styles.
// Port of the six AdminAreaTests cases that drive map code (the model cases are in
// search/AdminAreaTest.kt). MapLibre layers and bitmaps need native code, so the layer specs and the
// pill's size are tested through the pure functions the map code builds them from.

package uz.yarrow.map_sdk.areas

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point
import uz.yarrow.map_sdk.map.AdminAreaBoundaryTiles
import uz.yarrow.map_sdk.map.AdminAreaLabelHit
import uz.yarrow.map_sdk.map.AdminAreaLabelLayer
import uz.yarrow.map_sdk.map.AreaNamePill
import uz.yarrow.map_sdk.map.ImageryAreaNames
import uz.yarrow.map_sdk.map.isAdminAreaLabel
import uz.yarrow.map_sdk.map.toPoint
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.AdminAreaLabel
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import org.maplibre.geojson.Polygon as GeoPolygon

class AdminAreaMapTests {

    private val spot = Coordinate(latitude = 40.5119, longitude = 68.7674)

    // --- Labels ---

    /** A label as the tile query returns it: a point with the label's attributes. */
    private fun labelFeature(id: Int, at: Coordinate, extra: Map<String, Any> = emptyMap()): Feature {
        val properties = JsonObject().apply {
            addProperty("id", id)
            addProperty("name", "Bog'ishamol mahallasi")
            for ((key, value) in extra) {
                when (value) {
                    is Number -> addProperty(key, value)
                    else -> addProperty(key, value.toString())
                }
            }
        }
        return Feature.fromGeometry(at.toPoint(), properties)
    }

    @Test
    fun testLabelHitMatchesItsOwnFeatureOnly() {
        val hit = AdminAreaLabelHit(
            AdminAreaLabel(id = 598, name = "Bog'ishamol mahallasi", level = AdminArea.Level.MAHALLA, coordinate = spot),
            labelFeature(598, spot),
        )
        assertTrue("the same tile feature, another query's object", hit.matches(labelFeature(598, spot)))
        assertFalse(hit.matches(labelFeature(599, spot)))
        assertFalse(hit.matches(labelFeature(598, spot.destination(meters = 30.0, bearing = 90.0))))
    }

    // --- Name pill ---

    @Test
    fun testNamePillFitsItsNameAndCapsLongOnes() {
        // The android.jar stubs can't measure text: the 17 dp bold face's average advance (about
        // 0.56 em) stands in for Paint.measureText.
        val measure: (String) -> Float = { it.length * 9.5f }
        val short = AreaNamePill.size("Guliston shahar", scale = 3f, measure = measure)
        val long = AreaNamePill.size("Bog'ishamol mahallasi ".repeat(6), scale = 3f, measure = measure)
        assertEquals(3f, short.scale, 0f)
        assertTrue(short.width > short.height)
        assertTrue(long.width > short.width)
        assertTrue("long names are cut, not drawn across the map", long.width <= 320f)
        assertEquals("one line", short.height, long.height, 0f)
    }

    // --- Base-map areas ---

    @Test
    fun testEveryNamedLevelHasBoundaryTiles() {
        assertEquals("mahallah_tile", AdminAreaBoundaryTiles.source(AdminArea.Level.MAHALLA))
        assertEquals("district_tile", AdminAreaBoundaryTiles.source(AdminArea.Level.DISTRICT))
        assertEquals("region_tile", AdminAreaBoundaryTiles.source(AdminArea.Level.REGION))
        assertEquals("country_tile", AdminAreaBoundaryTiles.source(AdminArea.Level.COUNTRY))
        assertNull(AdminAreaBoundaryTiles.source(AdminArea.Level.OTHER))
        // The overview zooms sit inside each level's name band of the standard style.
        assertEquals(7.5, AdminAreaBoundaryTiles.overviewZoom(AdminArea.Level.REGION), 0.0)
        assertTrue(
            AdminAreaBoundaryTiles.overviewZoom(AdminArea.Level.MAHALLA) >
                AdminAreaBoundaryTiles.overviewZoom(AdminArea.Level.DISTRICT),
        )
    }

    /**
     * The tile filter is the style expression `["==", ["get", "id"], id]`: the `id` attribute, not
     * the (absent) MVT feature id.
     */
    @Test
    fun testTheTileFilterMatchesTheIDAttribute() {
        val json = AdminAreaBoundaryTiles.filter(id = 11).toArray()
        assertEquals("==", json[0])
        assertEquals(listOf("get", "id"), (json[1] as Array<*>).filterIsInstance<String>())
        assertEquals(11, (json[2] as Number).toInt())
    }

    @Test
    fun testTilePiecesBecomePolygonsOnce() {
        fun ring(lat: Double, lng: Double, size: Double): List<Point> = listOf(
            Point.fromLngLat(lng, lat),
            Point.fromLngLat(lng + size, lat),
            Point.fromLngLat(lng + size, lat + size),
            Point.fromLngLat(lng, lat + size),
            Point.fromLngLat(lng, lat),
        )
        fun polygon(outer: List<Point>, holes: List<List<Point>> = emptyList()): GeoPolygon =
            GeoPolygon.fromLngLats(listOf(outer) + holes)

        val main = Feature.fromGeometry(polygon(ring(40.0, 68.0, 1.0), holes = listOf(ring(40.4, 68.4, 0.1))))
        val sameInAnotherTile = Feature.fromGeometry(polygon(ring(40.0, 68.0, 1.0), holes = listOf(ring(40.4, 68.4, 0.1))))
        val parts = Feature.fromGeometry(
            MultiPolygon.fromPolygons(listOf(polygon(ring(41.0, 69.0, 0.2)), polygon(ring(42.0, 70.0, 0.2)))),
        )
        val point = Feature.fromGeometry(Point.fromLngLat(68.5, 40.5))
        val polygons = AdminAreaBoundaryTiles.polygons(listOf(main, sameInAnotherTile, parts, point))

        assertEquals("one main piece (its twin dropped) + the multipolygon's two parts", 3, polygons.size)
        assertEquals("outer ring + its hole", 2, polygons[0].size)
        assertEquals(Coordinate(latitude = 40.0, longitude = 68.0), polygons[0][0].first())
        val area = AdminArea(
            id = 11, name = "Sirdaryo", level = AdminArea.Level.REGION, polygons = polygons,
            boundarySource = AdminArea.BoundarySource.BASE_MAP,
        )
        assertEquals(BBox(minLatitude = 40.0, minLongitude = 68.0, maxLatitude = 42.2, maxLongitude = 70.2), area.bounds)
        assertTrue(area.contains(Coordinate(latitude = 40.2, longitude = 68.2)))
        assertFalse("inside the hole", area.contains(Coordinate(latitude = 40.45, longitude = 68.45)))
    }

    // --- Area names on imagery ---

    @Test
    fun testImageryGetsEveryLevelsNamesAsTappableLabels() {
        val sources = listOf("mahallah_tile_label", "district_tile_label", "region_tile_label", "country_tile_label")
        val layers = ImageryAreaNames.makeLayers { it in sources }
        assertEquals(
            "hit-tested like the standard style's own names, most specific first",
            listOf(AdminArea.Level.MAHALLA, AdminArea.Level.DISTRICT, AdminArea.Level.REGION, AdminArea.Level.COUNTRY),
            layers.map { AdminAreaLabelLayer.level(sourceLayer = it.sourceLayer, layerId = it.id) },
        )
        assertTrue(layers.all { ImageryAreaNames.isOwn(it.id) })
        assertEquals(sources, layers.map { it.sourceLayer })
        val region = layers.first { it.sourceLayer == "region_tile_label" }
        assertEquals(6f, region.minZoom, 0f)
        assertEquals(10f, region.maxZoom, 0f)
        val text = region.textColor
        assertEquals(
            "white over the photo",
            listOf(255, 255, 255, 255),
            listOf(text shr 16 and 0xFF, text shr 8 and 0xFF, text and 0xFF, text ushr 24),
        )

        val partial = ImageryAreaNames.makeLayers { it == "district_tile_label" }
        assertEquals(
            "only the sources the style has",
            listOf(AdminArea.Level.DISTRICT),
            partial.map { AdminAreaLabelLayer.level(sourceLayer = it.sourceLayer, layerId = it.id) },
        )
    }

    // --- Android: what tap dispatch reads from these ---

    /** The POI step skips a tapped label: one of the tap's hits, or anything shaped like a label. */
    @Test
    fun testTappedLabelsNeverReachThePOIStep() {
        val label = labelFeature(598, spot)
        val hit = AdminAreaLabelHit(
            AdminAreaLabel(id = 598, name = "Bog'ishamol mahallasi", level = AdminArea.Level.MAHALLA, coordinate = spot),
            label,
        )
        assertTrue("a hit of this tap", isAdminAreaLabel(labelFeature(598, spot), listOf(hit)))
        assertTrue(
            "a label of a layer the SDK doesn't know",
            isAdminAreaLabel(labelFeature(214, spot, mapOf("region_id" to 1)), emptyList()),
        )
        assertFalse(
            "a bus stop is a POI",
            isAdminAreaLabel(labelFeature(19731, spot, mapOf("node_type" to "bus_stop")), listOf(hit)),
        )
    }

    @Test
    fun testLabelLayersAreKnownBySourceLayerOrStyleID() {
        assertEquals(AdminArea.Level.DISTRICT, AdminAreaLabelLayer.level(sourceLayer = "district_tile_label", layerId = "any"))
        assertEquals(AdminArea.Level.REGION, AdminAreaLabelLayer.level(sourceLayer = null, layerId = "regions_label_tile_layer"))
        assertNull(AdminAreaLabelLayer.level(sourceLayer = "node_tile", layerId = "poi_layer"))
        assertTrue(AdminAreaLabelLayer.rank(AdminArea.Level.MAHALLA) < AdminAreaLabelLayer.rank(AdminArea.Level.COUNTRY))
        assertEquals("not a label level: last", 4, AdminAreaLabelLayer.rank(AdminArea.Level.OTHER))
    }
}
