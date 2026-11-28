// Public value types returned by SearchManager and GeocodingManager. Y-prefixed so they
// don't collide with host-app Place/Address types.

package uz.yarrow.map_sdk.model

import uz.yarrow.map_sdk.support.swiftTrim

/**
 * A place from `SearchManager` (a search row or `placeDetail(id)`).
 *
 * The contact fields ([phones], [website], [workingHours], [socials], [rating], [reviewsCount])
 * are not in the backend's spec: they are read when a response carries them, under the names
 * the vector tiles and the Yarrow web app use, and are empty / `null` otherwise. Today's
 * `/api/search` rows carry none of them; a tapped map POI ([PlacePoint]) usually does.
 */
data class YPlace(
    val id: Int,
    val name: String,
    val category: YPlaceCategory?,
    val tags: List<String>,
    val address: YAddress?,
    /** Distance from the search bias center, in kilometers. `null` unless the query included lat/lng. */
    val distance: Double?,
    /**
     * A short secondary line from the backend's `description` field, typically the street or
     * neighbourhood the place belongs to ("Shodlik MFY"). `null` when the backend sends none,
     * which is the case for most POIs.
     */
    val summary: String? = null,
    /** Phone numbers as written; dial one with [PlaceContact.phoneURL]. */
    val phones: List<String> = emptyList(),
    /** The website URL (`https://` added to a bare host). */
    val website: String? = null,
    /** The raw opening hours (`working_hours` / `openingHours`); parsed in [openingHours]. */
    val workingHours: String? = null,
    /** Social profile URLs by lowercased network: "telegram", "instagram", "whatsapp", "facebook", ... */
    val socials: Map<String, String> = emptyMap(),
    /** The average rating the place data carries, when any. */
    val rating: Double? = null,
    /** How many reviews [rating] is over, when sent. */
    val reviewsCount: Int? = null,
    /** The POI type (`node_type`), when the response names it (`"bus_stop"` for a stop). */
    val nodeType: String? = null,
    /**
     * The public-transport station id, when the response carries a `station_id`. Unlike a tapped
     * map POI, a search place's own [id] is NOT a station id (the stop "Uchrashuv" is station
     * 36979 but search id 290991), so there is no fallback to it: for a stop without one
     * ([isBusStop]), resolve the station by its position.
     */
    val stationID: Int? = null,
) {
    /** The v2.0 constructor, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    constructor(
        id: Int, name: String, category: YPlaceCategory?, tags: List<String>, address: YAddress?, distance: Double?,
    ) : this(id, name, category, tags, address, distance, summary = null)

    /** The place's coordinate, taken from its address. */
    val coordinate: Coordinate?
        get() = address?.coordinate

    /**
     * The street-level address line for rows and cards ([YAddress.addressLine]): the cleaned full
     * address, or street + building with district / city; `null` when the address is no finer
     * than a city or country.
     */
    val addressLine: String?
        get() = address?.addressLine

    /** [workingHours] parsed; `null` when absent or in a format the SDK doesn't understand (show the raw text then). */
    val openingHours: OpeningHours?
        get() = workingHours?.let { OpeningHours.parse(it) }

    /**
     * Whether the place is a public-transport stop: its [nodeType] is `"bus_stop"`, or (for
     * search rows, which carry no node type) its tags include `bus_stop`.
     */
    val isBusStop: Boolean
        get() = isBusStop(nodeType, tags)

    /** The v2.0 `copy`, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    fun copy(
        id: Int = this.id, name: String = this.name, category: YPlaceCategory? = this.category,
        tags: List<String> = this.tags, address: YAddress? = this.address, distance: Double? = this.distance,
    ): YPlace = copy(id = id, name = name, category = category, tags = tags, address = address, distance = distance,
        summary = summary)

    internal companion object {
        fun isBusStop(nodeType: String?, tags: List<String>): Boolean =
            nodeType?.lowercase() == PlacePoint.BUS_STOP_NODE_TYPE ||
                tags.any { it.lowercase() == PlacePoint.BUS_STOP_NODE_TYPE }
    }
}

/**
 * The category a place belongs to. This is the place's own (often fine-grained) category, e.g.
 * "Bank"; the top-level categories used for filtering are [YSearchCategory].
 */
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
     * A street-level address line for result rows and place cards, or `null` when the address has
     * nothing more precise than a city or country.
     *
     * Built from [fullAddress] with its empty parts removed (the backend pads it with blank
     * components: "Shodlik MFY Navoiy ko'chasi 59-uy , , , , Uzbekistan") and without a trailing
     * country, which is the same for every result. When that leaves only the country, region or
     * city, the line is composed from [street] + [building], then [district] and [city]:
     * "Guliston shoh 28, Guliston shahri".
     */
    val addressLine: String?
        get() {
            fun clean(value: String?): String? = value?.swiftTrim()?.takeIf { it.isNotEmpty() }
            val broad = listOf(country, region, city, district).mapNotNull { clean(it)?.lowercase() }.toSet()

            clean(fullAddress)?.let { full ->
                val raw = full.split(',').map { it.swiftTrim() }.filter { it.isNotEmpty() }
                // Consecutive duplicates ("Guliston, Guliston") read as noise.
                val parts = raw.filterIndexed { index, part -> index == 0 || raw[index - 1].lowercase() != part.lowercase() }
                    .toMutableList()
                val countryName = clean(country)
                if (parts.size > 1 && countryName != null && parts.last().equals(countryName, ignoreCase = true)) {
                    parts.removeAt(parts.size - 1)
                }
                if (parts.any { it.lowercase() !in broad }) return parts.joinToString(", ")
            }

            val streetText = clean(street)
            val buildingText = clean(building)
            var line = listOfNotNull(streetText, buildingText).joinToString(" ")
            // A street already ending in the house number ("... 59-uy") must not get it twice.
            if (streetText != null && buildingText != null) {
                val lastWord = streetText.split(' ').lastOrNull { it.isNotEmpty() }?.lowercase()
                if (lastWord != null && lastWord.startsWith(buildingText.lowercase())) {
                    val next = lastWord.getOrNull(buildingText.length)
                    if (next == null || !next.isSwiftNumber()) line = streetText
                }
            }
            if (line.isEmpty()) return null
            val seen = mutableSetOf<String>()
            val area = listOfNotNull(clean(district), clean(city))
                .filter { !line.contains(it, ignoreCase = true) }
                .filter { seen.add(it.lowercase()) }
            return (listOf(line) + area).joinToString(", ")
        }

    /**
     * A single-line display string. Returns [fullAddress] when present; otherwise joins the
     * non-empty components.
     */
    val formatted: String
        get() {
            fullAddress?.swiftTrim()?.takeIf { it.isNotEmpty() }?.let { return it }
            val parts = listOf(region, district, city, street, building)
                .mapNotNull { it?.swiftTrim() }
                .filter { it.isNotEmpty() }
            return if (parts.isEmpty()) "" else parts.joinToString(", ")
        }

    /** Swift `Character.isNumber`: any Unicode numeric character. */
    private fun Char.isSwiftNumber(): Boolean {
        val type = Character.getType(this)
        return type == Character.DECIMAL_DIGIT_NUMBER.toInt() || type == Character.LETTER_NUMBER.toInt() ||
            type == Character.OTHER_NUMBER.toInt()
    }
}

/** An autocomplete suggestion; a reduced projection of [YPlace]. */
data class YSuggestion(
    val id: Int,
    val title: String,
    val subtitle: String?,
    val coordinate: Coordinate?,
)

/**
 * One page of search results.
 *
 * @param pageSize the rows per page the backend applied; clamped to 0...100 like the backend.
 */
class YSearchPage(
    /** Total matches across all pages. The backend caps it at 10 000 for broad queries. */
    val total: Int,
    /** The 1-based page this is, as echoed by the backend. */
    val page: Int,
    pageSize: Int,
    val results: List<YPlace>,
    val aggregations: YAggregations?,
    /**
     * Spelling suggestions for the query ("Did you mean ..."), best first; empty when the backend
     * offers none. The Yarrow web app shows them as chips under "Nothing found"; applying one
     * searches again with it as the query. A suggestion that only repeats the query is dropped.
     */
    val didYouMean: List<String> = emptyList(),
) {
    /** The v2.0 constructor, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    constructor(total: Int, page: Int, pageSize: Int, results: List<YPlace>, aggregations: YAggregations?) :
        this(total, page, pageSize, results, aggregations, emptyList())

    /**
     * The number of rows per page the backend applied: the requested `page_size` capped at 100
     * (the backend echoes the requested value even when it returns fewer rows), or its default of
     * 15 when none was sent. `0` for the empty page of a blank query.
     */
    val pageSize: Int = pageSize.coerceIn(0, MAX_PAGE_SIZE)

    /**
     * Whether requesting `page + 1` can return more results: this page is non-empty, the pages so
     * far have not yet covered [total], and the next page still ends within the backend's
     * 10 000-result window (past it the backend answers 502). Based on [total] rather than on a
     * full page, so a malformed row the decoder skipped does not end infinite scroll early.
     */
    val hasMorePages: Boolean
        get() {
            // `page` is bounded before multiplying, so no page value can overflow.
            if (results.isEmpty() || pageSize <= 0 || page !in 1 until RESULT_WINDOW) return false
            return page * pageSize < total && (page + 1) * pageSize <= RESULT_WINDOW
        }

    operator fun component1(): Int = total
    operator fun component2(): Int = page
    operator fun component3(): Int = pageSize
    operator fun component4(): List<YPlace> = results
    operator fun component5(): YAggregations? = aggregations
    operator fun component6(): List<String> = didYouMean

    fun copy(
        total: Int = this.total, page: Int = this.page, pageSize: Int = this.pageSize,
        results: List<YPlace> = this.results, aggregations: YAggregations? = this.aggregations,
        didYouMean: List<String> = this.didYouMean,
    ): YSearchPage = YSearchPage(total, page, pageSize, results, aggregations, didYouMean)

    /** The v2.0 `copy`, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    fun copy(
        total: Int = this.total, page: Int = this.page, pageSize: Int = this.pageSize,
        results: List<YPlace> = this.results, aggregations: YAggregations? = this.aggregations,
    ): YSearchPage = YSearchPage(total, page, pageSize, results, aggregations, didYouMean)

    override fun equals(other: Any?): Boolean =
        other is YSearchPage && total == other.total && page == other.page && pageSize == other.pageSize &&
            results == other.results && aggregations == other.aggregations && didYouMean == other.didYouMean

    override fun hashCode(): Int {
        var result = total
        result = 31 * result + page
        result = 31 * result + pageSize
        result = 31 * result + results.hashCode()
        result = 31 * result + (aggregations?.hashCode() ?: 0)
        result = 31 * result + didYouMean.hashCode()
        return result
    }

    override fun toString(): String =
        "YSearchPage(total=$total, page=$page, pageSize=$pageSize, results=$results, " +
            "aggregations=$aggregations, didYouMean=$didYouMean)"

    internal companion object {
        /** The most rows the backend returns per page, whatever `page_size` asks for. */
        const val MAX_PAGE_SIZE = 100

        /** The backend's page size when the request has no `page_size`. */
        const val DEFAULT_PAGE_SIZE = 15

        /** The backend's result window: a page reaching past the 10 000th match fails with a 502. */
        const val RESULT_WINDOW = 10_000
    }
}

/**
 * A top-level POI category from `GET /api/search/categories` (`SearchManager.categories()`).
 *
 * Pass [id] as `SearchOptions.categoryID`, or to `SearchManager.browse(categoryID)`; the filter
 * also matches the category's sub-categories (e.g. "Finance" covers banks and ATMs). [name] is the
 * backend's label, passed through as sent.
 */
data class YSearchCategory(val id: Int, val name: String)

/** Search facets. */
data class YAggregations(
    val categories: List<YBucket>,
    val cities: List<YBucket>,
    val countries: List<YBucket>,
    val tags: List<YBucket>,
)

data class YBucket(val name: String, val count: Int)
