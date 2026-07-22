//
//  SearchDTO.kt
//  YarrowMapSDK
//
//  Internal wire types for `GET /api/search/`, plus the mapping to the public YSearchPage. Handles
//  two server quirks: `total` arrives as a string ("20"), and a single malformed result row is
//  skipped rather than failing the whole page.
//

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.model.YAggregations
import uz.yarrow.map_sdk.model.YBucket
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YPlaceCategory
import uz.yarrow.map_sdk.model.YSearchPage
import java.lang.reflect.Type

// MARK: - Page
@JsonAdapter(SearchPageDeserializer::class)
internal class SearchPageDTO(
    val total: Int,
    val page: Int,
    val pageSize: Int,
    val results: List<PlaceDTO>,
    val aggregations: AggregationsDTO?,
) {
    fun mapped(): YSearchPage = YSearchPage(
        total = maxOf(total, results.size),
        page = page,
        pageSize = pageSize,
        results = results.map { it.mapped() },
        aggregations = aggregations?.mapped(),
    )
}

/** Decodes the page tolerantly: string-or-int `total`, and element-wise result decoding. */
internal class SearchPageDeserializer : JsonDeserializer<SearchPageDTO> {
    override fun deserialize(
        json: JsonElement,
        typeOfT: Type,
        context: JsonDeserializationContext,
    ): SearchPageDTO {
        val obj = json.asJsonObject

        // `total` is a string ("20") on the gateway; accept an int too.
        val total = obj.get("total")?.let { el ->
            if (el.isJsonPrimitive) {
                val p = el.asJsonPrimitive
                if (p.isString) p.asString.toIntOrNull() ?: 0 else runCatching { p.asInt }.getOrDefault(0)
            } else 0
        } ?: 0

        val page = obj.get("page")?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: 1
        val pageSize = (obj.get("pageSize") ?: obj.get("page_size"))
            ?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: 0

        val aggregations = obj.get("aggregations")?.let {
            runCatching { context.deserialize<AggregationsDTO>(it, AggregationsDTO::class.java) }.getOrNull()
        }

        // Element-wise so a single bad row is skipped, not the whole page.
        val results = mutableListOf<PlaceDTO>()
        obj.get("results")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { row ->
            val place = runCatching { context.deserialize<PlaceDTO>(row, PlaceDTO::class.java) }.getOrNull()
            if (place != null && place.id != null && place.name != null) results.add(place)
        }

        return SearchPageDTO(total, page, pageSize, results, aggregations)
    }
}

// MARK: - Place
internal data class PlaceDTO(
    val id: Int?,
    val name: String?,
    val category: CategoryDTO?,
    val tags: List<String>?,
    val address: AddressDTO?,
    val distance: Double?,
) {
    fun mapped(): YPlace = YPlace(
        id = id ?: 0,
        name = name ?: "",
        category = category?.let { YPlaceCategory(it.id, it.name) },
        tags = tags ?: emptyList(),
        address = address?.mapped(),
        distance = distance,
    )
}

internal data class CategoryDTO(val id: Int?, val name: String?)

internal data class AddressDTO(
    @SerializedName("street", alternate = ["street_address"]) val street: String?,
    val building: String?,
    @SerializedName("city", alternate = ["area"]) val city: String?,
    val country: String?,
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

internal data class LocationDTO(val lat: Double, val lng: Double) {
    val coordinate: Coordinate get() = Coordinate(lat, lng)
}

// MARK: - Aggregations
internal data class AggregationsDTO(
    val categories: List<BucketDTO>?,
    val cities: List<BucketDTO>?,
    val countries: List<BucketDTO>?,
    val tags: List<BucketDTO>?,
) {
    fun mapped(): YAggregations = YAggregations(
        categories = (categories ?: emptyList()).map { it.mapped() },
        cities = (cities ?: emptyList()).map { it.mapped() },
        countries = (countries ?: emptyList()).map { it.mapped() },
        tags = (tags ?: emptyList()).map { it.mapped() },
    )
}

internal data class BucketDTO(val name: String, val count: Int) {
    fun mapped(): YBucket = YBucket(name, count)
}
