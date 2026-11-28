// Internal wire types for GET /api/search/, GET /api/search/{id} and GET /api/search/categories,
// plus the mapping to the public models. Every type decodes by hand from a JsonValue tree (Gson
// reaches them through @JsonAdapter), mirroring iOS's tolerant decoders and the server's quirks
// (all verified live):
//  - `total` arrives as a string ("183"); an empty result drops `total` and `results` entirely
//    (`{"page":1,"pageSize":15,"aggregations":{}}`);
//  - a single malformed result row is skipped rather than failing the whole page;
//  - aggregation buckets for documents without a value carry no `name` (`{"count":999}`);
//  - spelling suggestions: the Yarrow web app reads `didYouMean` as an array of strings (shown as
//    chips under "Nothing found"). No live response has carried one yet, so the key is read in
//    any spelling (`did_you_mean`, `suggestions`), as one string or a list, and list entries may
//    also be `{"text": ...}` objects or an Elasticsearch phrase-suggester entry
//    (`{"text": ..., "options": [{"text": ...}]}`).

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.annotations.JsonAdapter
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.PlaceAttributes
import uz.yarrow.map_sdk.model.PlaceContact
import uz.yarrow.map_sdk.model.PlaceSocials
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.model.YAggregations
import uz.yarrow.map_sdk.model.YBucket
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YPlaceCategory
import uz.yarrow.map_sdk.model.YSearchCategory
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.exactInt
import uz.yarrow.map_sdk.support.swiftInt
import uz.yarrow.map_sdk.support.swiftTrim
import uz.yarrow.map_sdk.support.swiftTrimWhitespaces
import java.lang.reflect.Type

// --- Page ---

/** `GET /api/search/` → `{total, page, pageSize, results, aggregations}`. Requires an object. */
@JsonAdapter(SearchPageDTO.Adapter::class, nullSafe = false)
internal class SearchPageDTO(
    val total: Int,
    val page: Int,
    val pageSize: Int,
    val results: List<PlaceDTO>,
    val aggregations: AggregationsDTO?,
    /** Spelling suggestions for the query ("Did you mean ..."), best first; empty when absent. */
    val didYouMean: List<String>,
) {
    /**
     * @param requestedPageSize the page size the request asked the backend to apply, used when
     *   the body does not echo one. The echoed value is capped at 100 by [YSearchPage], because
     *   the backend echoes e.g. `500` while returning 100 rows.
     * @param query the text searched for; a suggestion that only repeats it is dropped.
     */
    fun mapped(requestedPageSize: Int? = null, query: String? = null): YSearchPage {
        val typed = query?.swiftTrim()?.lowercase()
        return YSearchPage(
            total = maxOf(total, results.size),
            page = page,
            pageSize = if (pageSize > 0) pageSize else (requestedPageSize ?: 0),
            results = results.map { it.mapped() },
            aggregations = aggregations?.mapped(),
            didYouMean = didYouMean.filter { it.lowercase() != typed },
        )
    }

    class Adapter : JsonDeserializer<SearchPageDTO> {
        override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): SearchPageDTO =
            decode(JsonValue.from(json))
    }

    companion object {
        fun decode(value: JsonValue): SearchPageDTO {
            val obj = value.objectValue ?: throw JsonParseException("a search page is not an object")
            // `total` is a string ("20") on the gateway; accept an int too.
            val total = when (val raw = obj["total"]) {
                is JsonValue.Str -> swiftInt(raw.value) ?: 0
                is JsonValue.Num -> raw.value.exactInt() ?: 0
                else -> 0
            }
            val page = obj["page"]?.intValue ?: 1
            val pageSize = obj["pageSize"]?.intValue ?: obj["page_size"]?.intValue ?: 0
            val aggregations = obj["aggregations"]?.objectValue?.let { AggregationsDTO.decode(it) }
            // Element-wise so a single bad row (null, a scalar, a row without an id) is skipped, not the whole page.
            val results = obj["results"]?.arrayValue?.mapNotNull { row -> runCatching { PlaceDTO.decode(row) }.getOrNull() }
                ?: emptyList()
            return SearchPageDTO(total, page, pageSize, results, aggregations, suggestions(obj))
        }

        // --- Did you mean ---

        /**
         * The body's spelling suggestions: under `didYouMean` (the web app's key) or, failing that,
         * `suggestions` / `suggestion`, in any spelling, as one string or a list. Blank and repeated
         * entries (case-insensitively) are dropped, order kept.
         */
        fun suggestions(obj: Map<String, JsonValue>): List<String> {
            for (key in listOf("didYouMean", "suggestions", "suggestion")) {
                val value = PlaceAttributes.value(obj, listOf(key)) ?: continue
                val found = unique(suggestionTexts(value))
                if (found.isNotEmpty()) return found
            }
            return emptyList()
        }

        private fun suggestionTexts(value: JsonValue): List<String> = when (value) {
            // Placeholders ("null", "-") read as absent, as in tile attributes.
            is JsonValue.Str -> listOfNotNull(PlaceAttributes.text(value))
            is JsonValue.Arr -> value.value.flatMap { suggestionTexts(it) }
            is JsonValue.Obj -> {
                // A phrase-suggester entry lists its corrections under `options`; the entry's own
                // `text` is the query as typed, not a suggestion.
                val options = PlaceAttributes.value(value.value, listOf("options"))
                if (options is JsonValue.Arr) {
                    options.value.flatMap { suggestionTexts(it) }
                } else {
                    // Only text-like keys: a place row (`id`, `name`) is not a spelling suggestion.
                    listOfNotNull(PlaceAttributes.string(value.value, "text", "suggestion", "query", "value", "term"))
                }
            }
            else -> emptyList()
        }

        private fun unique(texts: List<String>): List<String> {
            val seen = HashSet<String>()
            return texts.mapNotNull { raw ->
                val text = raw.swiftTrim()
                if (text.isEmpty() || !seen.add(text.lowercase())) null else text
            }
        }
    }
}

// --- Place ---

/**
 * One place, from a search `results` row or the detail endpoint's `search.data`. Only `id` and
 * `name` are required; the search-only extras (`score`, `highlight`) are ignored.
 *
 * Also read, when present (none of them is in the spec, and today's rows carry none): the contact
 * fields the vector tiles and the Yarrow web app use (phones, website, opening hours, socials,
 * rating, review count, `node_type`, `station_id`) and the GeoJSON shape the web app also accepts
 * from `/search/{id}` (`{"features": [{"geometry": ..., "properties": {...}}]}`).
 */
@JsonAdapter(PlaceDTO.Adapter::class, nullSafe = false)
internal class PlaceDTO(
    val id: Int,
    val name: String,
    val description: String?,
    val category: CategoryDTO?,
    val tags: List<String>?,
    val address: AddressDTO?,
    val distance: Double?,
    val phones: List<String> = emptyList(),
    val website: String? = null,
    val workingHours: String? = null,
    val socials: Map<String, String> = emptyMap(),
    val rating: Double? = null,
    val reviewsCount: Int? = null,
    val nodeType: String? = null,
    val stationID: Int? = null,
) {
    fun mapped(): YPlace = YPlace(
        id = id,
        name = name,
        category = category?.let { YPlaceCategory(it.id, it.name) },
        tags = tags ?: emptyList(),
        address = address?.mapped(),
        distance = distance,
        summary = description,
        phones = phones,
        website = website,
        workingHours = workingHours,
        socials = socials,
        rating = rating,
        reviewsCount = reviewsCount,
        nodeType = nodeType,
        stationID = stationID,
    )

    class Adapter : JsonDeserializer<PlaceDTO> {
        override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): PlaceDTO =
            decode(JsonValue.from(json))
    }

    companion object {
        /** Throws [JsonParseException] when the value is not a place (no whole-number `id` or no string `name`). */
        fun decode(value: JsonValue): PlaceDTO {
            val attributes = value.objectValue ?: throw JsonParseException("a place is not an object")
            geoJSONFeature(attributes)?.let { return decodeFeature(it) }

            // `12.0`, as a re-encoded GeoJSON property may write it, is a whole number too.
            val id = attributes["id"]?.intValue ?: throw JsonParseException("place id is not an integer")
            val name = attributes["name"]?.stringValue ?: throw JsonParseException("place name is not a string")
            // Optional fields decode leniently: a wrong-typed extra must not drop the whole place.
            val description = attributes["description"]?.stringValue?.takeIf { it.swiftTrim().isNotEmpty() }
            val category = when (val raw = attributes["category"]) {
                is JsonValue.Obj -> CategoryDTO.decode(raw.value)
                is JsonValue.Str -> CategoryDTO(id = null, name = raw.value)
                else -> null
            }
            val tags = attributes["tags"]?.arrayValue?.let { items ->
                items.map { it.stringValue ?: return@let null }
            }
            // A bare string address (tile-style properties) is its full address.
            val decodedAddress = when (val raw = attributes["address"]) {
                is JsonValue.Obj -> AddressDTO.decode(raw.value)
                is JsonValue.Str -> AddressDTO(fullAddress = raw.value)
                else -> null
            }
            val a = PlaceAttributes
            return PlaceDTO(
                id = id,
                name = name,
                description = description,
                category = category,
                tags = tags,
                address = decodedAddress.withLocation(topLevelCoordinate(attributes)),
                distance = attributes["distance"]?.doubleValue,
                // The contact extras, read with the same rules as a tapped POI's attributes.
                phones = a.phones(attributes) ?: emptyList(),
                website = a.string(attributes, "website", "site", "web")?.let { PlaceContact.websiteURL(it) },
                workingHours = a.string(attributes, "working_hours", "opening_hours", "openingHours", "hours"),
                socials = PlaceSocials.fromAttributes(attributes).links,
                rating = a.double(attributes, "rating", "average_rating"),
                reviewsCount = a.int(attributes, "reviews_count", "review_count", "rating_count", "feedback_count"),
                nodeType = a.string(attributes, "node_type"),
                stationID = a.int(attributes, "station_id"),
            )
        }

        /** A lone `lat` / `lng` pair next to the fields (tile-style properties), used when the address has no location. */
        private fun topLevelCoordinate(obj: Map<String, JsonValue>): Coordinate? {
            val lat = PlaceAttributes.double(obj, "lat", "latitude") ?: return null
            val lng = PlaceAttributes.double(obj, "lng", "lon", "longitude") ?: return null
            if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
            return Coordinate(lat, lng)
        }

        // --- GeoJSON detail shape ---

        /** The first feature of a FeatureCollection, or the object itself when it is a Feature. */
        private fun geoJSONFeature(obj: Map<String, JsonValue>): Map<String, JsonValue>? {
            val features = obj["features"]
            if (features is JsonValue.Arr) return features.value.firstOrNull()?.objectValue
            if (obj["type"]?.stringValue == "Feature" && obj["properties"]?.objectValue != null) return obj
            return null
        }

        /**
         * A place from a GeoJSON feature: its properties, with the feature's id and point geometry
         * filling an id or location the properties lack.
         */
        private fun decodeFeature(feature: Map<String, JsonValue>): PlaceDTO {
            val properties = LinkedHashMap(feature["properties"]?.objectValue ?: emptyMap())
            if (!PlaceAttributes.contains(properties, "id")) feature["id"]?.let { properties["id"] = it }
            (properties["id"] as? JsonValue.Str)?.let { text ->
                swiftInt(text.value)?.let { properties["id"] = JsonValue.Num(it.toDouble()) }
            }
            val point = feature["geometry"]?.get("coordinates")?.arrayValue
            if (point != null && point.size >= 2) {
                val lng = point[0].doubleValue
                val lat = point[1].doubleValue
                if (lng != null && lat != null && !PlaceAttributes.contains(properties, "lat")) {
                    properties["lat"] = JsonValue.Num(lat)
                    properties["lng"] = JsonValue.Num(lng)
                }
            }
            return decode(JsonValue.Obj(properties))
        }
    }
}

/** A place's own category: an object of optional `id` (integer) and `name` (string); a wrong-typed field drops it. */
internal data class CategoryDTO(val id: Int?, val name: String?) {
    companion object {
        fun decode(obj: Map<String, JsonValue>): CategoryDTO? {
            val id = when (val raw = obj["id"]) {
                null, JsonValue.Null -> null
                else -> raw.intValue ?: return null
            }
            val name = when (val raw = obj["name"]) {
                null, JsonValue.Null -> null
                else -> raw.stringValue ?: return null
            }
            return CategoryDTO(id, name)
        }
    }
}

/**
 * The address with [coordinate] as its location when it has none (creating an address that holds
 * only the location if there was none at all).
 */
private fun AddressDTO?.withLocation(coordinate: Coordinate?): AddressDTO? {
    if (coordinate == null) return this
    if (this == null) return AddressDTO(location = LocationDTO(coordinate.latitude, coordinate.longitude))
    if (location != null) return this
    return AddressDTO(
        street = street, building = building, city = city, country = country, district = district,
        region = region, fullAddress = fullAddress, location = LocationDTO(coordinate.latitude, coordinate.longitude),
    )
}

/**
 * An address object. Every field is a string or absent (a wrong-typed value reads as absent);
 * the legacy GIS spellings `street_address` and `area` (city) are accepted, and `fullAddress`
 * (search rows) wins over `full_address` (place detail).
 */
internal class AddressDTO(
    val street: String? = null,
    val building: String? = null,
    val city: String? = null,
    val country: String? = null,
    val district: String? = null,
    val region: String? = null,
    val fullAddress: String? = null,
    val location: LocationDTO? = null,
) {
    fun mapped(): YAddress = YAddress(
        street = street, building = building, city = city, country = country,
        district = district, region = region, fullAddress = fullAddress,
        coordinate = location?.coordinate,
    )

    companion object {
        fun decode(obj: Map<String, JsonValue>): AddressDTO {
            fun string(key: String): String? = obj[key]?.stringValue
            return AddressDTO(
                street = string("street") ?: string("street_address"),
                building = string("building"),
                city = string("city") ?: string("area"),
                country = string("country"),
                district = string("district"),
                region = string("region"),
                fullAddress = string("fullAddress") ?: string("full_address"),
                location = LocationDTO.decode(obj["location"]),
            )
        }
    }
}

/** `{lat, lng}`, both numbers; anything else is no location. */
internal data class LocationDTO(val lat: Double, val lng: Double) {
    val coordinate: Coordinate get() = Coordinate(lat, lng)

    companion object {
        fun decode(value: JsonValue?): LocationDTO? {
            val obj = value?.objectValue ?: return null
            val lat = obj["lat"]?.doubleValue ?: return null
            val lng = obj["lng"]?.doubleValue ?: return null
            return LocationDTO(lat, lng)
        }
    }
}

// --- Aggregations ---

internal class AggregationsDTO(
    val categories: List<BucketDTO>,
    val cities: List<BucketDTO>,
    val countries: List<BucketDTO>,
    val tags: List<BucketDTO>,
) {
    fun mapped(): YAggregations = YAggregations(
        categories = categories.map { it.mapped() },
        cities = cities.map { it.mapped() },
        countries = countries.map { it.mapped() },
        tags = tags.map { it.mapped() },
    )

    companion object {
        fun decode(obj: Map<String, JsonValue>): AggregationsDTO = AggregationsDTO(
            categories = buckets(obj["categories"]),
            cities = buckets(obj["cities"]),
            countries = buckets(obj["countries"]),
            tags = buckets(obj["tags"]),
        )

        /**
         * A facet list, bucket by bucket. The backend emits a nameless `{"count": N}` bucket for
         * documents that have no value for the facet (e.g. no city); it cannot be used as a filter,
         * so it is dropped, without taking every other facet down with it.
         */
        private fun buckets(value: JsonValue?): List<BucketDTO> =
            value?.arrayValue?.mapNotNull { BucketDTO.decode(it) } ?: emptyList()
    }
}

internal data class BucketDTO(val name: String, val count: Int) {
    fun mapped(): YBucket = YBucket(name, count)

    companion object {
        fun decode(value: JsonValue): BucketDTO? {
            val obj = value.objectValue ?: return null
            val name = obj["name"]?.stringValue ?: return null
            val count = obj["count"]?.intValue ?: return null
            return BucketDTO(name, count)
        }
    }
}

// --- Categories ---

/**
 * `GET /api/search/categories` → `{"categories": [{"id": 2265, "name": "Finance"}, ...]}`. Also
 * accepts a bare array in case the wrapper is dropped. An empty object, a missing or `null`
 * `categories`, or a `null` body is an empty list; rows without an id or name are skipped.
 */
@JsonAdapter(SearchCategoriesDTO.Adapter::class, nullSafe = false)
internal class SearchCategoriesDTO(val categories: List<SearchCategoryDTO>) {

    fun mapped(): List<YSearchCategory> = categories.map { YSearchCategory(id = it.id, name = it.name) }

    class Adapter : JsonDeserializer<SearchCategoriesDTO> {
        override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): SearchCategoriesDTO =
            decode(JsonValue.from(json))
    }

    companion object {
        fun decode(value: JsonValue): SearchCategoriesDTO {
            val rows = when (value) {
                is JsonValue.Obj -> value.value["categories"]?.arrayValue ?: emptyList()
                is JsonValue.Arr -> value.value
                else -> emptyList()
            }
            return SearchCategoriesDTO(rows.mapNotNull { SearchCategoryDTO.decode(it) })
        }
    }
}

/**
 * One category row. `id` may arrive as a number or a numeric string (`"5"`, `" 6 "`), the same
 * leniency map-editor suggestions apply to their ids; `name` must be a string.
 */
internal class SearchCategoryDTO(val id: Int, val name: String) {
    companion object {
        fun decode(value: JsonValue): SearchCategoryDTO? {
            val obj = value.objectValue ?: return null
            val id = when (val raw = obj["id"]) {
                is JsonValue.Num -> raw.value.exactInt()
                is JsonValue.Str -> swiftInt(raw.value.swiftTrimWhitespaces())
                else -> null
            } ?: return null
            val name = obj["name"]?.stringValue ?: return null
            return SearchCategoryDTO(id, name)
        }
    }
}
