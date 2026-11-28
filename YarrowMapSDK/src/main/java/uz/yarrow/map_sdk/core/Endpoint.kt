// Catalogue of API endpoints: paths, gateway vs GIS host selection, response unwrapping, and
// legacy fallbacks.

package uz.yarrow.map_sdk.core

internal object Endpoint {

    /**
     * `GET /api/search/` - POI search, suggestions, category browsing and forward geocoding. Raw
     * `{total, page, pageSize, results, aggregations}` body. [query] carries the spec's parameters
     * (`q` is required, `""` browses); `SearchOptions.queryParameters` builds it.
     */
    fun search(query: Map<String, String?>): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "search/", query = query, unwrap = Unwrap.Raw)

    /**
     * `GET /api/search/{id}?is_bus_stop=` - place detail. The body is
     * `{search:{success,message,data:Place}, bus, boundary}`, so the payload is `search.data`.
     * Transport throws `Http(200, message)` for `search.success == false` and `Decoding` when
     * `search.data` is `null` or not an object.
     */
    fun placeDetail(id: Int, isBusStop: Boolean): ApiRequest =
        ApiRequest(
            host = TransportHost.GATEWAY,
            path = "search/$id",
            query = mapOf("is_bus_stop" to if (isBusStop) "true" else "false"),
            unwrap = Unwrap.KeyPath(listOf("search", "data")),
        )

    /**
     * `GET /api/search/boundary/{id}` - an administrative area's outline by its label id
     * (mahallas and districts): a flat `{success, name, type, district?, centroid, geometry_json}`
     * body whose `geometry_json` is a stringified (Multi)Polygon (`BoundaryDTO`). Answers 404
     * `{"detail":"Boundary not found"}` for ids without one (regions, the country, POIs).
     */
    fun boundary(id: Int): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "search/boundary/$id", unwrap = Unwrap.Raw)

    /**
     * Reverse geocoding. The GIS host serves it today: `POST gis.yarrow.uz/api/geocoding/` with a
     * `{lat,lng}` body. The gateway's spec'd `GET /api/geocoding/address` is only used under
     * GATEWAY_ONLY (with the GIS request kept as its fallback), so switching the policy is all it
     * takes once the gateway endpoint goes live. `GeocodeDTO` decodes both hosts' response shapes.
     */
    fun reverseGeocode(lat: Double, lng: Double): ApiRequest {
        val gis = ApiRequest(
            host = TransportHost.GIS,
            path = "api/geocoding/",
            method = HttpMethod.POST,
            bodyData = ApiRequest.jsonBody(mapOf("lat" to lat.toString(), "lng" to lng.toString())),
            includeApiKey = false,
            unwrap = Unwrap.Envelope,
        )
        if (YarrowMaps.fallbackPolicy != YarrowMaps.FallbackPolicy.GATEWAY_ONLY) return gis
        return ApiRequest(
            host = TransportHost.GATEWAY,
            path = "geocoding/address",
            query = mapOf("latitude" to lat.toString(), "longitude" to lng.toString()),
            unwrap = Unwrap.Raw,
            fallback = listOf(gis),
        )
    }

    /**
     * `POST /api/routing/route` with the spec's `RoutingRequest` body
     * `{profile: "CAR"|"FOOT"|"BICYCLE", coordinates: [{lat,lng}]}`: the schema has no other fields
     * (no alternatives or language flag; the language rides `Accept-Language`). Falls back to the
     * legacy `POST gis.yarrow.uz/route/` with body `{profile, coordinates:[[lat,lng]]}`. Both return
     * the `{success,message,data:{path,directions}}` envelope; `RouteDTO` normalizes the geometry.
     *
     * The gateway answers 502 to more than two coordinates, so `RoutingManager` sends one request
     * per stretch. Coordinates must be finite and in range: `RoutingManager` validates waypoints
     * before calling this.
     *
     * @param coordinates ordered waypoints as (latitude, longitude) pairs.
     */
    fun route(profile: String, coordinates: List<Pair<Double, Double>>): ApiRequest {
        val gatewayBody = ApiRequest.jsonBody(
            mapOf(
                "profile" to profile,
                "coordinates" to coordinates.map { mapOf("lat" to it.first, "lng" to it.second) },
            )
        )
        // The legacy GIS endpoint expects a lowercase profile and [lat,lng] arrays.
        val gisBody = ApiRequest.jsonBody(
            mapOf(
                "profile" to profile.lowercase(),
                "coordinates" to coordinates.map { listOf(it.first, it.second) },
            )
        )
        val gis = ApiRequest(
            host = TransportHost.GIS, path = "route/", method = HttpMethod.POST,
            bodyData = gisBody, includeApiKey = true, unwrap = Unwrap.Envelope,
        )
        return ApiRequest(
            host = TransportHost.GATEWAY, path = "routing/route", method = HttpMethod.POST,
            bodyData = gatewayBody, unwrap = Unwrap.Envelope, fallback = listOf(gis),
        )
    }

    /**
     * `GET /api/bus/{bus_id}` - upcoming arrivals of one bus. Raw response body. NO trailing slash
     * (with one the backend answers 404); the other transit endpoints are in `Endpoint+Transit.kt`.
     */
    fun busArrivals(busStopId: Int): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "bus/$busStopId", unwrap = Unwrap.Raw)

    /** `GET gis.yarrow.uz/api/weather/?lat=&lng=&lang=` returns `{success,message,data:Forecast}`. */
    fun weather(lat: Double?, lng: Double?, lang: String): ApiRequest {
        val query = mutableMapOf<String, String?>("lang" to lang)
        if (lat != null && lng != null) {
            query["lat"] = lat.toString()
            query["lng"] = lng.toString()
        }
        return ApiRequest(
            host = TransportHost.GIS, path = "api/weather/", query = query,
            includeApiKey = false, unwrap = Unwrap.Envelope,
        )
    }

    /** `GET gis.yarrow.uz/icons-image/` - the POI icon manifest (raw array). */
    fun iconImages(): ApiRequest =
        ApiRequest(host = TransportHost.GIS, path = "icons-image/", includeApiKey = false, unwrap = Unwrap.Raw)

    // Map-editor suggestion endpoints act on behalf of a signed-in user, so every request carries
    // the user's bearer token in addition to the project api_key. Without a token the gateway
    // answers 401 {"detail":"Not authenticated"}.

    /**
     * `POST /api/map-editor/` - create a suggestion (incident report, map correction). Body: the
     * spec's `MapEditorSchema` `{object_id, action, geometry_type, geometry_data, properties}`, all
     * required.
     */
    fun createSuggestion(body: ByteArray?, token: String?): ApiRequest =
        ApiRequest(
            host = TransportHost.GATEWAY, path = "map-editor/", method = HttpMethod.POST,
            bodyData = body, bearerToken = token, unwrap = Unwrap.Raw,
        )

    /** `GET /api/map-editor/` - all suggestions visible to the caller. */
    fun suggestions(token: String?): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "map-editor/", bearerToken = token, unwrap = Unwrap.Raw)

    /** `GET /api/map-editor/user` - the signed-in user's own suggestions. */
    fun userSuggestions(token: String?): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "map-editor/user", bearerToken = token, unwrap = Unwrap.Raw)

    /** `GET /api/map-editor/status/{status}` - suggestions filtered by moderation status. */
    fun suggestions(status: String, token: String?): ApiRequest =
        ApiRequest(
            host = TransportHost.GATEWAY, path = "map-editor/status/${pathSegment(status)}",
            bearerToken = token, unwrap = Unwrap.Raw,
        )

    /** `GET /api/map-editor/count` - how many suggestions the user has filed. */
    fun suggestionCount(token: String?): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "map-editor/count", bearerToken = token, unwrap = Unwrap.Raw)

    /** `GET /api/map-editor/count-by-status` - the user's suggestion counts per status. */
    fun suggestionCountByStatus(token: String?): ApiRequest =
        ApiRequest(
            host = TransportHost.GATEWAY, path = "map-editor/count-by-status",
            bearerToken = token, unwrap = Unwrap.Raw,
        )

    /** `GET /api/map-editor/{id}` - one suggestion. */
    fun suggestion(id: Int, token: String?): ApiRequest =
        ApiRequest(host = TransportHost.GATEWAY, path = "map-editor/$id", bearerToken = token, unwrap = Unwrap.Raw)

    /**
     * `PUT /api/map-editor/{id}` - edit a suggestion. Body: the spec's `EditSuggestionSchema`, every
     * `MapEditorSchema` field plus `status` and `created_at` (both required) and an optional
     * `reject_reason`.
     */
    fun editSuggestion(id: Int, body: ByteArray?, token: String?): ApiRequest =
        ApiRequest(
            host = TransportHost.GATEWAY, path = "map-editor/$id", method = HttpMethod.PUT,
            bodyData = body, bearerToken = token, unwrap = Unwrap.Raw,
        )

    /** `DELETE /api/map-editor/{id}` - delete a suggestion. */
    fun deleteSuggestion(id: Int, token: String?): ApiRequest =
        ApiRequest(
            host = TransportHost.GATEWAY, path = "map-editor/$id", method = HttpMethod.DELETE,
            bearerToken = token, unwrap = Unwrap.Raw,
        )

    // --- Helpers ---

    /**
     * Percent-encodes a caller-supplied string for use as ONE path segment: a `/`, `?`, `#`, `;`
     * or space in it would otherwise re-route the request or make the URL unbuildable. Keeps the
     * RFC 3986 path characters iOS's `urlPathAllowed` keeps, minus `/?#;`.
     */
    fun pathSegment(value: String): String {
        val allowed = "!$&'()*+,-.:=@_~"
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = (byte.toInt() and 0xFF).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || allowed.indexOf(c) >= 0) out.append(c)
            else out.append('%').append(String.format("%02X", byte.toInt() and 0xFF))
        }
        return out.toString()
    }
}
