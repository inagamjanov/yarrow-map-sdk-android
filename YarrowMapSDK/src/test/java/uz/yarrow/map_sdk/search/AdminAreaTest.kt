// The model side of administrative areas: tapped labels (what a mahalla / district / region
// label's tile attributes become: the name in the SDK language, the parent id, never a POI), and
// boundaries (the tolerant BoundaryDTO, the backend `type` to AdminArea.Level mapping, and the
// geometry helpers outerRing, contains, bounds). Port of the model and boundary-decoding cases of
// the iOS AdminAreaTests; the cases that drive the map controller (label hits, the name pill,
// boundary tiles, imagery names) are in areas/AdminAreaMapTests.kt.

package uz.yarrow.map_sdk.search

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.AdminAreaLabel
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.dto.BoundaryDTO
import uz.yarrow.map_sdk.support.JsonValue

class AdminAreaTest {

    private val spot = Coordinate(latitude = 40.5119, longitude = 68.7674)

    @Before
    fun configure() {
        // The label names follow `YarrowMaps.language` when no language is given.
        YarrowMaps.configure(accessToken = "test", language = "ru")
    }

    // --- Labels ---

    /** District tile attributes as decoded live (`district_tile_label`). */
    private val yashnobod: Map<String, JsonValue> = mapOf(
        "id" to JsonValue.of(214), "name" to JsonValue.of("Yashnobod Tumani"), "name_en" to JsonValue.of("Yashnabad District"),
        "name_ru" to JsonValue.of("Яшнабадский район"), "name_uz" to JsonValue.of("Yashnobod Tumani"),
        "region_id" to JsonValue.of(1), "soato_code" to JsonValue.of("1726266"),
    )

    @Test
    fun labelNameFollowsTheSDKLanguage() {
        val ru = AdminAreaLabel.fromAttributes(yashnobod, AdminArea.Level.DISTRICT, spot, language = "ru")
            ?: throw AssertionError("no label")
        assertEquals(214, ru.id)
        assertEquals("Яшнабадский район", ru.name)
        assertEquals(AdminArea.Level.DISTRICT, ru.level)
        assertEquals("a district's region", 1, ru.parentID)
        assertEquals(spot, ru.coordinate)

        assertEquals("Yashnabad District", AdminAreaLabel.fromAttributes(yashnobod, AdminArea.Level.DISTRICT, spot, language = "en-GB")?.name)
        assertEquals("Yashnobod Tumani", AdminAreaLabel.fromAttributes(yashnobod, AdminArea.Level.DISTRICT, spot, language = "uz")?.name)
        // Without one: `YarrowMaps.language` ("ru" in tests).
        assertEquals("Яшнабадский район", AdminAreaLabel.fromAttributes(yashnobod, AdminArea.Level.DISTRICT, spot)?.name)
    }

    @Test
    fun labelFallsBackToItsOwnNameAndNeedsAnID() {
        val mahalla = mapOf(
            "id" to JsonValue.of(598), "name" to JsonValue.of("Bog'ishamol mahallasi"),
            "name_ru" to JsonValue.of(" "), "district_id" to JsonValue.of(206),
        )
        val label = AdminAreaLabel.fromAttributes(mahalla, AdminArea.Level.MAHALLA, spot, language = "ru")
        assertEquals("a blank name_ru falls back to name", "Bog'ishamol mahallasi", label?.name)
        assertEquals("a mahalla's district", 206, label?.parentID)

        val region = mapOf("id" to JsonValue.of(13), "name_en" to JsonValue.of("Tashkent Region"), "country_id" to JsonValue.of(1))
        assertEquals(
            "any language's name beats none",
            "Tashkent Region",
            AdminAreaLabel.fromAttributes(region, AdminArea.Level.REGION, spot, language = "uz")?.name,
        )
        assertEquals(1, AdminAreaLabel.fromAttributes(region, AdminArea.Level.REGION, spot)?.parentID)

        assertNull(AdminAreaLabel.fromAttributes(mapOf("name" to JsonValue.of("No id")), AdminArea.Level.MAHALLA, spot))
        assertNull(AdminAreaLabel.fromAttributes(mapOf("id" to JsonValue.of(5)), AdminArea.Level.MAHALLA, spot))
    }

    /** The label layers' attributes carry a numeric id and a name: enough to pass for a POI. */
    @Test
    fun labelsAreNotPOIs() {
        assertTrue(AdminAreaLabel.looksLikeLabel(mapOf("id" to 598, "name" to "Bog'ishamol", "district_id" to 206)))
        assertTrue(AdminAreaLabel.looksLikeLabel(mapOf("id" to 214, "name" to "Yashnobod", "region_id" to 1)))
        assertTrue(AdminAreaLabel.looksLikeLabel(mapOf("id" to 13, "name" to "Toshkent viloyati", "country_id" to 1, "soato_code" to "196251")))
        // A bus stop (live `node_tile` attributes) and a POI that names its district are POIs.
        assertFalse(AdminAreaLabel.looksLikeLabel(mapOf("id" to 19731, "name" to "Guliston", "node_type" to "bus_stop", "stationId" to 19731)))
        assertFalse(AdminAreaLabel.looksLikeLabel(mapOf("id" to 7, "name" to "Cafe", "district" to "Guliston", "tuman" to "Guliston")))
    }

    // --- Levels ---

    @Test
    fun backendTypesMapOntoLevels() {
        assertEquals(AdminArea.Level.MAHALLA, AdminArea.Level.fromBackendType("mfy"))
        assertEquals(AdminArea.Level.MAHALLA, AdminArea.Level.fromBackendType(" MFY "))
        assertEquals(AdminArea.Level.DISTRICT, AdminArea.Level.fromBackendType("district"))
        assertEquals(AdminArea.Level.DISTRICT, AdminArea.Level.fromBackendType("city"))
        assertEquals(AdminArea.Level.REGION, AdminArea.Level.fromBackendType("region"))
        assertEquals(AdminArea.Level.REGION, AdminArea.Level.fromBackendType("viloyat"))
        assertEquals(AdminArea.Level.COUNTRY, AdminArea.Level.fromBackendType("country"))
        assertEquals(AdminArea.Level.OTHER, AdminArea.Level.fromBackendType("street"))
        assertEquals(AdminArea.Level.OTHER, AdminArea.Level.fromBackendType(null))
    }

    // --- Boundary shapes ---

    private val square = "[[68.70, 40.40], [68.80, 40.40], [68.80, 40.50], [68.70, 40.50], [68.70, 40.40]]"
    private val hole = "[[68.74, 40.44], [68.76, 40.44], [68.76, 40.46], [68.74, 40.46], [68.74, 40.44]]"
    private val islet = "[[69.00, 41.00], [69.01, 41.00], [69.01, 41.01], [69.00, 41.00]]"

    private fun decode(json: String): BoundaryDTO = Gson().fromJson(json, BoundaryDTO::class.java)

    /** Every shape the Yarrow web app's normaliser accepts decodes to the same polygon. */
    @Test
    fun everyGeoJSONShapeDecodes() {
        val polygon = """{"type":"Polygon","coordinates":[$square]}"""
        val properties = """{"name":"Bog'ishamol mahallasi","type":"mfy","district":"Guliston shahar","centroid":{"lat":40.45,"lng":68.75}}"""
        val shapes = listOf(
            polygon,
            """{"type":"Feature","geometry":$polygon,"properties":$properties}""",
            """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":null,"properties":{"name":"Point-less"}},{"type":"Feature","geometry":$polygon,"properties":$properties}]}""",
            """{"name":"Bog'ishamol mahallasi","type":"mfy","geometry":$polygon}""",
            """{"name":"Bog'ishamol mahallasi","type":"mfy","boundary":"${polygon.replace("\"", "\\\"")}"}""",
            """{"success":true,"data":{"type":"Feature","geometry":$polygon,"properties":$properties}}""",
        )
        for (json in shapes) {
            val dto = decode(json)
            assertEquals(json, 1, dto.polygons.size)
            assertEquals(json, 5, dto.polygons.first().first().size)
            assertEquals(json, Coordinate(latitude = 40.40, longitude = 68.70), dto.polygons.first().first().first())
        }
        // Metadata from a feature's properties: of the feature that drew something.
        val collection = decode(shapes[2])
        assertEquals("Bog'ishamol mahallasi", collection.name)
        assertEquals("Guliston shahar", collection.parentName)
        assertEquals(Coordinate(latitude = 40.45, longitude = 68.75), collection.centroid)
        assertEquals(AdminArea.Level.MAHALLA, collection.mapped(id = 598)?.level)
    }

    @Test
    fun multiPolygonKeepsEveryPartAndItsHoles() {
        val json = """{"name":"Split","type":"district","centroid":{"type":"Point","coordinates":[68.75,40.45]},""" +
            """"geometry_json":"{\"type\": \"MultiPolygon\", \"coordinates\": [[$islet], [$square, $hole]]}"}"""
        val area = decode(json).mapped(id = 206) ?: throw AssertionError("no area")

        assertEquals(2, area.polygons.size)
        assertEquals("outer ring + hole", 2, area.polygons[1].size)
        assertEquals("a GeoJSON Point centroid", Coordinate(latitude = 40.45, longitude = 68.75), area.centroid)
        assertEquals("the largest part's outline, not the first part's", area.polygons[1][0], area.outerRing)
        assertEquals(BBox(minLatitude = 40.40, minLongitude = 68.70, maxLatitude = 41.01, maxLongitude = 69.01), area.bounds)

        assertTrue(area.contains(Coordinate(latitude = 40.42, longitude = 68.72)))
        assertFalse("inside the hole", area.contains(Coordinate(latitude = 40.45, longitude = 68.75)))
        assertTrue("inside the islet", area.contains(Coordinate(latitude = 41.004, longitude = 69.006)))
        assertFalse(area.contains(Coordinate(latitude = 40.0, longitude = 68.0)))
    }

    @Test
    fun unusableRingsAreDropped() {
        val area = AdminArea(
            id = 1, name = "A", level = AdminArea.Level.MAHALLA,
            polygons = listOf(
                listOf(listOf(spot, spot)),                                                         // outer ring too short
                listOf(
                    listOf(Coordinate(40.4, 68.7), Coordinate(40.4, 68.8), Coordinate(40.5, 68.8)),
                    listOf(spot),                                                                   // hole too short
                ),
            ),
        )
        assertEquals(1, area.polygons.size)
        assertEquals(1, area.polygons[0].size)
        assertEquals("no centroid: the bounds' centre", area.bounds?.center, area.labelCoordinate)

        val empty = AdminArea(id = 2, name = "B", level = AdminArea.Level.OTHER, polygons = emptyList())
        assertNull(empty.bounds)
        assertNull(empty.labelCoordinate)
        assertEquals(emptyList<Coordinate>(), empty.outerRing)
    }

    // --- Base-map areas ---

    @Test
    fun anAreaIsGeometryUnlessReadFromTheBaseMap() {
        val square = listOf(Coordinate(40.4, 68.7), Coordinate(40.4, 68.8), Coordinate(40.5, 68.8), Coordinate(40.4, 68.7))
        assertEquals(
            AdminArea.BoundarySource.GEOMETRY,
            AdminArea(id = 598, name = "A", level = AdminArea.Level.MAHALLA, polygons = listOf(listOf(square))).boundarySource,
        )

        val region = AdminArea(
            id = 11, name = "Сырдарьинская область", level = AdminArea.Level.REGION, centroid = spot,
            polygons = emptyList(), boundarySource = AdminArea.BoundarySource.BASE_MAP,
        )
        assertEquals(AdminArea.BoundarySource.BASE_MAP, region.boundarySource)
        assertNull("nothing loaded yet", region.bounds)
        assertEquals("the pill still goes where the name was", spot, region.labelCoordinate)
        assertNotEquals(
            "a tile area is not the same area drawn from geometry",
            region,
            AdminArea(id = 11, name = "Сырдарьинская область", level = AdminArea.Level.REGION, centroid = spot, polygons = emptyList()),
        )
    }

    /** Boundary tiles carry the label tiles' name keys (live `region_tile`). */
    @Test
    fun aTilesNameFollowsTheSDKLanguage() {
        val sirdaryo = mapOf(
            "id" to JsonValue.of(11), "name" to JsonValue.of("Sirdaryo viloyati"), "name_en" to JsonValue.of("Sirdaryo Region"),
            "name_ru" to JsonValue.of("Сырдарьинская область"), "name_uz" to JsonValue.of("Sirdaryo viloyati"),
            "country_id" to JsonValue.of(1), "soato_code" to JsonValue.of("196253"),
        )
        assertEquals("Сырдарьинская область", AdminAreaLabel.localizedName(sirdaryo, language = "ru"))
        assertEquals("Sirdaryo Region", AdminAreaLabel.localizedName(sirdaryo, language = "en-US"))
        assertEquals("Only English", AdminAreaLabel.localizedName(mapOf("name_en" to JsonValue.of("Only English")), language = "uz"))
        assertNull(AdminAreaLabel.localizedName(mapOf("id" to JsonValue.of(11)), language = "ru"))
    }
}
