// Public value types returned by SearchManager and GeocodingManager. Y-prefixed so they
// don't collide with host-app Place/Address types.

package uz.yarrow.map_sdk.model

data class YPlace(
    val id: Int,
    val name: String,
    val category: YPlaceCategory?,
    val tags: List<String>,
    val address: YAddress?,
    /** Distance from the search bias center, in kilometers. `null` unless the query included lat/lng. */
    val distance: Double?,
) {
    /** The place's coordinate, taken from its address. */
    val coordinate: Coordinate?
        get() = address?.coordinate
}

data class YPlaceCategory(val id: Int?, val name: String?)

/**
 * A normalized address, used for both reverse-geocoding results and place addresses regardless of
 * which backend (gateway or legacy GIS) produced the response.
 */
data class YAddress(
    val street: String? = null,
    val building: String? = null,
    val city: String? = null,
    val country: String? = null,
    val district: String? = null,
    val region: String? = null,
    val fullAddress: String? = null,
    val coordinate: Coordinate? = null,
) {
    /**
     * A single-line display string. Returns [fullAddress] when present; otherwise joins the
     * non-empty components.
     */
    val formatted: String
        get() {
            fullAddress?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            val parts = listOf(region, district, city, street, building)
                .mapNotNull { it?.trim() }
                .filter { it.isNotEmpty() }
            return if (parts.isEmpty()) "" else parts.joinToString(", ")
        }
}

/** An autocomplete suggestion; a reduced projection of [YPlace]. */
data class YSuggestion(
    val id: Int,
    val title: String,
    val subtitle: String?,
    val coordinate: Coordinate?,
)

data class YSearchPage(
    val total: Int,
    val page: Int,
    val pageSize: Int,
    val results: List<YPlace>,
    val aggregations: YAggregations?,
)

/** Search facets. */
data class YAggregations(
    val categories: List<YBucket>,
    val cities: List<YBucket>,
    val countries: List<YBucket>,
    val tags: List<YBucket>,
)

data class YBucket(val name: String, val count: Int)
