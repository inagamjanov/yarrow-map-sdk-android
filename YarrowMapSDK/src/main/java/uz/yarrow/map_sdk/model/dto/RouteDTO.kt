//
//  RouteDTO.kt
//  YarrowMapSDK
//
//  Internal wire types for the routing `data` envelope and their mapping to the public Route. Route
//  geometry arrives as `{lat,lng}` objects from the gateway but as `[lng,lat]` arrays from the legacy
//  GIS host; WireCoordinate decodes both, so a host swap cannot silently flip lat/lng.
//

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteStep
import java.lang.reflect.Type

// MARK: - Response
@JsonAdapter(RouteResponseDeserializer::class)
internal class RouteResponseDTO(
    val path: PathDTO,
    val directions: List<DirectionDTO>,
) {
    fun mapped(): Route {
        val legs = path.features.mapIndexed { index, feature ->
            Route.Leg(
                id = feature.properties?.id ?: index,
                coordinates = feature.geometry.coordinates.map { it.coordinate },
                distance = feature.properties?.distance ?: 0.0,
                // The backend reports LEG duration in MINUTES while step durations are in seconds
                // (verified: leg 3.1617 min == Σ steps 189.7 s in a production response). Normalize
                // to seconds so Route.Leg.duration matches its documented unit.
                duration = (feature.properties?.duration ?: 0.0) * 60.0,
                summary = feature.properties?.description,
            )
        }
        val directions = this.directions.map { d ->
            RouteDirection(
                identifier = d.identifier ?: "",
                steps = (d.properties ?: emptyList()).map {
                    RouteStep(
                        instruction = it.instruction ?: "",
                        toStreet = it.toStreet ?: "",
                        modifier = it.modifier ?: "",
                        modifierKey = it.modifierKey ?: "",
                        distance = it.distance ?: 0.0,
                        duration = it.duration ?: 0.0,
                    )
                },
            )
        }
        return Route(legs = legs, directions = directions)
    }
}

/**
 * Decodes the route envelope. `directions` arrives as a bare array from the legacy GIS host, but
 * the live gateway wraps it in an object — `{"directions": {"routes": [{identifier, properties:
 * [...]}]}}` (verified against a production response). Both shapes are handled; anything else
 * degrades to an empty list rather than failing the route.
 */
internal class RouteResponseDeserializer : JsonDeserializer<RouteResponseDTO> {
    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext,
    ): RouteResponseDTO {
        val obj = json.asJsonObject
        val path = context.deserialize<PathDTO>(obj.get("path"), PathDTO::class.java)

        val directionsEl = obj.get("directions")
        val directionsArray = when {
            directionsEl == null -> null
            directionsEl.isJsonArray -> directionsEl.asJsonArray
            // Gateway shape: the array sits under "routes" (matched by value so a key rename
            // doesn't silently drop the instructions).
            directionsEl.isJsonObject ->
                directionsEl.asJsonObject.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            else -> null
        }
        val directions = directionsArray?.mapNotNull {
            runCatching { context.deserialize<DirectionDTO>(it, DirectionDTO::class.java) }.getOrNull()
        } ?: emptyList()

        return RouteResponseDTO(path, directions)
    }
}

internal data class PathDTO(val features: List<FeatureDTO>)

internal data class FeatureDTO(val geometry: GeometryDTO, val properties: PropertiesDTO?)

internal data class GeometryDTO(val coordinates: List<WireCoordinate>)

internal data class PropertiesDTO(
    val id: Int?,
    val description: String?,
    val distance: Double?,
    val duration: Double?,
)

internal data class DirectionDTO(
    val identifier: String?,
    val properties: List<StepDTO>?,
)

internal data class StepDTO(
    @SerializedName("to_street") val toStreet: String?,
    val instruction: String?,
    val modifier: String?,
    @SerializedName("modifier_key") val modifierKey: String?,
    val distance: Double?,
    val duration: Double?,
)

// MARK: - WireCoordinate (object-or-array tolerant)
/** Decodes a coordinate from either `{"lat":..,"lng":..}` (gateway) or `[lng, lat]` (legacy GeoJSON). */
@JsonAdapter(WireCoordinateDeserializer::class)
internal data class WireCoordinate(val lat: Double, val lng: Double) {
    val coordinate: Coordinate get() = Coordinate(lat, lng)
}

internal class WireCoordinateDeserializer : JsonDeserializer<WireCoordinate> {
    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext,
    ): WireCoordinate {
        if (json.isJsonObject) {
            val obj = json.asJsonObject
            val lat = obj.get("lat")?.takeIf { it.isJsonPrimitive }?.asDouble
            val lng = obj.get("lng")?.takeIf { it.isJsonPrimitive }?.asDouble
            if (lat != null && lng != null) return WireCoordinate(lat, lng)
        }
        if (json.isJsonArray) {
            val arr = json.asJsonArray
            if (arr.size() >= 2) {
                // GeoJSON array order is [longitude, latitude].
                return WireCoordinate(lat = arr[1].asDouble, lng = arr[0].asDouble)
            }
        }
        throw JsonParseException("Unrecognized coordinate shape: $json")
    }
}
