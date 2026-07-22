//
//  MapEditorManager.kt
//  YarrowMapSDK
//
//  Map incident reports and edit suggestions over `/api/map-editor/`. Users flag problems on the map
//  (a crash, a closed road, wrong map data); each report is stored as a suggestion that moderators
//  review. Every call acts on behalf of a signed-in user, so the manager is created with an
//  authorization callback that supplies the current access token.
//

package uz.yarrow.map_sdk.service

import com.google.gson.Gson
import com.google.gson.JsonElement
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.YarrowResult

// MARK: - IncidentCategory
/** What the user is reporting. The raw value is sent in the suggestion's `properties.category`. */
enum class IncidentCategory(val wireValue: String) {
    CRASH("crash"),
    ROAD_CLOSED("road_closed"),
    ROAD_WORKS("road_works"),
    TRAFFIC_JAM("traffic_jam"),
    POLICE("police"),
    HAZARD("hazard"),
    MAP_ERROR("map_error"),
    OTHER("other");

    companion object {
        fun fromWire(value: String?): IncidentCategory? = entries.firstOrNull { it.wireValue == value }
    }
}

// MARK: - SuggestionAction
/** What kind of change a suggestion proposes. The backend validates this as a strict enum. */
enum class SuggestionAction(val wireValue: String) {
    CREATE("create"), UPDATE("update"), DELETE("delete")
}

// MARK: - SuggestionDraft
/**
 * The payload for a new suggestion (`POST /api/map-editor/`). For incident reports use
 * [SuggestionDraft.incident] or the manager's [MapEditorManager.reportIncident] shorthand; the
 * primary constructor covers any other map edit.
 */
data class SuggestionDraft(
    /** Identifier of the map object the suggestion refers to; `0` for a bare coordinate. */
    val objectId: Int = 0,
    val action: SuggestionAction,
    /** Geometry kind. `"point"` is the verified value for point geometry. */
    val geometryType: String = "point",
    /** Geometry payload, e.g. `{"coordinates": [lng, lat]}`. */
    val geometryData: Map<String, JsonValue>,
    /** Free-form attributes of the suggestion (category, comment, place name, …). */
    val properties: Map<String, JsonValue> = emptyMap(),
) {
    /** The request body: the backend's `MapEditorSchema`. */
    internal val body: JsonValue
        get() = JsonValue.Obj(
            mapOf(
                "object_id" to JsonValue.Num(objectId.toDouble()),
                "action" to JsonValue.Str(action.wireValue),
                "geometry_type" to JsonValue.Str(geometryType),
                "geometry_data" to JsonValue.Obj(geometryData),
                "properties" to JsonValue.Obj(properties),
            )
        )

    companion object {
        /** A point incident report at a coordinate. */
        fun incident(
            category: IncidentCategory,
            at: Coordinate,
            comment: String? = null,
            placeId: Int? = null,
            placeName: String? = null,
        ): SuggestionDraft {
            val properties = mutableMapOf<String, JsonValue>(
                "category" to JsonValue.Str(category.wireValue),
                "source" to JsonValue.Str("android-sdk"),
            )
            comment?.takeIf { it.isNotEmpty() }?.let { properties["comment"] = JsonValue.Str(it) }
            placeName?.takeIf { it.isNotEmpty() }?.let { properties["place_name"] = JsonValue.Str(it) }
            return SuggestionDraft(
                objectId = placeId ?: 0,
                action = SuggestionAction.CREATE,
                geometryType = "point",
                geometryData = mapOf(
                    "type" to JsonValue.Str("Point"),
                    "coordinates" to JsonValue.Arr(
                        listOf(JsonValue.Num(at.longitude), JsonValue.Num(at.latitude))
                    ),
                ),
                properties = properties,
            )
        }
    }
}

// MARK: - MapSuggestion
/**
 * A stored suggestion as returned by the map-editor endpoints. The backend does not publish a
 * response schema, so decoding is tolerant: every field is optional except [id].
 */
data class MapSuggestion(
    val id: Int,
    val objectId: Int?,
    val action: String?,
    val geometryType: String?,
    /** The suggestion's point coordinate, when the geometry carries one. */
    val coordinate: Coordinate?,
    val properties: Map<String, JsonValue>,
    /** Moderation status (e.g. `"pending"`, `"approved"`, `"rejected"`). */
    val status: String?,
    val rejectReason: String?,
    val createdAt: String?,
) {
    /** The incident category, when the suggestion was created as an incident report. */
    val category: IncidentCategory?
        get() = IncidentCategory.fromWire(properties["category"]?.stringValue)

    /** The reporter's free-form comment, when present. */
    val comment: String?
        get() = properties["comment"]?.stringValue

    companion object {
        internal fun fromJson(json: JsonValue): MapSuggestion? {
            val obj = json.objectValue ?: return null
            val id = obj["id"]?.intValue ?: return null
            return MapSuggestion(
                id = id,
                objectId = obj["object_id"]?.intValue,
                action = obj["action"]?.stringValue,
                geometryType = obj["geometry_type"]?.stringValue,
                properties = obj["properties"]?.objectValue ?: emptyMap(),
                status = obj["status"]?.stringValue,
                rejectReason = obj["reject_reason"]?.stringValue,
                createdAt = obj["created_at"]?.stringValue,
                coordinate = coordinateFrom(obj["geometry_data"]),
            )
        }

        /**
         * Extracts a point from `geometry_data`. Handles GeoJSON `coordinates: [lng, lat]`, `{lat, lng}`,
         * and the stringified `coordinates: "[68.78, 40.5]"` the backend returns.
         */
        private fun coordinateFrom(geometry: JsonValue?): Coordinate? {
            val obj = geometry?.objectValue ?: return null
            obj["coordinates"]?.arrayValue?.let { pair ->
                if (pair.size >= 2) {
                    val lng = pair[0].doubleValue
                    val lat = pair[1].doubleValue
                    if (lng != null && lat != null) return Coordinate(lat, lng)
                }
            }
            obj["coordinates"]?.stringValue?.let { text ->
                val parts = text.trim('[', ']', ' ')
                    .split(",")
                    .mapNotNull { it.trim().toDoubleOrNull() }
                if (parts.size >= 2) return Coordinate(parts[1], parts[0])
            }
            val lat = obj["lat"]?.doubleValue
            val lng = obj["lng"]?.doubleValue
            if (lat != null && lng != null) return Coordinate(lat, lng)
            return null
        }
    }
}

// MARK: - MapEditorManager
/**
 * Files and manages map suggestions (`/api/map-editor/`).
 *
 * ```
 * val editor = MapEditorManager { session.accessToken }
 * editor.reportIncident(IncidentCategory.ROAD_CLOSED, coordinate, comment = "Blocked by works")
 * val mine = editor.mySuggestions()
 * ```
 *
 * @param authorization called before each request to obtain the user's current access token; return
 *   `null` when no user is signed in.
 */
class MapEditorManager(
    private val authorization: () -> String? = { null },
) {

    private val transport = Transport()
    private val gson = Gson()

    /** Convenience for a fixed token. */
    constructor(token: String) : this({ token })

    // MARK: Report / create

    /** Reports an incident (crash, closed road, map error, …) at a coordinate. */
    suspend fun reportIncident(
        category: IncidentCategory,
        at: Coordinate,
        comment: String? = null,
        placeId: Int? = null,
        placeName: String? = null,
    ) {
        createSuggestion(SuggestionDraft.incident(category, at, comment, placeId, placeName))
    }

    /** Submits a suggestion draft. Throws on any transport or server error; a normal return means accepted. */
    suspend fun createSuggestion(draft: SuggestionDraft) {
        val body = gson.toJson(draft.body.toGson()).toByteArray(Charsets.UTF_8)
        transport.send<JsonElement>(Endpoint.createSuggestion(body, authorization()))
    }

    // MARK: Read

    /** All suggestions visible to the caller. */
    suspend fun suggestions(): List<MapSuggestion> = list(Endpoint.suggestions(authorization()))

    /** The signed-in user's own suggestions. */
    suspend fun mySuggestions(): List<MapSuggestion> = list(Endpoint.userSuggestions(authorization()))

    /** Suggestions filtered by moderation status. */
    suspend fun suggestions(withStatus: String): List<MapSuggestion> =
        list(Endpoint.suggestions(withStatus, authorization()))

    /** One suggestion by id. Throws [YarrowError.NoResults] when the response carries none. */
    suspend fun suggestion(id: Int): MapSuggestion {
        val json = fetch(Endpoint.suggestion(id, authorization()))
        return firstSuggestion(json) ?: throw YarrowError.NoResults
    }

    /** How many suggestions the user has filed. */
    suspend fun suggestionCount(): Int {
        val json = fetch(Endpoint.suggestionCount(authorization()))
        return firstInt(json) ?: throw YarrowError.NoResults
    }

    /** The user's suggestion counts keyed by status, e.g. `{"pending": 2, "approved": 5}`. */
    suspend fun suggestionCounts(): Map<String, Int> {
        val json = fetch(Endpoint.suggestionCountByStatus(authorization()))
        return intMap(json)
    }

    // MARK: Update / delete

    /** Edits a suggestion. `status` is required by the backend; pass `rejectReason` on a rejection. */
    suspend fun updateSuggestion(id: Int, draft: SuggestionDraft, status: String, rejectReason: String? = null) {
        val fields = (draft.body.objectValue ?: emptyMap()).toMutableMap()
        fields["status"] = JsonValue.Str(status)
        rejectReason?.let { fields["reject_reason"] = JsonValue.Str(it) }
        val body = gson.toJson(JsonValue.Obj(fields).toGson()).toByteArray(Charsets.UTF_8)
        transport.send<JsonElement>(Endpoint.editSuggestion(id, body, authorization()))
    }

    /** Deletes a suggestion. */
    suspend fun deleteSuggestion(id: Int) {
        transport.send<JsonElement>(Endpoint.deleteSuggestion(id, authorization()))
    }

    // MARK: Callback overloads

    fun reportIncident(
        category: IncidentCategory,
        at: Coordinate,
        comment: String? = null,
        placeId: Int? = null,
        placeName: String? = null,
        callback: (YarrowResult<Unit>) -> Unit,
    ) {
        runCallback(callback) { reportIncident(category, at, comment, placeId, placeName) }
    }

    fun mySuggestions(callback: (YarrowResult<List<MapSuggestion>>) -> Unit) {
        runCallback(callback) { mySuggestions() }
    }

    // MARK: - Tolerant response mapping

    private suspend fun fetch(request: uz.yarrow.map_sdk.core.ApiRequest): JsonValue =
        JsonValue.from(transport.send<JsonElement>(request))

    private suspend fun list(request: uz.yarrow.map_sdk.core.ApiRequest): List<MapSuggestion> =
        suggestionArray(fetch(request))

    private fun suggestionArray(json: JsonValue): List<MapSuggestion> {
        json.arrayValue?.let { array -> return array.mapNotNull { MapSuggestion.fromJson(it) } }
        json.objectValue?.values?.forEach { value ->
            value.arrayValue?.let { array -> return array.mapNotNull { MapSuggestion.fromJson(it) } }
        }
        return emptyList()
    }

    private fun firstSuggestion(json: JsonValue): MapSuggestion? {
        MapSuggestion.fromJson(json)?.let { return it }
        json.objectValue?.values?.forEach { value ->
            MapSuggestion.fromJson(value)?.let { return it }
        }
        return null
    }

    private fun firstInt(json: JsonValue): Int? {
        json.intValue?.let { return it }
        for (key in listOf("count", "total", "data")) {
            json[key]?.intValue?.let { return it }
        }
        return null
    }

    private fun intMap(json: JsonValue): Map<String, Int> {
        var source = json.objectValue ?: emptyMap()
        source["data"]?.objectValue?.let { source = it }
        return source.mapNotNull { (k, v) -> v.intValue?.let { k to it } }.toMap()
    }
}
