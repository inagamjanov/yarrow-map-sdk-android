// Public value types returned by TransitManager: bus stops, live vehicles, routes and arrival
// predictions. Wire quirks (string ids, local-time timestamps, the per-endpoint meaning of
// route_name) are resolved in model/dto/TransitDTO.kt, so these stay plain and typed.

package uz.yarrow.map_sdk.model

import java.time.Instant
import kotlin.math.ceil

/** A public-transport stop. */
data class TransitStation(
    /** Station identifier; pass it to `TransitManager.arrivals(atStation)`. */
    val id: Int,
    /**
     * The operator's stop code. Currently always equal to [id], kept separately because the
     * backend publishes both.
     */
    val code: String? = null,
    /** Display name, as entered by the operator (Latin or Cyrillic, not localized). */
    val name: String,
    val coordinate: Coordinate,
    /**
     * Routes serving the stop. Empty when the backend has no route data for it, which is the case
     * for most stops outside the live-tracking area.
     */
    val routeIds: List<Int> = emptyList(),
)

/** A public-transport route (line). */
data class TransitRoute(
    /** Route identifier; pass it to `TransitManager.vehicles(routeId)`. */
    val id: Int,
    /** The number shown on the bus, e.g. `"13"`. */
    val number: String? = null,
    /** The full route name, typically "first terminal - last terminal", e.g. `"Янги бозор-ГулДУ"`. */
    val name: String? = null,
    /** Name of the terminal the route starts from (`kpp1`). */
    val firstTerminal: String? = null,
    /** Name of the terminal the route runs to (`kpp2`). */
    val lastTerminal: String? = null,
)

/**
 * Which way along its route a vehicle is running, relative to the route's terminals.
 *
 * An open set of raw values rather than a closed enum, so a value the backend adds later still
 * decodes (and round-trips) instead of dropping the vehicle.
 */
data class TransitDirection(val rawValue: String) {
    companion object {
        /** From the first terminal to the last (`KPP1_TO_KPP2`). Seen live. */
        val TOWARDS_LAST_TERMINAL = TransitDirection("KPP1_TO_KPP2")

        /** From the last terminal back to the first (`KPP2_TO_KPP1`). Inferred from the naming. */
        val TOWARDS_FIRST_TERMINAL = TransitDirection("KPP2_TO_KPP1")
    }
}

/** A live vehicle position from the tracking feed. */
data class TransitVehicle(
    /** The GPS tracker's identifier, stable per vehicle (the plate when no tracker id is sent). */
    val id: String,
    /** The vehicle's registration plate, e.g. `"20069YAA"`. */
    val plateNumber: String? = null,
    val routeId: Int? = null,
    /** The number shown on the bus, e.g. `"9"`. */
    val routeNumber: String? = null,
    val coordinate: Coordinate,
    /**
     * Course over ground in degrees clockwise from north (`0 until 360`), `null` when the tracker
     * did not report one (typically while stationary).
     */
    val heading: Double? = null,
    val direction: TransitDirection? = null,
    /**
     * Whether the vehicle is working its route ("на линии", wire `is_on_line`). Vehicles that don't
     * report it count as in service, since the feed only lists active trackers.
     */
    val isInService: Boolean = true,
    /** Seats + standing places, when reported. */
    val capacity: Int? = null,
    /** Current passenger count, when reported (`0` is common and may mean "not counted"). */
    val passengerCount: Int? = null,
    /**
     * Distance in meters as reported by the tracker (`distance_meters`). Its reference point is not
     * documented; the values look like the distance covered on the current shift.
     */
    val distanceTravelled: Double? = null,
    /** When the tracker recorded this position. */
    val recordedAt: Instant? = null,
    /** When the backend received it. */
    val receivedAt: Instant? = null,
)

/** A predicted arrival of a vehicle. */
data class TransitArrival(
    val routeId: Int? = null,
    /** The number shown on the bus, e.g. `"13"`. */
    val routeNumber: String? = null,
    /** The arriving vehicle's tracker id (matches [TransitVehicle.id]). */
    val vehicleId: String? = null,
    val plateNumber: String? = null,
    /**
     * Seconds until arrival, measured from the prediction's [TransitStationArrivals.updatedAt]
     * (the experimental `TransitManager.arrivalsForBus` does not report one). Decoded rows are
     * within `0..86_400`: an ETA beyond a day is treated as corrupt and the row skipped.
     */
    val eta: Double,
    /**
     * Whole minutes until arrival as the backend rounds it (up), for display. Defaults to [eta] in
     * minutes, rounded up; the default never fails: a NaN [eta] gives `0`, and one beyond `Int`'s
     * range clamps to `Int.MAX_VALUE` / `Int.MIN_VALUE`.
     */
    val etaMinutes: Int = wholeMinutes(eta),
    /** Distance left for the vehicle to travel to the stop, in meters. */
    val remainingDistance: Double? = null,
    val direction: TransitDirection? = null,
    /** Where the vehicle was when the prediction was made. */
    val vehicleCoordinate: Coordinate? = null,
    /** When that vehicle position was recorded. */
    val vehicleRecordedAt: Instant? = null,
    /** The backend's confidence in the prediction, `0..1`. */
    val confidence: Double? = null,
    /**
     * The stop the vehicle is arriving at. `null` on a station board (the board's `station` is the
     * stop); set on rows from `TransitManager.arrivalsForBus` when the backend names it.
     */
    val stationId: Int? = null,
    val stationName: String? = null,
) {
    internal companion object {
        /** [seconds] as whole minutes, rounded up; NaN is `0`, and out-of-range values clamp. */
        fun wholeMinutes(seconds: Double): Int = ceil(seconds / 60).toInt()
    }
}

/** The arrival board of one stop, from `TransitManager.arrivals(atStation)`. */
data class TransitStationArrivals(
    /**
     * The stop itself. `null` when the backend omits it or sends it without a usable position,
     * since [TransitStation.coordinate] is required: a few live stops carry impossible ones (e.g.
     * latitude 6.4e15). The rest of the board is still that of the stop you asked for.
     */
    val station: TransitStation?,
    /** Upcoming arrivals, soonest first. Empty when no tracked vehicle is heading here. */
    val arrivals: List<TransitArrival>,
    /**
     * Routes the backend lists with the board. For a stop without route data the backend currently
     * lists every tracked route rather than the stop's own, so prefer `station.routeIds` when it is
     * non-empty.
     */
    val routes: List<TransitRoute> = emptyList(),
    /**
     * A server note, e.g. "No upcoming vehicles are currently available for this station."
     * (English regardless of language).
     */
    val message: String? = null,
    /** When the predictions were computed; [TransitArrival.eta] counts from here. */
    val updatedAt: Instant? = null,
) {
    /** The route an arrival belongs to, when the board lists it. */
    fun route(arrival: TransitArrival): TransitRoute? {
        val routeId = arrival.routeId ?: return null
        return routes.firstOrNull { it.id == routeId }
    }
}
