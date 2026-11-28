// Reverse-geocoding wire model, shared by both hosts: the gateway /api/geocoding/address returns
// { city, country, street, building, district, region, fullAddress | full_address, location };
// legacy GIS /api/geocoding/ returns { street_address, area, district, region } inside the
// envelope. Every key is optional (a wrong-typed value reads as absent) so either shape decodes;
// the body must be an object. When both spellings are present `city` wins over `area`, `street`
// over `street_address` and `fullAddress` over `full_address`.

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.annotations.JsonAdapter
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.support.JsonValue
import java.lang.reflect.Type

@JsonAdapter(GeocodeDTO.Adapter::class, nullSafe = false)
internal class GeocodeDTO(
    val city: String?,
    val country: String?,
    val street: String?,
    val building: String?,
    val district: String?,
    val region: String?,
    val fullAddress: String?,
    val location: LocationDTO?,
) {
    fun mapped(): YAddress = YAddress(
        street = street, building = building, city = city, country = country,
        district = district, region = region, fullAddress = fullAddress,
        coordinate = location?.coordinate,
    )

    class Adapter : JsonDeserializer<GeocodeDTO> {
        override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): GeocodeDTO =
            decode(JsonValue.from(json))
    }

    companion object {
        fun decode(value: JsonValue): GeocodeDTO {
            val obj = value.objectValue ?: throw JsonParseException("a geocoding result is not an object")
            fun string(key: String): String? = obj[key]?.stringValue
            return GeocodeDTO(
                city = string("city") ?: string("area"),
                country = string("country"),
                street = string("street") ?: string("street_address"),
                building = string("building"),
                district = string("district"),
                region = string("region"),
                fullAddress = string("fullAddress") ?: string("full_address"),
                location = LocationDTO.decode(obj["location"]),
            )
        }
    }
}
