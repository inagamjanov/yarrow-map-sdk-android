// Public-transport decoding and requests. Port of the iOS TransitTests. Fixtures (transit_*.json)
// are real /api/bus/... responses captured from the live gateway in Guliston; transit_stations.json
// keeps ten real rows of the ~15k-row nationwide list, including one with a corrupt latitude. The
// request tests run the real Transport against StubServer, so paths, query parameters, envelope
// handling and error mapping are exercised end to end without the network.
//
// testVehicleMarkersSurviveAnyHeading (YarrowMapController.transitVehicleItems, the map's transit
// layer) is in areas/TransitMapTests.kt.

package uz.yarrow.map_sdk.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.core.transitBusArrivals
import uz.yarrow.map_sdk.core.transitStationArrivals
import uz.yarrow.map_sdk.core.transitVehicles
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.TransitArrival
import uz.yarrow.map_sdk.model.TransitDirection
import uz.yarrow.map_sdk.model.TransitStation
import uz.yarrow.map_sdk.model.TransitStationArrivals
import uz.yarrow.map_sdk.model.dto.TransitArrivalDTO
import uz.yarrow.map_sdk.model.dto.TransitDate
import uz.yarrow.map_sdk.model.dto.TransitListDTO
import uz.yarrow.map_sdk.model.dto.TransitStationArrivalsDTO
import uz.yarrow.map_sdk.model.dto.TransitStationDTO
import uz.yarrow.map_sdk.model.dto.TransitVehicleDTO
import uz.yarrow.map_sdk.service.TransitManager
import uz.yarrow.map_sdk.service.TransitStationCache
import uz.yarrow.map_sdk.support.YarrowResult
import uz.yarrow.map_sdk.testing.Fixtures
import uz.yarrow.map_sdk.testing.StubServer
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class TransitTest {

    // --- Helpers ---

    private fun stub() = StubServer(accessToken = "test", language = "ru", fallback = YarrowMaps.FallbackPolicy.AUTOMATIC)

    private fun stations(json: String) = TransitListDTO.decode(parse(json), TransitStationDTO::decode)
    private fun vehicles(json: String) = TransitListDTO.decode(parse(json), TransitVehicleDTO::decode)
    private fun arrivals(json: String) = TransitListDTO.decode(parse(json), TransitArrivalDTO::decode)
    private fun board(json: String): TransitStationArrivals = TransitStationArrivalsDTO.decode(parse(json)).mapped()

    /** The fixture's `data` array alone: what Transport's envelope step hands the decoder. */
    private fun envelopeUnwrapped(name: String) = parse(Fixtures.text(name)).asJsonObject.get("data")

    private fun seconds(instant: Instant?): Double = instant?.let { it.epochSecond + it.nano / 1e9 } ?: 0.0

    private fun assertClose(expected: Double, actual: Double, accuracy: Double, message: String = "") {
        assertTrue("$message: $actual is not within $accuracy of $expected", abs(expected - actual) <= accuracy)
    }

    /** Counts the catalogue fetches a TransitStationCache runs and how many ended cancelled. */
    private class FetchProbe {
        val started = AtomicInteger()
        val cancelled = AtomicInteger()
    }

    /** A catalogue fetch for TransitStationCache that takes [seconds] and reports to [probe]. */
    private fun slowFetch(probe: FetchProbe, seconds: Double, result: List<TransitStation>): suspend () -> List<TransitStation> = {
        probe.started.incrementAndGet()
        try {
            delay((seconds * 1000).toLong())
        } catch (e: CancellationException) {
            probe.cancelled.incrementAndGet()
            throw e
        }
        result
    }

    /** Polls [condition] until it holds or [timeoutMs] passes. */
    private suspend fun eventually(timeoutMs: Long = 3000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            delay(10)
        }
        return condition()
    }

    private val stop = TransitStation(id = 1, name = "Stop", coordinate = Coordinate(latitude = 40.5, longitude = 68.7))

    // --- Stations ---

    @Test
    fun stationsFixtureDecodesAndSkipsCorruptRows() {
        val list = stations(Fixtures.text("transit_stations"))

        // 10 rows; "Хонабод к." (18596) has latitude 6.4e15 and is dropped. Rows with a valid but
        // implausible position (OVIR at 0.66, 1.07) are kept: only impossible ones go.
        assertEquals(9, list.size)
        assertFalse(list.any { it.id == 18596 })
        assertTrue(list.any { it.id == 7773 })

        val hub = list.first()
        assertEquals(36979, hub.id)
        assertEquals("36979", hub.code)
        assertEquals("Uchrashuv bekati", hub.name)
        assertEquals(40.494238, hub.coordinate.latitude, 1e-9)
        assertEquals(68.775995, hub.coordinate.longitude, 1e-9)
        assertEquals(listOf(2016, 2682, 106, 1435, 2756, 3212), hub.routeIds)

        // Most stops carry no route_ids key at all.
        val noRoutes = list.first { it.id == 16041 }
        assertEquals(emptyList<Int>(), noRoutes.routeIds)
        assertEquals("Guliston chorva bozori 2 bekati (M)", noRoutes.name)
    }

    @Test
    fun stationsDecodeFromEnvelopeUnwrappedArray() {
        val rows = TransitListDTO.decode(envelopeUnwrapped("transit_stations"), TransitStationDTO::decode)
        assertEquals(9, rows.size)
        assertEquals(36979, rows.first().id)
    }

    @Test
    fun stationRowTolerance() {
        val list = stations(
            """
            {"data": [
              {"station_id": 1, "name": "Numeric id, GeoJSON pair", "location": [68.78, 40.5],
               "route_ids": [3015, "106", "x", null, 2.0]},
              {"station_id": "2", "name": "No location"},
              {"station_id": "3", "name": "Null island", "location": {"lat": 0, "lng": 0}},
              {"station_id": "4", "name": "Out of range", "location": {"lat": 91, "lng": 68}},
              {"station_id": "abc", "name": "Bad id", "location": {"lat": 40.5, "lng": 68.7}},
              {"id": "5", "location": {"latitude": "40.5", "longitude": "68.7"}, "extra": {"a": 1}},
              "garbage",
              null
            ]}
            """
        )
        assertEquals(listOf(1, 5), list.map { it.id })

        assertEquals(Coordinate(latitude = 40.5, longitude = 68.78), list[0].coordinate)
        assertEquals(listOf(3015, 106, 2), list[0].routeIds)
        assertNull(list[0].code)

        // Alias keys, string numbers, and a missing name.
        assertEquals(Coordinate(latitude = 40.5, longitude = 68.7), list[1].coordinate)
        assertEquals("", list[1].name)
    }

    @Test
    fun missingOrMalformedListIsEmpty() {
        assertEquals(0, stations("""{"updated_at":"x"}""").size)
        assertEquals(0, stations("""{"data":null}""").size)
        assertEquals(0, stations("""{"data":{"a":1}}""").size)
        assertEquals(0, stations("[]").size)
        decodingFailure("text") { stations("\"text\"") }
    }

    @Test
    fun nearbyAndBoundsFiltering() {
        val list = stations(Fixtures.text("transit_stations"))
        val uchrashuv = Coordinate(latitude = 40.494238, longitude = 68.775995)

        // Distances from Uchrashuv: 19695 ~ 259 m, 19362 ~ 304 m, 16778 ~ 609 m.
        assertEquals(listOf(36979, 19695, 19362), TransitManager.stationsNear(list, uchrashuv, 400.0).map { it.id })
        assertEquals(listOf(36979, 19695, 19362, 16778), TransitManager.stationsNear(list, uchrashuv, 700.0).map { it.id })
        assertEquals(emptyList<TransitStation>(), TransitManager.stationsNear(list, uchrashuv, 0.0))

        val box = BBox(minLatitude = 40.49, minLongitude = 68.77, maxLatitude = 40.50, maxLongitude = 68.78)
        assertEquals(setOf(36979, 19362, 19695), list.filter { box.contains(it.coordinate) }.map { it.id }.toSet())
    }

    @Test
    fun nearbyKeepsStopsJustInsideTheRadius() {
        // The radius is measured on the WGS-84 ellipsoid, as on iOS: at 40.5°N a degree of latitude
        // is ~111,044 m, so stops 498.8-500 m due north or south must survive the box pre-filter.
        // (Android's Coordinate.distance is spherical; the ellipsoidal measure is the manager's own.)
        val center = Coordinate(latitude = 40.494238, longitude = 68.775995)
        fun stop(id: Int, dLat: Double, dLng: Double) =
            TransitStation(id = id, name = "$id", coordinate = Coordinate(center.latitude + dLat, center.longitude + dLng))
        val north = stop(1, 0.0044982, 0.0)
        val south = stop(2, -0.0044982, 0.0)
        val east = stop(3, 0.0, 0.0058962)
        val outside = stop(4, 0.00451, 0.0)
        for (inside in listOf(north, south, east)) {
            val meters = TransitManager.geodesicDistance(inside.coordinate, center)
            assertTrue("${inside.id} is $meters m away", meters > 498.8 && meters <= 500)
        }
        assertTrue(TransitManager.geodesicDistance(outside.coordinate, center) > 500)

        val found = TransitManager.stationsNear(listOf(outside, east, south, north), center, 500.0)
        assertEquals(setOf(1, 2, 3), found.map { it.id }.toSet())
    }

    // --- Vehicles ---

    @Test
    fun vehiclesFixtureDecodes() {
        val list = vehicles(Fixtures.text("transit_vehicles"))
        assertEquals(8, list.size)

        val first = list[0]
        assertEquals("98945801756", first.id)
        assertEquals("20069YAA", first.plateNumber)
        assertEquals(2016, first.routeId)
        assertEquals("9", first.routeNumber)   // route_name carries the number on vehicles
        assertEquals(Coordinate(latitude = 40.469176, longitude = 68.769802), first.coordinate)
        assertNull("the row has no course", first.heading)
        assertEquals(TransitDirection.TOWARDS_LAST_TERMINAL, first.direction)
        assertTrue(first.isInService)
        assertEquals(64, first.capacity)
        assertEquals(0, first.passengerCount)
        assertEquals(37253.6, first.distanceTravelled ?: 0.0, 1e-6)
        // "2026.09.24 23:27:10" is Tashkent wall-clock time (UTC+5).
        assertEquals(Instant.ofEpochSecond(1_790_274_430), first.recordedAt)
        assertEquals(Instant.ofEpochSecond(1_790_274_431), first.receivedAt)

        assertEquals(149.0, list[1].heading ?: 0.0, 0.0)
        assertEquals(7, list.mapNotNull { it.heading }.size)
        assertEquals(setOf(2016, 1435, 2756, 2682, 3015), list.mapNotNull { it.routeId }.toSet())
    }

    @Test
    fun vehiclesDecodeFromEnvelopeUnwrappedArray() {
        val rows = TransitListDTO.decode(envelopeUnwrapped("transit_vehicles"), TransitVehicleDTO::decode)
        assertEquals(8, rows.size)
    }

    @Test
    fun unknownRouteBodyIsEmptyVehicleList() {
        // Live answer for route_id=999999: no data key at all.
        assertEquals(0, vehicles(Fixtures.text("transit_vehicles_unknown_route")).size)
    }

    @Test
    fun vehicleRowTolerance() {
        val list = vehicles(
            """
            [
              {"government_number": "01A123BC", "location": {"lat": 40.5, "lng": 68.7}, "course": -90,
               "is_on_line": "false", "capacity": "64", "direction": "SOMETHING_NEW"},
              {"tracker_id": 123, "location": {"lat": 40.5, "lng": 68.7}, "course": 725},
              {"tracker_id": "t", "location": {"lat": 40.5, "lng": 68.7}, "course": null, "is_on_line": 0},
              {"location": {"lat": 40.5, "lng": 68.7}},
              {"tracker_id": "no-position"}
            ]
            """
        )
        assertEquals("the plate stands in for a missing tracker id", listOf("01A123BC", "123", "t"), list.map { it.id })

        assertEquals(270.0, list[0].heading ?: 0.0, 0.0)
        assertFalse(list[0].isInService)
        assertEquals(64, list[0].capacity)
        assertEquals("unknown directions are preserved", "SOMETHING_NEW", list[0].direction?.rawValue)
        assertNull(list[0].routeId)

        assertEquals(5.0, list[1].heading ?: 0.0, 0.0)
        assertTrue("a vehicle that doesn't report is_on_line counts as in service", list[1].isInService)

        assertNull(list[2].heading)
        assertFalse(list[2].isInService)
    }

    // --- Station arrivals ---

    @Test
    fun stationArrivalsFixtureDecodes() {
        val result = board(Fixtures.text("transit_station_arrivals"))

        val station = result.station ?: error("no station")
        assertEquals(36979, station.id)
        assertEquals("Uchrashuv bekati", station.name)
        assertEquals(6, station.routeIds.size)
        assertNull(result.message)
        assertClose(1_790_274_455.511622, seconds(result.updatedAt), 1e-3)

        assertEquals("soonest first", listOf(261.0, 261.0, 273.0), result.arrivals.map { it.eta })
        val next = result.arrivals[0]
        assertEquals(1435, next.routeId)
        assertEquals("13", next.routeNumber)
        assertEquals("20993941080", next.vehicleId)
        assertEquals("20006VAA", next.plateNumber)
        assertEquals(5, next.etaMinutes)
        assertEquals(2766.7, next.remainingDistance ?: 0.0, 1e-6)
        assertEquals(TransitDirection.TOWARDS_LAST_TERMINAL, next.direction)
        assertEquals(Coordinate(latitude = 40.46961, longitude = 68.77017), next.vehicleCoordinate)
        assertEquals(Instant.ofEpochSecond(1_790_274_453), next.vehicleRecordedAt)
        assertEquals(0.25, next.confidence ?: 0.0, 0.0)
        assertNull("a station board's rows don't repeat the stop", next.stationId)
        // Equal ETAs keep the backend's order.
        assertEquals("20993261040", result.arrivals[1].vehicleId)

        assertEquals(6, result.routes.size)
        val route = result.route(next) ?: error("no route")
        assertEquals(1435, route.id)
        assertEquals("13", route.number)   // bus_number here; route_name is the full name
        assertEquals("Буюк келажак-Гулистон деҳқон бозори, Темир йўл бекати орқали", route.name)
        assertEquals("Buyuk kelajak MFY", route.firstTerminal)
        assertEquals("Yangi bozor1", route.lastTerminal)
    }

    @Test
    fun emptyStationBoard() {
        val result = board(Fixtures.text("transit_station_arrivals_empty"))
        assertEquals(16041, result.station?.id)
        assertEquals(emptyList<TransitArrival>(), result.arrivals)
        assertEquals("No upcoming vehicles are currently available for this station.", result.message)
        // Backend quirk: a stop without route data lists every tracked route.
        assertEquals(7, result.routes.size)
    }

    @Test
    fun boardKeepsItsDataWhenTheStationHasNoUsablePosition() {
        // Live boards of 18596 and 16716: 200 with a station whose position is impossible.
        // TransitStation.coordinate is required, so the station is null (as documented) while the
        // rest of the board still decodes.
        for (location in listOf("""{"lat":6435399505514232.0,"lng":39.77727466314235}""", """{"lat":41.56170999999999,"lng":603.9382}""")) {
            val result = board(
                """
                {"station": {"station_id": "18596", "station_code": "18596", "name": "Хонабод к.",
                             "location": $location},
                 "updated_at": "2026-09-24T18:50:41.297597+00:00",
                 "message": "No upcoming vehicles are currently available for this station.",
                 "routes": [{"route_id": "1435", "route_name": "Буюк келажак-Гулистон деҳқон бозори",
                             "bus_number": "13", "kpp1": "Buyuk kelajak MFY", "kpp2": "Yangi bozor1"}]}
                """
            )
            assertNull(result.station)
            assertEquals("No upcoming vehicles are currently available for this station.", result.message)
            assertEquals(listOf(1435), result.routes.map { it.id })
            assertNotNull(result.updatedAt)
        }
    }

    @Test
    fun stationBoardRejectsBareArray() {
        // Guards the envelope interplay: Transport offers the board's data array first, and
        // accepting it would drop the station and routes.
        decodingFailure("[]") { board("[]") }
    }

    @Test
    fun arrivalRowTolerance() {
        val result = board(
            """
            {"station": {"station_id": "7", "name": "Stop", "location": {"lat": 40.5, "lng": 68.7}},
             "data": [
               {"route_id": "1", "estimated_arrival_minutes": 3},
               {"route_id": "2", "estimated_arrival_seconds": -12, "estimated_arrival_minutes": -1},
               {"route_id": "3"},
               {"route_id": "4", "estimated_arrival_seconds": "90.5", "vehicle_location": {"lat": 0, "lng": 0}}
             ],
             "routes": [{"route_name": "no id"}, {"route_id": 9}],
             "updated_at": "not a date"}
            """
        )
        assertEquals(listOf(2, 4, 1), result.arrivals.map { it.routeId })
        assertEquals("an overdue vehicle is arriving now", 0.0, result.arrivals[0].eta, 0.0)
        assertEquals(0, result.arrivals[0].etaMinutes)
        assertEquals(90.5, result.arrivals[1].eta, 0.0)
        assertEquals("minutes round up when the backend omits them", 2, result.arrivals[1].etaMinutes)
        assertNull("(0, 0) is a placeholder, not a position", result.arrivals[1].vehicleCoordinate)
        assertEquals("minutes alone still give an ETA", 180.0, result.arrivals[2].eta, 0.0)
        assertEquals(listOf(9), result.routes.map { it.id })
        assertNull(result.updatedAt)
        assertNull(result.station?.code)
    }

    @Test
    fun implausibleEtaRowsAreSkipped() {
        // 1e22 s does not even fit the minute count; anything past a day is corrupt.
        val text = """
            {"data": [
              {"route_id": "1", "estimated_arrival_seconds": 1e22},
              {"route_id": "2", "estimated_arrival_seconds": -1e22},
              {"route_id": "3", "estimated_arrival_seconds": 90000},
              {"route_id": "4", "estimated_arrival_minutes": 9223372036854775807},
              {"route_id": "5", "estimated_arrival_seconds": 86400},
              {"route_id": "6", "estimated_arrival_seconds": 120, "estimated_arrival_minutes": 99999},
              {"route_id": "7", "estimated_arrival_seconds": "Infinity"}
            ]}
        """
        val rows = TransitArrivalDTO.sorted(arrivals(text))
        assertEquals(listOf(6, 5), rows.map { it.routeId })
        assertEquals("minutes past a day are re-derived from the seconds", listOf(2, 1440), rows.map { it.etaMinutes })

        assertEquals(listOf(6, 5), board(text).arrivals.map { it.routeId })
    }

    @Test
    fun busArrivalRowsNameTheirStop() {
        // GET /api/bus/{id} was 502 on every probe, so this is the tolerated shape family, not a
        // capture: flat station_id / station_name, or a nested station object.
        val rows = arrivals(
            """
            {"data": [
              {"station": {"station_id": "36979", "name": "Uchrashuv bekati"}, "estimated_arrival_seconds": 400},
              {"station_id": 19362, "station_name": "SQB bekati", "estimated_arrival_seconds": 120}
            ]}
            """
        )
        val sorted = TransitArrivalDTO.sorted(rows)
        assertEquals(listOf(19362, 36979), sorted.map { it.stationId })
        assertEquals(listOf("SQB bekati", "Uchrashuv bekati"), sorted.map { it.stationName })
    }

    // --- Dates & models ---

    @Test
    fun timestampParsing() {
        // Tracker wall-clock time is Tashkent (UTC+5).
        assertEquals(Instant.ofEpochSecond(1_790_274_430), TransitDate.parse("2026.09.24 23:27:10"))
        assertEquals(Instant.ofEpochSecond(1_790_274_430), TransitDate.parse("2026-09-24 23:27:10"))
        // ISO-8601 with Python's microsecond fraction, a Z, or no zone at all (read as UTC).
        assertClose(1_790_271_639.008085, seconds(TransitDate.parse("2026-09-24T17:40:39.008085+00:00")), 1e-4)
        assertEquals(Instant.ofEpochSecond(1_790_271_639), TransitDate.parse("2026-09-24T17:40:39Z"))
        assertEquals(Instant.ofEpochSecond(1_790_271_639), TransitDate.parse("2026-09-24T22:40:39+05:00"))
        assertEquals(Instant.ofEpochSecond(1_790_271_639), TransitDate.parse("2026-09-24T17:40:39"))
        assertNull(TransitDate.parse(""))
        assertNull(TransitDate.parse("yesterday"))
        assertNull(TransitDate.parse("2026.02.30 10:00:00"))
    }

    @Test
    fun arrivalMinutesDefaultRoundsUp() {
        assertEquals(7, TransitArrival(eta = 378.0).etaMinutes)   // live: 378 s -> 7 min
        assertEquals(4, TransitArrival(eta = 240.0).etaMinutes)
        assertEquals(0, TransitArrival(eta = 0.0).etaMinutes)
    }

    @Test
    fun arrivalInitNeverFailsOnExtremeEta() {
        assertEquals(0, TransitArrival(eta = Double.NaN).etaMinutes)
        assertEquals(Int.MAX_VALUE, TransitArrival(eta = Double.POSITIVE_INFINITY).etaMinutes)
        assertEquals(Int.MIN_VALUE, TransitArrival(eta = Double.NEGATIVE_INFINITY).etaMinutes)
        assertEquals(Int.MAX_VALUE, TransitArrival(eta = 1e22).etaMinutes)
        assertEquals(Int.MIN_VALUE, TransitArrival(eta = -1e22).etaMinutes)
        assertEquals("finite values keep rounding up", -1, TransitArrival(eta = -90.0).etaMinutes)
        assertEquals(5, TransitArrival(eta = Double.POSITIVE_INFINITY, etaMinutes = 5).etaMinutes)
    }

    // --- Requests (real Transport, stubbed network) ---

    @Test
    fun stationsRequestIsCachedAndRefreshable() = runBlocking {
        TransitStationCache.shared.removeAll()
        stub().use { stub ->
            stub.respond { fixture("transit_stations") }
            val manager = TransitManager()

            val first = manager.stations()
            val second = TransitManager().stations(near = Coordinate(latitude = 40.494238, longitude = 68.775995), radius = 400.0)
            assertEquals("decoded through Transport's envelope step", 9, first.size)
            assertEquals(listOf(36979, 19695, 19362), second.map { it.id })
            assertEquals("the catalogue is downloaded once", 1, stub.requestCount)

            val request = stub.requests().first()
            assertEquals("/api/bus/stations", request.encodedPath)
            assertEquals("test", request.query["api_key"])
            assertEquals("GET", request.method)

            manager.stations(forceRefresh = true)
            assertEquals(2, stub.requestCount)
        }
        TransitStationCache.shared.removeAll()
    }

    @Test
    fun concurrentStationCallsShareOneDownload() = runBlocking {
        TransitStationCache.shared.removeAll()
        stub().use { stub ->
            stub.respond { fixture("transit_stations").setBodyDelay(300, TimeUnit.MILLISECONDS) }
            val manager = TransitManager()

            val a = async { manager.stations() }
            val b = async { manager.stations() }
            val c = async { manager.stations(BBox(minLatitude = 40.0, minLongitude = 68.0, maxLatitude = 41.0, maxLongitude = 69.0)) }
            val all = a.await()
            val again = b.await()
            val inBox = c.await()
            assertEquals(all, again)
            assertEquals(7, inBox.size)
            assertEquals(1, stub.requestCount)
        }
        TransitStationCache.shared.removeAll()
    }

    @Test
    fun failedStationDownloadIsNotCached() = runBlocking {
        TransitStationCache.shared.removeAll()
        stub().use { stub ->
            stub.respond { json("""{"detail":"down"}""", code = 503) }
            val error = yarrowError { TransitManager().stations() }
            assertTrue("unexpected $error", error is YarrowError.Http)
            assertEquals(503, (error as YarrowError.Http).status)
            assertEquals("down", error.serverMessage)

            stub.respond { fixture("transit_stations") }
            val recovered = TransitManager().stations()
            assertEquals(9, recovered.size)
        }
        TransitStationCache.shared.removeAll()
    }

    @Test
    fun emptyStationListIsNotCached() = runBlocking {
        TransitStationCache.shared.removeAll()
        stub().use { stub ->
            val manager = TransitManager()
            val uchrashuv = Coordinate(latitude = 40.494238, longitude = 68.775995)

            // How this backend says "nothing": {updated_at} with no data, or an empty data.
            stub.respond { fixture("transit_vehicles_unknown_route") }
            val first = manager.stations()
            stub.respond { json("""{"data":[]}""") }
            val second = manager.stations(near = uchrashuv, radius = 400.0)
            assertEquals(emptyList<TransitStation>(), first)
            assertEquals(emptyList<TransitStation>(), second)
            assertEquals("an empty list is asked for again, not served from cache", 2, stub.requestCount)

            stub.respond { fixture("transit_stations") }
            val recovered = manager.stations()
            assertEquals(9, recovered.size)

            // An empty refresh is returned but does not evict the good list.
            stub.respond { fixture("transit_vehicles_unknown_route") }
            val refreshed = manager.stations(forceRefresh = true)
            val cached = manager.stations()
            assertEquals(emptyList<TransitStation>(), refreshed)
            assertEquals(9, cached.size)
            assertEquals(4, stub.requestCount)
        }
        TransitStationCache.shared.removeAll()
    }

    @Test
    fun cancelledCallerStopsWaitingWhileOthersKeepTheDownload() = runBlocking {
        val cache = TransitStationCache()
        val probe = FetchProbe()
        val fetch = slowFetch(probe, seconds = 1.5, result = listOf(stop))

        val quitter = async(Dispatchers.Default) { cache.stations("k", 600.0, false, fetch) }
        val stayer = async(Dispatchers.Default) { cache.stations("k", 600.0, false, fetch) }
        assertTrue(eventually { probe.started.get() == 1 })
        delay(200)   // let the second caller join as well

        val cancelledAt = System.nanoTime()
        quitter.cancel()
        quitter.join()
        val elapsed = (System.nanoTime() - cancelledAt) / 1e9
        assertTrue("must not sit out the 1.5 s download ($elapsed s)", elapsed < 0.5)
        assertTrue(quitter.isCancelled)

        assertEquals(listOf(stop), stayer.await())
        val again = cache.stations("k", 600.0, false, fetch)
        assertEquals("the shared download's result was cached", listOf(stop), again)
        assertEquals(1, probe.started.get())
        assertEquals("the remaining caller kept the download", 0, probe.cancelled.get())
    }

    @Test
    fun downloadIsCancelledWhenItsLastCallerLeaves() = runBlocking {
        val cache = TransitStationCache()
        val probe = FetchProbe()

        val caller = async(Dispatchers.Default) { cache.stations("k", 600.0, false, slowFetch(probe, 30.0, listOf(stop))) }
        assertTrue(eventually { probe.started.get() == 1 })

        val cancelledAt = System.nanoTime()
        caller.cancel()
        caller.join()
        assertTrue((System.nanoTime() - cancelledAt) / 1e9 < 1)
        assertTrue(caller.isCancelled)
        assertTrue("nobody is waiting any more, so the download is cancelled", eventually { probe.cancelled.get() == 1 })

        // Nothing abandoned is left to join: the next call downloads afresh.
        val fresh = cache.stations("k", 600.0, false, slowFetch(probe, 0.0, listOf(stop)))
        assertEquals(listOf(stop), fresh)
        assertEquals(2, probe.started.get())
    }

    @Test
    fun alreadyCancelledCallerDoesNotStartADownload() = runBlocking {
        val cache = TransitStationCache()
        val probe = FetchProbe()
        val fetch = slowFetch(probe, 0.0, emptyList())
        val caller = async {
            coroutineContext.job.cancel()
            cache.stations("k", 600.0, false, fetch)
        }
        try {
            caller.await()
            fail("expected a CancellationException")
        } catch (e: CancellationException) {
            // expected
        }
        assertEquals(0, probe.started.get())
    }

    @Test
    fun vehiclesRequestSendsRouteIdOnlyWhenGiven() = runBlocking {
        stub().use { stub ->
            stub.respond { request ->
                if (request.query["route_id"] == null) fixture("transit_vehicles") else fixture("transit_vehicles_unknown_route")
            }
            val manager = TransitManager()

            val all = manager.vehicles()
            assertEquals(8, all.size)
            val none = manager.vehicles(routeId = 999999)
            assertEquals(0, none.size)

            val requests = stub.requests()
            assertEquals(listOf("/api/bus/vehicles", "/api/bus/vehicles"), requests.map { it.encodedPath })
            assertNull(requests[0].query["route_id"])
            assertEquals("999999", requests[1].query["route_id"])
        }
    }

    @Test
    fun stationArrivalsRequestKeepsTrailingSlash() = runBlocking {
        stub().use { stub ->
            stub.respond { fixture("transit_station_arrivals") }
            val result = TransitManager().arrivals(atStation = 36979)
            assertEquals(36979, result.station?.id)
            assertEquals(3, result.arrivals.size)
            assertEquals("the envelope step must not swallow the board", 6, result.routes.size)
            // Without the slash the backend answers 404.
            assertEquals("/api/bus/stations/36979/", stub.requests().first().encodedPath)
        }
    }

    @Test
    fun unknownStationThrows404WithServerDetail() = runBlocking {
        stub().use { stub ->
            stub.respond { fixture("transit_station_not_found", code = 404) }
            val error = yarrowError { TransitManager().arrivals(atStation = 999999999) }
            assertTrue("unexpected $error", error is YarrowError.Http)
            assertEquals(404, (error as YarrowError.Http).status)
            assertEquals("Station 999999999 was not found", error.serverMessage)
        }
    }

    @Test
    fun busArrivalsSurfaceTheBackendOutage() = runBlocking {
        stub().use { stub ->
            stub.respond { fixture("transit_bus_unavailable", code = 502) }
            val error = yarrowError { TransitManager().arrivalsForBus(busId = 3015) }
            assertTrue("unexpected $error", error is YarrowError.Http)
            assertEquals(502, (error as YarrowError.Http).status)
            assertEquals("Bus service unavailable", error.serverMessage)
            // No trailing slash on this path (with one the backend answers 404).
            assertEquals("/api/bus/3015", stub.requests().first().encodedPath)
        }
    }

    @Test
    fun busArrivalsAcceptABareArray() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""[{"station_id":"1","estimated_arrival_seconds":60},{"estimated_arrival_seconds":30}]""") }
            val rows = TransitManager().arrivalsForBus(busId = 1)
            assertEquals(listOf(30.0, 60.0), rows.map { it.eta })
        }
    }

    @Test
    fun completionOverloadDeliversResult() {
        stub().use { stub ->
            stub.respond { fixture("transit_station_arrivals") }
            withMainDispatcher {
                val delivery = Delivery<YarrowResult<TransitStationArrivals>>()
                TransitManager().arrivals(atStation = 36979) { delivery.deliver(it) }
                when (val result = delivery.await()) {
                    is YarrowResult.Success -> assertEquals(3, result.value.arrivals.size)
                    is YarrowResult.Failure -> fail("unexpected ${result.error}")
                }
            }
        }
    }

    // --- Android: the original busArrivals API keeps working ---

    @Test
    @Suppress("DEPRECATION")
    fun legacyBusArrivalsKeepReadingRawRecords() = runBlocking {
        stub().use { stub ->
            stub.respond { json("""{"data": [{"route": "13", "arrival_minutes": 4, "extra": true}]}""") }
            val rows = TransitManager().busArrivals(busStopId = 290991)
            assertEquals(1, rows.size)
            assertEquals("13", rows[0].route)
            assertEquals(4, rows[0].minutesToArrival)
            assertEquals("/api/bus/290991", stub.requests().first().encodedPath)
        }
    }

    @Test
    fun transitEndpointsAreKeyedRawGatewayRequests() {
        // The requests themselves, as TransitTests pins them through the network.
        assertEquals("bus/stations/7/", Endpoint.transitStationArrivals(7).path)
        assertEquals("bus/7", Endpoint.transitBusArrivals(7).path)
        assertEquals(Endpoint.busArrivals(7).path, Endpoint.transitBusArrivals(7).path)
        assertTrue(Endpoint.transitVehicles(null).query.containsKey("route_id"))
        assertNull(Endpoint.transitVehicles(null).query["route_id"])
        assertEquals("3015", Endpoint.transitVehicles(3015).query["route_id"])
        assertTrue(Endpoint.transitStationArrivals(7).includeApiKey)
        assertNull(Endpoint.transitStationArrivals(7).bearerToken)
    }
}
