// The map-service API (/api/map-service/...): saved places, place folders, and feedback. Port of
// the iOS MapServiceTests.
//
//  - Requests are checked against the backend's OpenAPI spec itself (fixture
//    map-service_openapi_subset.json): every operation is covered, paths / methods / query
//    parameters match, and every request body validates against its schema exactly.
//  - Responses are undocumented and need a user session, so none could be captured. Decoding is
//    tested on hand-written samples in the shapes the gateway is known to produce (snake_case,
//    protobuf camelCase with string ids and dropped defaults, envelopes, wrapper keys).
//  - The two error bodies are real, captured from the live gateway without / with a bad token.
//
// Manager tests run the real Transport against StubServer (fallback AUTOMATIC, the production
// default: map-service requests have no GIS fallback, so an error surfaces after one request).

package uz.yarrow.map_sdk.services

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uz.yarrow.map_sdk.core.ApiRequest
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.TransportHost
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.core.allFeedback
import uz.yarrow.map_sdk.core.createFeedback
import uz.yarrow.map_sdk.core.createPlaceFolder
import uz.yarrow.map_sdk.core.createSavedPlace
import uz.yarrow.map_sdk.core.deleteFeedback
import uz.yarrow.map_sdk.core.deletePlaceFolder
import uz.yarrow.map_sdk.core.deleteSavedPlace
import uz.yarrow.map_sdk.core.feedback
import uz.yarrow.map_sdk.core.feedbackRating
import uz.yarrow.map_sdk.core.myFeedback
import uz.yarrow.map_sdk.core.placeFolders
import uz.yarrow.map_sdk.core.savedPlaces
import uz.yarrow.map_sdk.core.updateFeedback
import uz.yarrow.map_sdk.core.updatePlaceFolder
import uz.yarrow.map_sdk.core.updateSavedPlace
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Feedback
import uz.yarrow.map_sdk.model.FeedbackAuthor
import uz.yarrow.map_sdk.model.FeedbackObjectType
import uz.yarrow.map_sdk.model.FeedbackRating
import uz.yarrow.map_sdk.model.FeedbackTarget
import uz.yarrow.map_sdk.model.SavedPlace
import uz.yarrow.map_sdk.model.SavedPlaceFolder
import uz.yarrow.map_sdk.model.SavedPlaceType
import uz.yarrow.map_sdk.model.dto.FeedbackCreateBody
import uz.yarrow.map_sdk.model.dto.FeedbackDTO
import uz.yarrow.map_sdk.model.dto.FeedbackPatchBody
import uz.yarrow.map_sdk.model.dto.FeedbackRatingDTO
import uz.yarrow.map_sdk.model.dto.FolderCreateBody
import uz.yarrow.map_sdk.model.dto.FolderPatchBody
import uz.yarrow.map_sdk.model.dto.MapServiceDate
import uz.yarrow.map_sdk.model.dto.MapServiceItemDTO
import uz.yarrow.map_sdk.model.dto.MapServiceListDTO
import uz.yarrow.map_sdk.model.dto.PlaceFolderDTO
import uz.yarrow.map_sdk.model.dto.SavedPlaceCreateBody
import uz.yarrow.map_sdk.model.dto.SavedPlaceDTO
import uz.yarrow.map_sdk.model.dto.SavedPlacePatchBody
import uz.yarrow.map_sdk.model.dto.YarrowIdAvatar
import uz.yarrow.map_sdk.service.FeedbackManager
import uz.yarrow.map_sdk.service.SavedPlacesManager
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.YarrowResult
import uz.yarrow.map_sdk.testing.Fixtures
import uz.yarrow.map_sdk.testing.StubServer
import java.time.Instant
import kotlin.math.abs

class MapServiceTest {

    // --- Helpers ---

    private fun stub() = StubServer(accessToken = "test", language = "ru", fallback = YarrowMaps.FallbackPolicy.AUTOMATIC)

    private val savedPlaces get() = SavedPlacesManager(token = "user-token")
    private val feedbackManager get() = FeedbackManager(token = "user-token")

    private fun bodyString(request: ApiRequest): String =
        request.bodyData?.toString(Charsets.UTF_8) ?: error("missing body")

    private fun folders(json: String) = MapServiceListDTO.decode(parse(json), PlaceFolderDTO)
    private fun places(json: String) = MapServiceListDTO.decode(parse(json), SavedPlaceDTO)
    private fun reviews(json: String) = MapServiceListDTO.decode(parse(json), FeedbackDTO)
    private fun rating(json: String, target: FeedbackTarget = FeedbackTarget.place(42)) =
        FeedbackRatingDTO.decode(parse(json)).mapped(target)

    private fun seconds(instant: Instant?): Double = instant?.let { it.epochSecond + it.nano / 1e9 } ?: 0.0

    private fun assertClose(expected: Double, actual: Double, accuracy: Double, message: String = "") {
        assertTrue("$message: $actual is not within $accuracy of $expected", abs(expected - actual) <= accuracy)
    }

    private fun str(value: String) = JsonValue.Str(value)

    // --- Spec: endpoints ---

    private class EndpointCase(val request: ApiRequest, val template: String, val method: String, val bodySchema: String?)

    private fun endpointCases(): List<EndpointCase> {
        val token = "tok"
        val folderCreate = FolderCreateBody(name = "Work", description = "Trips", isShowUp = false)
        val placeCreate = SavedPlaceCreateBody(
            type = SavedPlaceType.HOME.wireValue, name = "Home", lat = 40.4995, lng = 68.7813, folderId = 4, address = "Guliston",
        )
        val feedbackCreate = FeedbackCreateBody(
            objectId = 42, objectType = FeedbackObjectType.PLACE.wireValue, rating = 5, text = "Great",
            properties = mapOf("source" to str("ios")),
        )
        return listOf(
            EndpointCase(Endpoint.allFeedback(token), "/api/map-service/feedback", "get", null),
            EndpointCase(Endpoint.myFeedback(token), "/api/map-service/feedback/me", "get", null),
            EndpointCase(Endpoint.feedback(FeedbackTarget.stop(17), token), "/api/map-service/feedback/object", "get", null),
            EndpointCase(Endpoint.feedbackRating(FeedbackTarget.trip(3), token), "/api/map-service/feedback/rating", "get", null),
            EndpointCase(Endpoint.createFeedback(feedbackCreate, token), "/api/map-service/feedback", "post", "SaveFeedbackSchema"),
            EndpointCase(
                Endpoint.updateFeedback(11, FeedbackPatchBody(rating = 4, text = "Ok"), token),
                "/api/map-service/feedback/{feedback_id}", "patch", "UpdateFeedbackSchema",
            ),
            EndpointCase(Endpoint.deleteFeedback(11, token), "/api/map-service/feedback/{feedback_id}", "delete", null),
            EndpointCase(Endpoint.placeFolders(token), "/api/map-service/folders", "get", null),
            EndpointCase(Endpoint.createPlaceFolder(folderCreate, token), "/api/map-service/folders", "post", "SaveFolderSchema"),
            EndpointCase(
                Endpoint.updatePlaceFolder(4, FolderPatchBody(name = "Renamed"), token),
                "/api/map-service/folders/{folder_id}", "patch", "UpdateFolderSchema",
            ),
            EndpointCase(Endpoint.deletePlaceFolder(4, token), "/api/map-service/folders/{folder_id}", "delete", null),
            EndpointCase(Endpoint.savedPlaces(4, token), "/api/map-service/places", "get", null),
            EndpointCase(Endpoint.savedPlaces(null, token), "/api/map-service/places", "get", null),
            EndpointCase(Endpoint.createSavedPlace(placeCreate, token), "/api/map-service/places", "post", "SavePlaceSchema"),
            EndpointCase(
                Endpoint.updateSavedPlace(5, SavedPlacePatchBody(folderId = 4, name = "Gym"), token),
                "/api/map-service/places/{place_id}", "patch", "UpdatePlaceSchema",
            ),
            EndpointCase(Endpoint.deleteSavedPlace(5, token), "/api/map-service/places/{place_id}", "delete", null),
        )
    }

    @Test
    fun endpointsCoverEveryMapServiceOperationInTheSpec() {
        val spec = MapServiceSpec.load()
        val covered = endpointCases().map { "${it.method} ${it.template}" }.toSet()
        val operations = spec.operations.map { "${it.method} ${it.path}" }.toSet()
        assertEquals(15, operations.size)
        assertEquals("SDK endpoints and spec operations differ", operations, covered)
    }

    @Test
    fun endpointsMatchSpecPathsMethodsQueryAndAuth() {
        val spec = MapServiceSpec.load()
        for (case in endpointCases()) {
            val label = "${case.method.uppercase()} ${case.template}"
            val operation = spec.operation(case.template, case.method) ?: error("$label: not in the spec")
            val request = case.request

            assertEquals(label, TransportHost.GATEWAY, request.host)
            assertEquals(label, case.method, request.method.name.lowercase())
            assertTrue("$label: concrete path /api/${request.path}", MapServiceSpec.pathMatches("/api/" + request.path, case.template))
            assertFalse("$label: the gateway 404s on a trailing slash", request.path.endsWith("/"))

            // The spec secures every map-service operation with HTTPBearer.
            assertTrue(label, operation.requiresBearer)
            assertEquals(label, "tok", request.bearerToken)
            assertTrue(label, request.includeApiKey)

            val sent = request.query.filterValues { it != null }.keys
            assertTrue("$label: query $sent", operation.queryParameters.containsAll(sent))
            assertTrue("$label: query $sent", sent.containsAll(operation.requiredQueryParameters))

            assertEquals(label, case.bodySchema, operation.requestBodySchema)
            if (case.bodySchema != null) {
                val body = parse(bodyString(request))
                assertEquals("$label: body does not match ${case.bodySchema}", emptyList<String>(), spec.validate(body, case.bodySchema))
            } else {
                assertNull(label, request.bodyData)
            }
        }
    }

    @Test
    fun objectQueriesUseTheSpecEnumNames() {
        val spec = MapServiceSpec.load()
        assertEquals(spec.enumValues("FeedbackObjectType"), FeedbackObjectType.entries.map { it.wireValue }.toSet())
        assertEquals(spec.enumValues("PlaceType"), SavedPlaceType.entries.map { it.wireValue }.toSet())

        val request = Endpoint.feedbackRating(FeedbackTarget.place(42), null)
        assertEquals("FEEDBACK_OBJECT_TYPE_PLACE", request.query["object_type"])
        assertEquals("42", request.query["object_id"])
        assertEquals("7", Endpoint.savedPlaces(7, null).query["folder_id"])
        val unfiltered = Endpoint.savedPlaces(null, null).query
        assertTrue(unfiltered.containsKey("folder_id"))
        assertNull(unfiltered["folder_id"])
    }

    // --- Spec: request bodies ---

    @Test
    fun everyBodyVariantValidatesAgainstItsSchema() {
        val spec = MapServiceSpec.load()
        val variants = listOf(
            "SaveFolderSchema" to Endpoint.createPlaceFolder(FolderCreateBody(name = "Home", description = null, isShowUp = true), null),
            "SaveFolderSchema" to Endpoint.createPlaceFolder(FolderCreateBody(name = "Work", description = "Trips", isShowUp = false), null),
            "UpdateFolderSchema" to Endpoint.updatePlaceFolder(1, FolderPatchBody(), null),
            "UpdateFolderSchema" to Endpoint.updatePlaceFolder(1, FolderPatchBody(name = "A", description = "B", isShowUp = false), null),
            "SavePlaceSchema" to Endpoint.createSavedPlace(
                SavedPlaceCreateBody(type = SavedPlaceType.CUSTOM.wireValue, name = "Gym", lat = -90.0, lng = 180.0, folderId = null, address = null),
                null,
            ),
            "SavePlaceSchema" to Endpoint.createSavedPlace(
                SavedPlaceCreateBody(
                    type = SavedPlaceType.WORK.wireValue, name = "Office", lat = 40.4995, lng = 68.7813, folderId = 3, address = "Guliston, 1/2",
                ),
                null,
            ),
            "UpdatePlaceSchema" to Endpoint.updateSavedPlace(1, SavedPlacePatchBody(folderId = 3), null),
            "UpdatePlaceSchema" to Endpoint.updateSavedPlace(
                1,
                SavedPlacePatchBody(folderId = 3, type = SavedPlaceType.HOME.wireValue, name = "Home", address = "Addr", lat = 41.3, lng = 69.2),
                null,
            ),
            "SaveFeedbackSchema" to Endpoint.createFeedback(
                FeedbackCreateBody(objectId = 1, objectType = FeedbackObjectType.ROUTE.wireValue, rating = 1, text = null, properties = null),
                null,
            ),
            "SaveFeedbackSchema" to Endpoint.createFeedback(
                FeedbackCreateBody(
                    objectId = 1, objectType = FeedbackObjectType.TRIP.wireValue, rating = 5, text = "Fast",
                    properties = mapOf("tags" to JsonValue.Arr(listOf(str("clean"), str("on_time"))), "n" to JsonValue.Num(2.0)),
                ),
                null,
            ),
            "UpdateFeedbackSchema" to Endpoint.updateFeedback(1, FeedbackPatchBody(), null),
            "UpdateFeedbackSchema" to Endpoint.updateFeedback(1, FeedbackPatchBody(rating = 3, text = "Hmm"), null),
        )
        for ((schema, request) in variants) {
            val text = bodyString(request)
            assertEquals("$schema: $text", emptyList<String>(), spec.validate(parse(text), schema))
        }
    }

    @Test
    fun theValidatorRejectsSchemaViolations() {
        // Guards the guard: the validator must flag what the body tests rely on it to flag.
        val spec = MapServiceSpec.load()
        fun rejects(schema: String, vararg body: Pair<String, Any>) = spec.validate(MapServiceSpec.jsonOf(*body), schema).isNotEmpty()
        assertTrue("a number is not a boolean", rejects("SaveFolderSchema", "name" to "A", "is_show_up" to 1))
        assertTrue("unknown key", rejects("SaveFolderSchema", "name" to "A", "isShowUp" to true))
        assertTrue("missing required name", rejects("SaveFolderSchema", "description" to "A"))
        assertTrue("missing required folder_id", rejects("UpdatePlaceSchema", "name" to "A"))
        assertTrue("not an enum member", rejects("SaveFeedbackSchema", "object_id" to 1, "object_type" to "PLACE", "rating" to 5))
        assertTrue(
            "rating above 5",
            rejects("SaveFeedbackSchema", "object_id" to 1, "object_type" to "FEEDBACK_OBJECT_TYPE_PLACE", "rating" to 6),
        )
        assertTrue("latitude out of range", rejects("SavePlaceSchema", "type" to "PLACE_TYPE_HOME", "name" to "A", "lat" to 91, "lng" to 0))
        assertTrue("fraction is not an integer", rejects("UpdatePlaceSchema", "folder_id" to 1.5))
    }

    @Test
    fun requestBodiesAreByteExact() {
        assertEquals(
            """{"is_show_up":true,"name":"Home"}""",
            bodyString(Endpoint.createPlaceFolder(FolderCreateBody(name = "Home", description = null, isShowUp = true), null)),
        )
        assertEquals(
            """{"description":"Trips","is_show_up":false,"name":"Work"}""",
            bodyString(Endpoint.createPlaceFolder(FolderCreateBody(name = "Work", description = "Trips", isShowUp = false), null)),
        )
        assertEquals("""{"is_show_up":false}""", bodyString(Endpoint.updatePlaceFolder(1, FolderPatchBody(isShowUp = false), null)))
        assertEquals("{}", bodyString(Endpoint.updatePlaceFolder(1, FolderPatchBody(), null)))
        assertEquals(
            """{"address":"Guliston, Navoiy 1/2","folder_id":7,"lat":40.4995,"lng":68.7813,"name":"Home","type":"PLACE_TYPE_HOME"}""",
            bodyString(
                Endpoint.createSavedPlace(
                    SavedPlaceCreateBody(type = "PLACE_TYPE_HOME", name = "Home", lat = 40.4995, lng = 68.7813, folderId = 7, address = "Guliston, Navoiy 1/2"),
                    null,
                )
            ),
        )
        assertEquals("""{"folder_id":7}""", bodyString(Endpoint.updateSavedPlace(1, SavedPlacePatchBody(folderId = 7), null)))
        assertEquals(
            """{"object_id":42,"object_type":"FEEDBACK_OBJECT_TYPE_PLACE","properties":{"source":"ios"},"rating":5,"text":"Great"}""",
            bodyString(
                Endpoint.createFeedback(
                    FeedbackCreateBody(objectId = 42, objectType = "FEEDBACK_OBJECT_TYPE_PLACE", rating = 5, text = "Great", properties = mapOf("source" to str("ios"))),
                    null,
                )
            ),
        )
        assertEquals("""{"rating":4}""", bodyString(Endpoint.updateFeedback(1, FeedbackPatchBody(rating = 4), null)))
    }

    // --- Decoding: folders ---

    @Test
    fun folderListDecodesRawSnakeCaseArray() {
        val list = folders(
            """
            [{"id": 1, "name": "Work", "description": "Trips", "is_show_up": true,
              "created_at": "2026-09-24T10:15:30Z", "updated_at": null},
             {"id": 2, "name": "Hidden", "description": "", "is_show_up": false}]
            """
        ).mapNotNull { it.mapped() }
        assertEquals(listOf(1, 2), list.map { it.id })
        assertEquals("Work", list[0].name)
        assertEquals("Trips", list[0].description)
        assertTrue(list[0].isShownOnMap)
        assertEquals(Instant.ofEpochSecond(1_790_244_930), list[0].createdAt)
        assertNull(list[0].updatedAt)
        assertNull("an empty string is protobuf's unset", list[1].description)
        assertFalse(list[1].isShownOnMap)
        assertEquals(emptyList<SavedPlace>(), list[1].places)
    }

    @Test
    fun folderListDecodesProtobufCamelCaseWithDroppedDefaults() {
        // How the gateway relays protobuf replies elsewhere: camelCase, int64 as strings, and
        // default values (false, "") left out.
        val list = folders(
            """
            {"folders": [{"id": "12", "name": "Work", "isShowUp": true, "createdAt": "2026-09-24T10:15:30.250Z"},
                         {"id": "13", "name": "Hidden"}]}
            """
        ).mapNotNull { it.mapped() }
        assertEquals(listOf(12, 13), list.map { it.id })
        assertTrue(list[0].isShownOnMap)
        assertClose(1_790_244_930.25, seconds(list[0].createdAt), 0.001)
        assertFalse("a dropped bool is false", list[1].isShownOnMap)
    }

    @Test
    fun folderListFindsWrappedArraysAndSkipsBadRows() {
        val wrapped = folders("""{"total": 3, "items": [{"name": "no id"}, 5, null, "x", {"id": 3, "name": "Ok"}, {"id": 4, "name": "Too"}]}""")
        assertEquals(listOf(3, 4), wrapped.mapNotNull { it.mapped() }.map { it.id })

        val nested = folders("""{"result": {"folders": [{"folder_id": 8, "title": "Via alt keys"}]}}""")
        assertEquals(8, nested.first().mapped()?.id)
        assertEquals("Via alt keys", nested.first().mapped()?.name)

        assertEquals("protobuf drops an empty list entirely", 0, folders("{}").size)
        assertEquals(0, folders("null").size)
        // Bare numbers in a list are not rows, and a list of nothing but them is not a list of folders.
        decodingFailure("[5, 6]") { folders("[5, 6]") }
    }

    @Test
    fun listNeverReadsALoneObjectOfAnotherKindAsARow() {
        // The folder answering places(inFolder): it has an id, but nothing a place has.
        decodingFailure("folder as places") { places("""{"id": 3, "name": "Work", "is_show_up": true}""") }
        assertEquals(
            "the folder with its places list, which is empty",
            0, places("""{"id": 3, "name": "Work", "is_show_up": true, "places": []}""").size,
        )
        // An object summary answering the reviews endpoint.
        assertEquals(0, reviews("""{"id": 5, "object_id": 42, "feedbacks": []}""").size)
        decodingFailure("summary as reviews") { reviews("""{"id": 5, "object_id": 42}""") }
        // A place is not a folder, and neither are a folder list's embedded places.
        decodingFailure("place as folders") { folders("""{"id": 10, "name": "Pharmacy", "lat": 40.5, "lng": 68.78, "folder_id": 1}""") }
        decodingFailure("places as folders") { folders("""{"places": [{"id": 10, "name": "Pharmacy", "lat": 40.5, "lng": 68.78}]}""") }

        // A lone object carrying the entity's own fields is still one row.
        assertEquals(listOf(5), places("""{"id": 5, "type": "PLACE_TYPE_HOME", "name": "Home"}""").map { it.id })
        assertEquals(listOf(6), places("""{"id": 6, "name": "Gym", "lat": 40.5, "lng": 68.78}""").map { it.id })
        assertEquals(listOf(3), folders("""{"id": 3, "name": "Work", "is_show_up": true}""").map { it.id })
        assertEquals(listOf(7), reviews("""{"id": 7, "rating": 4}""").map { it.id })
    }

    @Test
    fun listFindsRowsUnderAnUnknownTopLevelKey() {
        assertEquals(
            "protobuf names a repeated field in the singular",
            listOf(1), places("""{"place": [{"id": 1, "name": "A", "lat": 1, "lng": 2}]}""").map { it.id },
        )
        assertEquals(listOf(2), folders("""{"folder": [{"id": 2, "name": "B"}]}""").map { it.id })
        assertEquals(listOf(3), folders("""{"total": 1, "rows": [{"id": 3, "name": "C"}]}""").map { it.id })
        assertEquals(listOf(4), reviews("""{"list": [{"id": 4, "rating": 5}]}""").map { it.id })
        // An object holding rows that carry the entity's fields: the rows, not the object ...
        assertEquals(
            listOf(1, 2),
            reviews("""{"id": 42, "rating": 4.5, "reviews_page": [{"id": 1, "rating": 5}, {"id": 2, "rating": 4}]}""").map { it.id },
        )
        // ... while sub-objects without them never replace an object that is the entity.
        assertEquals(
            listOf(5),
            places("""{"id": 5, "type": "PLACE_TYPE_HOME", "lat": 1, "lng": 2, "photos": [{"id": 9, "url": "x"}]}""").map { it.id },
        )
        // Two arrays that could each be the list: any pick would be a guess.
        decodingFailure("two arrays") { folders("""{"rows": [{"id": 1, "name": "A"}], "other": [{"id": 2}]}""") }
    }

    @Test
    fun listIsEmptyOnlyForAnEmptyResponse() {
        val empty = listOf(
            "[]", "{}", "null", """{"data": null}""", """{"success": true, "message": "OK", "data": null}""",
            """{"folders": []}""", """{"data": {"folders": []}}""", """{"id": 77, "folders": []}""",
            """{"page": 1, "pageSize": 15}""", """{"page": 1, "pageSize": 15, "aggregations": {}}""", """{"total": "0"}""",
        )
        for (text in empty) assertEquals(text, 0, folders(text).size)
        val unreadable = listOf(
            "5", "\"x\"", "true", "[5, 6]", """[{"name": "no id"}]""", """{"detail": "x"}""",
            """{"total": 3}""", """{"rows": 1}""", """{"data": {"detail": "x"}}""",
        )
        for (text in unreadable) {
            val message = decodingFailure(text) { folders(text) }
            assertTrue("$text: $message", message.contains("folders"))
        }
    }

    @Test
    fun folderEmbeddedPlacesAreDecoded() {
        val list = folders(
            """
            [{"id": 1, "name": "Favourites", "is_show_up": true,
              "places": [{"id": 10, "type": "PLACE_TYPE_CUSTOM", "name": "Pharmacy", "lat": 40.5, "lng": 68.78, "folder_id": 1}]}]
            """
        )
        val folder = list.first().mapped() ?: error("no folder")
        assertEquals(listOf(10), folder.places.map { it.id })
        assertEquals(1, folder.places.first().folderId)
    }

    // --- Decoding: places ---

    @Test
    fun placeDecodesTheSavePlaceSchemaShape() {
        val list = places(
            """
            [{"id": 5, "type": "PLACE_TYPE_HOME", "name": "Home", "lat": 40.4995, "lng": 68.7813,
              "folder_id": null, "address": "Guliston, Navoiy 1", "created_at": "2026-09-24 10:15:30.123456",
              "user_id": 77}]
            """
        )
        val place = list.first().mapped() ?: error("no place")
        assertEquals(5, place.id)
        assertEquals(SavedPlaceType.HOME, place.type)
        assertEquals("Home", place.name)
        assertEquals(Coordinate(latitude = 40.4995, longitude = 68.7813), place.coordinate)
        assertNull(place.folderId)
        assertEquals("Guliston, Navoiy 1", place.address)
        assertClose(1_790_244_930.123456, seconds(place.createdAt), 1e-5, "a zone-less Python timestamp is UTC")
    }

    @Test
    fun placeDecodesProtobufStringsAndAlternativeGeometry() {
        val list = places(
            """
            {"places": [
              {"id": "6", "type": "PLACE_TYPE_WORK", "name": "Office", "lat": "40.51", "lng": "68.77", "folderId": "3"},
              {"id": 7, "type": "home", "name": "Nested", "location": {"latitude": 41.3, "longitude": 69.2}, "folderId": "0"},
              {"id": 8, "type": "PLACE_TYPE_UNSPECIFIED", "name": "GeoJSON",
               "geometry": {"type": "Point", "coordinates": [68.7813, 40.4995]}},
              {"id": 9, "name": "No coordinate"},
              {"type": "PLACE_TYPE_HOME", "name": "No id", "lat": 1, "lng": 2}
            ]}
            """
        ).mapNotNull { it.mapped() }
        assertEquals("a row without an id is dropped", listOf(6, 7, 8, 9), list.map { it.id })

        assertEquals(SavedPlaceType.WORK, list[0].type)
        assertEquals(Coordinate(latitude = 40.51, longitude = 68.77), list[0].coordinate)
        assertEquals(3, list[0].folderId)

        assertEquals(SavedPlaceType.HOME, list[1].type)
        assertEquals(Coordinate(latitude = 41.3, longitude = 69.2), list[1].coordinate)
        assertNull("folder 0 is protobuf's unset", list[1].folderId)

        assertEquals("an unknown type falls back to custom", SavedPlaceType.CUSTOM, list[2].type)
        assertEquals("GeoJSON is [lng, lat]", Coordinate(latitude = 40.4995, longitude = 68.7813), list[2].coordinate)

        assertNull(list[3].coordinate)
        assertEquals(SavedPlaceType.CUSTOM, list[3].type)
    }

    // --- Decoding: feedback ---

    @Test
    fun feedbackDecodesAuthorShapedLikeUserIDSchema() {
        val list = reviews(
            """
            [{"id": 31, "object_id": 42, "object_type": "FEEDBACK_OBJECT_TYPE_PLACE", "rating": 4,
              "text": "Clean and quick", "properties": {"source": "ios", "photos": 2},
              "user": {"id": 77, "first_name": "Ali", "last_name": "Valiyev"},
              "created_at": "2026-09-24T15:15:30+05:00"}]
            """
        )
        val review = list.first().mapped() ?: error("no review")
        assertEquals(31, review.id)
        assertEquals(FeedbackTarget.place(42), review.target)
        assertEquals(4, review.rating)
        assertEquals("Clean and quick", review.text)
        assertEquals(str("ios"), review.properties["source"])
        assertEquals(JsonValue.Num(2.0), review.properties["photos"])
        assertEquals(FeedbackAuthor(id = 77, firstName = "Ali", lastName = "Valiyev"), review.author)
        assertEquals("Ali Valiyev", review.author?.displayName)
        assertEquals(Instant.ofEpochSecond(1_790_244_930), review.createdAt)
    }

    @Test
    fun feedbackDecodesCamelCaseFlatAuthorAndLenientValues() {
        val list = reviews(
            """
            {"feedbacks": [
              {"id": "32", "objectId": "9", "objectType": "stop", "rating": 5.0, "userId": "78", "firstName": "Olga",
               "properties": "{\"line\": \"12\"}", "createdAt": 1790244930},
              {"id": 33, "rating": 3, "text": "  "}
            ]}
            """
        ).mapNotNull { it.mapped() }
        assertEquals(listOf(32, 33), list.map { it.id })
        assertEquals(FeedbackTarget.stop(9), list[0].target)
        assertEquals(5, list[0].rating)
        assertEquals(FeedbackAuthor(id = 78, firstName = "Olga", lastName = null), list[0].author)
        assertEquals("stringified JSON object", mapOf("line" to str("12")), list[0].properties)
        assertEquals(Instant.ofEpochSecond(1_790_244_930), list[0].createdAt)
        assertNull(list[1].target)
        assertNull("blank text is no text", list[1].text)
        assertNull(list[1].author)
    }

    // The Yarrow web app's review mapper reads a FLAT author (user_id, user_first_name,
    // user_last_name) and is_accepted; the fixtures are shaped like the data it maps.

    @Test
    fun feedbackDecodesTheWebAppsFlatAuthorAndModerationState() {
        val envelope = parse(Fixtures.text("feedback_object_web")).asJsonObject
        val list = MapServiceListDTO.decode(envelope.get("data"), FeedbackDTO).mapNotNull { it.mapped() }
        assertEquals(listOf(101, 102, 103), list.map { it.id })

        val ali = list[0]
        assertEquals(FeedbackTarget.place(133847), ali.target)
        assertEquals("Ali Valiyev", ali.authorName)
        assertEquals(77, ali.authorId)
        assertEquals(
            "a path is resolved against the Yarrow ID host, as the web app does",
            "https://id.yarrow.uz/media/avatars/77.png", ali.authorAvatarUrl,
        )
        assertEquals(
            FeedbackAuthor(id = 77, firstName = "Ali", lastName = "Valiyev", avatarUrl = "https://id.yarrow.uz/media/avatars/77.png"),
            ali.author,
        )
        assertEquals(true, ali.isAccepted)
        assertEquals(str("Guliston shoh 28"), ali.properties["name"])
        assertEquals(MapServiceDate.parse("2026-09-20T09:30:00Z"), ali.createdAt)

        val olga = list[1]
        assertEquals("an empty last name is no last name", "Olga", olga.authorName)
        assertEquals(78, olga.authorId)
        assertEquals("an absolute avatar URL is kept", "https://id.yarrow.uz/media/avatars/78.jpg", olga.authorAvatarUrl)
        assertEquals(false, olga.isAccepted)
        assertNull(olga.text)

        val bobur = list[2]
        assertEquals("a name without an id still names the author", "Bobur", bobur.authorName)
        assertNull(bobur.authorId)
        assertNull("FeedbackAuthor needs an id", bobur.author)
        assertNull(bobur.authorAvatarUrl)
        assertNull("not sent: the web app shows it as pending", bobur.isAccepted)
        assertEquals("only is_accepted == true is published", listOf(true, false, false), list.map { it.isPublished })
    }

    @Test
    fun feedbackDecodesTheProtobufSpellingsOfTheFlatAuthor() {
        val envelope = parse(Fixtures.text("feedback_me_web")).asJsonObject
        val list = MapServiceListDTO.decode(envelope.get("data"), FeedbackDTO).mapNotNull { it.mapped() }
        assertEquals(listOf(FeedbackTarget.stop(19257), FeedbackTarget.place(133847)), list.map { it.target })
        assertEquals(listOf("Ali Valiyev", "Ali"), list.map { it.authorName })
        assertEquals(listOf(77, 77), list.map { it.authorId })
        assertEquals("protobuf drops a false is_accepted", listOf(null, true), list.map { it.isAccepted })
        assertEquals("a review without is_accepted is pending", listOf(false, true), list.map { it.isPublished })
        assertEquals(
            "a relative path gets a slash and escaping",
            "https://id.yarrow.uz/media/avatars/77%20new.png", list[1].authorAvatarUrl,
        )
    }

    @Test
    fun feedbackAvatarResolution() {
        assertEquals("https://id.yarrow.uz/media/a.png", YarrowIdAvatar.url("/media/a.png"))
        assertEquals("https://id.yarrow.uz/media/a.png", YarrowIdAvatar.url("media/a.png"))
        assertEquals("https://cdn.yarrow.uz/a.png", YarrowIdAvatar.url("https://cdn.yarrow.uz/a.png"))
        assertEquals("https://cdn.yarrow.uz/a.png", YarrowIdAvatar.url("//cdn.yarrow.uz/a.png"))
        assertNull(YarrowIdAvatar.url("  "))
        assertNull(YarrowIdAvatar.url("null"))
    }

    @Test
    fun feedbackPublicInitDerivesTheAuthorFields() {
        val author = FeedbackAuthor(id = 5, firstName = "Ali", lastName = null, avatarUrl = "https://id.yarrow.uz/a.png")
        val review = Feedback(id = 1, objectType = FeedbackObjectType.PLACE, objectId = 2, rating = 5, author = author)
        assertEquals("Ali", review.authorName)
        assertEquals(5, review.authorId)
        assertEquals(author.avatarUrl, review.authorAvatarUrl)
        assertNull(review.isAccepted)
        val anonymous = Feedback(id = 2, objectType = FeedbackObjectType.PLACE, objectId = 2, rating = 4)
        assertNull(anonymous.authorName)
        assertNull(anonymous.authorId)
    }

    @Test
    fun ratingDecodesEveryPlausibleShape() {
        val target = FeedbackTarget.place(42)
        assertEquals(FeedbackRating(target, average = 4.5, count = null), rating("4.5"))
        assertEquals(4.5, rating("\"4.5\"").average, 0.0)
        assertEquals(FeedbackRating(target, average = 0.0, count = null), rating("null"))
        assertEquals("protobuf drops a 0.0 average", 0.0, rating("{}").average, 0.0)
        assertEquals(FeedbackRating(target, average = 4.25, count = 8), rating("""{"average_rating": 4.25, "count": "8"}"""))
        assertEquals(FeedbackRating(target, average = 3.5, count = 2), rating("""{"averageRating": 3.5, "totalCount": 2}"""))
        assertEquals(FeedbackRating(target, average = 3.0, count = 2), rating("""{"rating": {"average": 3, "total": 2}}"""))
        assertEquals(
            FeedbackRating(target, average = 4.8, count = 10),
            rating("""{"object_id": 42, "rating": 4.8, "feedback_count": 10}"""),
        )
    }

    @Test
    fun ratingFindsANestedAverageNextToATopLevelCount() {
        val target = FeedbackTarget.place(42)
        assertEquals(FeedbackRating(target, average = 4.5, count = 12), rating("""{"rating": {"avg": 4.5}, "total": 12}"""))
        assertEquals(FeedbackRating(target, average = 4.0, count = 7), rating("""{"stats": {"average": 4}, "count": 7}"""))
        assertEquals(
            "the top-level count wins",
            FeedbackRating(target, average = 3.0, count = 5), rating("""{"rating": {"average": 3, "count": 2}, "total": 5}"""),
        )
        assertEquals(FeedbackRating(target, average = 0.0, count = 0), rating("""{"summary": {"count": 0}}"""))
    }

    @Test
    fun ratingRejectsShapesWithoutAnAverageItCanFind() {
        val unreadable = listOf(
            """{"mean": 4.5}""", """{"mean": 4.5, "count": 3}""", """{"count": 3}""",
            """{"object_id": 42, "total": "12"}""", """{"stats": {"mean": 4}}""",
            """{"average": "n/a"}""", """{"average": "nan"}""", "[4.5]", "true", "\"abc\"",
        )
        for (text in unreadable) decodingFailure(text) { rating(text) }
        // Still "no ratings yet": nothing unread could be the average, and nothing is counted.
        val noRatings = listOf(
            "null", "{}", """{"count": 0}""", """{"rating": null, "count": "0"}""",
            """{"object_id": 42, "object_type": "FEEDBACK_OBJECT_TYPE_PLACE"}""", """{"success": true, "message": "OK"}""",
        )
        for (text in noRatings) assertEquals(text, 0.0, rating(text, FeedbackTarget.place(1)).average, 0.0)
    }

    // --- Decoding: create / update responses ---

    @Test
    fun itemResponseFindsTheEntityOrItsBareID() {
        assertEquals(5, MapServiceItemDTO.decode(parse("5"), PlaceFolderDTO)?.id)
        assertEquals(5, MapServiceItemDTO.decode(parse("\"5\""), PlaceFolderDTO)?.id)
        assertEquals(5, MapServiceItemDTO.decode(parse("""{"id": 5}"""), PlaceFolderDTO)?.id)
        assertEquals(6, MapServiceItemDTO.decode(parse("""{"message": "ok", "folder": {"id": 6, "name": "A"}}"""), PlaceFolderDTO)?.id)
        assertEquals(7, MapServiceItemDTO.decode(parse("""{"place": {"id": 7, "folder_id": 2}}"""), SavedPlaceDTO)?.id)
        assertNull("a place's folder_id is not its id", MapServiceItemDTO.decode(parse("""{"folder_id": 2}"""), SavedPlaceDTO))
        assertNull(MapServiceItemDTO.decode(parse("""{"message": "Created"}"""), FeedbackDTO))
        assertNull(MapServiceItemDTO.decode(parse("true"), FeedbackDTO))
        assertNull(MapServiceItemDTO.decode(parse("null"), FeedbackDTO))
    }

    @Test
    fun datesParseTheFormatsBackendsEmit() {
        val instant = Instant.ofEpochSecond(1_790_244_930)
        assertEquals(instant, MapServiceDate.parse("2026-09-24T10:15:30Z"))
        assertEquals(instant, MapServiceDate.parse("2026-09-24T10:15:30"))
        assertEquals(instant, MapServiceDate.parse("2026-09-24 10:15:30"))
        assertEquals(instant, MapServiceDate.parse("2026-09-24T15:15:30+05:00"))
        assertEquals(instant, MapServiceDate.parse("2026-09-24 10:15:30 +00:00"))
        assertClose(1_790_244_930.5, seconds(MapServiceDate.parse("2026-09-24T10:15:30.500000000Z")), 1e-6)
        assertEquals(instant, MapServiceDate.parse("1790244930"))
        assertEquals(instant, MapServiceDate.epoch(1_790_244_930_000.0))
        assertEquals(Instant.ofEpochSecond(1_790_208_000), MapServiceDate.parse("2026-09-24"))
        assertNull(MapServiceDate.parse(""))
        assertNull(MapServiceDate.parse("yesterday"))
    }

    // --- Managers: folders ---

    @Test
    fun foldersSendsUserTokenAndUnwrapsTheEnvelope() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"success": true, "message": "OK", "data": [{"id": 1, "name": "Work", "is_show_up": true}]}""") }
            val folders = savedPlaces.folders()
            assertEquals(listOf(SavedPlaceFolder(id = 1, name = "Work", isShownOnMap = true)), folders)

            val requests = stub.requests()
            assertEquals(1, requests.size)
            val sent = requests[0]
            assertEquals("GET", sent.method)
            assertEquals("/api/map-service/folders", sent.encodedPath)
            assertEquals(mapOf("api_key" to "test"), sent.query)
            assertEquals("Bearer user-token", sent.getHeader("Authorization"))
            // The spec also declares an access_token cookie; Transport mirrors the token there.
            assertEquals("access_token=user-token", sent.getHeader("Cookie"))
            assertEquals("ru", sent.getHeader("Accept-Language"))
            assertNull(sent.bodyText)
        }
    }

    @Test
    fun createFolderCompletesAnEchoedIDFromTheRequest() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"id": 9}""") }
            val folder = savedPlaces.createFolder(name = "Work", description = "Trips", isShownOnMap = false)
            assertEquals(SavedPlaceFolder(id = 9, name = "Work", description = "Trips", isShownOnMap = false), folder)

            val sent = stub.requests().first()
            assertEquals("POST", sent.method)
            assertEquals("/api/map-service/folders", sent.encodedPath)
            assertEquals("""{"description":"Trips","is_show_up":false,"name":"Work"}""", sent.bodyText)
        }
    }

    @Test
    fun createFolderPrefersTheResponseAndToleratesAnAcknowledgement() = runBlocking {
        stub().use { stub ->
            stub.respond {
                json("""{"success": true, "data": {"id": 10, "name": "Work (server)", "isShowUp": true, "createdAt": "2026-09-24T10:15:30Z"}}""")
            }
            val echoed = savedPlaces.createFolder(name = "Work")
            assertEquals(10, echoed?.id)
            assertEquals("Work (server)", echoed?.name)
            assertEquals(Instant.ofEpochSecond(1_790_244_930), echoed?.createdAt)

            stub.respond { json("""{"success": true, "message": "Folder created"}""") }
            val acknowledged = savedPlaces.createFolder(name = "Work")
            assertNull(acknowledged)
        }
    }

    @Test
    fun updateFolderReturnsOnlyAFullEcho() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"id": 4, "name": "Renamed", "is_show_up": true}""") }
            val updated = savedPlaces.updateFolder(id = 4, name = "Renamed")
            assertEquals(SavedPlaceFolder(id = 4, name = "Renamed", isShownOnMap = true), updated)
            val sent = stub.requests().last()
            assertEquals("PATCH", sent.method)
            assertEquals("/api/map-service/folders/4", sent.encodedPath)
            assertEquals("""{"name":"Renamed"}""", sent.bodyText)

            stub.respond { json("""{"id": 4}""") }
            val partial = savedPlaces.updateFolder(id = 4, isShownOnMap = false)
            assertNull("an id alone cannot describe the folder's other fields", partial)
        }
    }

    @Test
    fun deleteFolderAcceptsANullBody() = runBlocking {
        stub().use { stub ->
            stub.respond { json("null") }
            savedPlaces.deleteFolder(id = 4)
            val sent = stub.requests().first()
            assertEquals("DELETE", sent.method)
            assertEquals("/api/map-service/folders/4", sent.encodedPath)
            assertNull(sent.bodyText)
        }
    }

    // --- Managers: places ---

    @Test
    fun placesSendsTheFolderFilterOnlyWhenGiven() = runBlocking {
        stub().use { stub ->
            stub.respond {
                json("""[{"id": 5, "type": "PLACE_TYPE_HOME", "name": "Home", "lat": 40.4995, "lng": 68.7813, "folder_id": 7}]""")
            }
            val inFolder = savedPlaces.places(inFolder = 7)
            assertEquals(
                listOf(SavedPlace(id = 5, type = SavedPlaceType.HOME, name = "Home", coordinate = Coordinate(40.4995, 68.7813), folderId = 7)),
                inFolder,
            )
            savedPlaces.places()

            val requests = stub.requests()
            assertEquals(listOf("/api/map-service/places", "/api/map-service/places"), requests.map { it.encodedPath })
            assertEquals(mapOf("api_key" to "test", "folder_id" to "7"), requests[0].query)
            assertEquals(mapOf("api_key" to "test"), requests[1].query)
        }
    }

    @Test
    fun savePlaceSendsTheSchemaBodyAndCompletesTheResult() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"success": true, "message": "Saved", "data": {"id": "21"}}""") }
            val coordinate = Coordinate(latitude = 40.4995, longitude = 68.7813)
            val place = savedPlaces.savePlace(name = "Office", at = coordinate, type = SavedPlaceType.WORK, address = "Guliston", folderId = 3)
            assertEquals(
                SavedPlace(id = 21, type = SavedPlaceType.WORK, name = "Office", coordinate = coordinate, address = "Guliston", folderId = 3),
                place,
            )
            val sent = stub.requests().first()
            assertEquals("POST", sent.method)
            assertEquals("/api/map-service/places", sent.encodedPath)
            assertEquals(
                """{"address":"Guliston","folder_id":3,"lat":40.4995,"lng":68.7813,"name":"Office","type":"PLACE_TYPE_WORK"}""",
                sent.bodyText,
            )
        }
    }

    @Test
    fun updatePlaceAlwaysSendsTheRequiredFolderID() = runBlocking {
        stub().use { stub ->
            stub.respond {
                json("""{"place": {"id": 5, "type": "PLACE_TYPE_HOME", "name": "Home", "lat": 41.3, "lng": 69.25, "folder_id": 7}}""")
            }
            val moved = savedPlaces.updatePlace(id = 5, folderId = 7, coordinate = Coordinate(latitude = 41.3, longitude = 69.25))
            assertEquals(Coordinate(latitude = 41.3, longitude = 69.25), moved?.coordinate)
            val sent = stub.requests().first()
            assertEquals("PATCH", sent.method)
            assertEquals("/api/map-service/places/5", sent.encodedPath)
            assertEquals("""{"folder_id":7,"lat":41.3,"lng":69.25}""", sent.bodyText)
        }
    }

    @Test
    fun deletePlaceSendsNoBody() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"message": "Deleted"}""") }
            savedPlaces.deletePlace(id = 5)
            val sent = stub.requests().first()
            assertEquals("DELETE", sent.method)
            assertEquals("/api/map-service/places/5", sent.encodedPath)
            assertNull(sent.bodyText)
        }
    }

    // --- Managers: feedback ---

    @Test
    fun feedbackForObjectQueriesAndFillsTheTarget() = runBlocking {
        stub().use { stub ->
            stub.respond {
                json(
                    """{"feedbacks": [{"id": 1, "rating": 5, "text": "Great"}, """ +
                        """{"id": 2, "rating": 2, "object_type": "FEEDBACK_OBJECT_TYPE_PLACE", "object_id": 42}]}"""
                )
            }
            val list = feedbackManager.feedback(FeedbackTarget.place(42))
            assertEquals(listOf(1, 2), list.map { it.id })
            assertEquals(listOf(FeedbackTarget.place(42), FeedbackTarget.place(42)), list.map { it.target })

            val sent = stub.requests().first()
            assertEquals("GET", sent.method)
            assertEquals("/api/map-service/feedback/object", sent.encodedPath)
            assertEquals(
                mapOf("api_key" to "test", "object_type" to "FEEDBACK_OBJECT_TYPE_PLACE", "object_id" to "42"),
                sent.query,
            )
        }
    }

    @Test
    fun feedbackForObjectReadsTheWebShapedEnvelope() = runBlocking {
        stub().use { stub ->
            stub.respond { fixture("feedback_object_web") }
            val list = feedbackManager.feedback(FeedbackTarget.place(133847))
            assertEquals(listOf("Ali Valiyev", "Olga", "Bobur"), list.map { it.authorName })
            assertEquals(listOf(true, false, null), list.map { it.isAccepted })

            stub.respond { fixture("feedback_me_web") }
            val mine = feedbackManager.myFeedback()
            assertEquals(listOf(201, 202), mine.map { it.id })
            assertEquals(str("Xalq banki"), mine.first().properties["name"])
        }
    }

    @Test
    fun ratingQueriesTheRatingEndpoint() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"average_rating": 4.2, "count": 5}""") }
            val result = feedbackManager.rating(FeedbackTarget.stop(17))
            assertEquals(FeedbackRating(FeedbackTarget.stop(17), average = 4.2, count = 5), result)
            val sent = stub.requests().first()
            assertEquals("/api/map-service/feedback/rating", sent.encodedPath)
            assertEquals("FEEDBACK_OBJECT_TYPE_STOP", sent.query["object_type"])
            assertEquals("17", sent.query["object_id"])
        }
    }

    @Test
    fun submitFeedbackSendsTheSchemaBodyAndCompletesTheResult() = runBlocking {
        stub().use { stub ->
            stub.respond { json("31") }
            val review = feedbackManager.submitFeedback(
                FeedbackTarget.place(42), rating = 5, text = "Great", properties = mapOf("source" to str("ios")),
            )
            assertEquals(
                Feedback(
                    id = 31, objectType = FeedbackObjectType.PLACE, objectId = 42, rating = 5, text = "Great",
                    properties = mapOf("source" to str("ios")),
                ),
                review,
            )
            val sent = stub.requests().first()
            assertEquals("POST", sent.method)
            assertEquals("/api/map-service/feedback", sent.encodedPath)
            assertEquals(
                """{"object_id":42,"object_type":"FEEDBACK_OBJECT_TYPE_PLACE","properties":{"source":"ios"},"rating":5,"text":"Great"}""",
                sent.bodyText,
            )
        }
    }

    @Test
    fun myAndAllFeedbackHitTheirEndpoints() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""[{"id": 1, "rating": 4}]""") }
            val mine = feedbackManager.myFeedback()
            val all = feedbackManager.allFeedback()
            assertEquals(listOf(1), mine.map { it.id })
            assertEquals(listOf(1), all.map { it.id })
            assertEquals(listOf("/api/map-service/feedback/me", "/api/map-service/feedback"), stub.requests().map { it.encodedPath })
        }
    }

    @Test
    fun updateAndDeleteFeedback() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"id": 31, "rating": 3, "text": "Changed my mind"}""") }
            val updated = feedbackManager.updateFeedback(id = 31, rating = 3, text = "Changed my mind")
            assertEquals(3, updated?.rating)
            stub.respond { json("""{"success": true}""") }
            feedbackManager.deleteFeedback(id = 31)

            val requests = stub.requests()
            assertEquals(listOf("PATCH", "DELETE"), requests.map { it.method })
            assertEquals(listOf("/api/map-service/feedback/31", "/api/map-service/feedback/31"), requests.map { it.encodedPath })
            assertEquals("""{"rating":3,"text":"Changed my mind"}""", requests[0].bodyText)
            assertNull(requests[1].bodyText)
        }
    }

    // --- Managers: unreadable responses and invalid input ---

    @Test
    fun unrecognisedResponsesSurfaceAsDecodingErrors() = runBlocking {
        stub().use { stub ->
            // The folder itself answering the places endpoint is not a place.
            stub.respond { json("""{"id": 3, "name": "Work", "is_show_up": true}""") }
            val placesError = yarrowError { savedPlaces.places(inFolder = 3) }
            assertTrue("unexpected $placesError", placesError is YarrowError.Decoding)

            stub.respond { json("""{"detail": "Something odd"}""") }
            val foldersError = yarrowError { savedPlaces.folders() }
            assertTrue("unexpected $foldersError", foldersError is YarrowError.Decoding)
            val reviewsError = yarrowError { feedbackManager.myFeedback() }
            assertTrue("unexpected $reviewsError", reviewsError is YarrowError.Decoding)

            stub.respond { json("""{"mean": 4.5, "count": 3}""") }
            val ratingError = yarrowError { feedbackManager.rating(FeedbackTarget.place(42)) }
            assertTrue("unexpected $ratingError", ratingError is YarrowError.Decoding)
            assertTrue(ratingError.message, (ratingError as YarrowError.Decoding).detail.contains("mean"))

            // An empty envelope is still an empty list.
            stub.respond { json("""{"success": true, "message": "OK", "data": null}""") }
            val none = savedPlaces.places()
            assertEquals(emptyList<SavedPlace>(), none)
        }
    }

    @Test
    fun invalidCoordinatesAreRejectedBeforeSending() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"id": 1}""") }
            val invalid = listOf(
                Coordinate(latitude = Double.NaN, longitude = 68.78), Coordinate(latitude = 40.5, longitude = Double.POSITIVE_INFINITY),
                Coordinate(latitude = 90.5, longitude = 68.78), Coordinate(latitude = 40.5, longitude = -180.5),
            )
            for (coordinate in invalid) {
                val saved = yarrowError { savedPlaces.savePlace(name = "X", at = coordinate) }
                assertTrue("savePlace $coordinate: $saved", saved is YarrowError.Unsupported)
                val moved = yarrowError { savedPlaces.updatePlace(id = 1, folderId = 2, coordinate = coordinate) }
                assertTrue("updatePlace $coordinate: $moved", moved is YarrowError.Unsupported)
            }
            assertEquals("nothing is sent", 0, stub.requestCount)

            // The callback overload reports it as such, not as a network failure.
            val delivery = Delivery<YarrowResult<SavedPlace?>>()
            withMainDispatcher {
                savedPlaces.savePlace(name = "X", at = Coordinate(latitude = Double.NaN, longitude = 0.0)) { delivery.deliver(it) }
                val result = delivery.await()
                assertTrue("unexpected $result", result is YarrowResult.Failure && result.error is YarrowError.Unsupported)
            }

            // The limits themselves are valid.
            savedPlaces.savePlace(name = "Edge", at = Coordinate(latitude = -90.0, longitude = 180.0))
            assertEquals(1, stub.requestCount)
        }
    }

    @Test
    fun unencodableFeedbackPropertiesThrowAYarrowError() = runBlocking {
        stub().use { stub ->
            stub.respond { json("31") }
            val error = yarrowError {
                feedbackManager.submitFeedback(FeedbackTarget.place(42), rating = 5, properties = mapOf("score" to JsonValue.Num(Double.NaN)))
            }
            assertTrue("unexpected $error", error is YarrowError.Unsupported)
            assertTrue("names the field: ${error.message}", (error as YarrowError.Unsupported).detail.contains("score"))
            assertEquals("nothing is sent", 0, stub.requestCount)

            val delivery = Delivery<YarrowResult<Feedback?>>()
            withMainDispatcher {
                feedbackManager.submitFeedback(
                    FeedbackTarget.place(42), rating = 5, properties = mapOf("n" to JsonValue.Num(Double.POSITIVE_INFINITY)),
                ) { delivery.deliver(it) }
                val result = delivery.await()
                assertTrue("unexpected $result", result is YarrowResult.Failure && result.error is YarrowError.Unsupported)
            }
        }
    }

    @Test
    fun updatePlaceOutsideAnyFolderSendsFolderZero() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"id": 5}""") }
            // A place saved without a folder passes its folderId straight through.
            val unfiled = SavedPlace(id = 5, type = SavedPlaceType.CUSTOM, name = "Gym", coordinate = null, folderId = null)
            savedPlaces.updatePlace(id = unfiled.id, folderId = unfiled.folderId, name = "Gym 2")
            savedPlaces.updatePlace(id = 5, folderId = 7, name = "Gym 3")
            val delivery = Delivery<YarrowResult<SavedPlace?>>()
            withMainDispatcher {
                savedPlaces.updatePlace(id = 5, folderId = null, type = SavedPlaceType.WORK) { delivery.deliver(it) }
                val result = delivery.await()
                if (result is YarrowResult.Failure) fail("unexpected ${result.error}")
            }

            val bodies = stub.requests().mapNotNull { it.bodyText }
            assertEquals(
                listOf("""{"folder_id":0,"name":"Gym 2"}""", """{"folder_id":7,"name":"Gym 3"}""", """{"folder_id":0,"type":"PLACE_TYPE_WORK"}"""),
                bodies,
            )
            val spec = MapServiceSpec.load()
            assertEquals(emptyList<String>(), spec.validate(parse(bodies[0]), "UpdatePlaceSchema"))
            // The decoder reads the 0 back as "no folder".
            val echoed = MapServiceItemDTO.decode(parse("""{"id": 5, "name": "Gym 2", "folder_id": 0}"""), SavedPlaceDTO)
            assertNotNull(echoed)
            assertNull(echoed?.mapped()?.folderId)
        }
    }

    @Test
    fun deletesTreatAnEmptySuccessBodyAsSuccess() = runBlocking {
        stub().use { stub ->
            stub.respond { json("", code = 204) }
            savedPlaces.deletePlace(id = 5)
            savedPlaces.deleteFolder(id = 4)
            stub.respond { json(" \n", code = 200) }
            feedbackManager.deleteFeedback(id = 31)
            val requests = stub.requests()
            assertEquals(listOf("DELETE", "DELETE", "DELETE"), requests.map { it.method })
            assertEquals(
                listOf("/api/map-service/places/5", "/api/map-service/folders/4", "/api/map-service/feedback/31"),
                requests.map { it.encodedPath },
            )
        }
    }

    // --- Managers: errors (live-captured bodies) ---

    @Test
    fun missingTokenSurfacesTheGateways401() = runBlocking {
        stub().use { stub ->
            stub.respond { fixture("map-service_unauthenticated_401", code = 401) }
            val error = yarrowError { SavedPlacesManager().folders() }
            assertTrue("unexpected $error", error is YarrowError.Http)
            assertEquals(401, (error as YarrowError.Http).status)
            assertEquals("Not authenticated", error.serverMessage)
            val sent = stub.requests().first()
            assertNull("no token, no Authorization header", sent.getHeader("Authorization"))
            assertNull("no token, no access_token cookie", sent.getHeader("Cookie"))
        }
    }

    @Test
    fun invalidTokenSurfacesTheGateways502WithoutRetrying() = runBlocking {
        stub().use { stub ->
            stub.respond { fixture("map-service_invalid_token_502", code = 502) }
            val error = yarrowError { feedbackManager.rating(FeedbackTarget.place(1)) }
            assertTrue("unexpected $error", error is YarrowError.Http)
            assertEquals(502, (error as YarrowError.Http).status)
            assertEquals("Auth service unavailable", error.serverMessage)
            assertEquals("no fallback host for map-service", 1, stub.requestCount)
        }
    }

    @Test
    fun envelopeFailureIsNotReportedAsSuccess() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"success": false, "message": "Folder not found"}""") }
            val error = yarrowError { savedPlaces.deleteFolder(id = 99) }
            assertTrue("$error", error.message?.contains("Folder not found") == true)
        }
    }

    @Test
    fun completionOverloadsDeliverResults() {
        stub().use { stub ->
            withMainDispatcher {
                stub.respond { json("""[{"id": 3, "name": "Work"}]""") }
                val folders = Delivery<YarrowResult<List<SavedPlaceFolder>>>()
                savedPlaces.folders { folders.deliver(it) }
                when (val result = folders.await()) {
                    is YarrowResult.Success -> assertEquals(listOf(3), result.value.map { it.id })
                    is YarrowResult.Failure -> fail("unexpected ${result.error}")
                }

                stub.respond { fixture("map-service_unauthenticated_401", code = 401) }
                val deleted = Delivery<YarrowResult<Unit>>()
                FeedbackManager().deleteFeedback(id = 1) { deleted.deliver(it) }
                val result = deleted.await()
                assertTrue(
                    "unexpected $result",
                    result is YarrowResult.Failure && (result.error as? YarrowError.Http)?.status == 401,
                )
            }
        }
    }
}
