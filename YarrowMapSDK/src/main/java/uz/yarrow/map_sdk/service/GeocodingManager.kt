// Reverse geocoding is served by the GIS host (POST gis.yarrow.uz/api/geocoding/); under
// GATEWAY_ONLY it uses the gateway's GET /api/geocoding/address with GIS as fallback. Forward
// geocoding is layered on SearchManager since there is no dedicated endpoint.

package uz.yarrow.map_sdk.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.YAddress
import uz.yarrow.map_sdk.model.YPlace
import uz.yarrow.map_sdk.model.dto.GeocodeDTO
import uz.yarrow.map_sdk.support.YarrowResult

/**
 * Reverse geocoding (coordinate to address) and forward geocoding (address to coordinates).
 * Stateless and cheap: create it where needed.
 */
class GeocodingManager {

    private val transport = Transport()
    private val search = SearchManager()

    /**
     * The address at [coordinate]. Either host's response shape resolves into one [YAddress]; a
     * response without address fields is an empty address, not an error.
     */
    suspend fun reverse(coordinate: Coordinate): YAddress {
        val dto: GeocodeDTO = transport.send(
            Endpoint.reverseGeocode(coordinate.latitude, coordinate.longitude)
        )
        return dto.mapped()
    }

    /** Resolves an address string to candidate places' addresses (best match first). */
    suspend fun forward(text: String, near: Coordinate? = null, limit: Int = 10): List<YAddress> {
        val page = search.search(text, SearchOptions(near = near, pageSize = limit))
        return page.results.mapNotNull { it.address }
    }

    /**
     * Geocodes many address strings with bounded concurrency (data import). A failed query yields
     * `null` at its index rather than failing the whole batch.
     */
    suspend fun batchForward(
        queries: List<String>,
        near: Coordinate? = null,
        maxConcurrent: Int = 4,
    ): List<YPlace?> = coroutineScope {
        val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
        queries.map { query ->
            async {
                semaphore.withPermit {
                    runCatching { search.forwardGeocode(query, near) }.getOrNull()
                }
            }
        }.awaitAll()
    }

    /** Reverse-geocodes many coordinates with bounded concurrency; failed items are `null`. */
    suspend fun batchReverse(
        coordinates: List<Coordinate>,
        maxConcurrent: Int = 4,
    ): List<YAddress?> = coroutineScope {
        val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
        coordinates.map { coordinate ->
            async {
                semaphore.withPermit {
                    runCatching { reverse(coordinate) }.getOrNull()
                }
            }
        }.awaitAll()
    }

    fun reverse(coordinate: Coordinate, callback: (YarrowResult<YAddress>) -> Unit) {
        runCallback(callback) { reverse(coordinate) }
    }
}
