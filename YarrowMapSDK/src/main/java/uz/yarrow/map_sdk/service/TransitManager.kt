//
//  TransitManager.kt
//  YarrowMapSDK
//
//  Live bus arrivals for a stop, from the gateway `GET /api/bus/{bus_id}`. Bus stops are places —
//  find them via SearchManager and read details with `placeDetail(id, isBusStop = true)`; the place
//  id is the stop id.
//
//  The backend publishes no response schema for this endpoint yet, so decoding is tolerant:
//  `route` / `minutesToArrival` are best-effort extractions, and `raw` always carries the full
//  record so no field is lost.
//

package uz.yarrow.map_sdk.service

import com.google.gson.JsonElement
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.YarrowResult

// MARK: - BusArrival
/** One arriving bus at a stop. Tolerantly decoded — see [raw] for the full backend record. */
data class BusArrival(
    /** Route number/name, when the record carries a recognizable field. */
    val route: String?,
    /** Estimated minutes to arrival, when recognizable. */
    val minutesToArrival: Int?,
    /** The complete record as returned by the backend. */
    val raw: Map<String, JsonValue>,
)

// MARK: - TransitManager
class TransitManager {

    private val transport = Transport()

    /**
     * Live arrival estimates for a bus stop (`GET /api/bus/{bus_id}`).
     *
     * @param busStopId the stop's place id (bus stops come from search; see
     *   `SearchManager.placeDetail(id, isBusStop = true)`).
     */
    suspend fun busArrivals(busStopId: Int): List<BusArrival> {
        val json = JsonValue.from(transport.send<JsonElement>(Endpoint.busArrivals(busStopId)))
        return parseArrivals(json)
    }

    /** Callback overload; delivered on the main thread. */
    fun busArrivals(busStopId: Int, callback: (YarrowResult<List<BusArrival>>) -> Unit) {
        runCallback(callback) { busArrivals(busStopId) }
    }

    // MARK: - Tolerant parsing

    /** Accepts a raw array, or an object wrapping the array under any key (`data`, `arrivals`, …). */
    private fun parseArrivals(json: JsonValue): List<BusArrival> {
        val array = json.arrayValue
            ?: json.objectValue?.values?.firstNotNullOfOrNull { it.arrayValue }
            ?: return emptyList()
        return array.mapNotNull { entry ->
            val record = entry.objectValue ?: return@mapNotNull null
            BusArrival(
                route = firstString(record, ROUTE_KEYS),
                minutesToArrival = firstInt(record, ARRIVAL_KEYS),
                raw = record,
            )
        }
    }

    private fun firstString(record: Map<String, JsonValue>, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { key ->
            record[key]?.let { it.stringValue ?: it.intValue?.toString() }
        }

    private fun firstInt(record: Map<String, JsonValue>, keys: List<String>): Int? =
        keys.firstNotNullOfOrNull { key ->
            record[key]?.let { it.intValue ?: it.doubleValue?.toInt() ?: it.stringValue?.toIntOrNull() }
        }

    private companion object {
        val ROUTE_KEYS = listOf("route", "route_name", "name", "number", "bus_number", "bus")
        val ARRIVAL_KEYS = listOf("arrival_minutes", "minutes", "eta", "arrival_time", "arrival", "time")
    }
}
