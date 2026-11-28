// Incident reports and map edit suggestions over /api/map-editor/. Each report is stored as a
// suggestion that moderators review, approve, or reject. Every call runs as a signed-in user, so
// the manager takes an authorization callback that supplies the current access token; Transport
// sends it as both `Authorization: Bearer` and the `access_token` cookie, the two mechanisms the
// spec declares. Request bodies follow the spec's MapEditorSchema (create) and
// EditSuggestionSchema (edit); responses are untyped in the spec and need a user token, so they
// are decoded tolerantly.

package uz.yarrow.map_sdk.service

import com.google.gson.JsonElement
import uz.yarrow.map_sdk.core.ApiRequest
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.dto.WireValues
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.YarrowResult
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs

// --- IncidentCategory ---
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

// --- SuggestionAction ---
/**
 * What kind of change a suggestion proposes. The spec types `action` as a plain string, but the
 * backend validates it as a strict enum: exactly these lowercase names are accepted.
 */
enum class SuggestionAction(val wireValue: String) {
    CREATE("create"), UPDATE("update"), DELETE("delete")
}

// --- SuggestionDraft ---
/**
 * The payload for a new suggestion (`POST /api/map-editor/`). For incident reports use
 * [SuggestionDraft.incident] or the manager's [MapEditorManager.reportIncident] shorthand; the
 * primary constructor covers any other map edit.
 */
data class SuggestionDraft(
    /** Identifier of the map object the suggestion refers to; `0` for a bare coordinate. */
    val objectId: Int = 0,
    val action: SuggestionAction,
    /** Geometry kind. The backend validates this as a strict enum; `"point"` is the verified value. */
    val geometryType: String = "point",
    /** Geometry payload, e.g. `{"coordinates": [lng, lat]}`. */
    val geometryData: Map<String, JsonValue>,
    /** Free-form attributes of the suggestion (category, comment, place name, ...). */
    val properties: Map<String, JsonValue> = emptyMap(),
) {
    /** The request body: the spec's `MapEditorSchema`, all five fields required there. */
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
        /**
         * A point incident report at a coordinate.
         *
         * @param category the problem being reported.
         * @param at where it is.
         * @param comment optional free-form details from the user.
         * @param placeId the affected place's identifier when the report is about a known POI.
         * @param placeName human-readable place name or address, for moderators.
         */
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
            // Incidents ride the map-editor pipeline as a `create` suggestion at a point; what
            // happened lives in `properties`. The backend's ActionType enum has no report member.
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

// --- MapSuggestion ---
/**
 * A stored suggestion as returned by the map-editor endpoints. The backend does not publish a
 * response schema and every read requires a user token, so decoding is tolerant: every field is
 * optional except [id], numbers may arrive as strings, and unknown fields are ignored.
 */
data class MapSuggestion @JvmOverloads constructor(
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
    /**
     * `created_at` as the backend sent it. The spec's edit schema types it as an integer
     * timestamp, so a numeric value is rendered as its digits (e.g. `"1758726000"`); a string value
     * is passed through unchanged. Use [createdDate] for an [Instant].
     */
    val createdAt: String?,
    /** The raw `geometry_data` object as stored by the backend. */
    val geometryData: Map<String, JsonValue> = emptyMap(),
) {
    /** The v2.0 `copy`, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    fun copy(
        id: Int = this.id, objectId: Int? = this.objectId, action: String? = this.action,
        geometryType: String? = this.geometryType, coordinate: Coordinate? = this.coordinate,
        properties: Map<String, JsonValue> = this.properties, status: String? = this.status,
        rejectReason: String? = this.rejectReason, createdAt: String? = this.createdAt,
    ): MapSuggestion = copy(
        id = id, objectId = objectId, action = action, geometryType = geometryType, coordinate = coordinate,
        properties = properties, status = status, rejectReason = rejectReason, createdAt = createdAt,
        geometryData = geometryData,
    )

    /** The incident category, when the suggestion was created as an incident report. */
    val category: IncidentCategory?
        get() = IncidentCategory.fromWire(properties["category"]?.stringValue)

    /** The reporter's free-form comment, when present. */
    val comment: String?
        get() = properties["comment"]?.stringValue

    /**
     * `created_at` as an instant: an epoch timestamp (seconds, or milliseconds when the value is
     * too large to be seconds) or an ISO-8601 string. `null` when absent or unrecognised.
     */
    val createdDate: Instant?
        get() {
            val raw = createdAt ?: return null
            integer(JsonValue.Str(raw))?.let { epoch ->
                // 10^11 s is the year 5138; anything larger is a millisecond timestamp.
                return if (abs(epoch) >= 100_000_000_000L) Instant.ofEpochMilli(epoch) else Instant.ofEpochSecond(epoch)
            }
            return isoDate(raw)
        }

    /**
     * The `created_at` integer the edit schema requires: the stored number itself (so its unit
     * round-trips untouched), or an ISO-8601 string converted to epoch seconds.
     */
    internal val createdAtTimestamp: Long?
        get() {
            val raw = createdAt ?: return null
            return integer(JsonValue.Str(raw)) ?: isoDate(raw)?.epochSecond
        }

    /**
     * The edit payload that re-submits this suggestion unchanged except for the moderation fields
     * (the spec's `EditSuggestionSchema` requires every field). Missing stored fields fall back to
     * the values the SDK itself creates suggestions with.
     */
    internal fun editBody(status: String, rejectReason: String?, createdAt: Long): Map<String, Any?> = mapOf(
        "object_id" to (objectId ?: 0),
        "action" to (action ?: SuggestionAction.CREATE.wireValue),
        "geometry_type" to (geometryType ?: "point"),
        "geometry_data" to WireValues.wire(JsonValue.Obj(geometryData)),
        "properties" to WireValues.wire(JsonValue.Obj(properties)),
        "status" to status,
        "created_at" to createdAt,
        "reject_reason" to rejectReason,
    )

    companion object {
        internal fun fromJson(json: JsonValue): MapSuggestion? {
            val obj = json.objectValue ?: return null
            val id = obj["id"]?.let { integer(it) }?.toIntOrNull() ?: return null
            val created = obj["created_at"]?.takeUnless { it == JsonValue.Null }
            return MapSuggestion(
                id = id,
                objectId = obj["object_id"]?.let { integer(it) }?.toIntOrNull(),
                action = obj["action"]?.stringValue,
                geometryType = obj["geometry_type"]?.stringValue,
                coordinate = coordinateFrom(obj["geometry_data"]),
                properties = obj["properties"]?.objectValue ?: emptyMap(),
                status = obj["status"]?.stringValue,
                rejectReason = obj["reject_reason"]?.stringValue,
                createdAt = created?.stringValue ?: created?.let { integer(it) }?.toString(),
                geometryData = obj["geometry_data"]?.objectValue ?: emptyMap(),
            )
        }

        private fun Long.toIntOrNull(): Int? = takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

        /** An integer from a JSON number or a numeric string (the backend's storage is not typed). */
        internal fun integer(value: JsonValue): Long? {
            (value as? JsonValue.Num)?.value?.let { number ->
                if (!number.isFinite()) return null
                // A whole number within Long, else a fraction below 9e15 truncated (Swift's Int(Double)).
                if (number % 1.0 == 0.0 && number >= -9.223372036854775808E18 && number < 9.223372036854775808E18) {
                    return number.toLong()
                }
                return if (abs(number) < 9e15) number.toLong() else null
            }
            return value.stringValue?.let { WireValues.parseLong(WireValues.trimSpaces(it)) }
        }

        private val isoZoned: DateTimeFormatter = DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd()
            .appendPattern("[XXX][XX][X]")
            .toFormatter(Locale.ROOT)
            .withResolverStyle(ResolverStyle.LENIENT)

        private fun naive(separator: Char): DateTimeFormatter = DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd'$separator'HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd()
            .toFormatter(Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)

        private val isoNaive = listOf(naive('T'), naive(' '))

        /**
         * An ISO-8601 instant with a zone, or Python's `datetime.isoformat()` without one (read as
         * UTC), at millisecond precision.
         */
        private fun isoDate(text: String): Instant? {
            runCatching { return OffsetDateTime.parse(text, isoZoned).toInstant().truncatedTo(ChronoUnit.MILLIS) }
            for (formatter in isoNaive) {
                runCatching {
                    return LocalDateTime.parse(text, formatter).toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS)
                }
            }
            return null
        }

        /**
         * Extracts a point from `geometry_data`. Handles GeoJSON `coordinates: [lng, lat]`, `{lat, lng}`,
         * and the stringified `coordinates: "[68.78, 40.5]"` the backend returns (its storage flattens
         * the array into a string).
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
                    .mapNotNull { WireValues.parseFiniteDouble(WireValues.trimSpaces(it)) }
                if (parts.size >= 2) return Coordinate(parts[1], parts[0])
            }
            val lat = obj["lat"]?.doubleValue
            val lng = obj["lng"]?.doubleValue
            if (lat != null && lng != null) return Coordinate(lat, lng)
            return null
        }
    }
}

// --- MapEditorManager ---
/**
 * Files and manages map suggestions (`/api/map-editor/`).
 *
 * ```
 * val editor = MapEditorManager { session.accessToken }
 * editor.reportIncident(IncidentCategory.ROAD_CLOSED, coordinate, comment = "Blocked by works")
 * val mine = editor.mySuggestions()
 * ```
 *
 * Failures surface as `YarrowError`; without a token the gateway answers
 * `401 {"detail":"Not authenticated"}`. A draft holding a NaN or infinite number throws
 * `YarrowError.Unsupported` before anything is sent.
 *
 * @param authorization called before each request to obtain the user's current access token; return
 *   `null` when no user is signed in.
 */
class MapEditorManager(
    private val authorization: () -> String? = { null },
) {

    private val transport = Transport()

    /** Convenience for a fixed token. */
    constructor(token: String) : this({ token })

    // --- Report / create ---

    /** Reports an incident (crash, closed road, map error, ...) at a coordinate. */
    suspend fun reportIncident(
        category: IncidentCategory,
        at: Coordinate,
        comment: String? = null,
        placeId: Int? = null,
        placeName: String? = null,
    ) {
        createSuggestion(SuggestionDraft.incident(category, at, comment, placeId, placeName))
    }

    /**
     * Submits a suggestion draft (`POST /api/map-editor/`). Throws on any transport or server
     * error; a normal return means the report was accepted. The response carries no id: read
     * reports back with [mySuggestions].
     */
    suspend fun createSuggestion(draft: SuggestionDraft) {
        val body = encode(WireValues.wire(draft.body))
        transport.send<JsonElement?>(Endpoint.createSuggestion(body, authorization()))
    }

    // --- Read ---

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
        return firstSuggestion(json, id) ?: throw YarrowError.NoResults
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

    // --- Update / delete ---

    /**
     * Edits a suggestion (`PUT /api/map-editor/{id}`), replacing its fields with [draft]. `status`
     * is required by the backend; pass [rejectReason] on a rejection.
     *
     * The edit schema also requires the suggestion's integer `created_at`: this overload reads the
     * suggestion first ([suggestion]) and sends its stored `created_at` back unchanged, so an edit
     * never rewrites the creation time. If that read fails its error is thrown, and if the stored
     * suggestion has no readable `created_at` the call throws [YarrowError.Decoding]; nothing is
     * sent in either case. Pass `createdAt` to the other overload to skip the read.
     */
    suspend fun updateSuggestion(id: Int, draft: SuggestionDraft, status: String, rejectReason: String? = null) {
        updateSuggestion(id, draft, status, rejectReason, createdAt = null)
    }

    /**
     * Edits a suggestion (`PUT /api/map-editor/{id}`) with an explicit `created_at`, the integer
     * timestamp the edit schema requires. When [createdAt] is `null` the SDK reads the suggestion
     * first and sends its stored `created_at` back unchanged (see the overload without it).
     */
    suspend fun updateSuggestion(
        id: Int,
        draft: SuggestionDraft,
        status: String,
        rejectReason: String? = null,
        createdAt: Long?,
    ) {
        @Suppress("UNCHECKED_CAST")
        val fields = (WireValues.wire(draft.body) as? Map<String, Any?>).orEmpty().toMutableMap()
        fields["status"] = status
        if (rejectReason != null) fields["reject_reason"] = rejectReason
        fields["created_at"] = createdAt ?: storedCreatedAt(suggestion(id))
        edit(id, fields)
    }

    /**
     * Changes a suggestion's moderation status (`PUT /api/map-editor/{id}`), re-sending its stored
     * fields and `created_at` unchanged: the edit schema requires the full suggestion, not just the
     * status. Pass a suggestion read from this manager. Throws [YarrowError.Decoding] without
     * sending anything when the suggestion has no readable `created_at`; use
     * `updateSuggestion(id, draft, status, rejectReason, createdAt)` then.
     */
    suspend fun updateSuggestion(suggestion: MapSuggestion, status: String, rejectReason: String? = null) {
        val createdAt = storedCreatedAt(suggestion)
        edit(suggestion.id, suggestion.editBody(status, rejectReason, createdAt))
    }

    /** Deletes a suggestion. Any 2xx is success, whatever its body. */
    suspend fun deleteSuggestion(id: Int) {
        transport.send<JsonElement?>(Endpoint.deleteSuggestion(id, authorization()))
    }

    // --- Callback overloads ---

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

    // --- Helpers ---

    private suspend fun edit(id: Int, fields: Map<String, Any?>) {
        val body = encode(fields)
        transport.send<JsonElement?>(Endpoint.editSuggestion(id, body, authorization()))
    }

    /**
     * The stored `created_at` an edit must send back. Making one up (e.g. "now") would silently
     * overwrite the creation time, so a missing or unreadable value is an error.
     */
    private fun storedCreatedAt(suggestion: MapSuggestion): Long =
        suggestion.createdAtTimestamp ?: throw YarrowError.Decoding(
            "suggestion ${suggestion.id} has no readable created_at (got ${suggestion.createdAt ?: "none"}); " +
                "pass createdAt explicitly"
        )

    /**
     * The JSON body: sorted keys, whole numbers as integers (`object_id`, `created_at`), and a NaN
     * or infinite number rejected with [YarrowError.Unsupported] before anything is sent.
     */
    private fun encode(body: Any?): ByteArray = ApiRequest.sortedJsonBody(body)

    // --- Tolerant response mapping ---
    // The endpoints return untyped JSON. Lists may arrive raw ([...]) or wrapped ({data: [...]},
    // {suggestions: [...]}); counts raw (3) or wrapped ({count: 3}).

    private suspend fun fetch(request: ApiRequest): JsonValue =
        JsonValue.from(transport.send<JsonElement?>(request))

    private suspend fun list(request: ApiRequest): List<MapSuggestion> =
        suggestionArray(fetch(request))

    private fun suggestionArray(json: JsonValue): List<MapSuggestion> {
        json.arrayValue?.let { array -> return array.mapNotNull { MapSuggestion.fromJson(it) } }
        json.objectValue?.values?.forEach { value ->
            value.arrayValue?.let { array -> return array.mapNotNull { MapSuggestion.fromJson(it) } }
        }
        return emptyList()
    }

    /**
     * The suggestion in a single-item response: the object itself (`{id,...}`), wrapped
     * (`{data:{id,...}}`), or a one-element list, raw or wrapped (`[{id,...}]`, `{data:[{id,...}]}`).
     * A row whose id matches [id] wins over the first parseable one.
     */
    private fun firstSuggestion(json: JsonValue, id: Int): MapSuggestion? {
        MapSuggestion.fromJson(json)?.let { return it }
        val candidates = mutableListOf<MapSuggestion>()
        val values = json.arrayValue ?: json.objectValue?.values?.toList() ?: emptyList()
        for (value in values) {
            val single = MapSuggestion.fromJson(value)
            if (single != null) {
                candidates.add(single)
            } else {
                value.arrayValue?.let { rows -> candidates.addAll(rows.mapNotNull { MapSuggestion.fromJson(it) }) }
            }
        }
        return candidates.firstOrNull { it.id == id } ?: candidates.firstOrNull()
    }

    private fun firstInt(json: JsonValue): Int? {
        exactInt(json)?.let { return it }
        for (key in listOf("count", "total", "data")) {
            json[key]?.let { exactInt(it) }?.let { return it }
        }
        return null
    }

    private fun intMap(json: JsonValue): Map<String, Int> {
        var source = json.objectValue ?: emptyMap()
        source["data"]?.objectValue?.let { source = it }
        return source.mapNotNull { (k, v) -> exactInt(v)?.let { k to it } }.toMap()
    }

    /** A whole JSON number within `Int`; `null` for fractions, strings, and out-of-range values. */
    private fun exactInt(value: JsonValue): Int? {
        val number = value.doubleValue ?: return null
        if (number % 1.0 != 0.0 || number < Int.MIN_VALUE || number > Int.MAX_VALUE) return null
        return number.toInt()
    }
}
