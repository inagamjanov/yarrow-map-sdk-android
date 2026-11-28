// A fixed, simulated user location for the map: while one is set, the puck, userLocation,
// recenterOnUser and user tracking (follow / follow with heading) all use the coordinate the host
// gave instead of the device GPS. For testing away from the area the backend covers (a developer
// elsewhere can't route or navigate from "here"), demos and screenshots. Port of the iOS SDK's
// Map/YarrowMapController+SimulatedLocation.swift.
//
// Backed by a custom MapLibre LocationEngine on the map's location component; clearing it hands
// MapLibre's own device engine back. The simulated engine:
//  - reports the coordinate when the component starts it and again whenever it moves (MapLibre keeps
//    the puck where the last report put it, so nothing has to tick in between);
//  - needs no location permission (it reads no location), and its fix never goes stale;
//  - leaves the compass to MapLibre's sensor engine, so follow with heading still turns the map
//    with the phone.
//
// Only the map's own location changes. Navigation takes its fixes from its own provider, and the
// host's own location client keeps reporting where the device really is.
@file:JvmName("YarrowMapControllerSimulatedLocation")

package uz.yarrow.map_sdk.map

import android.app.PendingIntent
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.maplibre.android.location.engine.LocationEngine
import org.maplibre.android.location.engine.LocationEngineCallback
import org.maplibre.android.location.engine.LocationEngineRequest
import org.maplibre.android.location.engine.LocationEngineResult
import uz.yarrow.map_sdk.model.Coordinate

/**
 * The coordinate set by [setSimulatedUserLocation], or `null` while the map shows the device's real
 * location.
 */
val YarrowMapController.simulatedUserLocation: Coordinate?
    get() = (locationEngineOverride as? SimulatedLocationEngine)?.coordinate

/**
 * Pins the map's user location to [coordinate] instead of the device GPS (the puck, `userLocation`,
 * `recenterOnUser` and `setUserTracking` follow it) or, with `null`, goes back to the device GPS.
 * Calling it again with another coordinate moves the puck there (a following camera follows); the
 * same coordinate again does nothing. Needs no location permission.
 *
 * Works whether the puck is showing or not: set it before `showUserLocation()` to start there, or
 * any time after; the puck jumps to the new source's first fix and a running tracking mode keeps
 * going.
 */
fun YarrowMapController.setSimulatedUserLocation(coordinate: Coordinate?) {
    val current = locationEngineOverride as? SimulatedLocationEngine
    if (coordinate != null) {
        if (!coordinate.isValid) return
        if (current != null) {
            current.coordinate = coordinate
            return
        }
        installLocationEngine(SimulatedLocationEngine(coordinate))
        Log.i(LOG_TAG, "on at ${coordinate.latitude}, ${coordinate.longitude}")
    } else if (current != null) {
        current.stop()
        installLocationEngine(null)
        Log.i(LOG_TAG, "off, device location")
    }
}

private const val LOG_TAG = "YarrowSDK-SimulatedLocation"

/**
 * The location engine behind [setSimulatedUserLocation]: one fixed coordinate, reported when the
 * location component starts it and whenever it changes. Called on the main thread only.
 */
internal class SimulatedLocationEngine(coordinate: Coordinate) : LocationEngine {

    private val main = Handler(Looper.getMainLooper())
    private val callbacks = LinkedHashSet<LocationEngineCallback<LocationEngineResult>>()

    /** Where the user "is". A change is reported at once to every listener. */
    var coordinate: Coordinate = coordinate
        set(value) {
            if (value == field) return
            field = value
            val result = result()
            callbacks.toList().forEach { it.onSuccess(result) }
        }

    override fun getLastLocation(callback: LocationEngineCallback<LocationEngineResult>) {
        callback.onSuccess(result())
    }

    override fun requestLocationUpdates(
        request: LocationEngineRequest,
        callback: LocationEngineCallback<LocationEngineResult>,
        looper: Looper?,
    ) {
        callbacks.add(callback)
        // Next turn: the component registers before it is ready to take the fix.
        main.post { if (callback in callbacks) callback.onSuccess(result()) }
    }

    override fun requestLocationUpdates(request: LocationEngineRequest, pendingIntent: PendingIntent?) = Unit

    override fun removeLocationUpdates(callback: LocationEngineCallback<LocationEngineResult>) {
        callbacks.remove(callback)
    }

    override fun removeLocationUpdates(pendingIntent: PendingIntent?) = Unit

    /** Drops every listener (the engine is being replaced or the map torn down). */
    fun stop() {
        callbacks.clear()
        main.removeCallbacksAndMessages(null)
    }

    /** The fix: a good GPS fix (5 m) without altitude, course or speed. */
    private fun result(): LocationEngineResult {
        val fix = Location("yarrow-simulated").apply {
            latitude = coordinate.latitude
            longitude = coordinate.longitude
            accuracy = 5f
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        return LocationEngineResult.create(fix)
    }
}
