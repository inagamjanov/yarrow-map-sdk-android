// Administrative areas: mahallas, districts (a city of district rank, such as "Guliston shahar",
// is a district), regions and the country. Two public models:
//
//  - AdminAreaLabel: an area's name label tapped on the base map, read from the vector tile;
//  - AdminArea: the area itself with its boundary, from SearchManager.adminArea(id), ready to be
//    highlighted on the map, or read from the base map's own boundary tiles for the areas the
//    backend has no border for (the regions and the country).
//
// A boundary is a GeoJSON (Multi)Polygon. `polygons` keeps every part with its holes, so an area
// made of several pieces (an exclave, a district split by a river) draws whole. An area read from
// the tiles is drawn from the tiles themselves (`boundarySource == BASE_MAP`): its `polygons` are
// only the tile pieces loaded when it was read, kept for `bounds` and `contains`.

package uz.yarrow.map_sdk.model

import uz.yarrow.map_sdk.map.annotations.GeoMath
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.SdkLanguage
import uz.yarrow.map_sdk.support.swiftTrim
import kotlin.math.abs

/**
 * An administrative area with its boundary, as `SearchManager.adminArea(id)` returns it. Test
 * points against it with [contains].
 *
 * @param polygons per polygon: the outer ring, then its holes. Rings with fewer than 3 valid
 *   points, and polygons whose outer ring has fewer than 3, are dropped.
 * @param boundarySource [BoundarySource.BASE_MAP] draws the area from the base map's boundary
 *   tiles by [id] and [level] ([polygons] may then be empty).
 */
class AdminArea(
    /**
     * The area's id: the id its map label carries ([AdminAreaLabel.id]). Ids are unique per level
     * only: a mahalla and a district may share one.
     */
    val id: Int,
    /**
     * The name as the backend sends it ("Bog'ishamol mahallasi", "Guliston shahar"), Uzbek
     * whatever the language. For display in the UI language prefer the tapped label's name.
     */
    val name: String,
    val level: Level,
    /**
     * The area it belongs to, as the backend names it: a mahalla's district ("Guliston shahar").
     * `null` when the backend sends none (districts today).
     */
    val parentName: String? = null,
    /** The backend's centroid, where the name is drawn. `null` when not sent. */
    val centroid: Coordinate? = null,
    polygons: List<List<List<Coordinate>>>,
    /**
     * Where the outline comes from: [BoundarySource.GEOMETRY] (the backend's, or yours: [polygons]
     * is all of it) or [BoundarySource.BASE_MAP] (the base map's tiles).
     */
    val boundarySource: BoundarySource = BoundarySource.GEOMETRY,
) {

    /** The administrative rank of an area (or of a tapped label). */
    enum class Level(val rawValue: String) {
        /** A mahalla (MFY, a citizens' assembly), the smallest unit. Backend type `"mfy"`. */
        MAHALLA("mahalla"),

        /** A district (tuman), or a city of district rank ("Guliston shahar"). Backend type `"district"`. */
        DISTRICT("district"),

        /** A region (viloyat), or Tashkent city. */
        REGION("region"),

        /** The country. */
        COUNTRY("country"),

        /** A type the SDK doesn't know. */
        OTHER("other");

        companion object {
            /** The level whose [rawValue] is [rawValue], or `null`. */
            fun fromRawValue(rawValue: String): Level? = entries.firstOrNull { it.rawValue == rawValue }

            /**
             * Reads the backend's `type` ("mfy", "district", ...), tolerating the spellings other
             * sources use; anything unknown is [OTHER].
             */
            internal fun fromBackendType(backendType: String?): Level =
                when ((backendType ?: "").swiftTrim().lowercase()) {
                    "mfy", "mahalla", "mahallah", "mahalla_fuqarolar_yigini", "neighbourhood", "neighborhood" -> MAHALLA
                    "district", "tuman", "city", "shahar", "town" -> DISTRICT
                    "region", "viloyat", "province", "oblast" -> REGION
                    "country", "davlat" -> COUNTRY
                    else -> OTHER
                }
        }
    }

    /** Where an area's outline comes from, and so how the map highlight draws it. */
    enum class BoundarySource(val rawValue: String) {
        /** [polygons] is the whole outline (`SearchManager.adminArea(id)`, or your own data), and the highlight draws it. */
        GEOMETRY("geometry"),

        /**
         * The base map's own boundary tiles: the highlight is drawn straight from the tiles,
         * filtered to the area's [id] and [level], whole and seamless at every zoom. [polygons]
         * holds the pieces of the tiles loaded when the area was read (cut at tile edges, possibly
         * not all of it, or none yet), for [bounds] and [contains].
         */
        BASE_MAP("baseMap");

        companion object {
            /** The source whose [rawValue] is [rawValue], or `null`. */
            fun fromRawValue(rawValue: String): BoundarySource? = entries.firstOrNull { it.rawValue == rawValue }
        }
    }

    /**
     * The boundary: one entry per polygon, each the outer ring first, then its holes. Rings are
     * closed as in GeoJSON (the last point repeats the first).
     */
    val polygons: List<List<List<Coordinate>>> = polygons.mapNotNull { rings ->
        val valid = rings.map { ring -> ring.filter { it.isValid } }
        val outer = valid.firstOrNull()?.takeIf { it.size >= 3 } ?: return@mapNotNull null
        listOf(outer) + valid.drop(1).filter { it.size >= 3 }
    }

    /** The box around every polygon; `null` when the area has no geometry. */
    val bounds: BBox? = BBox.containing(this.polygons.flatMap { it.firstOrNull() ?: emptyList() })

    /** Where the area's name belongs: the centroid, else the centre of [bounds]; `null` when the area has neither. */
    val labelCoordinate: Coordinate?
        get() = centroid?.takeIf { it.isValid } ?: bounds?.center

    /**
     * The outer ring of the largest polygon: the area's main outline (an exclave's ring is left
     * out); for a [BoundarySource.BASE_MAP] area, the largest tile piece. Empty when the area has
     * no geometry.
     */
    val outerRing: List<Coordinate>
        get() = polygons.maxByOrNull { planarArea(it[0]) }?.firstOrNull() ?: emptyList()

    /** Whether a coordinate lies inside the area: in one of its polygons, outside that polygon's holes. */
    fun contains(coordinate: Coordinate): Boolean = polygons.any { rings ->
        GeoMath.pointInRing(coordinate, rings[0]) && rings.drop(1).none { GeoMath.pointInRing(coordinate, it) }
    }

    override fun equals(other: Any?): Boolean =
        other is AdminArea && id == other.id && name == other.name && level == other.level &&
            parentName == other.parentName && centroid == other.centroid && polygons == other.polygons &&
            boundarySource == other.boundarySource

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + name.hashCode()
        result = 31 * result + level.hashCode()
        result = 31 * result + (parentName?.hashCode() ?: 0)
        result = 31 * result + (centroid?.hashCode() ?: 0)
        result = 31 * result + polygons.hashCode()
        result = 31 * result + boundarySource.hashCode()
        return result
    }

    override fun toString(): String =
        "AdminArea(id=$id, name=$name, level=$level, parentName=$parentName, centroid=$centroid, " +
            "polygons=${polygons.size}, bounds=$bounds, boundarySource=$boundarySource)"

    private companion object {
        /** A ring's area in square degrees (shoelace), only to compare the parts of one area. */
        fun planarArea(ring: List<Coordinate>): Double {
            if (ring.size < 3) return 0.0
            var sum = 0.0
            for (index in ring.indices) {
                val a = ring[index]
                val b = ring[(index + 1) % ring.size]
                sum += a.longitude * b.latitude - b.longitude * a.latitude
            }
            return abs(sum) / 2
        }
    }
}

/**
 * An administrative area's name label on the base map (a mahalla, district, region or country
 * name), as tapped. Fetch the area's boundary with `SearchManager().adminArea(label.id)`
 * (mahallas and districts).
 */
data class AdminAreaLabel(
    /** The area's id ([AdminArea.id]). Unique per level only. */
    val id: Int,
    /**
     * The name in the SDK language (`YarrowMaps.language`: the tile's `name_ru` / `name_uz` /
     * `name_en`), else the tile's own `name`. Mahalla names are Uzbek in every language.
     */
    val name: String,
    /** Which label layer was tapped. */
    val level: AdminArea.Level,
    /** Where the label is drawn. */
    val coordinate: Coordinate,
    /**
     * The id of the area it belongs to, when the tile carries it: a mahalla's district
     * (`district_id`), a district's region (`region_id`), a region's country (`country_id`).
     */
    val parentID: Int? = null,
) {
    internal companion object {
        /**
         * Reads a label from its tile attributes (`id`, `name`, `name_ru` / `name_uz` / `name_en`
         * and the parent's id). `null` without a whole-number id or any name.
         *
         * @param language "ru" / "uz" / "en" (any "ru-RU"-style tag works); `null` uses `YarrowMaps.language`.
         */
        fun fromAttributes(
            attributes: Map<String, JsonValue>,
            level: AdminArea.Level,
            coordinate: Coordinate,
            language: String? = null,
        ): AdminAreaLabel? {
            val id = PlaceAttributes.int(attributes, "id") ?: return null
            val name = localizedName(attributes, language) ?: return null
            val parentKey = when (level) {
                AdminArea.Level.MAHALLA -> "district_id"
                AdminArea.Level.DISTRICT -> "region_id"
                AdminArea.Level.REGION -> "country_id"
                AdminArea.Level.COUNTRY, AdminArea.Level.OTHER -> null
            }
            return AdminAreaLabel(id, name, level, coordinate, parentKey?.let { PlaceAttributes.int(attributes, it) })
        }

        /**
         * The name in tile attributes for a language: `name_<language>`, else `name`, else any
         * other `name_*`. Area labels and boundary tiles carry the same name keys.
         *
         * @param language "ru" / "uz" / "en" (any "ru-RU"-style tag works); `null` uses `YarrowMaps.language`.
         */
        fun localizedName(attributes: Map<String, JsonValue>, language: String? = null): String? {
            val code = SdkLanguage.resolve(language).code
            val others = SdkLanguage.entries.map { "name_${it.code}" }
            return PlaceAttributes.string(attributes, "name_$code")
                ?: PlaceAttributes.string(attributes, "name")
                ?: PlaceAttributes.string(attributes, others)
        }

        /**
         * Whether tile attributes look like an admin-area label rather than a POI: no `node_type`,
         * and a parent id or SOATO code, keys the label layers carry and POIs don't. Keeps a label
         * of a layer the SDK doesn't know from passing for a POI (its numeric `id` and `name`
         * would). Only key presence counts.
         */
        fun looksLikeLabel(attributes: Map<String, *>): Boolean {
            if ("node_type" in attributes) return false
            return listOf("district_id", "region_id", "country_id", "soato_code").any { it in attributes }
        }
    }
}
