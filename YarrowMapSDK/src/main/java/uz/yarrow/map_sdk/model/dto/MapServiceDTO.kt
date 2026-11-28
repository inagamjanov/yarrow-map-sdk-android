// Internal wire types for the map-service API (/api/map-service/...): saved places, place
// folders, and feedback. Request bodies mirror the spec's schemas exactly; responses are decoded
// tolerantly.
//
// Why so tolerant: the spec leaves every response untyped ("200": {}) and all endpoints need a
// user session, so no success body could be observed. What is known about the gateway is that it
// relays its microservices' protobuf replies (/api/search/ answers with camelCase keys, 64-bit
// integers as strings, and default values 0, "", false, [] dropped) while other endpoints answer
// in snake_case. So the decoders here:
//
//  - accept every key as snake_case or lowerCamelCase,
//  - accept numbers as JSON numbers or numeric strings, booleans as bools, 0/1, or strings,
//  - treat missing fields as protobuf defaults,
//  - find lists raw ([...]), under a wrapper key ({"folders": [...]}, {"items": [...]}), or, as a
//    last resort, under any top-level key holding an array of id-bearing objects (Transport has
//    already unwrapped a {success, message, data} envelope),
//  - skip list rows without an id instead of failing the whole list.
//
// Tolerance stops where guessing would invent data: a list or rating response in a shape the
// decoders cannot read throws YarrowError.Decoding instead of reading as "no saved places" or
// "average 0", and a lone object becomes a list row only when it carries fields of that entity (a
// folder is never read as a saved place). Only a response that is positively empty (null, [], {},
// an empty list under a list key, or paging counters alone) reads as [].

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Feedback
import uz.yarrow.map_sdk.model.FeedbackAuthor
import uz.yarrow.map_sdk.model.FeedbackObjectType
import uz.yarrow.map_sdk.model.FeedbackRating
import uz.yarrow.map_sdk.model.FeedbackTarget
import uz.yarrow.map_sdk.model.SavedPlace
import uz.yarrow.map_sdk.model.SavedPlaceFolder
import uz.yarrow.map_sdk.model.SavedPlaceType
import uz.yarrow.map_sdk.support.JsonValue
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.util.Locale

// --- Request bodies (exact spec schemas) ---
// Each body becomes a map for ApiRequest.sortedJsonBody, which omits null fields: a null field is
// never sent as `null`. For PATCH bodies that means "leave unchanged".

/** `SaveFolderSchema`: body of `POST /api/map-service/folders`. */
internal data class FolderCreateBody(
    val name: String,
    val description: String?,
    /** Always sent, although the schema defaults it to `true`, so the request states intent. */
    val isShowUp: Boolean,
) {
    fun toWire(): Map<String, Any?> = mapOf("name" to name, "description" to description, "is_show_up" to isShowUp)
}

/** `UpdateFolderSchema`: body of `PATCH /api/map-service/folders/{id}`. Every field optional. */
internal data class FolderPatchBody(
    val name: String? = null,
    val description: String? = null,
    val isShowUp: Boolean? = null,
) {
    fun toWire(): Map<String, Any?> = mapOf("name" to name, "description" to description, "is_show_up" to isShowUp)
}

/** `SavePlaceSchema`: body of `POST /api/map-service/places`. */
internal data class SavedPlaceCreateBody(
    val type: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    val folderId: Int?,
    val address: String?,
) {
    fun toWire(): Map<String, Any?> = mapOf(
        "type" to type, "name" to name, "lat" to lat, "lng" to lng, "folder_id" to folderId, "address" to address,
    )
}

/**
 * `UpdatePlaceSchema`: body of `PATCH /api/map-service/places/{id}`. The schema makes `folder_id`
 * REQUIRED (and non-nullable) while every other field is optional.
 */
internal data class SavedPlacePatchBody(
    val folderId: Int,
    val type: String? = null,
    val name: String? = null,
    val address: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
) {
    fun toWire(): Map<String, Any?> = mapOf(
        "folder_id" to folderId, "type" to type, "name" to name, "address" to address, "lat" to lat, "lng" to lng,
    )
}

/** `SaveFeedbackSchema`: body of `POST /api/map-service/feedback`. */
internal data class FeedbackCreateBody(
    val objectId: Int,
    val objectType: String,
    val rating: Int,
    val text: String?,
    val properties: Map<String, JsonValue>?,
) {
    fun toWire(): Map<String, Any?> = mapOf(
        "object_id" to objectId,
        "object_type" to objectType,
        "rating" to rating,
        "text" to text,
        "properties" to properties?.let { WireValues.wire(JsonValue.Obj(it)) },
    )
}

/** `UpdateFeedbackSchema`: body of `PATCH /api/map-service/feedback/{id}`. */
internal data class FeedbackPatchBody(
    val rating: Int? = null,
    val text: String? = null,
) {
    fun toWire(): Map<String, Any?> = mapOf("rating" to rating, "text" to text)
}

// --- Flexible keys ---

/**
 * Reads one JSON object's fields, looking each one up under several names and, for every name,
 * both its snake_case and lowerCamelCase spelling (`folder_id`, `folderId`). `null` members count
 * as absent.
 */
internal class MapServiceFields(private val obj: JsonObject) {

    operator fun get(key: String): JsonElement? = obj.get(key)

    /** Keys among [names] (each in both spellings) that are present and not `null`, in order. */
    fun presentKeys(names: List<String>): List<String> =
        names.flatMap { variants(it) }.filter { key -> obj.get(key)?.isJsonNull == false }

    /** Every key of the object whose value is not `null`, in document order. */
    val nonNullKeys: List<String>
        get() = obj.entrySet().filter { !it.value.isJsonNull }.map { it.key }

    /** Whether the value under [key] is an empty array, or an object with no non-`null` member. */
    fun holdsEmptyContainer(key: String): Boolean {
        val value = obj.get(key) ?: return false
        if (value.isJsonArray) return value.asJsonArray.size() == 0
        if (value.isJsonObject) return value.asJsonObject.entrySet().none { !it.value.isJsonNull }
        return false
    }

    private inline fun <T> first(names: List<String>, parse: (JsonElement) -> T?): T? {
        for (key in presentKeys(names)) {
            val element = obj.get(key) ?: continue
            parse(element)?.let { return it }
        }
        return null
    }

    fun int(vararg names: String): Int? = int(names.asList())

    /** An integer from a whole JSON number or a numeric string. */
    fun int(names: List<String>): Int? = first(names) { element ->
        WireValues.number(element)?.let { return@first WireValues.exactInt(it) }
        WireValues.string(element)?.let { WireValues.parseInt(WireValues.trimSpaces(it)) }
    }

    fun double(vararg names: String): Double? = double(names.asList())

    /** A finite number; `"nan"` / `"inf"` strings are not. */
    fun double(names: List<String>): Double? = first(names) { element ->
        WireValues.number(element)?.let { return@first WireValues.finiteDouble(it) }
        WireValues.string(element)?.let { WireValues.parseFiniteDouble(WireValues.trimSpaces(it)) }
    }

    /** A boolean from a bool, a whole number (non-zero is `true`), or `true/1/yes` / `false/0/no`. */
    fun bool(vararg names: String): Boolean? = first(names.asList()) { element ->
        WireValues.boolean(element)?.let { return@first it }
        WireValues.number(element)?.let { number -> return@first WireValues.exactLong(number)?.let { it != 0L } }
        when (WireValues.string(element)?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }

    fun string(vararg names: String): String? = first(names.asList()) { WireValues.string(it) }

    /**
     * A string with surrounding whitespace removed, `null` when empty: for optional text fields,
     * where protobuf's "unset" is an empty string.
     */
    fun text(vararg names: String): String? = first(names.asList()) { element ->
        WireValues.string(element)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun date(vararg names: String): Instant? = first(names.asList()) { element ->
        WireValues.string(element)?.let { return@first MapServiceDate.parse(it) }
        WireValues.number(element)?.let { number -> WireValues.finiteDouble(number)?.let { MapServiceDate.epoch(it) } }
    }

    /**
     * A JSON object; also accepts the object serialized into a string, the way the map-editor
     * service returns some nested JSON.
     */
    fun objectValue(vararg names: String): Map<String, JsonValue>? = first(names.asList()) { element ->
        if (element.isJsonObject) return@first JsonValue.from(element).objectValue
        val text = WireValues.string(element) ?: return@first null
        val parsed = runCatching { JsonParser.parseString(text) }.getOrNull()
        parsed?.takeIf { it.isJsonObject }?.let { JsonValue.from(it).objectValue }
    }

    fun nested(vararg names: String): MapServiceFields? = first(names.asList()) { of(it) }

    /** An array of numbers only (`[68.78, 40.5]`). */
    fun doubles(vararg names: String): List<Double>? = first(names.asList()) { element ->
        if (!element.isJsonArray) return@first null
        val values = element.asJsonArray.map { item -> WireValues.number(item)?.let { WireValues.finiteDouble(it) } }
        if (values.any { it == null }) null else values.filterNotNull()
    }

    companion object {
        /** [element] as a field reader when it is a JSON object. */
        fun of(element: JsonElement?): MapServiceFields? =
            element?.takeIf { it.isJsonObject }?.let { MapServiceFields(it.asJsonObject) }

        /** [name] as written (snake_case) and in lowerCamelCase: `folder_id` -> `folderId`. */
        fun variants(name: String): List<String> {
            val parts = name.split('_').filter { it.isNotEmpty() }
            if (parts.size <= 1) return listOf(name)
            val camel = parts.first() + parts.drop(1).joinToString("") { part ->
                part.substring(0, 1).uppercase() + part.substring(1)
            }
            return listOf(name, camel)
        }

        /** Both spellings of every name, for matching an object's actual keys. */
        fun spellings(names: List<String>): Set<String> = names.flatMap { variants(it) }.toSet()
    }
}

// --- Dates ---

/**
 * Lenient timestamp parsing. Accepts RFC 3339 / ISO 8601 (with or without fractional seconds of
 * any precision, `Z` or `+hh:mm`), Python's `isoformat()` without a zone and with a space
 * separator (read as UTC), a bare date, and Unix epochs in seconds or milliseconds.
 */
internal object MapServiceDate {

    private val internetDateTime: DateTimeFormatter = DateTimeFormatterBuilder()
        .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
        .appendPattern("[XXX][XX]")
        .toFormatter(Locale.ROOT)
        .withResolverStyle(ResolverStyle.LENIENT)

    private val fullDate: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
        .withResolverStyle(ResolverStyle.LENIENT)

    fun parse(raw: String): Instant? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        WireValues.parseFiniteDouble(text)?.let { return epoch(it) }

        // "2026-09-24 12:00:00" -> "2026-09-24T12:00:00"; later spaces precede a zone.
        if (text.length > 10 && text[10] == ' ') text = text.substring(0, 10) + "T" + text.substring(11)
        text = text.replace(" ", "")

        val timeStart = text.indexOf('T')
        if (timeStart < 0) {
            return runCatching { LocalDate.parse(text, fullDate).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
        }

        // The fraction is cut out, the rest parsed, and the fraction added back.
        var nanos = 0L
        val dot = text.indexOf('.', startIndex = timeStart)
        if (dot >= 0) {
            var end = dot + 1
            while (end < text.length && text[end].isDigit()) end++
            nanos = WireValues.fractionNanos(text.substring(dot + 1, end))
            text = text.removeRange(dot, end)
        }
        // No zone designator -> UTC (Python's naive isoformat()).
        val time = text.substring(text.indexOf('T') + 1)
        if (!(time.endsWith("Z") || time.contains('+') || time.contains('-'))) text += "Z"

        return runCatching { OffsetDateTime.parse(text, internetDateTime).toInstant().plusNanos(nanos) }.getOrNull()
    }

    /**
     * Epoch seconds, or milliseconds when the magnitude says so (anything past year ~33658 in
     * seconds is certainly milliseconds).
     */
    fun epoch(value: Double): Instant? {
        if (!value.isFinite() || value <= 0) return null
        return WireValues.instantOfSeconds(if (value > 1e12) value / 1000 else value)
    }
}

// --- Entities and containers ---

/**
 * A map-service entity DTO. Decoding one never throws for well-formed JSON: an unusable shape
 * yields a DTO whose [id] is `null`, which the containers below discard.
 */
internal interface MapServiceEntityDTO {
    val id: Int?

    /**
     * Whether the object has an id plus a field only this kind of entity has (a place's coordinate
     * or type, a folder's visibility, description, or places, a review's rating). An id alone
     * cannot tell a folder from a place from a review, so a lone object (or rows found by scanning
     * unknown keys) are read as this entity only on that evidence.
     */
    val hasEntityFields: Boolean
}

/** How to decode one kind of entity, and where list and single-object responses may put it. */
internal abstract class MapServiceEntityKind<E : MapServiceEntityDTO>(
    /** Wrapper keys a list response may put the array under, most specific first. */
    val listKeys: List<String>,
    /** Wrapper keys a single-object response may put the entity under. */
    val itemKeys: List<String>,
) {
    /** The entity in [json]: an object, or a bare id (`5`, `"5"`); `id == null` when neither. */
    abstract fun decode(json: JsonElement?): E
}

/** Wrapper keys shared by every entity, tried after the entity-specific ones. */
private val genericWrapperKeys = listOf("data", "items", "results", "result", "item")

/**
 * Every entity's own wrapper keys. The scan for a list under an unknown key skips the other
 * entities' keys, so a folder's `places` are never read as folders.
 */
private val entityWrapperKeys: List<String> by lazy {
    SavedPlaceDTO.listKeys + SavedPlaceDTO.itemKeys + PlaceFolderDTO.listKeys + PlaceFolderDTO.itemKeys +
        FeedbackDTO.listKeys + FeedbackDTO.itemKeys
}

/**
 * Keys an empty page may carry besides its missing list: the envelope's `success` / `message` and
 * paging fields. The gateway relays protobuf replies with empty repeated fields dropped, so an
 * empty page can arrive as just `{"page": 1, "pageSize": 15}` (as `/api/search/` answers).
 */
private val listMetadataKeys = listOf(
    "success", "message", "page", "page_size", "per_page", "limit", "offset", "pages", "total_pages",
    "has_more", "has_next", "next", "previous", "total", "count", "total_count",
)

/** The paging fields that count rows: a non-zero count means rows exist that were not found. */
private val listCountKeys = listOf("total", "count", "total_count")

/** A bare id (`5` or `"5"`): how some create endpoints answer. */
private fun bareId(json: JsonElement?): Int? {
    WireValues.number(json)?.let { return WireValues.exactInt(it) }
    return WireValues.string(json)?.let { WireValues.parseInt(WireValues.trimSpaces(it)) }
}

/** The elements of [array] that are objects with an id; other rows are skipped. */
private fun <E : MapServiceEntityDTO> rows(array: List<JsonElement>, kind: MapServiceEntityKind<E>): List<E> =
    array.filter { it.isJsonObject }.map { kind.decode(it) }.filter { it.id != null }

/**
 * A list of entities, looked for in this order:
 *
 *  1. a raw array (`[...]`), keeping the rows that have an id;
 *  2. under the entity's list or item keys or a generic wrapper key (`{"places": [...]}`,
 *     `{"place": [...]}`, `{"data": ...}`), one or two levels deep;
 *  3. under any other top-level key holding an array of objects with ids (`{"rows": [...]}`) whose
 *     rows carry this entity's own fields (see [MapServiceEntityDTO.hasEntityFields]);
 *  4. the body itself, when it is a lone object carrying this entity's own fields;
 *  5. under an unknown key whose rows have only ids, when exactly one such array exists.
 *
 * A positively empty response is `[]`: `null`, `[]`, `{}`, a list key holding `[]` or `null`, or
 * only envelope / paging fields with no non-zero count. Anything else throws
 * `YarrowError.Decoding` instead of reading as an empty list or as made-up rows: an array with no
 * usable row, a bare value, an object without a recognisable list (e.g. the folder itself
 * answering the places endpoint), or several arrays that could each be the list.
 */
internal object MapServiceListDTO {

    private sealed class Outcome<out E> {
        class Rows<E>(val rows: List<E>) : Outcome<E>()
        object Empty : Outcome<Nothing>()
        class Unrecognised(val reason: String) : Outcome<Nothing>()
    }

    /** The rows in [json]; throws `YarrowError.Decoding` for an unrecognisable shape. */
    fun <E : MapServiceEntityDTO> decode(json: JsonElement?, kind: MapServiceEntityKind<E>): List<E> =
        when (val outcome = search(json, kind, depth = 0)) {
            is Outcome.Rows -> outcome.rows
            Outcome.Empty -> emptyList()
            is Outcome.Unrecognised -> {
                val noun = kind.listKeys.firstOrNull() ?: "items"
                throw YarrowError.Decoding("Unrecognised map-service response for $noun: ${outcome.reason}.")
            }
        }

    /** [decode], or `null` when the shape is unrecognisable. */
    fun <E : MapServiceEntityDTO> decodeOrNull(json: JsonElement?, kind: MapServiceEntityKind<E>): List<E>? =
        when (val outcome = search(json, kind, depth = 0)) {
            is Outcome.Rows -> outcome.rows
            Outcome.Empty -> emptyList()
            is Outcome.Unrecognised -> null
        }

    /** The entity's list and item keys, then the generic wrappers, without duplicates. */
    private fun wrapperKeys(kind: MapServiceEntityKind<*>): List<String> =
        (kind.listKeys + kind.itemKeys + genericWrapperKeys).distinct()

    private fun <E : MapServiceEntityDTO> search(json: JsonElement?, kind: MapServiceEntityKind<E>, depth: Int): Outcome<E> {
        if (json == null || json.isJsonNull) return Outcome.Empty
        if (json.isJsonArray) {
            val array = json.asJsonArray
            if (array.size() == 0) return Outcome.Empty
            val found = rows(array.toList(), kind)
            return if (found.isEmpty()) Outcome.Unrecognised("a list without any row that has an id") else Outcome.Rows(found)
        }
        // Only an object can hold rows: a bare number is an id for a create response, but as a
        // list it describes nothing.
        val fields = MapServiceFields.of(json) ?: return Outcome.Unrecognised("a bare value instead of a list")
        val keys = fields.nonNullKeys
        if (keys.isEmpty()) return Outcome.Empty   // {}: protobuf drops an empty list entirely

        // 2. Known wrapper keys. An explicitly empty list there answers the request.
        val wrappers = wrapperKeys(kind)
        var listedEmpty = false
        if (depth < 2) {
            for (key in fields.presentKeys(wrappers)) {
                when (val nested = search(fields[key], kind, depth + 1)) {
                    is Outcome.Rows -> return nested
                    Outcome.Empty -> listedEmpty = true
                    is Outcome.Unrecognised -> continue
                }
            }
        }
        if (listedEmpty) return Outcome.Empty

        // 3-5. Arrays under other keys, and the object itself.
        val known = MapServiceFields.spellings(wrappers)
        val skipped = known + MapServiceFields.spellings(listMetadataKeys) +
            (MapServiceFields.spellings(entityWrapperKeys) - known)
        val candidates = mutableListOf<List<E>>()
        for (key in keys) {
            if (key in skipped) continue
            val value = fields[key]?.takeIf { it.isJsonArray } ?: continue
            val found = rows(value.asJsonArray.toList(), kind)
            if (found.isNotEmpty()) candidates.add(found)
        }
        val typed = candidates.filter { rows -> rows.any { it.hasEntityFields } }
        if (typed.size > 1) return Outcome.Unrecognised("several arrays could be the list")
        typed.firstOrNull()?.let { return Outcome.Rows(it) }
        val single = kind.decode(json)
        if (single.hasEntityFields) return Outcome.Rows(listOf(single))
        if (candidates.size > 1) return Outcome.Unrecognised("several arrays could be the list")
        candidates.firstOrNull()?.let { return Outcome.Rows(it) }

        // Nothing found: [] only when every field says there is nothing to list.
        val metadata = MapServiceFields.spellings(listMetadataKeys)
        val counts = MapServiceFields.spellings(listCountKeys)
        val saysEmpty = keys.all { name ->
            when {
                name in counts -> fields.int(name) == 0
                name == "success" -> fields.bool(name) != false
                else -> name in metadata || fields.holdsEmptyContainer(name)
            }
        }
        return if (saysEmpty) Outcome.Empty else Outcome.Unrecognised("an object without a recognisable list")
    }
}

/**
 * The entity a create / update response carries: the body itself, the body nested under a
 * wrapper key, or a bare id (`5`, `"5"`). `null` for acknowledgements without one
 * (`{"message": "Created"}`). Never throws.
 */
internal object MapServiceItemDTO {
    fun <E : MapServiceEntityDTO> decode(json: JsonElement?, kind: MapServiceEntityKind<E>): E? {
        val direct = kind.decode(json)
        if (direct.id != null) return direct
        val fields = MapServiceFields.of(json) ?: return null
        for (key in fields.presentKeys(kind.itemKeys + genericWrapperKeys)) {
            decode(fields[key], kind)?.let { return it }
        }
        return null
    }
}

// --- Coordinates ---

/**
 * Reads a point from `lat`/`lng` (or `latitude`/`longitude`) at the top level, from an object
 * under `location` / `coordinates` / `coordinate` / `point` / `position`, or from a GeoJSON `Point`
 * (`coordinates: [lng, lat]`) under `geometry` / `location` / `geom` / `point`.
 */
private fun mapServiceCoordinate(fields: MapServiceFields, depth: Int = 0): Coordinate? {
    val lat = fields.double("lat", "latitude")
    val lng = fields.double("lng", "lon", "long", "longitude")
    if (lat != null && lng != null) return Coordinate(latitude = lat, longitude = lng)
    if (fields.string("type")?.lowercase() == "point") {
        val pair = fields.doubles("coordinates")
        if (pair != null && pair.size >= 2) return Coordinate(latitude = pair[1], longitude = pair[0])
    }
    if (depth != 0) return null
    for (key in fields.presentKeys(listOf("location", "coordinates", "coordinate", "point", "position", "geometry", "geom"))) {
        val nested = MapServiceFields.of(fields[key]) ?: continue
        mapServiceCoordinate(nested, depth + 1)?.let { return it }
    }
    return null
}

// --- Saved place ---

internal class SavedPlaceDTO(
    override val id: Int? = null,
    val type: String? = null,
    val name: String? = null,
    val coordinate: Coordinate? = null,
    val address: String? = null,
    val folderId: Int? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
) : MapServiceEntityDTO {

    /** Whether the response carried a full place rather than an acknowledgement with an id. */
    val isComplete: Boolean
        get() = id != null && name != null

    /** A coordinate or a place type: what tells a place from a folder or a review. */
    override val hasEntityFields: Boolean
        get() {
            if (id == null) return false
            if (coordinate != null) return true
            val type = type ?: return false
            return SavedPlaceType.fromWire(type) != null || type.uppercase().startsWith("PLACE_TYPE_")
        }

    /** The public model; `null` without an id. */
    fun mapped(): SavedPlace? {
        val id = id ?: return null
        return SavedPlace(
            id = id,
            type = SavedPlaceType.fromWire(type) ?: SavedPlaceType.CUSTOM,
            name = name ?: "",
            coordinate = coordinate,
            address = address,
            folderId = folderId,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    /**
     * The created place: the response's fields, completed from the request body for anything the
     * response left out (a create response may echo only the new id).
     */
    fun mapped(creating: SavedPlaceCreateBody): SavedPlace? {
        val body = creating
        val id = id ?: return null
        return SavedPlace(
            id = id,
            type = SavedPlaceType.fromWire(type)
                ?: SavedPlaceType.entries.firstOrNull { it.wireValue == body.type }
                ?: SavedPlaceType.CUSTOM,
            name = name ?: body.name,
            coordinate = coordinate ?: Coordinate(latitude = body.lat, longitude = body.lng),
            address = address ?: body.address?.takeIf { it.isNotEmpty() },
            folderId = folderId ?: body.folderId,
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    companion object : MapServiceEntityKind<SavedPlaceDTO>(
        listKeys = listOf("places", "saved_places", "place_list"),
        itemKeys = listOf("place", "saved_place"),
    ) {
        override fun decode(json: JsonElement?): SavedPlaceDTO {
            val c = MapServiceFields.of(json) ?: return SavedPlaceDTO(id = bareId(json))
            return SavedPlaceDTO(
                // Only the place's own id keys: folder_id also sits on a place and must not be
                // read as its id.
                id = c.int("id", "place_id"),
                type = c.string("type", "place_type"),
                name = c.string("name", "title"),
                coordinate = mapServiceCoordinate(c),
                address = c.text("address", "full_address"),
                // 0 is protobuf's "unset", and never a real row id.
                folderId = c.int("folder_id")?.takeIf { it != 0 },
                createdAt = c.date("created_at", "created"),
                updatedAt = c.date("updated_at", "updated", "modified_at"),
            )
        }
    }
}

// --- Folder ---

internal class PlaceFolderDTO(
    override val id: Int? = null,
    val name: String? = null,
    val description: String? = null,
    val isShowUp: Boolean? = null,
    val places: List<SavedPlaceDTO> = emptyList(),
    /** Whether the response carried a places list, even an empty one. */
    val listsPlaces: Boolean = false,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
) : MapServiceEntityDTO {

    val isComplete: Boolean
        get() = id != null && name != null

    /** A visibility flag, a description, or a places list: what tells a folder from a place or a review. */
    override val hasEntityFields: Boolean
        get() = id != null && (isShowUp != null || description != null || listsPlaces)

    fun mapped(): SavedPlaceFolder? {
        val id = id ?: return null
        return SavedPlaceFolder(
            id = id,
            name = name ?: "",
            description = description,
            // Missing -> false: protobuf drops only default (false) values.
            isShownOnMap = isShowUp ?: false,
            places = places.mapNotNull { it.mapped() },
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    /**
     * The created folder, completed from the request body (see [SavedPlaceDTO.mapped]). Here a
     * missing `is_show_up` means "not echoed", so the requested value is used.
     */
    fun mapped(creating: FolderCreateBody): SavedPlaceFolder? {
        val body = creating
        val id = id ?: return null
        return SavedPlaceFolder(
            id = id,
            name = name ?: body.name,
            description = description ?: body.description?.takeIf { it.isNotEmpty() },
            isShownOnMap = isShowUp ?: body.isShowUp,
            places = places.mapNotNull { it.mapped() },
            createdAt = createdAt,
            updatedAt = updatedAt,
        )
    }

    companion object : MapServiceEntityKind<PlaceFolderDTO>(
        listKeys = listOf("folders", "folder_list"),
        itemKeys = listOf("folder"),
    ) {
        override fun decode(json: JsonElement?): PlaceFolderDTO {
            val c = MapServiceFields.of(json) ?: return PlaceFolderDTO(id = bareId(json))
            val placeKeys = c.presentKeys(listOf("places", "saved_places"))
            val places = placeKeys.firstNotNullOfOrNull { key -> MapServiceListDTO.decodeOrNull(c[key], SavedPlaceDTO) }
            return PlaceFolderDTO(
                id = c.int("id", "folder_id"),
                name = c.string("name", "title"),
                description = c.text("description"),
                isShowUp = c.bool("is_show_up", "show_up", "is_shown", "is_visible", "visible"),
                places = places ?: emptyList(),
                listsPlaces = placeKeys.isNotEmpty(),
                createdAt = c.date("created_at", "created"),
                updatedAt = c.date("updated_at", "updated", "modified_at"),
            )
        }
    }
}

// --- Feedback ---

internal class FeedbackDTO(
    override val id: Int? = null,
    val objectType: String? = null,
    val objectId: Int? = null,
    val rating: Int? = null,
    val text: String? = null,
    val properties: Map<String, JsonValue> = emptyMap(),
    val author: FeedbackAuthor? = null,
    /** The author's name, id and avatar, also when there is no id to build an `author` from. */
    val authorName: String? = null,
    val authorId: Int? = null,
    val authorAvatarUrl: String? = null,
    val isAccepted: Boolean? = null,
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
) : MapServiceEntityDTO {

    val isComplete: Boolean
        get() = id != null && rating != null

    /** A rating: what tells a review from a place or a folder. */
    override val hasEntityFields: Boolean
        get() = isComplete

    /**
     * The public model; `null` without an id. [target] fills in an object type / id the response
     * left out (known for per-object lookups).
     */
    fun mapped(target: FeedbackTarget? = null): Feedback? {
        val id = id ?: return null
        return feedback(
            id = id,
            objectType = FeedbackObjectType.fromWire(objectType) ?: target?.type,
            objectId = objectId?.takeIf { it != 0 } ?: target?.id,
            rating = rating ?: 0,
            text = text,
            properties = properties,
        )
    }

    /** The created review, completed from the request body. */
    fun mapped(creating: FeedbackCreateBody): Feedback? {
        val body = creating
        val id = id ?: return null
        return feedback(
            id = id,
            objectType = FeedbackObjectType.fromWire(objectType)
                ?: FeedbackObjectType.entries.firstOrNull { it.wireValue == body.objectType },
            objectId = objectId?.takeIf { it != 0 } ?: body.objectId,
            rating = rating ?: body.rating,
            text = text ?: body.text?.takeIf { it.isNotEmpty() },
            properties = properties.ifEmpty { body.properties ?: emptyMap() },
        )
    }

    private fun feedback(
        id: Int,
        objectType: FeedbackObjectType?,
        objectId: Int?,
        rating: Int,
        text: String?,
        properties: Map<String, JsonValue>,
    ): Feedback = Feedback(
        id = id,
        objectType = objectType,
        objectId = objectId,
        rating = rating,
        text = text,
        properties = properties,
        author = author,
        createdAt = createdAt,
        updatedAt = updatedAt,
        authorName = authorName ?: author?.displayName?.takeIf { it.isNotEmpty() },
        authorId = authorId ?: author?.id,
        authorAvatarUrl = authorAvatarUrl ?: author?.avatarUrl,
        isAccepted = isAccepted,
    )

    companion object : MapServiceEntityKind<FeedbackDTO>(
        listKeys = listOf("feedbacks", "feedback", "reviews", "feedback_list"),
        itemKeys = listOf("feedback", "review"),
    ) {
        override fun decode(json: JsonElement?): FeedbackDTO {
            val c = MapServiceFields.of(json) ?: return FeedbackDTO(id = bareId(json))

            // The author, read the way the web app's review mapper does: FLAT user_id,
            // user_first_name, user_last_name (what the live backend sends) and, for other shapes,
            // a nested user object like the gateway's UserIDSchema ({id, first_name, last_name}) or
            // flat first_name / last_name. A nested object wins field by field over the flat keys.
            val user = c.nested("user", "author", "owner")
            val userId = user?.int("id", "user_id") ?: c.int("user_id", "author_id", "owner_id")
            val firstName = user?.text("first_name") ?: c.text("user_first_name", "author_first_name", "first_name")
            val lastName = user?.text("last_name") ?: c.text("user_last_name", "author_last_name", "last_name")
            val avatar = user?.text("avatar", "avatar_url", "photo", "image")
                ?: c.text("user_avatar", "user_avatar_url", "author_avatar", "avatar", "avatar_url")
            val avatarUrl = avatar?.let { YarrowIdAvatar.url(it) }
            val joined = listOfNotNull(firstName, lastName).joinToString(" ")
            val authorName = joined.ifEmpty {
                user?.text("full_name", "name", "username") ?: c.text("user_name", "user_full_name", "author_name")
            }

            return FeedbackDTO(
                id = c.int("id", "feedback_id"),
                objectType = c.string("object_type"),
                objectId = c.int("object_id"),
                // The schema's rating is an integer; round a float rather than drop the review.
                rating = c.int("rating") ?: c.double("rating")?.let { WireValues.roundHalfAwayFromZero(it).toInt() },
                text = c.text("text", "comment"),
                properties = c.objectValue("properties") ?: emptyMap(),
                author = userId?.let { FeedbackAuthor(it, firstName, lastName, avatarUrl) },
                authorName = authorName,
                authorId = userId,
                authorAvatarUrl = avatarUrl,
                isAccepted = c.bool("is_accepted", "accepted", "is_approved", "is_published"),
                createdAt = c.date("created_at", "created"),
                updatedAt = c.date("updated_at", "updated", "modified_at"),
            )
        }
    }
}

// --- Avatars ---

/**
 * Resolves the avatar paths the Yarrow ID service hands out. The web app renders a review's
 * avatar as `https://id.yarrow.uz` + the path (`/media/avatars/42.png`); absolute and
 * protocol-relative URLs are taken as they are. Characters a URL cannot hold (spaces, Cyrillic)
 * are percent-encoded.
 */
internal object YarrowIdAvatar {
    const val HOST = "https://id.yarrow.uz"

    fun url(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.lowercase() == "null") return null
        val lowered = text.lowercase()
        if (lowered.startsWith("http://") || lowered.startsWith("https://")) return encoded(text)
        if (text.startsWith("//")) return encoded("https:$text")
        val path = if (text.startsWith("/")) text else "/$text"
        return encoded(HOST + path)
    }

    private fun encoded(text: String): String? = text.toHttpUrlOrNull()?.toString()
}

// --- Rating ---

/**
 * `GET /api/map-service/feedback/rating`. Accepts a bare number (`4.5`, `"4.5"`), `null` (no
 * ratings), or an object with an average under one of several names plus an optional count. The
 * average may sit one level down (`{"rating": {"average": 4.5, "count": 2}}`); it is looked for
 * there whenever the top level has none, and a top-level count wins over a nested one
 * (`{"rating": {"avg": 4.5}, "total": 12}` is 4.5 over 12).
 *
 * A missing average reads as 0 only when nothing unread could be it: `{}`, or nothing but a zero
 * count and the rated object's type / id (protobuf drops a 0.0 average). Every other shape
 * (`{"mean": 4.5}`, a count of ratings without their average, an array, a bool) throws
 * `YarrowError.Decoding` instead of reporting an average of 0.
 */
internal class FeedbackRatingDTO(val average: Double?, val count: Int?) {

    fun mapped(target: FeedbackTarget): FeedbackRating = FeedbackRating(target, average ?: 0.0, count)

    companion object {
        private val averageKeys = listOf(
            "average_rating", "avg_rating", "average", "avg", "rating", "mean_rating", "average_score", "score", "value",
        )
        private val countKeys = listOf(
            "count", "total", "total_count", "rating_count", "ratings_count", "feedback_count", "feedbacks_count",
            "reviews_count", "total_feedbacks", "total_ratings", "total_reviews",
        )

        /** Where a nested rating object may sit. */
        private val nestedKeys = listOf("rating", "data", "result", "stats", "summary")

        /** Fields that may accompany a rating without being part of it. */
        private val contextKeys = listOf("object_id", "object_type", "success", "message")

        /** The rating in [json]; throws `YarrowError.Decoding` when it holds no average the SDK can find. */
        fun decode(json: JsonElement?): FeedbackRatingDTO {
            if (json == null || json.isJsonNull) return FeedbackRatingDTO(null, null)   // no ratings yet
            WireValues.number(json)?.let { number ->
                val value = WireValues.finiteDouble(number) ?: throw unrecognised("the number ${number.asString}")
                return FeedbackRatingDTO(value, null)
            }
            WireValues.string(json)?.let { text ->
                val value = WireValues.parseFiniteDouble(WireValues.trimSpaces(text))
                    ?: throw unrecognised("the text \"$text\"")
                return FeedbackRatingDTO(value, null)
            }
            val c = MapServiceFields.of(json) ?: throw unrecognised("neither a number nor an object")
            c.double(averageKeys)?.let { return FeedbackRatingDTO(it, c.int(countKeys)) }
            var count = c.int(countKeys)

            val understood = MapServiceFields.spellings(contextKeys).toMutableSet()
            if (count != null) understood += MapServiceFields.spellings(countKeys)
            for (key in c.presentKeys(nestedKeys)) {
                val nested = try {
                    decode(c[key])
                } catch (e: YarrowError.Decoding) {
                    continue
                }
                understood += key
                count = count ?: nested.count
                nested.average?.let { return FeedbackRatingDTO(it, count) }
            }

            // No average anywhere. It is protobuf's dropped 0.0 only if no unread field could hold
            // it and no ratings are counted (ratings are 1..5, so their average is never 0).
            val unread = c.nonNullKeys.filter { it !in understood }
            if (unread.isNotEmpty()) throw unrecognised("no average among ${unread.sorted().joinToString(", ")}")
            if (count != null && count > 0) throw unrecognised("$count ratings without an average")
            return FeedbackRatingDTO(null, count)
        }

        private fun unrecognised(reason: String) = YarrowError.Decoding("Unrecognised rating response: $reason.")
    }
}
