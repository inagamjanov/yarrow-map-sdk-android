// A base-map building selected by a tap (YarrowMapController.onBuildingTap), with what the vector
// tiles carry for it. Port of the iOS SDK's Map/BuildingFeature.swift.
//
// The Yarrow style draws buildings from `polygon_tile` features whose `polygon_type` is a building
// kind ("buildings", "building", "apartments", "retail", "amenity") and their house numbers from a
// separate point layer (`building_number_tile`, text field `number`). The footprint carries little
// beyond an id and that type, so the number is taken from the label drawn on the building, and
// every other field is read when present under the usual OSM / tile spellings. For a full address,
// reverse-geocode the tap point with GeocodingManager, as the Yarrow web app does.

package uz.yarrow.map_sdk.map

import com.google.gson.JsonObject
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiPolygon
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.JsonValue
import org.maplibre.geojson.Polygon as GeoPolygon

/**
 * A building of the base map, delivered by `YarrowMapController.onBuildingTap` with the tapped
 * coordinate. Every field but [identifier] is optional: the tiles carry only some of them.
 */
data class BuildingFeature(
    /** The tile feature's identifier (or its `id` attribute), as text. */
    val identifier: String?,
    /**
     * The building type: the Yarrow tiles' `polygon_type` ("building", "apartments", "retail",
     * "amenity", ...), else a `building` attribute.
     */
    val kind: String? = null,
    /** The building's own name (a business center, a school), when the tiles name it. */
    val name: String? = null,
    /** The house number: the building's own attribute, else the number label drawn on it. */
    val houseNumber: String? = null,
    val street: String? = null,
    /** A full address, when the tiles carry one. */
    val address: String? = null,
    /** Floors above ground. */
    val levels: Int? = null,
    /** Height in meters. */
    val height: Double? = null,
    /**
     * The footprint's outer ring as rendered. Tiles clip geometry at their edges, so a building that
     * spans two tiles may be partial: draw it as a highlight, don't measure it.
     */
    val outline: List<Coordinate> = emptyList(),
    /** Every attribute of the tapped feature, as text, for fields the SDK doesn't name. */
    val attributes: Map<String, String> = emptyMap(),
) {

    /** A building known by its identifier only (the 2.0 shape of this type). */
    constructor(identifier: String?) : this(identifier, kind = null)

    /** The numeric id (the Yarrow web app opens a building by it), when [identifier] is one. */
    val id: Int?
        get() = identifier?.toIntOrNull()

    /**
     * "Amir Temur ko'chasi, 15": the street and house number, else [address], else the house number
     * alone; `null` when the tiles know none of them.
     */
    val formattedAddress: String?
        get() {
            if (street != null && houseNumber != null) return "$street, $houseNumber"
            return address ?: street ?: houseNumber
        }

    companion object {

        /** The `polygon_type` values the Yarrow style draws as buildings (`buildings_tile_layer`). */
        internal val buildingKinds = setOf("buildings", "building", "apartments", "retail", "amenity")

        /**
         * Reads a building from its tile attributes. [houseNumber] is the number label drawn on the
         * building, used when the footprint carries none of its own.
         */
        internal fun fromAttributes(
            identifier: String?,
            attributes: Map<String, JsonValue>,
            houseNumber: String?,
            outline: List<Coordinate>,
        ): BuildingFeature {
            val a = TileAttributes
            val text = LinkedHashMap<String, String>()
            for ((key, value) in attributes) {
                val string = a.text(value)
                if (string != null) {
                    text[key] = string
                } else if (value is JsonValue.Bool) {
                    text[key] = if (value.value) "true" else "false"
                }
            }
            val levels = a.int(attributes, "building:levels", "building_levels", "levels", "floors", "floor_count")
                ?: a.double(attributes, "building:levels", "building_levels", "levels", "floors")
                    ?.let { Math.round(it).toInt() }
            return BuildingFeature(
                identifier = identifier ?: a.string(attributes, "id", "osm_id"),
                kind = a.string(attributes, "polygon_type", "building", "type"),
                name = a.string(attributes, "name", "name:uz", "name:ru", "name:en"),
                houseNumber = a.string(attributes, "addr:housenumber", "housenumber", "house_number", "number")
                    ?: houseNumber,
                street = a.string(attributes, "addr:street", "street", "street_name"),
                address = a.string(attributes, "address", "full_address", "addr:full"),
                levels = levels,
                height = a.double(attributes, "height", "building:height", "render_height"),
                outline = outline,
                attributes = text,
            )
        }

        /**
         * A tapped base-map feature as a building: `null` for non-polygons, for SDK-drawn shapes (ids
         * starting with `yarrow-`) and for polygons of another kind (parks, water, landuse) when the
         * feature says what it is.
         *
         * @param houseNumber looks up the number label drawn on the building's outline; asked only
         *   when the footprint carries no number of its own.
         */
        internal fun from(feature: Feature, houseNumber: (List<Coordinate>) -> String?): BuildingFeature? {
            val polygon = when (val geometry = feature.geometry()) {
                is GeoPolygon -> geometry
                is MultiPolygon -> geometry.polygons().firstOrNull() ?: return null
                else -> return null
            }
            val identifier = feature.id()
            if (identifier != null && identifier.startsWith("yarrow-")) return null
            val attributes = jsonAttributes(feature.properties())
            val type = TileAttributes.string(attributes, "polygon_type")
            if (type != null && type.lowercase() !in buildingKinds) return null
            val outline = polygon.coordinates().firstOrNull().orEmpty()
                .map { Coordinate(it.latitude(), it.longitude()) }
            val ownNumber = TileAttributes.string(attributes, "addr:housenumber", "housenumber", "house_number", "number")
            return fromAttributes(
                identifier = identifier,
                attributes = attributes,
                houseNumber = if (ownNumber == null) houseNumber(outline) else null,
                outline = outline,
            )
        }

        /**
         * Whether [point] lies inside [ring] (even-odd rule on longitude / latitude, exact enough at
         * building scale).
         */
        internal fun contains(point: Coordinate, ring: List<Coordinate>): Boolean {
            if (ring.size < 3) return false
            var inside = false
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[j]
                if ((a.latitude > point.latitude) != (b.latitude > point.latitude)) {
                    val crossing = (b.longitude - a.longitude) * (point.latitude - a.latitude) /
                        (b.latitude - a.latitude) + a.longitude
                    if (point.longitude < crossing) inside = !inside
                }
                j = i
            }
            return inside
        }

        /**
         * Tile attribute values as [JsonValue]s: strings, numbers and booleans; `null`, arrays and
         * objects are skipped (tile attributes are flat scalars).
         */
        internal fun jsonAttributes(properties: JsonObject?): Map<String, JsonValue> {
            val result = LinkedHashMap<String, JsonValue>()
            properties ?: return result
            for ((key, element) in properties.entrySet()) {
                if (element == null || !element.isJsonPrimitive) continue
                val primitive = element.asJsonPrimitive
                result[key] = when {
                    primitive.isBoolean -> JsonValue.Bool(primitive.asBoolean)
                    primitive.isNumber -> JsonValue.Num(primitive.asDouble)
                    else -> JsonValue.Str(primitive.asString)
                }
            }
            return result
        }
    }
}

/** The name the building-tap API is also known by on iOS. */
typealias BuildingInfo = BuildingFeature

/**
 * Lenient lookups in tile attributes (the iOS SDK's `PlaceAttributes`, the parts buildings use): a
 * key is found under its exact name first, then in any spelling (lower-cased, `_` `-` and spaces
 * removed), and placeholder strings ("null", "none", "-", ...) read as absent.
 */
internal object TileAttributes {

    /** Key spelling folded away: `building_levels` and `BuildingLevels` both become `buildinglevels`. */
    fun normalize(key: String): String = key.lowercase().filter { it != '_' && it != '-' && it != ' ' }

    /** The first present, non-null value among [names], in any spelling. */
    fun value(attributes: Map<String, JsonValue>, names: List<String>): JsonValue? {
        for (name in names) {
            val exact = attributes[name]
            if (exact != null && exact != JsonValue.Null) return exact
        }
        val folded = HashMap<String, JsonValue>()
        for ((key, value) in attributes) {
            if (value == JsonValue.Null) continue
            folded.putIfAbsent(normalize(key), value)
        }
        for (name in names) folded[normalize(name)]?.let { return it }
        return null
    }

    /** The first of [names] holding usable text: trimmed and non-empty; numbers are written out. */
    fun string(attributes: Map<String, JsonValue>, vararg names: String): String? {
        for (name in names) {
            val value = value(attributes, listOf(name)) ?: continue
            text(value)?.let { return it }
        }
        return null
    }

    /** A value as text: a trimmed, non-placeholder string or a finite number (whole ones without `.0`). */
    fun text(value: JsonValue): String? = when (value) {
        is JsonValue.Str -> value.value.trim().takeIf {
            it.isNotEmpty() && it.lowercase() !in setOf("null", "none", "nil", "-", "undefined")
        }
        is JsonValue.Num -> {
            val number = value.value
            when {
                !number.isFinite() -> null
                number == Math.rint(number) && kotlin.math.abs(number) < 9.2e18 -> number.toLong().toString()
                else -> number.toString()
            }
        }
        else -> null
    }

    /** A whole number, from a JSON number without a fraction or an integer string. */
    fun int(attributes: Map<String, JsonValue>, vararg names: String): Int? =
        when (val value = value(attributes, names.toList())) {
            is JsonValue.Num -> {
                val number = value.value
                val whole = number.isFinite() && number == Math.rint(number) &&
                    number >= Int.MIN_VALUE && number <= Int.MAX_VALUE
                if (whole) number.toInt() else null
            }
            is JsonValue.Str -> value.value.trim().toIntOrNull()
            else -> null
        }

    /** A finite number, from a JSON number or a numeric string ("4.5", "4,5"). */
    fun double(attributes: Map<String, JsonValue>, vararg names: String): Double? =
        when (val value = value(attributes, names.toList())) {
            is JsonValue.Num -> value.value.takeIf { it.isFinite() }
            is JsonValue.Str -> value.value.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
}
