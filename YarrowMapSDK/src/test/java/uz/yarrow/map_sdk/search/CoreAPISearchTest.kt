// Pins the search surface to the gateway's OpenAPI spec and to the response shapes captured from
// the live API (fixtures core_search_*.json). Requests run through the real Transport against a
// stub host, so each test checks both halves of the contract: what the SDK sends (path, query,
// headers) and how it decodes what the backend returns. Port of the search, categories,
// place-detail and boundary cases of the iOS CoreAPIAlignmentTests.

package uz.yarrow.map_sdk.search

import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YBucket
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YPlaceCategory
import uz.yarrow.map_sdk.model.YSearchCategory
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.model.dto.SearchCategoriesDTO
import uz.yarrow.map_sdk.model.dto.SearchPageDTO
import uz.yarrow.map_sdk.service.SearchManager
import uz.yarrow.map_sdk.service.SearchOptions

class CoreAPISearchTest {

    private val guliston = Coordinate(latitude = 40.4995, longitude = 68.7813)

    /** [count] minimal search result rows, ids 1...count. */
    private fun rows(count: Int): String = (0 until count).joinToString(",") { """{"id":${it + 1},"name":"P$it"}""" }

    // --- Search: categories ---

    @Test
    fun categoriesDecodeLiveResponse(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_categories") }

            val categories = SearchManager().categories()

            assertEquals(29, categories.size)
            assertEquals(YSearchCategory(id = 2300, name = "Agriculture"), categories.first())
            assertTrue(categories.contains(YSearchCategory(id = 2265, name = "Finance")))
            assertTrue(categories.contains(YSearchCategory(id = 2264, name = "Healthcare")))

            val request = stub.requests.first()
            assertEquals("GET", request.method)
            assertEquals("/api/search/categories", request.urlPath)
            assertEquals("ru", request.getHeader("Accept-Language"))
            assertNull("categories are public: no user token", request.getHeader("Authorization"))
        }
    }

    @Test
    fun categoriesToleranceBareArrayAndBadRows() {
        val wrapped = """{"categories":[{"id":1,"name":"A"},null,{"id":"x"},{"name":"no id"},{"id":2,"name":"B"}]}"""
        assertEquals(
            listOf(YSearchCategory(1, "A"), YSearchCategory(2, "B")),
            Gson().fromJson(wrapped, SearchCategoriesDTO::class.java).mapped(),
        )
        val bare = """[{"id":7,"name":"C","extra":true}]"""
        assertEquals(listOf(YSearchCategory(7, "C")), Gson().fromJson(bare, SearchCategoriesDTO::class.java).mapped())
    }

    @Test
    fun categoriesEmptyShapesAreEmptyAndNumericStringIDsAreAccepted(): Unit = runBlocking {
        for (body in listOf("{}", """{"categories":null}""", """{"categories":{}}""", "null", "[]")) {
            assertEquals(body, emptyList<YSearchCategory>(), Gson().fromJson(body, SearchCategoriesDTO::class.java).mapped())
        }
        // Numeric-string ids are read the way map-editor suggestions read them; non-numeric ones are skipped.
        val strings = """{"categories":[{"id":"5","name":"E"},{"id":" 6 ","name":"F"},{"id":"6a","name":"G"}]}"""
        assertEquals(
            listOf(YSearchCategory(5, "E"), YSearchCategory(6, "F")),
            Gson().fromJson(strings, SearchCategoriesDTO::class.java).mapped(),
        )

        // Through the real transport: an empty object is no categories, not a decoding error.
        CoreStub().use { stub ->
            stub.handler = { json("{}") }
            assertEquals(emptyList<YSearchCategory>(), SearchManager().categories())
        }
    }

    // --- Search: query parameters ---

    @Test
    fun searchSendsEverySpecQueryParameter(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            val box = BBox(minLatitude = 40.49, minLongitude = 68.77, maxLatitude = 40.51, maxLongitude = 68.79)
            val options = SearchOptions(
                near = guliston, radius = 1.5, bbox = "ignored", boundingBox = box,
                category = "Bank", categoryID = 2265, tags = listOf("bank", "atm"),
                city = "Sirdaryo viloyati", country = "Uzbekistan",
                sortBy = "distance", page = 2, pageSize = 5,
            )

            SearchManager().search("  bank ", options)

            val request = stub.requests.first()
            assertEquals("/api/search/", request.urlPath)
            // Every query parameter of `GET /api/search/` in the spec, plus the project key.
            val specParameters = setOf(
                "q", "api_key", "lat", "lng", "radius", "bbox", "category", "tags", "city", "country", "sort_by",
                "category_id", "page", "page_size",
            )
            assertEquals(specParameters, request.queryNames)
            assertEquals("bank", request.query("q"))
            assertEquals("test-key", request.query("api_key"))
            assertEquals("40.4995", request.query("lat"))
            assertEquals("68.7813", request.query("lng"))
            assertEquals("1.5", request.query("radius"))
            // Top-left then bottom-right corner (lat,lng each), the only order the live backend
            // accepts; `boundingBox` wins over the raw string.
            assertEquals("40.51,68.77,40.49,68.79", request.query("bbox"))
            assertEquals("Bank", request.query("category"))
            assertEquals("2265", request.query("category_id"))
            assertEquals("bank,atm", request.query("tags"))
            assertEquals("Sirdaryo viloyati", request.query("city"))
            assertEquals("Uzbekistan", request.query("country"))
            assertEquals("distance", request.query("sort_by"))
            assertEquals("2", request.query("page"))
            assertEquals("5", request.query("page_size"))
        }
    }

    @Test
    fun searchDefaultsSendOnlyRequiredAndPagingParameters(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            SearchManager().search("bank", SearchOptions(bbox = "40.51,68.77,40.49,68.79", page = 0, pageSize = 0))
            val request = stub.requests.first()
            assertEquals(setOf("q", "api_key", "bbox", "page"), request.queryNames)
            assertEquals("a raw bbox passes through", "40.51,68.77,40.49,68.79", request.query("bbox"))
            assertEquals("page is clamped to 1", "1", request.query("page"))
            assertNull("a non-positive page size leaves the backend default (15)", request.query("page_size"))
        }
    }

    @Test
    fun pageSizeIsClampedToTheBackendCapAndReportedAsApplied(): Unit = runBlocking {
        CoreStub().use { stub ->
            // Live: `page_size=500` returns 100 rows but echoes `"pageSize":500`, and `page_size=0`
            // returns the default 15 rows (a negative one is a 502).
            stub.handler = { request ->
                val size = request.query("page_size")
                json("""{"total":"183","page":1,"pageSize":${if (size == null) 15 else 500},"results":[${rows(if (size == null) 15 else 100)}]}""")
            }

            val capped = SearchManager().search("bank", SearchOptions(pageSize = 500))
            assertEquals("100", stub.requests.last().query("page_size"))
            assertEquals("the size the backend applied, not the echoed 500", 100, capped.pageSize)
            assertEquals(100, capped.results.size)
            assertTrue("83 of 183 results are still on page 2", capped.hasMorePages)

            for (size in listOf(0, -5)) {
                val page = SearchManager().search("bank", SearchOptions(pageSize = size))
                assertNull("$size", stub.requests.last().query("page_size"))
                assertEquals(15, page.pageSize)
                assertTrue(page.hasMorePages)
            }

            SearchManager().search("bank", SearchOptions(pageSize = 100))
            assertEquals("100", stub.requests.last().query("page_size"))
            SearchManager().search("bank", SearchOptions(pageSize = 1))
            assertEquals("1", stub.requests.last().query("page_size"))

            // A body without an echoed page size reports the size that was requested.
            stub.handler = { json("""{"total":"40","page":1,"results":[${rows(20)}]}""") }
            val unechoed = SearchManager().search("bank", SearchOptions(pageSize = 20))
            assertEquals(20, unechoed.pageSize)
            assertTrue(unechoed.hasMorePages)
        }
    }

    @Test
    fun blankSearchMakesNoRequest(): Unit = runBlocking {
        CoreStub().use { stub ->
            val page = SearchManager().search("   ")
            assertTrue(page.results.isEmpty())
            assertFalse(page.hasMorePages)
            assertTrue(stub.requests.isEmpty())
        }
    }

    @Test
    fun browseSendsEmptyQueryWithCategoryID(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_browse_2264") }
            val page = SearchManager().browse(
                categoryID = 2264,
                options = SearchOptions(near = guliston, categoryID = 1, sortBy = "distance", pageSize = 5),
            )
            val request = stub.requests.first()
            assertEquals("the spec requires q; empty means no text constraint", "", request.query("q"))
            assertEquals("the argument overrides options.categoryID", "2264", request.query("category_id"))
            assertEquals("distance", request.query("sort_by"))

            assertEquals(151, page.total)
            assertEquals(5, page.results.size)
            assertEquals(listOf(291991, 291399, 291975, 291990, 291401), page.results.map { it.id })
            // Nearest first under sort_by=distance.
            val distances = page.results.mapNotNull { it.distance }
            assertEquals(distances.sorted(), distances)
            assertTrue(page.hasMorePages)
        }
    }

    // --- Search: response decoding ---

    @Test
    fun searchDecodesLiveBankPageIncludingNamelessBuckets(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            val page = SearchManager().search("bank", SearchOptions(near = guliston))

            assertEquals("total arrives as the string \"183\"", 183, page.total)
            assertEquals(1, page.page)
            assertEquals(15, page.pageSize)
            assertEquals(15, page.results.size)
            assertTrue(page.hasMorePages)

            val first = page.results.first()
            assertEquals(291988, first.id)
            assertEquals(YPlaceCategory(id = 1620, name = "Bank"), first.category)
            assertEquals(listOf("bank", "sirdaryo_poi_umumiy"), first.tags)
            assertEquals(0.37, first.distance)
            assertEquals("Shodlik MFY Alisher Navoiy shoh ko'chasi 59-uy", first.address?.street)
            assertEquals(40.496352, first.coordinate?.latitude ?: 0.0, 1e-9)
            assertEquals(68.779913, first.coordinate?.longitude ?: 0.0, 1e-9)

            // The live page's `categories` and `cities` facets consist of a single nameless
            // `{"count":183}` bucket. It must be dropped without discarding the other facets.
            val aggregations = page.aggregations ?: throw AssertionError("one nameless bucket must not drop every facet")
            assertEquals(emptyList<YBucket>(), aggregations.categories)
            assertEquals(emptyList<YBucket>(), aggregations.cities)
            assertEquals(listOf(YBucket(name = "Uzbekistan", count = 183)), aggregations.countries)
            assertEquals(YBucket(name = "bino", count = 118), aggregations.tags.first())
            assertTrue(aggregations.tags.contains(YBucket(name = "bank", count = 24)))
        }
    }

    @Test
    fun searchDecodesLiveEmptyResultShape(): Unit = runBlocking {
        CoreStub().use { stub ->
            // No match: the backend drops `total` and `results` altogether.
            stub.handler = { fixture("core_search_empty") }
            val page = SearchManager().search("apteka", SearchOptions(near = guliston))
            assertEquals(0, page.total)
            assertTrue(page.results.isEmpty())
            assertFalse(page.hasMorePages)
            assertEquals(emptyList<YBucket>(), page.aggregations?.tags)
        }
    }

    @Test
    fun lossyArraysSkipNullAndScalarRowsWithoutStalling() {
        val json = """
            {"total":"2","page":1,"pageSize":15,
             "results":[null,"junk",5,[1],{"id":"bad"},{"id":1,"name":"A","description":"  ","distance":"far"},
                        {"id":2,"name":"B","description":"Shodlik MFY","tags":"not-an-array"}],
             "aggregations":{"tags":[null,{"count":3},{"name":"x","count":1}],"cities":"oops"}}
        """
        val page = Gson().fromJson(json, SearchPageDTO::class.java).mapped()
        assertEquals(listOf(1, 2), page.results.map { it.id })
        assertNull("a blank description is no summary", page.results[0].summary)
        assertNull("a wrong-typed optional field is dropped, not the row", page.results[0].distance)
        assertEquals("Shodlik MFY", page.results[1].summary)
        assertEquals(emptyList<String>(), page.results[1].tags)
        assertEquals(listOf(YBucket(name = "x", count = 1)), page.aggregations?.tags)
        assertEquals(emptyList<YBucket>(), page.aggregations?.cities)
    }

    @Test
    fun hasMorePages() {
        fun page(total: Int, page: Int, pageSize: Int, count: Int): YSearchPage {
            val places = (0 until count).map { YPlace(id = it, name = "$it", category = null, tags = emptyList(), address = null, distance = null) }
            return YSearchPage(total = total, page = page, pageSize = pageSize, results = places, aggregations = null)
        }
        assertTrue(page(total = 183, page = 1, pageSize = 15, count = 15).hasMorePages)
        assertTrue(page(total = 183, page = 12, pageSize = 15, count = 15).hasMorePages)
        assertFalse(page(total = 183, page = 13, pageSize = 15, count = 3).hasMorePages)
        assertFalse(page(total = 15, page = 1, pageSize = 15, count = 15).hasMorePages)
        assertFalse(page(total = 0, page = 1, pageSize = 15, count = 0).hasMorePages)
        // A skipped malformed row does not end paging early.
        assertTrue(page(total = 183, page = 1, pageSize = 15, count = 14).hasMorePages)

        // The backend returns at most 100 rows per page but echoes the requested size.
        val echoed500 = page(total = 183, page = 1, pageSize = 500, count = 100)
        assertEquals(100, echoed500.pageSize)
        assertTrue("the other 83 results are on page 2", echoed500.hasMorePages)
        assertFalse(page(total = 183, page = 2, pageSize = 500, count = 83).hasMorePages)
        assertEquals(0, page(total = 0, page = 1, pageSize = -3, count = 0).pageSize)

        // The 10 000-result window: live, page 666 at size 15 is the last one that answers (page
        // 667 is a 502), even though `total` reports 10 000.
        assertTrue(page(total = 10_000, page = 665, pageSize = 15, count = 15).hasMorePages)
        assertFalse(page(total = 10_000, page = 666, pageSize = 15, count = 15).hasMorePages)
        assertTrue(page(total = 10_000, page = 99, pageSize = 100, count = 100).hasMorePages)
        assertFalse(page(total = 10_000, page = 100, pageSize = 100, count = 100).hasMorePages)
        assertFalse("an absurd page must not overflow", page(total = 10_000, page = Int.MAX_VALUE, pageSize = 100, count = 1).hasMorePages)
        assertFalse(page(total = 10_000, page = Int.MIN_VALUE, pageSize = 100, count = 1).hasMorePages)
    }

    @Test
    fun boundingBoxIsNormalisedBeforeSerialising(): Unit = runBlocking {
        CoreStub().use { stub ->
            // Live: swapped latitudes are a 502; swapped longitudes return a wrapped-around, wider box.
            stub.handler = { fixture("core_search_bank_en") }
            val swapped = BBox(minLatitude = 40.51, minLongitude = 68.79, maxLatitude = 40.49, maxLongitude = 68.77)
            SearchManager().search("bank", SearchOptions(boundingBox = swapped))
            assertEquals("40.51,68.77,40.49,68.79", stub.requests.first().query("bbox"))

            val lngSwapped = BBox(minLatitude = 40.49, minLongitude = 68.79, maxLatitude = 40.51, maxLongitude = 68.77)
            assertEquals("40.51,68.77,40.49,68.79", SearchOptions.bboxParameter(lngSwapped))
            val ordered = BBox(minLatitude = 40.49, minLongitude = 68.77, maxLatitude = 40.51, maxLongitude = 68.79)
            assertEquals("40.51,68.77,40.49,68.79", SearchOptions.bboxParameter(ordered))
        }
    }

    /** Android addition: `searchInBounds` restricts the search with the backend's corner order. */
    @Test
    fun searchInBoundsSendsTheBackendBoxOrder(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_bank_en") }
            val box = BBox(minLatitude = 40.49, minLongitude = 68.77, maxLatitude = 40.51, maxLongitude = 68.79)
            SearchManager().searchInBounds("bank", box, SearchOptions(bbox = "ignored"))
            assertEquals("40.51,68.77,40.49,68.79", stub.requests.first().query("bbox"))
        }
    }

    // --- Search: detail / boundary ---

    @Test
    fun placeDetailDecodesLiveSearchDataEnvelope(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_detail_133847") }
            val place = SearchManager().placeDetail(id = 133847)

            val request = stub.requests.first()
            assertEquals("/api/search/133847", request.urlPath)
            assertEquals("false", request.query("is_bus_stop"))
            assertEquals("test-key", request.query("api_key"))

            assertEquals(133847, place.id)
            assertEquals("Guliston shoh 28", place.name)
            assertEquals("Guliston shoh", place.summary)
            assertEquals(YPlaceCategory(id = 790, name = "bino"), place.category)
            assertEquals("the detail payload carries no tags", emptyList<String>(), place.tags)
            assertEquals("Guliston shoh", place.address?.street)
            assertEquals("28", place.address?.building)
            assertEquals("Guliston shahri", place.address?.district)
            assertEquals(
                "detail spells it full_address, search spells it fullAddress",
                "Guliston shoh 28, Guliston shahri, , , Uzbekistan",
                place.address?.fullAddress,
            )
            assertEquals(40.51225184850005, place.coordinate?.latitude ?: 0.0, 1e-12)
        }
    }

    @Test
    fun busStopDetailFallsBackWhenTheBusServiceFails(): Unit = runBlocking {
        CoreStub().use { stub ->
            // Live: `is_bus_stop=true` answers 502 "Bus service unavailable" for every stop, while
            // the same id without the flag returns the place.
            stub.handler = { request ->
                if (request.query("is_bus_stop") == "true") fixture("core_search_detail_bus_502", code = 502)
                else fixture("core_search_detail_22330")
            }
            val place = SearchManager().placeDetail(id = 22330, isBusStop = true)

            assertEquals(22330, place.id)
            assertEquals("Shkoladnissa1", place.name)
            assertEquals(listOf("true", "false"), stub.requests.map { it.query("is_bus_stop") })
        }
    }

    @Test
    fun nonBusStopDetailServerErrorIsNotRetried(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_detail_bus_502", code = 502) }
            val error = expectFailure<YarrowError.Http>("expected an HTTP error") {
                SearchManager().placeDetail(id = 22330, isBusStop = false)
            }
            assertEquals(502, error.status)
            assertEquals("Bus service unavailable", error.serverMessage)
            assertEquals(1, stub.requests.size)
        }
    }

    @Test
    fun placeDetailWithNullOrScalarDataThrowsDecodingInsteadOfCrashing(): Unit = runBlocking {
        CoreStub().use { stub ->
            for (data in listOf("null", "\"oops\"", "5", "true")) {
                stub.handler = { json("""{"search":{"success":true,"message":"ok","data":$data},"bus":null,"boundary":null}""") }
                val error = expectFailure<YarrowError.Decoding>("$data must throw") { SearchManager().placeDetail(id = 133847) }
                assertTrue(error.detail, error.detail.contains("search.data"))
            }
            stub.handler = { json("""{"search":"down"}""") }
            expectFailure<YarrowError.Decoding>("a scalar `search` must throw") { SearchManager().placeDetail(id = 133847) }
        }
    }

    @Test
    fun placeDetailUnsuccessfulSearchIsAnError(): Unit = runBlocking {
        CoreStub().use { stub ->
            for (data in listOf("null", """{"id":133847,"name":"Guliston shoh 28"}""")) {
                stub.handler = { json("""{"search":{"success":false,"message":"Place not found","data":$data},"bus":null}""") }
                val error = expectFailure<YarrowError.Http>("search.success == false must throw (data: $data)") {
                    SearchManager().placeDetail(id = 133847, isBusStop = true)
                }
                assertEquals(200, error.status)
                assertEquals("Place not found", error.serverMessage)
            }
            // A bus-stop lookup is only retried on a 5xx, not on an unsuccessful 200.
            assertEquals(2, stub.requests.size)
        }
    }

    @Test
    fun boundaryNotFoundIsNoResults(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_boundary_404", code = 404) }
            // Expected: the live 404 {"detail":"Boundary not found"}.
            expectFailure<YarrowError.NoResults>("expected NoResults") { SearchManager().boundary(id = 291988) }
            assertEquals("/api/search/boundary/291988", stub.requests.first().urlPath)
        }
    }

    /** The live mahalla shape (trimmed): a flat body with the geometry as a stringified MultiPolygon. */
    @Test
    fun adminAreaDecodesLiveMahalla(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_boundary_mfy_598") }

            val area = SearchManager().adminArea(id = 598)

            val request = stub.requests.first()
            assertEquals("GET", request.method)
            assertEquals("/api/search/boundary/598", request.urlPath)
            assertEquals("test-key", request.query("api_key"))

            assertEquals(598, area.id)
            assertEquals("Bog'ishamol mahallasi", area.name)
            assertEquals("backend type \"mfy\"", AdminArea.Level.MAHALLA, area.level)
            assertEquals("Guliston shahar", area.parentName)
            assertEquals(Coordinate(latitude = 40.51188490752475, longitude = 68.76741831224297), area.centroid)
            assertEquals(1, area.polygons.size)
            assertEquals("one outer ring, no holes", 1, area.polygons[0].size)
            assertEquals(14, area.polygons[0][0].size)
            assertEquals(
                "GeoJSON [lng, lat] read in that order",
                Coordinate(latitude = 40.510994772131866, longitude = 68.77693316136258),
                area.polygons[0][0].first(),
            )
            val bounds = area.bounds ?: throw AssertionError("no bounds")
            assertEquals(40.509318077334754, bounds.minLatitude, 0.0)
            assertEquals(40.514785307276796, bounds.maxLatitude, 0.0)
            assertEquals(68.7598023713571, bounds.minLongitude, 0.0)
            assertEquals(68.77693316136258, bounds.maxLongitude, 0.0)
            assertEquals(area.centroid, area.labelCoordinate)
            assertTrue(area.contains(area.centroid ?: throw AssertionError("no centroid")))
            assertFalse("the Guliston test point lies in another mahalla", area.contains(guliston))
        }
    }

    @Test
    fun adminAreaDecodesLiveDistrict(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_boundary_district_206") }

            val area = SearchManager().adminArea(id = 206)

            assertEquals("Guliston shahar", area.name)
            assertEquals("a city of district rank", AdminArea.Level.DISTRICT, area.level)
            assertNull("districts carry no parent today", area.parentName)
            assertEquals(16, area.polygons.first().first().size)
            assertTrue(area.contains(guliston))
            assertEquals(area.polygons[0][0], area.outerRing)
        }
    }

    /** `boundary(id)` reads the same live shape (it used to throw NoResults on it): the outer ring of the largest polygon. */
    @Test
    fun boundaryReturnsTheLiveOuterRing(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_boundary_mfy_598") }
            val ring = SearchManager().boundary(id = 598)
            assertEquals(14, ring.size)
            assertEquals("a closed GeoJSON ring", ring.first(), ring.last())
        }
    }

    /** Regions (and the country) have no boundary on the backend yet: the live 404. */
    @Test
    fun adminAreaNotFoundIsNoResults(): Unit = runBlocking {
        CoreStub().use { stub ->
            stub.handler = { fixture("core_search_boundary_404", code = 404) }
            expectFailure<YarrowError.NoResults>("expected NoResults") { SearchManager().adminArea(id = 11) }
            assertEquals("/api/search/boundary/11", stub.requests.first().urlPath)
        }
    }

    @Test
    fun adminAreaWithoutGeometryIsNoResults(): Unit = runBlocking {
        CoreStub().use { stub ->
            for (body in listOf(
                """{"success":true,"name":"X","type":"mfy","geometry_json":null}""",
                """{"success":true,"name":"X","type":"mfy","geometry_json":"not json"}""",
                """{"success":true,"name":"X","type":"mfy","geometry_json":"{\"type\":\"Polygon\",\"coordinates\":[[[68.7,40.5],[68.8,40.5]]]}"}""",
                "{}",
            )) {
                stub.handler = { json(body) }
                expectFailure<YarrowError.NoResults>("expected NoResults for $body") { SearchManager().adminArea(id = 1) }
            }
        }
    }
}
