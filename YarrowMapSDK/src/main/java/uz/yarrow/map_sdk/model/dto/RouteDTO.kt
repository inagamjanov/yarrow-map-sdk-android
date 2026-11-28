// Wire types for the routing `data` envelope and their mapping to the public Route. Geometry
// arrives as {lat,lng} objects from the gateway but as [lng,lat] arrays from the legacy GIS
// host; WireCoordinate decodes both so a host swap can't silently flip lat/lng.

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonArray
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteStep
import java.lang.reflect.Type

@JsonAdapter(RouteResponseDeserializer::class)
internal class RouteResponseDTO(
    val path: PathDTO,
    val directions: List<DirectionDTO>,
) {
    fun mapped(): Route {
        val legs = path.features.mapIndexed { index, feature ->
            val steps = stepsForLeg(feature.properties?.description, index)
            val distance = feature.properties?.distance ?: 0.0
            Route.Leg(
                id = feature.properties?.id ?: index,
                coordinates = feature.geometry.coordinates.map { it.coordinate },
                distance = distance,
                duration = legDurationSeconds(feature.properties?.duration, distance, steps),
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
        // The waypoints are set by RoutingManager, which knows what it asked for.
        return Route(legs = legs, directions = directions)
    }

    /**
     * The turn-by-turn steps belonging to a leg: matched by identifier (`"Route 1"` on both the
     * feature and its direction), falling back to position.
     */
    private fun stepsForLeg(name: String?, index: Int): List<StepDTO> {
        if (name != null) {
            directions.firstOrNull { it.identifier == name }?.let { return it.properties ?: emptyList() }
        }
        return directions.getOrNull(index)?.properties ?: emptyList()
    }

    companion object {
        /**
         * Normalises a leg duration to seconds. Both hosts report the leg duration in MINUTES
         * while step durations are in seconds (e.g. 3.87 for a leg whose steps sum to 232 s), so
         * the step sum is preferred when available. Otherwise the reported value is converted
         * from minutes, unless that reading implies a speed under 1 km/h: then it already is
         * seconds (guards against the backend switching units).
         */
        fun legDurationSeconds(reported: Double?, distance: Double, steps: List<StepDTO>): Double {
            val stepSum = steps.sumOf { it.duration ?: 0.0 }
            if (stepSum > 0) return stepSum
            if (reported == null || reported <= 0) return 0.0
            val asMinutes = reported * 60
            if (distance > 0 && distance / asMinutes < 0.28) return reported
            return asMinutes
        }
    }
}

/**
 * Decodes the route envelope's `data`. `path` is required and strict: a missing or malformed
 * geometry fails the decode (so `Transport` can fall back to the legacy host, and an error body
 * such as `{"detail": "Routing service unavailable"}` never becomes an empty route).
 *
 * `directions` is a bare array on the legacy GIS host, but the live gateway wraps it in an
 * object: `{"directions": {"routes": [{identifier, properties: [...]}]}}`. Any other shape, or a
 * malformed direction, degrades to fewer (or no) turn-by-turn steps rather than failing the
 * route: the renderer only needs the leg geometry.
 */
internal class RouteResponseDeserializer : JsonDeserializer<RouteResponseDTO> {
    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext,
    ): RouteResponseDTO {
        if (!json.isJsonObject) throw JsonParseException("A route response must be an object: $json")
        val obj = json.asJsonObject
        val path = decodePath(obj.get("path"), context)

        val directionsEl = obj.get("directions")
        val directionsArray: JsonArray? = when {
            directionsEl == null || directionsEl.isJsonNull -> null
            directionsEl.isJsonArray -> directionsEl.asJsonArray
            // Gateway shape: the array sits under "routes"; any array-valued key is accepted so a
            // key rename doesn't silently drop the instructions.
            directionsEl.isJsonObject -> directionsEl.asJsonObject.let { wrapper ->
                wrapper.get("routes")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?: wrapper.entrySet().firstOrNull { it.value.isJsonArray }?.value?.asJsonArray
            }
            else -> null
        }
        val directions = directionsArray?.mapNotNull {
            runCatching { context.deserialize<DirectionDTO>(it, DirectionDTO::class.java) }.getOrNull()
        } ?: emptyList()

        return RouteResponseDTO(path, directions)
    }

    private fun decodePath(element: JsonElement?, context: JsonDeserializationContext): PathDTO {
        val path = element.objectOrThrow("path")
        val features = path.get("features")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw JsonParseException("'path.features' is not an array")
        return PathDTO(features.mapIndexed { index, feature -> decodeFeature(feature, "path.features.$index", context) })
    }

    private fun decodeFeature(element: JsonElement, at: String, context: JsonDeserializationContext): FeatureDTO {
        val feature = element.objectOrThrow(at)
        val geometry = feature.get("geometry").objectOrThrow("$at.geometry")
        val coordinates = geometry.get("coordinates")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw JsonParseException("'$at.geometry.coordinates' is not an array")
        val points = coordinates.mapIndexed { index, point ->
            context.deserialize<WireCoordinate?>(point, WireCoordinate::class.java)
                ?: throw JsonParseException("'$at.geometry.coordinates.$index' is null")
        }
        val propertiesEl = feature.get("properties")
        val properties = when {
            propertiesEl == null || propertiesEl.isJsonNull -> null
            propertiesEl.isJsonObject -> context.deserialize<PropertiesDTO>(propertiesEl, PropertiesDTO::class.java)
            else -> throw JsonParseException("'$at.properties' is not an object")
        }
        return FeatureDTO(GeometryDTO(points), properties)
    }

    private fun JsonElement?.objectOrThrow(at: String): JsonObject =
        this?.takeIf { it.isJsonObject }?.asJsonObject ?: throw JsonParseException("'$at' is not an object")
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
