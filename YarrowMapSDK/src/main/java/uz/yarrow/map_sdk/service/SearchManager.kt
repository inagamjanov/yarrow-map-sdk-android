// POI search, category browsing, autosuggest, place detail, administrative-area boundaries and
// forward geocoding over GET /api/search/... suspend functions are the primary API; callback
// overloads exist for callers that don't use coroutines.

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.searchCategories
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.map.annotations.GeoMath
import uz.yarrow.map_sdk.model.AdminArea
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YSearchCategory
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.model.YSuggestion
import uz.yarrow.map_sdk.model.dto.BoundaryDTO
import uz.yarrow.map_sdk.model.dto.PlaceDTO
import uz.yarrow.map_sdk.model.dto.SearchCategoriesDTO
import uz.yarrow.map_sdk.model.dto.SearchPageDTO
import uz.yarrow.map_sdk.support.YarrowResult
import uz.yarrow.map_sdk.support.swiftTrim

/**
 * Filters, bias and paging for `SearchManager.search` and `browse`. Every property maps onto a
 * query parameter of `GET /api/search/`; `null` leaves it out so the backend default applies.
 */
data class SearchOptions(
    /**
     * Center for proximity bias (`lat`/`lng`). Results are distance-ranked around it and
     * `YPlace.distance` is populated.
     */
    val near: Coordinate? = null,
    /** Search radius around [near], in kilometres (`radius`; `1` keeps results within ~1 km). Ignored without [near]. */
    val radius: Double? = null,
    /**
     * Raw `bbox` parameter. The backend expects the box's top-left then bottom-right corner as
     * `"maxLat,minLng,minLat,maxLng"` and answers 502 to any other order, including
     * `BBox.queryString`'s `minLng,minLat,maxLng,maxLat`. Prefer [boundingBox], which is
     * serialized correctly; when both are set, [boundingBox] wins.
     */
    val bbox: String? = null,
    /**
     * The spec's free-text `category` filter. The live backend currently ignores it; filter with
     * [categoryID] instead. A category link's node type (`YarrowLink.category`) goes here.
     */
    val category: String? = null,
    /** Tag filter; several tags match places carrying ANY of them (sent comma-joined as `tags`). */
    val tags: List<String>? = null,
    /** Exact city / region name as it appears in `YAggregations.cities` (`city`). */
    val city: String? = null,
    /** Country name (`country`); the backend defaults to "Uzbekistan". */
    val country: String? = null,
    /**
     * Result order (`sort_by`): `"relevance"` (backend default) or `"distance"` (needs [near]).
     * Other values are silently treated as relevance.
     */
    val sortBy: String? = null,
    /** 1-based page number (`page`). Values below 1 are sent as 1. */
    val page: Int = 1,
    /**
     * Results per page (`page_size`), sent clamped to 1...100: the backend returns at most 100
     * rows per page whatever is requested. `0` or less sends no `page_size`, so the backend's own
     * default of 15 applies. `YSearchPage.pageSize` reports the size actually applied.
     */
    val pageSize: Int = 20,
    /** Restricts results to a geographic box (sent as `bbox` in the backend's corner order, normalised first). */
    val boundingBox: BBox? = null,
    /**
     * Restricts results to a category from `SearchManager.categories()` and its sub-categories
     * (`category_id`).
     */
    val categoryID: Int? = null,
) {
    /** The v2.0 constructor, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    constructor(
        near: Coordinate? = null, radius: Double? = null, bbox: String? = null, category: String? = null,
        tags: List<String>? = null, city: String? = null, country: String? = null, sortBy: String? = null,
        page: Int = 1, pageSize: Int = 20,
    ) : this(near, radius, bbox, category, tags, city, country, sortBy, page, pageSize, boundingBox = null)

    /** The v2.0 `copy`, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    fun copy(
        near: Coordinate? = this.near, radius: Double? = this.radius, bbox: String? = this.bbox,
        category: String? = this.category, tags: List<String>? = this.tags, city: String? = this.city,
        country: String? = this.country, sortBy: String? = this.sortBy, page: Int = this.page,
        pageSize: Int = this.pageSize,
    ): SearchOptions = copy(
        near = near, radius = radius, bbox = bbox, category = category, tags = tags, city = city,
        country = country, sortBy = sortBy, page = page, pageSize = pageSize, boundingBox = boundingBox,
    )

    /** The `GET /api/search/` query for [term] (the spec's required `q`; `""` browses). */
    internal fun queryParameters(term: String): Map<String, String?> {
        val params = linkedMapOf<String, String?>(
            "q" to term,
            // The backend treats a page below 1 as page 1; send 1 so the echoed page is right.
            "page" to maxOf(page, 1).toString(),
            // A negative page_size is a 502 and one above the cap is silently cut to 100 (while the
            // requested value is echoed back), so only 1...100 is ever sent; 0 or less leaves it out.
            "page_size" to requestedPageSize?.toString(),
        )
        near?.let { params["lat"] = it.latitude.toString(); params["lng"] = it.longitude.toString() }
        radius?.let { params["radius"] = it.toString() }
        val box = boundingBox
        if (box != null) params["bbox"] = bboxParameter(box) else bbox?.let { params["bbox"] = it }
        category?.let { params["category"] = it }
        categoryID?.let { params["category_id"] = it.toString() }
        tags?.takeIf { it.isNotEmpty() }?.let { params["tags"] = it.joinToString(",") }
        city?.let { params["city"] = it }
        country?.let { params["country"] = it }
        sortBy?.let { params["sort_by"] = it }
        return params
    }

    /** The `page_size` sent: [pageSize] clamped to 1...100, or `null` (parameter omitted, backend default) when it is 0 or less. */
    internal val requestedPageSize: Int?
        get() = if (pageSize > 0) minOf(pageSize, YSearchPage.MAX_PAGE_SIZE) else null

    /** The page size the backend applies to this request's results. */
    internal val effectivePageSize: Int
        get() = requestedPageSize ?: YSearchPage.DEFAULT_PAGE_SIZE

    internal companion object {
        /**
         * The backend's `bbox` layout: top-left corner then bottom-right corner, each as lat,lng
         * (`maxLat,minLng,minLat,maxLng`), the only order the live endpoint accepts. The box is
         * normalised first: a box built with its minimum and maximum swapped would otherwise be a
         * 502 (latitudes) or a wrapped-around, much wider box (longitudes).
         */
        fun bboxParameter(box: BBox): String {
            val north = maxOf(box.minLatitude, box.maxLatitude)
            val south = minOf(box.minLatitude, box.maxLatitude)
            val west = minOf(box.minLongitude, box.maxLongitude)
            val east = maxOf(box.minLongitude, box.maxLongitude)
            return "$north,$west,$south,$east"
        }
    }
}

/**
 * POI search, category browsing, autosuggest, place detail, administrative-area boundaries and
 * forward geocoding, all on `GET /api/search/...`. Stateless and cheap: create it where needed.
 */
class SearchManager {

    private val transport = Transport()

    // --- Search ---

    /**
     * Full-text search. A blank [query] returns an empty page without a request; to list places
     * without a text query use [browse].
     */
    suspend fun search(query: String, options: SearchOptions = SearchOptions()): YSearchPage {
        val term = query.swiftTrim()
        if (term.isEmpty()) {
            return YSearchPage(total = 0, page = 1, pageSize = 0, results = emptyList(), aggregations = null)
        }
        return page(term, options)
    }

    /** Searches restricted to a bounding box (e.g. the visible region: `controller.visibleBounds`). */
    suspend fun searchInBounds(query: String, bounds: BBox, options: SearchOptions = SearchOptions()): YSearchPage =
        search(query, options.copy(boundingBox = bounds))

    /**
     * Searches along a route corridor: results within [corridorKm] of the route's primary leg,
     * closest-to-the-route data preserved in the page order. Client-side filter over a bbox search.
     */
    suspend fun searchAlongRoute(
        query: String,
        route: Route,
        corridorKm: Double = 1.0,
        limit: Int = 25,
    ): List<YPlace> {
        val path = route.primary?.coordinates ?: return emptyList()
        val box = BBox.containing(path)?.scaled(1.2) ?: return emptyList()
        val page = search(query, SearchOptions(boundingBox = box, pageSize = maxOf(limit * 2, 40)))
        return page.results
            .filter { place ->
                val coordinate = place.coordinate ?: return@filter false
                GeoMath.distanceToPathMeters(coordinate, path) <= corridorKm * 1000.0
            }
            .take(limit)
    }

    // --- Categories ---

    /**
     * The top-level POI categories (`GET /api/search/categories`), in backend order. Use a
     * category's `id` with [browse] or `SearchOptions.categoryID`.
     */
    suspend fun categories(): List<YSearchCategory> {
        val dto: SearchCategoriesDTO = transport.send(Endpoint.searchCategories())
        return dto.mapped()
    }

    /**
     * Places in a category without a text query, e.g. "pharmacies near me". The backend matches the
     * category and its sub-categories; pass `near` (and `sortBy = "distance"` for nearest-first) in
     * [options]. `options.categoryID` is overridden by [categoryID].
     */
    suspend fun browse(categoryID: Int, options: SearchOptions = SearchOptions()): YSearchPage =
        // The spec requires `q`; an empty one is accepted and means "no text constraint".
        page(term = "", options = options.copy(categoryID = categoryID))

    private suspend fun page(term: String, options: SearchOptions): YSearchPage {
        val dto: SearchPageDTO = transport.send(Endpoint.search(options.queryParameters(term)))
        return dto.mapped(requestedPageSize = options.effectivePageSize, query = term)
    }

    // --- Suggest (autosuggest) ---

    suspend fun suggest(query: String, near: Coordinate? = null, limit: Int = 8): List<YSuggestion> {
        val page = search(query, SearchOptions(near = near, pageSize = limit))
        return page.results.map {
            YSuggestion(id = it.id, title = it.name, subtitle = it.address?.formatted, coordinate = it.coordinate)
        }
    }

    // --- Detail / boundary ---

    /**
     * Full detail for one place (`GET /api/search/{id}`). Pass `isBusStop = true` for bus-stop POIs
     * so the backend can add live bus data. That bus lookup currently fails server-side (502 "Bus
     * service unavailable" for every stop), so on a 5xx the place is fetched again without the
     * flag: the stop still gets its detail instead of an error.
     */
    suspend fun placeDetail(id: Int, isBusStop: Boolean = false): YPlace {
        val dto: PlaceDTO = try {
            transport.send(Endpoint.placeDetail(id, isBusStop))
        } catch (e: YarrowError.Http) {
            if (!isBusStop || e.status !in 500..599) throw e
            transport.send(Endpoint.placeDetail(id, isBusStop = false))
        }
        return dto.mapped()
    }

    /**
     * An administrative area with its boundary (`GET /api/search/boundary/{id}`): a mahalla or a
     * district (cities of district rank included), by the id its map label carries
     * (`AdminAreaLabel.id`).
     *
     * Throws [YarrowError.NoResults] when the backend has no boundary for the id (its 404 "Boundary
     * not found", which regions and the country get today, as do POI ids) or when the response
     * carries no readable polygon.
     */
    suspend fun adminArea(id: Int): AdminArea {
        val dto: BoundaryDTO = try {
            transport.send(Endpoint.boundary(id))
        } catch (e: YarrowError.Http) {
            if (e.status == 404) throw YarrowError.NoResults
            throw e
        }
        return dto.mapped(id) ?: throw YarrowError.NoResults
    }

    /**
     * The outline of the administrative area [id] (`GET /api/search/boundary/{id}`): the outer ring
     * of its largest polygon. [adminArea] returns the whole area: every polygon with its holes, the
     * name, level and centroid. Throws [YarrowError.NoResults] like [adminArea].
     */
    suspend fun boundary(id: Int): List<Coordinate> = adminArea(id).outerRing

    // --- Forward geocoding (address to coordinates) ---

    /** The best-matching place for a free-form address string, or `null` if nothing matches. */
    suspend fun forwardGeocode(text: String, near: Coordinate? = null): YPlace? {
        val page = search(text, SearchOptions(near = near, pageSize = 1))
        return page.results.firstOrNull()
    }

    // --- Callback overloads ---

    fun search(query: String, options: SearchOptions = SearchOptions(), callback: (YarrowResult<YSearchPage>) -> Unit) {
        runCallback(callback) { search(query, options) }
    }

    fun categories(callback: (YarrowResult<List<YSearchCategory>>) -> Unit) {
        runCallback(callback) { categories() }
    }

    fun browse(categoryID: Int, options: SearchOptions = SearchOptions(), callback: (YarrowResult<YSearchPage>) -> Unit) {
        runCallback(callback) { browse(categoryID, options) }
    }

    fun placeDetail(id: Int, isBusStop: Boolean = false, callback: (YarrowResult<YPlace>) -> Unit) {
        runCallback(callback) { placeDetail(id, isBusStop) }
    }

    fun adminArea(id: Int, callback: (YarrowResult<AdminArea>) -> Unit) {
        runCallback(callback) { adminArea(id) }
    }
}
