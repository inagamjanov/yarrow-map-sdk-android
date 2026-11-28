package uz.yarrow.map_sdk.core

import com.google.gson.JsonElement
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uz.yarrow.map_sdk.testing.StubServer

class TransportTest {

    // --- User authorization ---

    @Test
    fun userTokenTravelsAsBearerHeaderAndCookie() {
        val headers = authorizationHeaders("abc.def")
        assertEquals("Bearer abc.def", headers["Authorization"])
        assertEquals("access_token=abc.def", headers["Cookie"])
    }

    @Test
    fun fullHeaderValueIsTolerated() {
        val headers = authorizationHeaders("  Bearer abc.def ")
        assertEquals("Bearer abc.def", headers["Authorization"])
        assertEquals("access_token=abc.def", headers["Cookie"])
    }

    @Test
    fun blankTokenSendsNothing() {
        // Like iOS: only a token that is blank after trimming sends no credentials.
        assertTrue(authorizationHeaders("   ").isEmpty())
        assertTrue(authorizationHeaders("").isEmpty())
    }

    @Test
    fun cookieUnsafeTokenUsesTheHeaderOnly() {
        val headers = authorizationHeaders("a;b c")
        assertEquals("Bearer a;b c", headers["Authorization"])
        assertFalse(headers.containsKey("Cookie"))
    }

    // --- Request bodies ---

    @Test
    fun sortedBodyIsDeterministicAndOmitsNulls() {
        val body = ApiRequest.sortedJsonBody(
            mapOf("z" to 1, "a" to mapOf("y" to "a/b=c", "b" to null), "m" to listOf(mapOf("k" to 2, "c" to 3)))
        ).toString(Charsets.UTF_8)
        assertEquals("""{"a":{"y":"a/b=c"},"m":[{"c":3,"k":2}],"z":1}""", body)
    }

    @Test
    fun explicitJsonNullIsWrittenWhileAbsentFieldsAreOmitted() {
        val body = ApiRequest.sortedJsonBody(
            mapOf("absent" to null, "properties" to mapOf("note" to com.google.gson.JsonNull.INSTANCE, "n" to 1))
        ).toString(Charsets.UTF_8)
        assertEquals("""{"properties":{"n":1,"note":null}}""", body)
    }

    @Test
    fun nonFiniteNumberIsRejectedNamingTheField() {
        try {
            ApiRequest.sortedJsonBody(mapOf("properties" to mapOf("speed" to Double.NaN)))
            fail("expected YarrowError.Unsupported")
        } catch (e: YarrowError.Unsupported) {
            assertTrue(e.detail, e.detail.contains("properties.speed"))
        }
    }

    @Test
    fun pathSegmentEscapesRoutingCharacters() {
        assertEquals("in%20review%2Fx", Endpoint.pathSegment("in review/x"))
        assertEquals("a%3Fb%23c%3Bd", Endpoint.pathSegment("a?b#c;d"))
        assertEquals("approved", Endpoint.pathSegment("approved"))
        assertEquals("%D0%BE%D0%BA", Endpoint.pathSegment("ок"))
    }

    // --- Wire behaviour ---

    @Test
    fun userAuthorizedRequestCarriesKeyLanguageAndToken() = runBlocking {
        StubServer().use { stub ->
            stub.enqueue("""{"ok":true}""")
            val request = ApiRequest(host = TransportHost.GATEWAY, path = "map-editor/user", bearerToken = "t0k")
            Transport().send<JsonElement>(request)
            val recorded = stub.takeRequest()
            assertEquals("/api/map-editor/user?api_key=test-key", recorded.path)
            assertEquals("Bearer t0k", recorded.getHeader("Authorization"))
            assertEquals("access_token=t0k", recorded.getHeader("Cookie"))
            assertEquals("ru", recorded.getHeader("Accept-Language"))
        }
    }

    @Test
    fun keyPathSuccessFalseIsAnHttpError() = runBlocking {
        StubServer().use { stub ->
            stub.enqueue("""{"search":{"success":false,"message":"Not found","data":null}}""")
            val request = ApiRequest(
                host = TransportHost.GATEWAY, path = "search/1", unwrap = Unwrap.KeyPath(listOf("search", "data")),
            )
            try {
                Transport().send<JsonElement>(request)
                fail("expected YarrowError.Http")
            } catch (e: YarrowError.Http) {
                assertEquals(200, e.status)
                assertEquals("Not found", e.serverMessage)
            }
        }
    }

    @Test
    fun gatewayFailureFallsBackToGis() = runBlocking {
        StubServer().use { stub ->
            stub.enqueue("""{"detail":"boom"}""", code = 500)
            stub.enqueue("""{"success":true,"message":"","data":{"v":1}}""")
            val gis = ApiRequest(host = TransportHost.GIS, path = "route/", unwrap = Unwrap.Envelope)
            val request = ApiRequest(host = TransportHost.GATEWAY, path = "routing/route", fallback = listOf(gis))
            val value: JsonElement = Transport().send(request)
            assertEquals(1, value.asJsonObject["v"].asInt)
            assertEquals("/api/routing/route?api_key=test-key", stub.takeRequest().path)
            assertEquals("/gis/route/?api_key=test-key", stub.takeRequest().path)
        }
    }

    @Test
    fun deleteSendsNoBodyAndBlankSuccessDecodesAsNull() = runBlocking {
        StubServer().use { stub ->
            stub.enqueue("")
            val request = ApiRequest(
                host = TransportHost.GATEWAY, path = "map-editor/7", method = HttpMethod.DELETE,
                bodyData = ApiRequest.jsonBody(mapOf("x" to 1)),
            )
            val value: JsonElement? = Transport().send(request)
            assertTrue(value == null || value.isJsonNull)
            val recorded = stub.takeRequest()
            assertEquals("DELETE", recorded.method)
            assertEquals(0L, recorded.bodySize)
        }
    }

    @Test
    fun httpErrorCarriesFastApiDetail() = runBlocking {
        StubServer(fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY).use { stub ->
            stub.enqueue("""{"detail":"Not authenticated"}""", code = 401)
            try {
                Transport().send<JsonElement>(ApiRequest(host = TransportHost.GATEWAY, path = "map-editor/"))
                fail("expected YarrowError.Http")
            } catch (e: YarrowError.Http) {
                assertEquals(401, e.status)
                assertEquals("Not authenticated", e.serverMessage)
            }
        }
    }
}
