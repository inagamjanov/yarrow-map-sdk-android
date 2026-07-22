//
//  PlacePoint.kt
//  YarrowMapSDK
//
//  Attributes of a POI tapped on the vector map (symbol-layer features in the style), delivered
//  through `YarrowMapController.onPlaceTap`. Decoded directly from the tapped feature's attributes.
//

package uz.yarrow.map_sdk.model

import com.google.gson.annotations.SerializedName

/** A point of interest selected on the map, decoded from the tapped feature's attributes. */
data class PlacePoint(
    val id: Int,
    val name: String? = null,
    val description: String? = null,
    @SerializedName("node_type") val nodeType: String? = null,
    val address: String? = null,
    val phone: List<String>? = null,
    val socials: PlaceSocials? = null,
    val website: String? = null,
    val rating: Float? = null,
    @SerializedName("reviews_count") val reviewsCount: Int? = null,
    @SerializedName("working_hours") val workingHours: String? = null,
    val distance: Float? = null,
)

/** Social media links associated with a place. */
data class PlaceSocials(
    val facebook: String? = null,
    val instagram: String? = null,
    val telegram: String? = null,
    val whatsapp: String? = null,
)
