// Public transport over /api/bus/...: the stop catalogue, live vehicle positions and arrival
// predictions. The stop catalogue is one nationwide list (~15k stops, ~2 MB uncompressed) with no
// server-side area filter, so it is fetched once, cached in memory for a few minutes and filtered
// on the device. Vehicles and arrivals are live data and never cached.
//
// The original busArrivals(busStopId) call (GET /api/bus/{bus_id}, decoded into raw BusArrival
// records) keeps working; arrivalsForBus(busId) reads the same endpoint into typed rows.

package uz.yarrow.map_sdk.service

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.core.transitBusArrivals
import uz.yarrow.map_sdk.core.transitStationArrivals
import uz.yarrow.map_sdk.core.transitStations
import uz.yarrow.map_sdk.core.transitVehicles
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.TransitArrival
import uz.yarrow.map_sdk.model.TransitStation
import uz.yarrow.map_sdk.model.TransitStationArrivals
import uz.yarrow.map_sdk.model.TransitVehicle
import uz.yarrow.map_sdk.model.dto.TransitArrivalDTO
import uz.yarrow.map_sdk.model.dto.TransitListDTO
import uz.yarrow.map_sdk.model.dto.TransitStationArrivalsDTO
import uz.yarrow.map_sdk.model.dto.TransitStationDTO
import uz.yarrow.map_sdk.model.dto.TransitVehicleDTO
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.YarrowResult
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** One arriving bus at a stop. Tolerantly decoded; [raw] has the full backend record. */
data class BusArrival(
    /** Route number/name, when the record carries a recognizable field. */
    val route: String?,
    /** Estimated minutes to arrival, when recognizable. */
    val minutesToArrival: Int?,
    /** The complete record as returned by the backend. */
    val raw: Map<String, JsonValue>,
)

/**
 * Bus stops, live buses and arrival times.
 *
 * ```
 * val transit = TransitManager()
 * val nearby = transit.stations(near = userCoordinate, radius = 500.0)
 * val board = transit.arrivals(atStation = nearby[0].id)
 * for (arrival in board.arrivals) {
 *     println("${arrival.routeNumber ?: "?"} in ${arrival.etaMinutes} min")
 * }
 * val buses = transit.vehicles(routeId = 3015)
 * ```
 *
 * Live tracking currently covers the Guliston area; stops elsewhere are listed but usually have
 * no route data or predictions. Failures surface as `YarrowError`.
 */
class TransitManager {

    private val transport = Transport()

    // --- Stations ---

    /**
     * Every stop the backend knows, nationwide (`GET /api/bus/stations`).
     *
     * The list is cached in memory for [STATION_CACHE_LIFETIME] seconds and shared by all
     * `TransitManager` instances, so repeated calls (and the area queries below) do not
     * re-download it. Concurrent first calls share a single download; a caller whose coroutine is
     * cancelled stops waiting at once, while the others keep the download (it is cancelled only
     * when no caller is left). An empty answer is returned but not cached, so the next call asks
     * again. Stops with an unusable position are left out.
     *
     * @param forceRefresh download the list even when a fresh cached copy exists.
     */
    suspend fun stations(forceRefresh: Boolean = false): List<TransitStation> {
        val transport = transport
        return TransitStationCache.shared.stations(cacheKey(), STATION_CACHE_LIFETIME, forceRefresh) {
            val json = transport.send<JsonElement?>(Endpoint.transitStations())
            TransitListDTO.decode(json, TransitStationDTO::decode)
        }
    }

    /** Stops within [radius] meters of [near], nearest first. */
    suspend fun stations(near: Coordinate, radius: Double = 500.0): List<TransitStation> =
        stationsNear(stations(), near, radius)

    /** Stops inside a bounding box, e.g. the map's visible bounds. */
    suspend fun stations(bounds: BBox): List<TransitStation> =
        stations().filter { bounds.contains(it.coordinate) }

    /**
     * The catalogue stop a place stands for, e.g. a bus stop found by search, whose search id is
     * not a station id. Among the stops within [within] meters of [near], one whose name matches
     * [named] wins (case, punctuation and a trailing "bekati" / "остановка" ignored); otherwise the
     * nearest. `null` when no stop is that close.
     */
    suspend fun station(near: Coordinate, named: String? = null, within: Double = 60.0): TransitStation? =
        stationIn(stations(), near, named, within)

    // --- Vehicles ---

    /**
     * Live positions of the tracked vehicles (`GET /api/bus/vehicles`), optionally limited to one
     * route. Poll this for live updates (the backend refreshes positions every few seconds). An
     * unknown route yields an empty list, not an error.
     */
    suspend fun vehicles(routeId: Int? = null): List<TransitVehicle> {
        val json = transport.send<JsonElement?>(Endpoint.transitVehicles(routeId))
        return TransitListDTO.decode(json, TransitVehicleDTO::decode)
    }

    // --- Arrivals ---

    /**
     * The arrival board of a stop (`GET /api/bus/stations/{id}/`): upcoming vehicles (soonest
     * first) and the routes involved.
     *
     * A stop with nothing on the way returns an empty `arrivals` list with the server's `message`.
     * An unknown stop throws `YarrowError.Http(404, ...)`.
     */
    suspend fun arrivals(atStation: Int): TransitStationArrivals {
        // Requested as an object: the envelope step must not hand back the board's `data` array.
        val json = transport.send<JsonObject?>(Endpoint.transitStationArrivals(atStation))
        return TransitStationArrivalsDTO.decode(json).mapped()
    }

    /**
     * Upcoming arrivals of one bus (`GET /api/bus/{bus_id}`), soonest first. **Experimental.**
     *
     * The backend has answered this endpoint with 502 "Bus service unavailable" for every id
     * tried, so today it throws `YarrowError.Http(502, ...)` and its response has never been seen.
     * What [busId] identifies (route or vehicle) and the result shape are guesses: rows are decoded
     * with the same tolerant rules as a station board, and [TransitArrival.stationId] /
     * [TransitArrival.stationName] are filled when the backend names the stop. No prediction time is
     * returned, so [TransitArrival.eta] has no reference point here (read it as "from about now").
     * Expect this method to change once the endpoint works; [arrivals] is the verified way to get
     * predictions.
     */
    suspend fun arrivalsForBus(busId: Int): List<TransitArrival> {
        val json = transport.send<JsonElement?>(Endpoint.transitBusArrivals(busId))
        return TransitArrivalDTO.sorted(TransitListDTO.decode(json, TransitArrivalDTO::decode))
    }

    /**
     * Live arrival estimates for a bus stop (`GET /api/bus/{bus_id}`), as raw records.
     *
     * @param busStopId the stop's place id (bus stops come from search; see
     *   `SearchManager.placeDetail(id, isBusStop = true)`).
     */
    @Deprecated(
        "Use arrivalsForBus(busId) for typed rows from this endpoint, or arrivals(atStation) for a " +
            "stop's arrival board (the verified way to get predictions).",
    )
    suspend fun busArrivals(busStopId: Int): List<BusArrival> {
        val json = JsonValue.from(transport.send<JsonElement?>(Endpoint.transitBusArrivals(busStopId)))
        return parseArrivals(json)
    }

    // --- Callback overloads ---

    /** Callback overload of [stations]; delivered on the main thread. */
    fun stations(forceRefresh: Boolean = false, callback: (YarrowResult<List<TransitStation>>) -> Unit) {
        runCallback(callback) { stations(forceRefresh) }
    }

    /** Callback overload of [stations] near a point; delivered on the main thread. */
    fun stations(near: Coordinate, radius: Double = 500.0, callback: (YarrowResult<List<TransitStation>>) -> Unit) {
        runCallback(callback) { stations(near, radius) }
    }

    /** Callback overload of [stations] inside a box; delivered on the main thread. */
    fun stations(bounds: BBox, callback: (YarrowResult<List<TransitStation>>) -> Unit) {
        runCallback(callback) { stations(bounds) }
    }

    /** Callback overload of [station]; delivered on the main thread. */
    fun station(
        near: Coordinate,
        named: String? = null,
        within: Double = 60.0,
        callback: (YarrowResult<TransitStation?>) -> Unit,
    ) {
        runCallback(callback) { station(near, named, within) }
    }

    /** Callback overload of [vehicles]; delivered on the main thread. */
    fun vehicles(routeId: Int? = null, callback: (YarrowResult<List<TransitVehicle>>) -> Unit) {
        runCallback(callback) { vehicles(routeId) }
    }

    /** Callback overload of [arrivals]; delivered on the main thread. */
    fun arrivals(atStation: Int, callback: (YarrowResult<TransitStationArrivals>) -> Unit) {
        runCallback(callback) { arrivals(atStation) }
    }

    /** Callback overload of [arrivalsForBus] (experimental: the endpoint has only answered 502 so far). */
    fun arrivalsForBus(busId: Int, callback: (YarrowResult<List<TransitArrival>>) -> Unit) {
        runCallback(callback) { arrivalsForBus(busId) }
    }

    /** Callback overload of the deprecated [busArrivals]; delivered on the main thread. */
    @Deprecated("Use arrivalsForBus(busId, callback), or arrivals(atStation, callback) for a stop's board.")
    @Suppress("DEPRECATION")
    fun busArrivals(busStopId: Int, callback: (YarrowResult<List<BusArrival>>) -> Unit) {
        runCallback(callback) { busArrivals(busStopId) }
    }

    // --- Raw bus records (busArrivals) ---

    /** Accepts a raw array, or an object wrapping the array under any key (`data`, `arrivals`, ...). */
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

    companion object {
        /** How long the downloaded stop catalogue is reused before it is fetched again, in seconds. */
        const val STATION_CACHE_LIFETIME: Double = 10 * 60.0

        private val ROUTE_KEYS = listOf("route", "route_name", "name", "number", "bus_number", "bus")
        private val ARRIVAL_KEYS = listOf("arrival_minutes", "minutes", "eta", "arrival_time", "arrival", "time")

        /**
         * Stops within [radius] meters of [center], nearest first. A cheap bounding-box pass runs
         * before the exact distance so a nationwide list stays fast to filter.
         */
        internal fun stationsNear(all: List<TransitStation>, center: Coordinate, radius: Double): List<TransitStation> {
            if (radius <= 0) return emptyList()
            // A degree of latitude spans 110.57-111.69 km on the WGS-84 ellipsoid, a degree of
            // longitude at least 111.319 km * cos(lat). Sizing the box at 110 km per degree keeps
            // every stop within `radius` inside it; the exact distance below does the filtering.
            val metersPerDegree = 110_000.0
            val latSpan = radius / metersPerDegree
            val lngSpan = radius / (metersPerDegree * max(cos(Math.toRadians(center.latitude)), 0.01))
            return all.asSequence()
                .filter {
                    abs(it.coordinate.latitude - center.latitude) <= latSpan &&
                        abs(it.coordinate.longitude - center.longitude) <= lngSpan
                }
                .map { it to geodesicDistance(it.coordinate, center) }
                .filter { it.second <= radius }
                .sortedBy { it.second }
                .map { it.first }
                .toList()
        }

        internal fun stationIn(
            all: List<TransitStation>,
            near: Coordinate,
            named: String?,
            within: Double,
        ): TransitStation? {
            val candidates = stationsNear(all, near, within)
            val wanted = named?.let { stopNameKey(it) }
            if (!wanted.isNullOrEmpty()) {
                candidates.firstOrNull { stopNameKey(it.name) == wanted }?.let { return it }
            }
            return candidates.firstOrNull()
        }

        /**
         * A stop name reduced for comparison: lowercased, letters and digits only, without the
         * "stop" word the catalogue appends ("Uchrashuv bekati" matches "Uchrashuv").
         */
        private fun stopNameKey(name: String): String {
            val words = name.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }.toMutableList()
            val stopWords = setOf("bekati", "bekat", "остановка", "бекати", "stop", "ост")
            if (words.size > 1 && words.last() in stopWords) words.removeAt(words.lastIndex)
            return words.joinToString(" ")
        }

        /**
         * The distance in meters on the WGS-84 ellipsoid (Vincenty's inverse formula), the measure
         * iOS uses for these radius queries. Falls back to the spherical distance for the rare
         * nearly antipodal pairs the iteration does not converge on.
         */
        internal fun geodesicDistance(from: Coordinate, to: Coordinate): Double {
            val a = 6_378_137.0
            val f = 1 / 298.257223563
            val b = (1 - f) * a
            val l = Math.toRadians(to.longitude - from.longitude)
            val u1 = atan((1 - f) * tan(Math.toRadians(from.latitude)))
            val u2 = atan((1 - f) * tan(Math.toRadians(to.latitude)))
            val sinU1 = sin(u1)
            val cosU1 = cos(u1)
            val sinU2 = sin(u2)
            val cosU2 = cos(u2)
            var lambda = l
            repeat(200) {
                val sinLambda = sin(lambda)
                val cosLambda = cos(lambda)
                val crossTerm = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda
                val sinSigma = sqrt((cosU2 * sinLambda) * (cosU2 * sinLambda) + crossTerm * crossTerm)
                if (sinSigma == 0.0) return 0.0   // coincident points
                val cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda
                val sigma = atan2(sinSigma, cosSigma)
                val sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma
                val cosSqAlpha = 1 - sinAlpha * sinAlpha
                val cos2SigmaM = if (cosSqAlpha != 0.0) cosSigma - 2 * sinU1 * sinU2 / cosSqAlpha else 0.0
                val c = f / 16 * cosSqAlpha * (4 + f * (4 - 3 * cosSqAlpha))
                val previous = lambda
                lambda = l + (1 - c) * f * sinAlpha *
                    (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
                if (abs(lambda - previous) < 1e-12) {
                    val uSq = cosSqAlpha * (a * a - b * b) / (b * b)
                    val bigA = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)))
                    val bigB = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)))
                    val deltaSigma = bigB * sinSigma * (
                        cos2SigmaM + bigB / 4 * (
                            cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
                                bigB / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)
                            )
                        )
                    return b * bigA * (sigma - deltaSigma)
                }
            }
            return from.distance(to)
        }

        /**
         * The cache is keyed by gateway so reconfiguring the SDK to another backend never serves the
         * previous backend's stops.
         */
        private fun cacheKey(): String = YarrowMaps.configurationOrNull?.hosts?.gateway ?: ""
    }
}

// --- Station cache ---

/**
 * Process-wide cache of the stop catalogue, shared by every [TransitManager]. Concurrent callers
 * share one download and never race on the stored list.
 *
 * A download runs in the cache's own scope rather than in the caller that started it, so callers
 * can leave independently: a cancelled caller stops waiting at once (`CancellationException`), and
 * the transfer itself is cancelled only when its last waiter has left.
 */
internal class TransitStationCache(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private class Entry(val key: String, val stations: List<TransitStation>, val fetchedAt: Long)

    private class Download(val key: String, val deferred: Deferred<List<TransitStation>>) {
        /** Callers still waiting for it. */
        var waiters = 0
    }

    private val mutex = Mutex()
    private var entry: Entry? = null

    /**
     * In-flight downloads. One leaves the table when it completes, when its last waiter gives up,
     * or on [removeAll]; only a download still listed may store its result.
     */
    private val downloads = HashMap<Long, Download>()

    /** The download new callers join. */
    private var current: Long? = null
    private var nextId = 0L

    /**
     * The cached list for [key] when it is younger than [maxAge] seconds (and [forceRefresh] is
     * false); otherwise joins the download under way for [key], or starts one with [fetch].
     */
    suspend fun stations(
        key: String,
        maxAge: Double,
        forceRefresh: Boolean,
        fetch: suspend () -> List<TransitStation>,
    ): List<TransitStation> {
        val (id, deferred) = mutex.withLock {
            val cached = entry
            if (!forceRefresh && cached != null && cached.key == key &&
                nanoTime() - cached.fetchedAt < (maxAge * 1_000_000_000).toLong()
            ) {
                return cached.stations
            }
            // An already-cancelled caller starts nothing.
            currentCoroutineContext().ensureActive()
            // Join a download already under way for the same backend instead of starting another.
            val joined = current?.takeIf { downloads[it]?.key == key } ?: start(key, fetch)
            val download = downloads.getValue(joined)
            download.waiters += 1
            joined to download.deferred
        }
        try {
            return deferred.await()
        } catch (e: CancellationException) {
            // This caller was cancelled: stop waiting now, and give the download up when nobody else
            // waits for it. (A download that itself ended cancelled is passed on as it is.)
            if (!currentCoroutineContext().isActive) withContext(NonCancellable) { leave(id) }
            throw e
        }
    }

    /**
     * Drops the cached list and detaches in-flight downloads, so the next call fetches afresh
     * (tests, or a host reacting to a backend change). A detached download still answers the
     * callers already waiting on it but stores nothing.
     */
    suspend fun removeAll() {
        mutex.withLock {
            entry = null
            downloads.clear()
            current = null
        }
    }

    /** Starts a download; called with the mutex held. */
    private fun start(key: String, fetch: suspend () -> List<TransitStation>): Long {
        val id = nextId++
        val deferred = scope.async(start = CoroutineStart.LAZY) {
            val stations = try {
                fetch()
            } catch (e: Throwable) {
                finish(id, key, null)
                throw e
            }
            finish(id, key, stations)
            stations
        }
        downloads[id] = Download(key, deferred)
        current = id
        deferred.start()
        return id
    }

    /**
     * Records a completed download. An empty list is handed to its callers but never stored: the
     * backend says "nothing" with `{updated_at}` and no `data`, which is worth asking again rather
     * than serving for `maxAge`, and it must not replace a good list either.
     */
    private suspend fun finish(id: Long, key: String, stations: List<TransitStation>?) {
        withContext(NonCancellable) {
            mutex.withLock {
                if (downloads.remove(id) == null) return@withLock   // detached or abandoned
                if (current == id) current = null
                if (!stations.isNullOrEmpty()) entry = Entry(key, stations, nanoTime())
            }
        }
    }

    /**
     * A waiter's coroutine was cancelled. The last one to leave cancels the transfer, so the 2 MB
     * download does not run on for nobody.
     */
    private suspend fun leave(id: Long) {
        mutex.withLock {
            val download = downloads[id] ?: return@withLock   // already finished
            if (download.waiters > 1) {
                download.waiters -= 1
                return@withLock
            }
            downloads.remove(id)?.deferred?.cancel()
            if (current == id) current = null
        }
    }

    companion object {
        /** The cache every [TransitManager] uses. */
        val shared = TransitStationCache()
    }
}
