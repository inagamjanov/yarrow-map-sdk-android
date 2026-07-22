//
//  GeocodeDTO.kt
//  YarrowMapSDK
//
//  Wire model for reverse-geocoding responses. Decodes both host shapes into a YAddress:
//   - gateway `/api/geocoding/address` → { city, country, street, district, region, full_address, location }
//   - legacy GIS `/api/geocoding/`     → { street_address, area, district, region } (inside the envelope)
//  All keys are optional so either response decodes without error.
//

package uz.yarrow.map_sdk.model.dto

import com.google.gson.annotations.SerializedName
import uz.yarrow.map_sdk.model.YAddress

internal data class GeocodeDTO(
    @SerializedName("city", alternate = ["area"]) val city: String?,
    val country: String?,
    @SerializedName("street", alternate = ["street_address"]) val street: String?,
    val building: String?,
    val district: String?,
    val region: String?,
    @SerializedName("full_address", alternate = ["fullAddress"]) val fullAddress: String?,
    val location: LocationDTO?,
) {
    fun mapped(): YAddress = YAddress(
        street = street, building = building, city = city, country = country,
        district = district, region = region, fullAddress = fullAddress,
        coordinate = location?.coordinate,
    )
}
