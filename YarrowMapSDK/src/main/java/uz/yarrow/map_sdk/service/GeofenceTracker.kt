//
//  GeofenceTracker.kt
//  YarrowMapSDK
//
//  Client-side geofencing: enter / exit / dwell events over the SDK's Zone geometry. Pure logic —
//  feed it location updates from any source (the map's user location, FusedLocationProvider, a
//  simulator) and it emits events. No system geofencing APIs, no permissions of its own.
//
//      val fences = GeofenceTracker()
//      fences.addCircular("pickup", pickupPoint, radius = 150.0)
//      fences.onEvent = { event -> if (event.type == GeofenceTracker.EventType.ENTER) driverArrived() }
//      // on every location update:
//      fences.update(currentCoordinate)
//

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.map.annotations.Zone
import uz.yarrow.map_sdk.model.Coordinate

class GeofenceTracker(
    /** How long a position must stay inside a fence before a DWELL event fires. */
    private val dwellMillis: Long = 30_000,
) {

    enum class EventType { ENTER, EXIT, DWELL }

    data class Event(val zoneId: String, val type: EventType, val coordinate: Coordinate)

    private class State {
        var inside = false
        var enteredAtMs = 0L
        var dwellFired = false
    }

    private val zones = LinkedHashMap<String, Zone>()
    private val states = HashMap<String, State>()

    /** Called for every emitted event (in addition to the events returned from [update]). */
    var onEvent: ((Event) -> Unit)? = null

    /** Registers a zone as a geofence (reusing an id replaces the fence and resets its state). */
    fun add(zone: Zone) {
        zones[zone.id] = zone
        states[zone.id] = State()
    }

    /** Registers a circular fence. Returns false when [radius] is not positive. */
    fun addCircular(id: String, center: Coordinate, radius: Double): Boolean {
        val zone = Zone(id = id, center = center, radius = radius) ?: return false
        add(zone)
        return true
    }

    fun remove(id: String) {
        zones.remove(id)
        states.remove(id)
    }

    fun clear() {
        zones.clear()
        states.clear()
    }

    /** The registered fences. */
    val fences: List<Zone>
        get() = zones.values.toList()

    /**
     * Feeds a location sample. Returns the events this sample produced (ENTER when a fence is newly
     * entered, EXIT when left, DWELL once after [dwellMillis] continuously inside).
     */
    fun update(coordinate: Coordinate, timestampMs: Long = System.currentTimeMillis()): List<Event> {
        val events = mutableListOf<Event>()
        for ((id, zone) in zones) {
            val state = states.getValue(id)
            val inside = zone.contains(coordinate)
            when {
                inside && !state.inside -> {
                    state.inside = true
                    state.enteredAtMs = timestampMs
                    state.dwellFired = false
                    events += Event(id, EventType.ENTER, coordinate)
                }
                !inside && state.inside -> {
                    state.inside = false
                    events += Event(id, EventType.EXIT, coordinate)
                }
                inside && !state.dwellFired && timestampMs - state.enteredAtMs >= dwellMillis -> {
                    state.dwellFired = true
                    events += Event(id, EventType.DWELL, coordinate)
                }
            }
        }
        events.forEach { onEvent?.invoke(it) }
        return events
    }
}
