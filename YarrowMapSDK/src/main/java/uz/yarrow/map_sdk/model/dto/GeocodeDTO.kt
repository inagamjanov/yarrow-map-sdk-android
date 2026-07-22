// Reverse-geocoding wire model, shared by both hosts: the gateway /api/geocoding/address
// returns { city, country, street, district, region, full_address, location }; legacy GIS
// /api/geocoding/ returns { street_address, area, district, region } inside the envelope.
// Every key is optional so either shape decodes.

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
