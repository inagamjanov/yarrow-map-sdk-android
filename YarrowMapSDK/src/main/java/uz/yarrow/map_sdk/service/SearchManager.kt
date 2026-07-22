//
//  SearchManager.kt
//  YarrowMapSDK
//
//  POI search, autosuggest, place detail, and forward geocoding over `GET /api/search/`. suspend is
//  the primary API; callback overloads are provided for callback-style call sites.
//

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.map.annotations.GeoMath
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.YSearchPage
import uz.yarrow.map_sdk.model.YSuggestion
import uz.yarrow.map_sdk.model.dto.BoundaryDTO
import uz.yarrow.map_sdk.model.dto.PlaceDTO
import uz.yarrow.map_sdk.model.dto.SearchPageDTO
import uz.yarrow.map_sdk.support.YarrowResult

// MARK: - SearchOptions
data class SearchOptions(
    /** Center for proximity bias. Results are distance-ranked around it and `YPlace.distance` is populated. */
    val near: Coordinate? = null,
    /** Radius in km. */
    val radius: Double? = null,
    /** Raw `"minLng,minLat,maxLng,maxLat"` (or use `BBox.queryString`). */
    val bbox: String? = null,
    val category: String? = null,
    val tags: List<String>? = null,
    val city: String? = null,
    val country: String? = null,
    val sortBy: String? = null,
    val page: Int = 1,
    val pageSize: Int = 20,
)

// MARK: - SearchManager
class SearchManager {

    private val transport = Transport()

    // MARK: Search

    suspend fun search(query: String, options: SearchOptions = SearchOptions()): YSearchPage {
        val term = query.trim()
        if (term.isEmpty()) {
            return YSearchPage(total = 0, page = 1, pageSize = 0, results = emptyList(), aggregations = null)
        }
        val params = mutableMapOf<String, String?>(
            "q" to term,
            "page" to options.page.toString(),
            "page_size" to options.pageSize.toString(),
        )
        options.near?.let { params["lat"] = it.latitude.toString(); params["lng"] = it.longitude.toString() }
        options.radius?.let { params["radius"] = it.toString() }
        options.bbox?.let { params["bbox"] = it }
        options.category?.let { params["category"] = it }
        options.tags?.takeIf { it.isNotEmpty() }?.let { params["tags"] = it.joinToString(",") }
        options.city?.let { params["city"] = it }
        options.country?.let { params["country"] = it }
        options.sortBy?.let { params["sort_by"] = it }

        val dto: SearchPageDTO = transport.send(Endpoint.search(params))
        return dto.mapped()
    }

    // MARK: Bounds / corridor search

    /** Searches restricted to a bounding box (e.g. the visible region: `controller.visibleBounds`). */
    suspend fun searchInBounds(query: String, bounds: BBox, options: SearchOptions = SearchOptions()): YSearchPage =
        search(query, options.copy(bbox = bounds.queryString))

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
        val page = search(query, SearchOptions(bbox = box.queryString, pageSize = maxOf(limit * 2, 40)))
        return page.results
            .filter { place ->
                val coordinate = place.coordinate ?: return@filter false
                GeoMath.distanceToPathMeters(coordinate, path) <= corridorKm * 1000.0
            }
            .take(limit)
    }

    // MARK: Suggest (autosuggest)

    suspend fun suggest(query: String, near: Coordinate? = null, limit: Int = 8): List<YSuggestion> {
        val page = search(query, SearchOptions(near = near, pageSize = limit))
        return page.results.map {
            YSuggestion(id = it.id, title = it.name, subtitle = it.address?.formatted, coordinate = it.coordinate)
        }
    }

    // MARK: Detail / boundary

    suspend fun placeDetail(id: Int, isBusStop: Boolean = false): YPlace {
        val dto: PlaceDTO = transport.send(Endpoint.placeDetail(id, isBusStop))
        return dto.mapped()
    }

    /**
     * The outer ring of the place's polygon boundary from `GET /api/search/boundary/{id}`. Throws
     * [YarrowError.NoResults] when no ring can be extracted.
     */
    suspend fun boundary(id: Int): List<Coordinate> {
        val dto: BoundaryDTO = transport.send(Endpoint.boundary(id))
        if (dto.ring.isEmpty()) throw YarrowError.NoResults
        return dto.ring
    }

    // MARK: Forward geocoding (address → coordinates)

    /** The best-matching place for a free-form address string, or `null` if nothing matches. */
    suspend fun forwardGeocode(text: String, near: Coordinate? = null): YPlace? {
        val page = search(text, SearchOptions(near = near, pageSize = 1))
        return page.results.firstOrNull()
    }

    // MARK: Callback overloads

    fun search(query: String, options: SearchOptions = SearchOptions(), callback: (YarrowResult<YSearchPage>) -> Unit) {
        runCallback(callback) { search(query, options) }
    }

    fun placeDetail(id: Int, isBusStop: Boolean = false, callback: (YarrowResult<YPlace>) -> Unit) {
        runCallback(callback) { placeDetail(id, isBusStop) }
    }
}
