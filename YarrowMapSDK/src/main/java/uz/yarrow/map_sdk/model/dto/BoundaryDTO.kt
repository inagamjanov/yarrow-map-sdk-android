// Decodes GET /api/search/boundary/{id}: an administrative area's outline. The live shape
// (verified for mahallas and districts) is flat, with the geometry as a STRING of GeoJSON:
//
//     {"success": true, "name": "Bog'ishamol mahallasi", "type": "mfy",
//      "district": "Guliston shahar", "centroid": {"lat": 40.51, "lng": 68.77},
//      "geometry_json": "{\"type\": \"MultiPolygon\", \"coordinates\": [[[[68.77, 40.51], ...]]]}"}
//
// Read as tolerantly as the Yarrow web app's normaliser: a `data` wrapper, a FeatureCollection, a
// Feature, a bare (Multi)Polygon, or the flat shape with `geometry_json` / `geometry` / `boundary`
// as a string or an object, so a backend change between these shapes doesn't break the call.
// Nothing here throws on a bad geometry: an unreadable one decodes as no polygons, which
// SearchManager reports as YarrowError.NoResults. GeoJSON coordinate order is [lng, lat].

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.annotations.JsonAdapter
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.PlaceAttributes
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.swiftTrim
import java.lang.reflect.Type

@JsonAdapter(BoundaryDTO.Adapter::class, nullSafe = false)
internal class BoundaryDTO(
    val name: String?,
    val type: String?,
    /** The parent area's name (`district`: a mahalla's district). */
    val parentName: String?,
    val centroid: Coordinate?,
    /** Per polygon: the outer ring, then its holes. */
    val polygons: List<List<List<Coordinate>>>,
) {
    /** The area, or `null` when no polygon could be read. */
    fun mapped(id: Int): AdminArea? {
        val area = AdminArea(
            id = id, name = name ?: "", level = AdminArea.Level.fromBackendType(type),
            parentName = parentName, centroid = centroid, polygons = polygons,
        )
        return if (area.polygons.isEmpty()) null else area
    }

    class Adapter : JsonDeserializer<BoundaryDTO> {
        override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): BoundaryDTO =
            decode(JsonValue.from(json))
    }

    companion object {
        fun decode(json: JsonValue): BoundaryDTO {
            var root = json
            // `{data: ...}` (the app envelope, when the transport didn't unwrap it).
            root["data"]?.let { if (it is JsonValue.Obj) root = it }

            val properties = mutableListOf<Map<String, JsonValue>>()
            val polygons = mutableListOf<List<List<Coordinate>>>()
            collect(root, polygons, properties, depth = 0)

            // The first object that names the area: the flat body, else a feature's properties.
            val a = PlaceAttributes
            val meta = properties.firstOrNull { a.string(it, "name") != null } ?: properties.firstOrNull() ?: emptyMap()
            return BoundaryDTO(
                name = a.string(meta, "name", "name_uz", "name_ru", "name_en"),
                type = a.string(meta, "type", "level", "admin_level"),
                parentName = a.string(meta, "district", "parent", "parent_name"),
                centroid = coordinate(meta["centroid"] ?: meta["center"]),
                polygons = polygons,
            )
        }

        // --- Normalising ---

        /**
         * Walks a GeoJSON value or the flat body, appending every polygon found and each object
         * that may carry the area's metadata (the flat body, feature properties) in document order.
         */
        private fun collect(
            value: JsonValue,
            polygons: MutableList<List<List<Coordinate>>>,
            properties: MutableList<Map<String, JsonValue>>,
            depth: Int,
        ) {
            // geometry_json -> Feature -> geometry is as deep as any real payload nests.
            if (depth >= 6) return
            when (value) {
                is JsonValue.Str -> {
                    // A stringified GeoJSON document (`geometry_json`).
                    val trimmed = value.value.swiftTrim()
                    if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return
                    val parsed = JsonValue.parse(trimmed) ?: return
                    collect(parsed, polygons, properties, depth + 1)
                }

                // A bare list of features or geometries.
                is JsonValue.Arr -> value.value.forEach { collect(it, polygons, properties, depth + 1) }

                is JsonValue.Obj -> {
                    val obj = value.value
                    when (obj["type"]?.stringValue) {
                        "FeatureCollection" -> obj["features"]?.arrayValue?.forEach { collect(it, polygons, properties, depth + 1) }
                        "Feature" -> {
                            val before = polygons.size
                            obj["geometry"]?.let { collect(it, polygons, properties, depth + 1) }
                            // Only a feature that drew something describes the area.
                            val props = obj["properties"]?.objectValue
                            if (polygons.size > before && props != null) properties.add(props)
                        }
                        "Polygon" -> polygon(obj["coordinates"])?.let { polygons.add(it) }
                        "MultiPolygon" -> obj["coordinates"]?.arrayValue?.forEach { part -> polygon(part)?.let { polygons.add(it) } }
                        "GeometryCollection" -> obj["geometries"]?.arrayValue?.forEach { collect(it, polygons, properties, depth + 1) }
                        else -> {
                            // The flat body: its own fields are the metadata, the shape sits under a key.
                            properties.add(obj)
                            val shape = obj["geometry_json"] ?: obj["geometry"] ?: obj["boundary"]
                            if (shape != null) collect(shape, polygons, properties, depth + 1)
                        }
                    }
                }

                else -> return
            }
        }

        /**
         * A Polygon's `coordinates` (`[[[lng, lat]]]`): the outer ring, then its holes. `null` when
         * the outer ring has fewer than 3 usable positions; short holes are dropped.
         */
        private fun polygon(value: JsonValue?): List<List<Coordinate>>? {
            val rings = (value?.arrayValue ?: emptyList()).map { ring -> (ring.arrayValue ?: emptyList()).mapNotNull { position(it) } }
            val outer = rings.firstOrNull()?.takeIf { it.size >= 3 } ?: return null
            return listOf(outer) + rings.drop(1).filter { it.size >= 3 }
        }

        /** A GeoJSON position `[lng, lat, ...]`; `null` unless both are valid. */
        private fun position(value: JsonValue): Coordinate? {
            val pair = value.arrayValue ?: return null
            if (pair.size < 2) return null
            val lng = pair[0].doubleValue ?: return null
            val lat = pair[1].doubleValue ?: return null
            return Coordinate(lat, lng).takeIf { it.isValid }
        }

        /** A centroid: `{lat, lng}` (also `latitude` / `longitude` / `lon`), a GeoJSON Point, or a `[lng, lat]` position. */
        private fun coordinate(value: JsonValue?): Coordinate? {
            if (value == null) return null
            val obj = value.objectValue ?: return position(value)
            if (obj["type"]?.stringValue == "Point") obj["coordinates"]?.let { return position(it) }
            val lat = PlaceAttributes.double(obj, "lat", "latitude") ?: return null
            val lng = PlaceAttributes.double(obj, "lng", "lon", "longitude") ?: return null
            return Coordinate(lat, lng).takeIf { it.isValid }
        }
    }
}
