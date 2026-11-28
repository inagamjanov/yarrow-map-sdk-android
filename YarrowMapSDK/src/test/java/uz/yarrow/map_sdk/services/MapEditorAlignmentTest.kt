// The map-editor surface pinned to the gateway's OpenAPI spec and the live behaviour: port of the
// map-editor cases of the iOS CoreAPIAlignmentTests (its search and routing cases belong to other
// slices). Requests run through the real Transport against StubServer (key "test-key", GATEWAY_ONLY),
// so each test checks what the SDK sends (path, headers, JSON body) and how it reads the answer.
//
// Not ported from these cases: the `httpShouldHandleCookies` checks of
// testAuthorizeNormalisesTheToken (OkHttp keeps no cookie jar in the SDK, so there is no stored
// cookie to suppress), and the SearchManager.categories() half of
// testEmptySuccessBodyIsSuccessForIgnoredResponses (search slice).

package uz.yarrow.map_sdk.services

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.core.authorizationHeaders
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.service.IncidentCategory
import uz.yarrow.map_sdk.service.MapEditorManager
import uz.yarrow.map_sdk.service.MapSuggestion
import uz.yarrow.map_sdk.service.SuggestionAction
import uz.yarrow.map_sdk.service.SuggestionDraft
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.testing.StubServer
import java.time.Instant

class MapEditorAlignmentTest {

    private val guliston = Coordinate(latitude = 40.4995, longitude = 68.7813)

    private fun stub() = StubServer(accessToken = "test-key", language = "ru", fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY)

    private fun suggestion(json: String): MapSuggestion? = MapSuggestion.fromJson(JsonValue.from(parse(json)))

    private fun coordinates(vararg values: Double) = JsonValue.Arr(values.map { JsonValue.Num(it) })

    /** `EditSuggestionSchema.required` in the spec. */
    private val editSchemaRequired = setOf(
        "object_id", "action", "geometry_type", "geometry_data", "properties", "status", "created_at",
    )

    // --- Authorization ---

    @Test
    fun userTokenIsSentAsBearerAndAccessTokenCookie() = runBlocking {
        stub().use { stub ->
            stub.respond { json("[]") }
            val token = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.c2lnbmF0dXJl-_"

            MapEditorManager(token = token).mySuggestions()

            val request = stub.requests().first()
            assertEquals("/api/map-editor/user", request.encodedPath)
            assertEquals("Bearer $token", request.getHeader("Authorization"))
            assertEquals("access_token=$token", request.getHeader("Cookie"))
        }
    }

    @Test
    fun noTokenSendsNoUserCredentials() = runBlocking {
        stub().use { stub ->
            stub.respond { json("[]") }
            MapEditorManager().suggestions()
            val request = stub.requests().first()
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("Cookie"))
        }
    }

    @Test
    fun authorizeNormalisesTheToken() {
        // A full header value is accepted without doubling the scheme.
        val prefixed = authorizationHeaders("  Bearer abc.def  ")
        assertEquals("Bearer abc.def", prefixed["Authorization"])
        assertEquals("access_token=abc.def", prefixed["Cookie"])

        // A token that would corrupt the Cookie header is sent as the bearer only.
        val unsafe = authorizationHeaders("abc;def")
        assertEquals("Bearer abc;def", unsafe["Authorization"])
        assertNull(unsafe["Cookie"])

        val blank = authorizationHeaders("   ")
        assertNull(blank["Authorization"])
        assertNull(blank["Cookie"])
    }

    @Test
    fun unauthenticatedResponseSurfacesAsHttp401() = runBlocking {
        // Live: every map-editor operation answers 401 {"detail":"Not authenticated"} without a token.
        stub().use { stub ->
            stub.respond { fixture("core_map_editor_401", code = 401) }
            val error = yarrowError { MapEditorManager().suggestionCount() }
            assertTrue("unexpected $error", error is YarrowError.Http)
            assertEquals(401, (error as YarrowError.Http).status)
            assertEquals("Not authenticated", error.serverMessage)
        }
    }

    @Test
    fun statusIsEncodedAsOnePathSegment() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"data":[]}""") }
            MapEditorManager(token = "t").suggestions(withStatus = "in review/x")
            assertEquals("/api/map-editor/status/in%20review%2Fx", stub.requests().first().encodedPath)
        }
    }

    // --- Payloads ---

    @Test
    fun createBodyIsTheSpecMapEditorSchema() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"message":"ok"}""") }
            MapEditorManager(token = "t").reportIncident(
                IncidentCategory.ROAD_CLOSED, at = guliston, comment = "Blocked", placeId = 291988, placeName = "Bank",
            )

            val request = stub.requests().first()
            assertEquals("POST", request.method)
            assertEquals("/api/map-editor/", request.encodedPath)
            val body = request.jsonBody
            assertEquals(setOf("object_id", "action", "geometry_type", "geometry_data", "properties"), body.keySet())
            assertEquals("an integer, as iOS writes it", "291988", body.get("object_id").asJsonPrimitive.asString)
            assertEquals("create", body.get("action").asString)
            assertEquals("point", body.get("geometry_type").asString)
            val geometry = body.getAsJsonObject("geometry_data")
            assertEquals("GeoJSON order: lng, lat", listOf(68.7813, 40.4995), geometry.getAsJsonArray("coordinates").map { it.asDouble })
            val properties = body.getAsJsonObject("properties")
            assertEquals("road_closed", properties.get("category").asString)
            assertEquals("Blocked", properties.get("comment").asString)
        }
    }

    @Test
    fun draftUpdateSendsEditSchemaWithTheStoredCreatedAt() = runBlocking {
        stub().use { stub ->
            stub.respond { request ->
                if (request.method == "GET") json("""{"id":42,"object_id":0,"action":"create","status":"pending","created_at":1758726000}""")
                else json("{}")
            }
            val draft = SuggestionDraft(
                action = SuggestionAction.UPDATE,
                geometryData = mapOf("coordinates" to coordinates(68.78, 40.5)),
                properties = mapOf("comment" to JsonValue.Str("moved")),
            )

            MapEditorManager(token = "t").updateSuggestion(id = 42, draft = draft, status = "approved")

            val requests = stub.requests()
            assertEquals("created_at is read back before the edit", listOf("GET", "PUT"), requests.map { it.method })
            val put = requests[1]
            assertEquals("/api/map-editor/42", put.encodedPath)
            assertEquals("access_token=t", put.getHeader("Cookie"))
            val body = put.jsonBody
            assertTrue("${body.keySet()}", body.keySet().containsAll(editSchemaRequired))
            assertFalse(body.has("reject_reason"))
            assertEquals("update", body.get("action").asString)
            assertEquals("approved", body.get("status").asString)
            assertEquals("1758726000", body.get("created_at").asJsonPrimitive.asString)
        }
    }

    @Test
    fun draftUpdateWithExplicitCreatedAtSkipsTheRead() = runBlocking {
        stub().use { stub ->
            stub.respond { json("{}") }
            val draft = SuggestionDraft(action = SuggestionAction.DELETE, geometryData = emptyMap())
            MapEditorManager(token = "t").updateSuggestion(
                id = 7, draft = draft, status = "rejected", rejectReason = "duplicate", createdAt = 123,
            )
            val requests = stub.requests()
            assertEquals(listOf("PUT"), requests.map { it.method })
            val body = requests.first().jsonBody
            assertEquals(123, body.get("created_at").asInt)
            assertEquals("duplicate", body.get("reject_reason").asString)
        }
    }

    @Test
    fun draftUpdateNeverInventsCreatedAt() = runBlocking {
        val draft = SuggestionDraft(action = SuggestionAction.UPDATE, geometryData = mapOf("coordinates" to coordinates(68.78, 40.5)))

        // The stored suggestion has no readable created_at: throw, send nothing.
        for (stored in listOf("""{"id":42,"status":"pending"}""", """{"id":42,"created_at":"yesterday"}""")) {
            stub().use { stub ->
                stub.respond { json(stored) }
                val error = yarrowError { MapEditorManager(token = "t").updateSuggestion(id = 42, draft = draft, status = "approved") }
                assertTrue("an edit must not invent created_at ($stored): $error", error is YarrowError.Decoding)
                assertTrue(error.message, (error as YarrowError.Decoding).detail.contains("created_at"))
                assertEquals(stored, listOf("GET"), stub.requests().map { it.method })
            }
        }

        // The read itself fails: its error is passed on, nothing is sent.
        stub().use { stub ->
            stub.respond { json("""{"detail":"Auth service unavailable"}""", code = 502) }
            val error = yarrowError { MapEditorManager(token = "t").updateSuggestion(id = 42, draft = draft, status = "approved") }
            assertTrue("a failed read must fail the edit: $error", error is YarrowError.Http)
            assertEquals(502, (error as YarrowError.Http).status)
            assertEquals(listOf("GET"), stub.requests().map { it.method })
        }

        // An unrecognised body: NoResults, nothing is sent.
        stub().use { stub ->
            stub.respond { json("""{"message":"ok"}""") }
            val error = yarrowError { MapEditorManager(token = "t").updateSuggestion(id = 42, draft = draft, status = "approved") }
            assertTrue("an unreadable suggestion must fail the edit: $error", error is YarrowError.NoResults)
            assertEquals(listOf("GET"), stub.requests().map { it.method })
        }
    }

    @Test
    fun suggestionReadAcceptsListShapedResponses() = runBlocking {
        val bodies = listOf(
            """[{"id":42,"created_at":1758726000}]""",
            """{"data":[{"id":41,"created_at":1},{"id":42,"created_at":1758726000}]}""",
        )
        for (stored in bodies) {
            stub().use { stub ->
                stub.respond { request -> if (request.method == "GET") json(stored) else json("{}") }
                val draft = SuggestionDraft(action = SuggestionAction.UPDATE, geometryData = emptyMap())
                MapEditorManager(token = "t").updateSuggestion(id = 42, draft = draft, status = "approved")
                val put = stub.requests().last()
                assertEquals("PUT", put.method)
                assertEquals(stored, 1758726000L, put.jsonBody.get("created_at").asLong)
            }
        }
    }

    @Test
    fun statusUpdateWithoutCreatedAtThrowsAndSendsNothing() = runBlocking {
        stub().use { stub ->
            val stored = suggestion("""{"id": 9, "status": "pending"}""") ?: error("no suggestion")
            val error = yarrowError { MapEditorManager(token = "t").updateSuggestion(stored, status = "approved") }
            assertTrue("an edit must not invent created_at: $error", error is YarrowError.Decoding)
            assertTrue(error.message, (error as YarrowError.Decoding).detail.contains("created_at"))
            assertEquals(0, stub.requestCount)
        }
    }

    @Test
    fun emptySuccessBodyIsSuccessForIgnoredResponses() = runBlocking {
        for (status in listOf(200, 204)) {
            stub().use { stub ->
                stub.respond { json(if (status == 200) " \n" else "", code = status) }
                MapEditorManager(token = "t").deleteSuggestion(id = 7)
                val requests = stub.requests()
                assertEquals(listOf("DELETE"), requests.map { it.method })
                assertEquals("/api/map-editor/7", requests.first().encodedPath)
            }
        }
        stub().use { stub ->
            stub.respond { json("", code = 204) }
            MapEditorManager(token = "t").updateSuggestion(
                id = 7, draft = SuggestionDraft(action = SuggestionAction.DELETE, geometryData = emptyMap()),
                status = "rejected", createdAt = 1,
            )
            assertEquals(1, stub.requestCount)
        }
    }

    @Test
    fun statusUpdateResendsTheStoredSuggestion() = runBlocking {
        stub().use { stub ->
            stub.respond { json("{}") }
            val stored = suggestion(
                """
                {"id": 9, "object_id": "291988", "action": "create", "geometry_type": "point",
                 "geometry_data": {"type": "Point", "coordinates": "[68.78, 40.5]"},
                 "properties": {"category": "crash"}, "status": "pending",
                 "created_at": "2026-09-24T18:30:00Z"}
                """
            ) ?: error("no suggestion")

            MapEditorManager(token = "t").updateSuggestion(stored, status = "rejected", rejectReason = "dup")

            val request = stub.requests().first()
            assertEquals("PUT", request.method)
            assertEquals("/api/map-editor/9", request.encodedPath)
            val body = request.jsonBody
            assertTrue(body.keySet().containsAll(editSchemaRequired))
            assertEquals("291988", body.get("object_id").asJsonPrimitive.asString)
            assertEquals("[68.78, 40.5]", body.getAsJsonObject("geometry_data").get("coordinates").asString)
            assertEquals("crash", body.getAsJsonObject("properties").get("category").asString)
            assertEquals("rejected", body.get("status").asString)
            assertEquals("dup", body.get("reject_reason").asString)
            assertEquals("ISO created_at -> epoch seconds", "1790274600", body.get("created_at").asJsonPrimitive.asString)
        }
    }

    @Test
    fun mapSuggestionDecodesCreatedAtInEveryShape() {
        val seconds = suggestion("""{"id": 1, "created_at": 1758726000}""") ?: error("no suggestion")
        assertEquals("1758726000", seconds.createdAt)
        assertEquals(Instant.ofEpochSecond(1758726000), seconds.createdDate)
        assertEquals(1758726000L, seconds.createdAtTimestamp)

        val millis = suggestion("""{"id": "2", "created_at": 1758726000123}""") ?: error("no suggestion")
        assertEquals("a numeric-string id is accepted", 2, millis.id)
        assertEquals(Instant.ofEpochMilli(1758726000123), millis.createdDate)
        assertEquals("the stored unit round-trips", 1758726000123L, millis.createdAtTimestamp)

        val python = suggestion("""{"id": 3, "created_at": "2026-09-24T18:30:00.123456"}""") ?: error("no suggestion")
        assertEquals("2026-09-24T18:30:00.123456", python.createdAt)
        val pythonDate = python.createdDate ?: error("no date")
        assertEquals(1_790_274_600.123, pythonDate.epochSecond + pythonDate.nano / 1e9, 0.001)

        val missing = suggestion("""{"id": 4, "created_at": null}""") ?: error("no suggestion")
        assertNull(missing.createdAt)
        assertNull(missing.createdDate)
        assertNull("id is the one required field", suggestion("""{"object_id": 1}"""))
    }

    // --- Android: existing API keeps working ---

    @Test
    fun storedGeometryIsKeptForResubmission() {
        val stored = suggestion("""{"id": 5, "geometry_data": {"type": "Point", "coordinates": [68.78, 40.5]}}""") ?: error("no suggestion")
        assertEquals(Coordinate(latitude = 40.5, longitude = 68.78), stored.coordinate)
        assertEquals(JsonValue.Str("Point"), stored.geometryData["type"])
        // The original nine-argument constructor still builds a suggestion (no stored geometry).
        val legacy = MapSuggestion(5, null, "create", "point", null, emptyMap(), "pending", null, "1")
        assertEquals(emptyMap<String, JsonValue>(), legacy.geometryData)
    }

    @Test
    fun aNonFiniteDraftIsRejectedBeforeSending() = runBlocking {
        stub().use { stub ->
            stub.respond { json("{}") }
            val error = yarrowError {
                MapEditorManager(token = "t").reportIncident(IncidentCategory.HAZARD, at = Coordinate(latitude = Double.NaN, longitude = 68.0))
            }
            assertTrue("unexpected $error", error is YarrowError.Unsupported)
            assertEquals(0, stub.requestCount)
        }
    }
}
