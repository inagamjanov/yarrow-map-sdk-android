// Internal wire types for the /api/bus/... endpoints and their mapping to the public transit
// models. The spec publishes no response schemas, so every shape here comes from live responses,
// and decoding is deliberately forgiving:
//
//  - ids arrive as numeric strings ("36979"); numbers are accepted too;
//  - a row with no usable id / position / ETA is skipped, never failing the whole list (the live
//    station list contains coordinates like lat 6.4e15; an ETA beyond a day is not usable either);
//  - a missing list ({"updated_at": ...} for an unknown route) is an empty list;
//  - timestamps are either ISO-8601 (updated_at) or Tashkent wall-clock time without a zone
//    ("2026.09.24 23:27:10", UTC+5, no DST);
//  - route_name is the bus NUMBER on vehicles and arrivals but the full route NAME on the board's
//    routes, where the number is bus_number.

package uz.yarrow.map_sdk.model.dto

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.TransitArrival
import uz.yarrow.map_sdk.model.TransitDirection
import uz.yarrow.map_sdk.model.TransitRoute
import uz.yarrow.map_sdk.model.TransitStation
import uz.yarrow.map_sdk.model.TransitStationArrivals
import uz.yarrow.map_sdk.model.TransitVehicle
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

// --- Lists (stations, vehicles, bus arrivals) ---

/**
 * A list of rows from either `{data: [row], ...}` or a bare `[row]`.
 *
 * Both forms matter: Transport first tries the `{success,message,data}` envelope, which on these
 * bodies unwraps `data` and hands this decoder the bare array; the whole object (tests, or a body
 * whose `data` is missing) takes the keyed path.
 */
internal object TransitListDTO {
    /** The rows [row] accepts; a missing, `null` or non-array `data` is an empty list. */
    fun <T> decode(json: JsonElement?, row: (JsonElement) -> T?): List<T> {
        if (json != null && json.isJsonArray) return json.asJsonArray.mapNotNull { lossy(it, row) }
        val obj = json?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw YarrowError.Decoding("Unrecognised transit response: neither a list nor an object.")
        return TransitFields(obj).lossyArray("data", row)
    }
}

/** One row through [row], `null` (skipped) when it cannot be read. */
private fun <T> lossy(element: JsonElement, row: (JsonElement) -> T?): T? = runCatching { row(element) }.getOrNull()

// --- Station arrivals board ---

/** `{station, data: [arrival], routes: [route], updated_at, message?}`. */
internal class TransitStationArrivalsDTO(
    val station: TransitStation?,
    val arrivals: List<TransitArrival>,
    val routes: List<TransitRoute>,
    val message: String?,
    val updatedAt: Instant?,
) {
    fun mapped(): TransitStationArrivals = TransitStationArrivals(
        station = station,
        arrivals = TransitArrivalDTO.sorted(arrivals),
        routes = routes,
        message = message,
        updatedAt = updatedAt,
    )

    companion object {
        /**
         * Must be a keyed object, never a bare array: a board's `data` IS the arrivals array, and
         * accepting it would "succeed" with the station and routes silently dropped.
         */
        fun decode(json: JsonElement?): TransitStationArrivalsDTO {
            val obj = json?.takeIf { it.isJsonObject }?.asJsonObject
                ?: throw YarrowError.Decoding("Unrecognised station board: not an object.")
            val c = TransitFields(obj)
            return TransitStationArrivalsDTO(
                // null when the stop has no usable position (live: 18596, 16716, 31352), since the
                // public TransitStation.coordinate is required; the board itself is still valid.
                station = obj.get("station")?.let { TransitStationDTO.decode(it) },
                arrivals = c.lossyArray("data", TransitArrivalDTO::decode),
                routes = c.lossyArray("routes", TransitRouteDTO::decode),
                message = c.string("message"),
                updatedAt = c.date("updated_at"),
            )
        }
    }
}

// --- Station ---

/** `{station_id, station_code, name, location: {lat, lng}, route_ids?: ["3015"]}`. */
internal object TransitStationDTO {
    /** The station, or `null` without an id or a usable position. */
    fun decode(json: JsonElement): TransitStation? {
        val c = TransitFields.of(json) ?: return null
        val id = c.int("station_id", "id") ?: return null
        // A stop without a usable position cannot be shown or searched by area: skip it.
        val coordinate = c.coordinate("location", "coordinate") ?: return null
        return TransitStation(
            id = id,
            code = c.string("station_code", "code"),
            name = c.string("name", "station_name") ?: "",
            coordinate = coordinate,
            routeIds = c.intArray("route_ids"),
        )
    }
}

// --- Route ---

/** `{route_id, route_name, bus_number, kpp1, kpp2}`: `route_name` is the full name here. */
internal object TransitRouteDTO {
    fun decode(json: JsonElement): TransitRoute? {
        val c = TransitFields.of(json) ?: return null
        val id = c.int("route_id", "id") ?: return null
        return TransitRoute(
            id = id,
            number = c.string("bus_number", "number"),
            name = c.string("route_name", "name"),
            firstTerminal = c.string("kpp1"),
            lastTerminal = c.string("kpp2"),
        )
    }
}

// --- Vehicle ---

/**
 * `{tracker_id, government_number, route_id, route_name, location, course?, direction, is_on_line,
 * capacity, passenger_count, distance_meters, system_date_time, registration_date_time}`:
 * `route_name` is the bus number here.
 */
internal object TransitVehicleDTO {
    fun decode(json: JsonElement): TransitVehicle? {
        val c = TransitFields.of(json) ?: return null
        val plate = c.string("government_number", "plate_number")
        // The plate stands in for a missing tracker id so the row keeps a stable identity.
        val id = c.string("tracker_id", "vehicle_id") ?: plate ?: return null
        val coordinate = c.coordinate("location", "vehicle_location") ?: return null
        return TransitVehicle(
            id = id,
            plateNumber = plate,
            routeId = c.int("route_id"),
            routeNumber = c.string("bus_number", "route_name"),
            coordinate = coordinate,
            heading = c.double("course", "heading")?.let { normalizedHeading(it) },
            direction = c.string("direction")?.let { TransitDirection(it) },
            isInService = c.bool("is_on_line") ?: true,
            capacity = c.int("capacity"),
            passengerCount = c.int("passenger_count"),
            distanceTravelled = c.double("distance_meters"),
            recordedAt = c.date("system_date_time"),
            receivedAt = c.date("registration_date_time"),
        )
    }

    /** Folds a course into `0 until 360`; non-finite values mean "unknown". */
    fun normalizedHeading(degrees: Double): Double? {
        if (!degrees.isFinite()) return null
        val folded = degrees % 360
        return if (folded < 0) folded + 360 else folded
    }
}

// --- Arrival ---

/**
 * `{route_id, route_name, tracker_id, government_number, estimated_arrival_seconds,
 * estimated_arrival_minutes, remaining_distance_meters, direction, vehicle_location,
 * position_timestamp, confidence}`: `route_name` is the bus number here.
 */
internal object TransitArrivalDTO {

    /**
     * The largest ETA (either sign) taken at face value. Live predictions are minutes away; anything
     * past a day is a corrupt value.
     */
    const val MAX_ETA: Double = 24 * 60 * 60.0

    fun decode(json: JsonElement): TransitArrival? {
        val c = TransitFields.of(json) ?: return null
        val minutes = c.long("estimated_arrival_minutes", "eta_minutes")
        // Seconds are authoritative; the minute value is a display rounding of them.
        val seconds = c.double("estimated_arrival_seconds", "eta_seconds", "eta")
            ?: minutes?.let { it.toDouble() * 60 }
            ?: return null
        if (abs(seconds) > MAX_ETA) return null
        // A vehicle that has just passed can come back slightly negative; that is "now".
        val eta = max(0.0, seconds)
        // Minutes past a day disagree with the (plausible) seconds; derive them instead.
        val etaMinutes = minutes?.let { max(0L, it) }?.takeIf { it <= (MAX_ETA / 60).toLong() }?.toInt()
        var stationId = c.int("station_id")
        var stationName = c.string("station_name")
        c.nested("station")?.let { nested ->
            stationId = stationId ?: nested.int("station_id", "id")
            stationName = stationName ?: nested.string("name", "station_name")
        }
        return TransitArrival(
            routeId = c.int("route_id"),
            routeNumber = c.string("bus_number", "route_name"),
            vehicleId = c.string("tracker_id", "vehicle_id"),
            plateNumber = c.string("government_number", "plate_number"),
            eta = eta,
            etaMinutes = etaMinutes ?: TransitArrival.wholeMinutes(eta),
            remainingDistance = c.double("remaining_distance_meters"),
            direction = c.string("direction")?.let { TransitDirection(it) },
            vehicleCoordinate = c.coordinate("vehicle_location"),
            vehicleRecordedAt = c.date("position_timestamp"),
            confidence = c.double("confidence"),
            stationId = stationId,
            stationName = stationName,
        )
    }

    /** Soonest first; the sort is stable so equal ETAs keep the backend's order. */
    fun sorted(arrivals: List<TransitArrival>): List<TransitArrival> = arrivals.sortedBy { it.eta }
}

// --- Dates ---

internal object TransitDate {

    /** Uzbekistan is UTC+5 year-round; the tracker's zone-less wall-clock times are in it. */
    val backendZone: ZoneId = runCatching { ZoneId.of("Asia/Tashkent") }.getOrDefault(ZoneOffset.ofHours(5))

    /** Seconds required, zone `Z` or `+hh:mm` (iOS `.withInternetDateTime`). */
    private val internetDateTime: DateTimeFormatter = DateTimeFormatterBuilder()
        .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
        .appendPattern("[XXX][XX]")
        .toFormatter(Locale.ROOT)
        .withResolverStyle(ResolverStyle.LENIENT)

    private val zonelessDateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss", Locale.ROOT)
        .withResolverStyle(ResolverStyle.LENIENT)

    /**
     * Parses `"2026-09-24T18:27:15.004602+00:00"` (ISO-8601, any fraction length; no zone is UTC)
     * or the tracker's `"2026.09.24 23:27:10"` (Tashkent time). `null` for anything else.
     */
    fun parse(text: String): Instant? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.contains('T')) parseIso8601(trimmed) else parseWallClock(trimmed)
    }

    private fun parseIso8601(text: String): Instant? {
        // The fraction (Python emits microseconds) is split off and added back as nanoseconds.
        var base = text
        var nanos = 0L
        val dot = text.indexOf('.')
        if (dot >= 0) {
            var end = dot + 1
            while (end < text.length && text[end].isDigit()) end++
            nanos = WireValues.fractionNanos(text.substring(dot + 1, end))
            base = text.removeRange(dot, end)
        }
        runCatching { return OffsetDateTime.parse(base, internetDateTime).toInstant().plusNanos(nanos) }
        // No zone designator: read it as UTC rather than guessing a local zone.
        return runCatching {
            LocalDateTime.parse(base, zonelessDateTime).toInstant(ZoneOffset.UTC).plusNanos(nanos)
        }.getOrNull()
    }

    /** `yyyy.MM.dd HH:mm:ss` (any separators), in Tashkent time; an impossible date is `null`. */
    private fun parseWallClock(text: String): Instant? {
        val fields = text.split(Regex("[^0-9]+")).filter { it.isNotEmpty() }.mapNotNull { WireValues.parseLong(it) }
        if (fields.size != 6 && fields.size != 5) return null
        if (fields.any { it !in Int.MIN_VALUE..Int.MAX_VALUE }) return null
        return runCatching {
            LocalDateTime.of(
                fields[0].toInt(), fields[1].toInt(), fields[2].toInt(), fields[3].toInt(), fields[4].toInt(),
                if (fields.size == 6) fields[5].toInt() else 0,
            ).atZone(backendZone).toInstant()
        }.getOrNull()
    }
}

// --- Field readers ---

/** Reads one row object's fields, trying each key in order and returning the first usable value. */
internal class TransitFields(private val obj: JsonObject) {

    private inline fun <T> first(keys: Array<out String>, read: (JsonElement) -> T?): T? {
        for (key in keys) {
            val element = obj.get(key)?.takeIf { !it.isJsonNull } ?: continue
            read(element)?.let { return it }
        }
        return null
    }

    /** An integer from a whole number or a numeric string (ids arrive as `"36979"`). */
    fun int(vararg keys: String): Int? = first(keys) { element ->
        WireValues.number(element)?.let { return@first WireValues.exactInt(it) }
        WireValues.string(element)?.let { WireValues.parseInt(WireValues.trimSpaces(it)) }
    }

    /** [int] with the `Long` range. */
    fun long(vararg keys: String): Long? = first(keys) { element ->
        WireValues.number(element)?.let { return@first WireValues.exactLong(it) }
        WireValues.string(element)?.let { WireValues.parseLong(WireValues.trimSpaces(it)) }
    }

    fun double(vararg keys: String): Double? = first(keys) { element ->
        WireValues.number(element)?.let { return@first WireValues.finiteDouble(it) }
        WireValues.string(element)?.let { WireValues.parseFiniteDouble(WireValues.trimSpaces(it)) }
    }

    /** A non-empty string; numbers are stringified (tracker ids may arrive as numbers). */
    fun string(vararg keys: String): String? = first(keys) { element ->
        WireValues.string(element)?.let { return@first it.trim().takeIf { trimmed -> trimmed.isNotEmpty() } }
        val number = WireValues.number(element) ?: return@first null
        WireValues.exactLong(number)?.toString() ?: WireValues.finiteDouble(number)?.toString()
    }

    fun bool(vararg keys: String): Boolean? = first(keys) { element ->
        WireValues.boolean(element)?.let { return@first it }
        WireValues.number(element)?.let { number -> return@first WireValues.exactLong(number)?.let { it != 0L } }
        when (WireValues.string(element)?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }

    fun date(vararg keys: String): Instant? = first(keys) { element ->
        WireValues.string(element)?.let { TransitDate.parse(it) }
    }

    /** `["3015", 106]` -> `[3015, 106]`; unparseable entries are dropped. */
    fun intArray(key: String): List<Int> {
        val array = obj.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            WireValues.number(element)?.let { return@mapNotNull WireValues.exactInt(it) }
            WireValues.string(element)?.let { WireValues.parseInt(WireValues.trimSpaces(it)) }
        }
    }

    /**
     * A valid position from `{lat, lng}` (also `latitude`/`longitude`, `lon`) or GeoJSON
     * `[lng, lat]`. Out-of-range values and the `(0, 0)` placeholder count as missing.
     */
    fun coordinate(vararg keys: String): Coordinate? {
        for (key in keys) {
            val element = obj.get(key) ?: continue
            var candidate: Coordinate? = null
            val nested = of(element)
            if (nested != null) {
                val lat = nested.double("lat", "latitude")
                val lng = nested.double("lng", "lon", "longitude")
                if (lat != null && lng != null) candidate = Coordinate(latitude = lat, longitude = lng)
            } else if (element.isJsonArray) {
                val pair = element.asJsonArray.map { item -> WireValues.number(item)?.let { WireValues.finiteDouble(it) } }
                if (pair.size >= 2 && pair.all { it != null }) candidate = Coordinate(latitude = pair[1]!!, longitude = pair[0]!!)
            }
            if (candidate != null && candidate.isValid && !(candidate.latitude == 0.0 && candidate.longitude == 0.0)) {
                return candidate
            }
        }
        return null
    }

    /** A nested object's fields, or `null`. */
    fun nested(key: String): TransitFields? = of(obj.get(key))

    /** Rows under [key]; a missing, `null` or non-array value is an empty list. */
    fun <T> lossyArray(key: String, row: (JsonElement) -> T?): List<T> {
        val array = obj.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { lossy(it, row) }
    }

    companion object {
        fun of(element: JsonElement?): TransitFields? =
            element?.takeIf { it.isJsonObject }?.let { TransitFields(it.asJsonObject) }
    }
}
