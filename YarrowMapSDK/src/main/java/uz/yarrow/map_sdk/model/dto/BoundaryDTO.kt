//
//  BoundaryDTO.kt
//  YarrowMapSDK
//
//  Best-effort decode of `GET /api/search/boundary/{id}` (shape unverified — no UI consumer yet).
//  Accepts a bare Polygon geometry, a Feature, or a FeatureCollection and extracts the outer ring.
//  GeoJSON coordinate order is `[lng, lat]`.
//

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonArray
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.annotations.JsonAdapter
import uz.yarrow.map_sdk.model.Coordinate
import java.lang.reflect.Type

@JsonAdapter(BoundaryDeserializer::class)
internal class BoundaryDTO(val ring: List<Coordinate>)

internal class BoundaryDeserializer : JsonDeserializer<BoundaryDTO> {
    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext,
    ): BoundaryDTO {
        val rings = extractPolygon(json)
        val outer = rings?.firstOrNull() ?: JsonArray()
        val ring = outer.mapNotNull { pair ->
            val arr = pair.takeIf { it.isJsonArray }?.asJsonArray ?: return@mapNotNull null
            if (arr.size() >= 2) Coordinate(latitude = arr[1].asDouble, longitude = arr[0].asDouble) else null
        }
        return BoundaryDTO(ring)
    }

    /** Extracts a Polygon's coordinate rings (`[[[lng,lat]]]`) from a bare geometry, Feature, or FeatureCollection. */
    private fun extractPolygon(json: JsonElement): List<JsonArray>? {
        if (!json.isJsonObject) return null
        val obj = json.asJsonObject

        // Geometry inline: { coordinates: [[[lng,lat]]] }
        ringsFrom(obj)?.let { return it }

        // Feature: { geometry: { coordinates: … } }
        (obj.get("geometry") as? JsonObject ?: obj.get("geometry")?.takeIf { it.isJsonObject }?.asJsonObject)
            ?.let { geometry -> ringsFrom(geometry)?.let { return it } }

        // FeatureCollection: { features: [ { geometry: { coordinates: … } } ] }
        obj.get("features")?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("geometry")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.let { geometry -> ringsFrom(geometry)?.let { return it } }

        return null
    }

    /** Reads a `coordinates: [[[lng,lat]]]` array (a list of rings) from an object. */
    private fun ringsFrom(obj: JsonObject): List<JsonArray>? {
        val coordinates = obj.get("coordinates")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        // Each element should itself be a ring (array of [lng,lat] arrays).
        val rings = coordinates.mapNotNull { it.takeIf { e -> e.isJsonArray }?.asJsonArray }
        return rings.ifEmpty { null }
    }
}
