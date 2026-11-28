// Where NavigationManager gets its locations from:
//
//  - DeviceLocationProvider: the device GPS through the fused location provider, tuned for
//    navigation (high accuracy, 1 s interval, no distance filter).
//  - SimulatedLocationProvider: drives along the route at a realistic speed. For demos, QA and
//    the emulator; follows reroutes.
//  - Any custom NavigationLocationProvider, or NavigationManager.update(location) for hosts that
//    already own a location client.

package uz.yarrow.map_sdk.navigation.core

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.defaultSpeed
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Why a location provider cannot deliver usable fixes, published as
 * `NavigationManager.locationIssue`, so UI can tell the user what to change in Settings.
 */
enum class NavigationLocationIssue {
    /** The app has no location permission (or location is turned off on the device). */
    ACCESS_DENIED,

    /**
     * The app has only approximate location: fixes are kilometres off and cannot drive
     * turn-by-turn guidance.
     */
    PRECISE_LOCATION_OFF,
}

/** A source of location fixes for `NavigationManager`. Main-thread only. */
interface NavigationLocationProvider {
    /** Set by `NavigationManager`; the provider calls it with every new fix. */
    var locationHandler: ((Location) -> Unit)?

    /**
     * Set by `NavigationManager`; the provider calls it when it cannot deliver locations (e.g.
     * permission denied), usually with [YarrowError.LocationUnavailable].
     */
    var failureHandler: ((YarrowError) -> Unit)?

    /** The most recent fix, if any. */
    val lastLocation: Location?

    /**
     * Why the provider last called [failureHandler] with [YarrowError.LocationUnavailable], when
     * it can tell. `NavigationManager` reads it at that moment. Optional: the default `null` is
     * shown by the drop-in UI as missing location access.
     */
    val locationIssue: NavigationLocationIssue?
        get() = null

    fun startUpdating()

    fun stopUpdating()

    /** Called when the navigated route is set or replaced (start / reroute). Optional. */
    fun routeDidChange(route: NavigationRoute) {}
}

/**
 * Asks the user for location permission on the SDK's behalf. A library cannot show the system
 * permission dialog (it needs the host's Activity), so the host installs one in
 * [DeviceLocationProvider.permissionRequester]. Without it a missing permission fails at once:
 * `lastError` becomes [YarrowError.LocationUnavailable] with
 * [NavigationLocationIssue.ACCESS_DENIED].
 */
interface LocationPermissionRequester {

    /**
     * Requests `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` (for example with
     * `ActivityResultContracts.RequestMultiplePermissions`) and returns once the user has
     * answered. Navigation never needs `ACCESS_BACKGROUND_LOCATION`.
     */
    suspend fun requestLocationPermission()

    /**
     * Asks the user to upgrade an approximate grant to a precise one (Android 12+: request
     * `ACCESS_FINE_LOCATION` again) and returns once answered. [purposeKey] is
     * [DeviceLocationProvider.temporaryFullAccuracyPurposeKey], for the rationale to show. The
     * default does nothing (the session then reports [NavigationLocationIssue.PRECISE_LOCATION_OFF]).
     */
    suspend fun requestPreciseLocation(purposeKey: String) {}
}

/** Whether the app may read the device location (internal; never prompts). */
internal enum class AuthorizationStatus { NOT_DETERMINED, DENIED, AUTHORIZED }

/**
 * Device GPS for turn-by-turn navigation, through the fused location provider: high accuracy,
 * one fix per second, no distance filter.
 *
 * Permissions: the host declares `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` (the SDK's
 * manifest already does) and either grants them before starting navigation or installs a
 * [permissionRequester]. Fixes keep coming with the screen off only while the host runs a
 * foreground service of type `location` (see `NavigationManager.needsBackgroundExecution`).
 *
 * @param profile kept for parity with iOS, where it picks the activity type; the fused provider
 *   needs no hint.
 * @param allowsBackgroundUpdates whether the session should go on with the screen off (it then
 *   asks the host's foreground service to stay up).
 */
class DeviceLocationProvider @JvmOverloads constructor(
    context: Context,
    profile: RouteProfile = RouteProfile.CAR,
    var allowsBackgroundUpdates: Boolean = true,
) : NavigationLocationProvider {

    override var locationHandler: ((Location) -> Unit)? = null
    override var failureHandler: ((YarrowError) -> Unit)? = null

    override var lastLocation: Location? = null
        private set

    /**
     * Why the last [YarrowError.LocationUnavailable] failure was reported: access denied (or
     * location off), or precise location off. Typed, so UI never has to parse the error message.
     */
    override var locationIssue: NavigationLocationIssue? = null
        private set

    /** Kept for parity with iOS (the activity type); the fused provider needs no hint. */
    var profile: RouteProfile = profile

    /**
     * When the user granted only approximate location, the provider asks for precise location
     * through [permissionRequester] with this purpose key (once per session). Without a key or a
     * requester, or if the user declines, it reports [NavigationLocationIssue.PRECISE_LOCATION_OFF]:
     * approximate (km-scale) fixes cannot drive turn-by-turn guidance.
     */
    var temporaryFullAccuracyPurposeKey: String? = "Navigation"

    /** Feeds `NavigationManager.needsBackgroundExecution` while updates run. */
    internal val backgroundHold = BackgroundHold()

    private val appContext: Context = context.applicationContext ?: context
    private val fused: FusedLocationProviderClient by lazy { LocationServices.getFusedLocationProviderClient(appContext) }
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            receive(result.locations)
        }
    }
    private val logTag = "YarrowSDK-DeviceLocation"

    private var isUpdating = false
    private var updatesRequested = false
    private var arrived = false
    private var askedForPermission = false
    private var isAskingForPermission = false

    /** The precise-location prompt is offered once per session. */
    private var didRequestFullAccuracy = false

    /** The prompt is on screen: a re-check meanwhile must not be taken as the user declining. */
    private var isRequestingFullAccuracy = false

    private var activityCallbacks: Application.ActivityLifecycleCallbacks? = null
    private var providersReceiver: BroadcastReceiver? = null

    override fun startUpdating() {
        isUpdating = true
        // A reused provider starts every session fresh (arrived mode lowered the accuracy).
        arrived = false
        didRequestFullAccuracy = false
        askedForPermission = false
        locationIssue = null
        seedLastLocation()
        observeAuthorization()
        when (authorizationStatus) {
            AuthorizationStatus.NOT_DETERMINED -> requestPermission() // updates begin once granted
            AuthorizationStatus.DENIED -> fail(NavigationLocationIssue.ACCESS_DENIED)
            AuthorizationStatus.AUTHORIZED -> beginUpdates()
        }
    }

    override fun stopUpdating() {
        isUpdating = false
        removeUpdates()
        backgroundHold.isActive = false
        stopObservingAuthorization()
    }

    /**
     * After arrival: no background updates, and cheaper fixes; the puck still follows the user
     * while they look at the map.
     */
    internal fun enterArrivedMode() {
        backgroundHold.isActive = false
        arrived = true
        if (updatesRequested) {
            removeUpdates()
            requestUpdates()
        }
    }

    /**
     * The current permission decision (the origin-fix timeout of `NavigationManager.start(to)`
     * only counts once the user has answered the permission prompt).
     */
    internal val authorizationStatus: AuthorizationStatus
        get() = when {
            !isLocationEnabled() -> AuthorizationStatus.DENIED
            hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
                hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) -> AuthorizationStatus.AUTHORIZED
            isAskingForPermission || (permissionRequester != null && !askedForPermission) -> AuthorizationStatus.NOT_DETERMINED
            else -> AuthorizationStatus.DENIED
        }

    private fun beginUpdates() {
        if (!isUpdating) return
        locationIssue = null // authorized; the accuracy check below may set it again
        backgroundHold.isActive = allowsBackgroundUpdates && !arrived
        removeUpdates()
        requestUpdates()
        checkAccuracyAuthorization()
    }

    @SuppressLint("MissingPermission")
    private fun requestUpdates() {
        val request = if (arrived) ARRIVED_REQUEST else NAVIGATION_REQUEST
        try {
            fused.requestLocationUpdates(request, callback, Looper.getMainLooper())
            updatesRequested = true
        } catch (e: SecurityException) {
            Log.e(logTag, e.message ?: "SecurityException")
            fail(NavigationLocationIssue.ACCESS_DENIED)
        }
    }

    private fun removeUpdates() {
        if (!updatesRequested) return
        updatesRequested = false
        fused.removeLocationUpdates(callback)
    }

    @SuppressLint("MissingPermission")
    private fun seedLastLocation() {
        // A recent cached fix lets navigation show a position immediately (not delivered).
        if (authorizationStatus != AuthorizationStatus.AUTHORIZED) return
        try {
            fused.lastLocation.addOnSuccessListener { location ->
                val current = lastLocation
                if (isUpdating && location != null && ageSeconds(location) < 30 &&
                    (current == null || location.time > current.time)
                ) {
                    lastLocation = location
                }
            }
        } catch (_: SecurityException) {
        }
    }

    /** With only approximate location, ask for precise once; otherwise surface the problem. */
    private fun checkAccuracyAuthorization() {
        val reduced = !hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) &&
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!reduced || isRequestingFullAccuracy) return
        val key = temporaryFullAccuracyPurposeKey
        val requester = permissionRequester
        if (key == null || requester == null || didRequestFullAccuracy) {
            fail(NavigationLocationIssue.PRECISE_LOCATION_OFF)
            return
        }
        didRequestFullAccuracy = true
        isRequestingFullAccuracy = true
        scope.launch {
            try {
                requester.requestPreciseLocation(key)
            } finally {
                isRequestingFullAccuracy = false
                if (isUpdating) {
                    if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
                        beginUpdates() // re-request so fine granularity applies
                    } else {
                        fail(NavigationLocationIssue.PRECISE_LOCATION_OFF)
                    }
                }
            }
        }
    }

    private fun requestPermission() {
        val requester = permissionRequester
        if (requester == null) {
            fail(NavigationLocationIssue.ACCESS_DENIED)
            return
        }
        if (isAskingForPermission) return
        isAskingForPermission = true
        scope.launch {
            try {
                requester.requestLocationPermission()
            } finally {
                isAskingForPermission = false
                askedForPermission = true
                authorizationChanged()
            }
        }
    }

    /** Reports that no usable fixes can be delivered, recording why for [locationIssue]. */
    private fun fail(issue: NavigationLocationIssue) {
        if (locationIssue == issue) return // already reported
        locationIssue = issue
        val message = when {
            issue == NavigationLocationIssue.PRECISE_LOCATION_OFF ->
                "Precise Location is off. Turn it on in Settings to use navigation."
            !isLocationEnabled() -> "Location is turned off on the device."
            else -> "Location access is denied."
        }
        failureHandler?.invoke(YarrowError.LocationUnavailable(message))
    }

    private fun receive(locations: List<Location>) {
        if (!isUpdating) return
        for (location in locations) {
            if (!location.hasAccuracy()) continue
            lastLocation = location
            locationHandler?.invoke(location)
        }
    }

    /** Re-checks the permission and the location switch (back from Settings, location toggled). */
    private fun authorizationChanged() {
        if (!isUpdating) return
        when (authorizationStatus) {
            AuthorizationStatus.AUTHORIZED -> if (!updatesRequested) beginUpdates() else checkAccuracyAuthorization()
            AuthorizationStatus.DENIED -> {
                removeUpdates()
                backgroundHold.isActive = false
                fail(NavigationLocationIssue.ACCESS_DENIED)
            }
            AuthorizationStatus.NOT_DETERMINED -> requestPermission()
        }
    }

    private fun observeAuthorization() {
        if (activityCallbacks == null) {
            val application = appContext as? Application
            if (application != null) {
                val callbacks = object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(activity: Activity) = authorizationChanged()
                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                    override fun onActivityStarted(activity: Activity) = Unit
                    override fun onActivityPaused(activity: Activity) = Unit
                    override fun onActivityStopped(activity: Activity) = Unit
                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                    override fun onActivityDestroyed(activity: Activity) = Unit
                }
                application.registerActivityLifecycleCallbacks(callbacks)
                activityCallbacks = callbacks
            }
        }
        if (providersReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) = authorizationChanged()
            }
            runCatching {
                ContextCompat.registerReceiver(
                    appContext, receiver, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                providersReceiver = receiver
            }
        }
    }

    private fun stopObservingAuthorization() {
        activityCallbacks?.let { (appContext as? Application)?.unregisterActivityLifecycleCallbacks(it) }
        activityCallbacks = null
        providersReceiver?.let { runCatching { appContext.unregisterReceiver(it) } }
        providersReceiver = null
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun isLocationEnabled(): Boolean {
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return runCatching { LocationManagerCompat.isLocationEnabled(manager) }.getOrDefault(true)
    }

    companion object {

        /**
         * Shows the system permission dialogs for the SDK (Android only: iOS asks by itself).
         * Process-wide; set it from the host's Activity and clear it when that Activity goes
         * away. Without it, navigation needs the permission granted beforehand.
         */
        @JvmStatic
        @Volatile
        var permissionRequester: LocationPermissionRequester? = null

        /**
         * Whether the host app can keep navigation running with the screen off: its manifest
         * requests `FOREGROUND_SERVICE` (and `FOREGROUND_SERVICE_LOCATION` on Android 14+) and
         * declares a service with `foregroundServiceType="location"`.
         */
        @JvmStatic
        fun hostSupportsBackgroundLocation(context: Context): Boolean = runCatching {
            val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES
            val info: PackageInfo = if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, flags)
            }
            val permissions = info.requestedPermissions?.toSet().orEmpty()
            if (Manifest.permission.FOREGROUND_SERVICE !in permissions) return@runCatching false
            if (Build.VERSION.SDK_INT >= 34 && Manifest.permission.FOREGROUND_SERVICE_LOCATION !in permissions) {
                return@runCatching false
            }
            if (Build.VERSION.SDK_INT < 29) return@runCatching true
            info.services.orEmpty().any { (it.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) != 0 }
        }.getOrDefault(false)

        private val NAVIGATION_REQUEST: LocationRequest by lazy {
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
                .setMinUpdateIntervalMillis(500L)
                .setMinUpdateDistanceMeters(0f)
                .setWaitForAccurateLocation(false)
                .build()
        }

        /** After arrival: the same rate, but no update for under 10 m of movement. */
        private val ARRIVED_REQUEST: LocationRequest by lazy {
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
                .setMinUpdateDistanceMeters(10f)
                .build()
        }
    }
}

/**
 * The age of a fix in seconds. Fused fixes carry `elapsedRealtimeNanos` (immune to clock
 * changes); a host-built `Location` may set only `time`, so the wall clock is the fallback.
 */
internal fun ageSeconds(location: Location): Double =
    if (location.elapsedRealtimeNanos > 0) {
        (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1e9
    } else {
        abs(System.currentTimeMillis() - location.time) / 1000.0
    }

/**
 * Emits locations along the navigated route, as if a device were driving it: at each stretch's
 * expected speed (from the backend durations) times [speedMultiplier], slowing for turns. Follows
 * reroutes from where the simulated vehicle currently is, and never leaves the route.
 *
 * With [keepsRunningInBackground] the drive asks to go on with the screen off, like a real trip
 * (`NavigationManager.needsBackgroundExecution`); the host's foreground service keeps it running.
 *
 * @param speedMultiplier speed-up factor over the expected speed (2 = twice as fast), at least 0.1.
 * @param updateInterval seconds between fixes (GPS delivers ~1 Hz), at least 0.1.
 */
class SimulatedLocationProvider @JvmOverloads constructor(
    speedMultiplier: Double = 1.0,
    updateInterval: Double = 1.0,
    var keepsRunningInBackground: Boolean = true,
) : NavigationLocationProvider {

    override var locationHandler: ((Location) -> Unit)? = null
    override var failureHandler: ((YarrowError) -> Unit)? = null

    override var lastLocation: Location? = null
        private set

    /** Speed-up factor over the expected speed (2 = twice as fast). */
    var speedMultiplier: Double = max(speedMultiplier, 0.1)

    /** Seconds between fixes. */
    val updateInterval: Double = max(updateInterval, 0.1)

    internal val keepAlive = BackgroundKeepAlive()

    private var route: NavigationRoute? = null
    private var distance = 0.0
    private var lastCoordinate: Coordinate? = null
    private var timer: Job? = null
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    override fun routeDidChange(route: NavigationRoute) {
        // Continue from the current simulated position on a reroute; start at the origin otherwise.
        val projection = lastCoordinate?.let { route.geometry.project(it) }
        distance = if (projection != null && projection.distanceFromRoute < 50) projection.distanceAlong else 0.0
        this.route = route
    }

    override fun startUpdating() {
        timer?.cancel()
        val intervalMs = (updateInterval * 1000).toLong()
        timer = scope.launch {
            while (isActive) {
                delay(intervalMs)
                tick()
            }
        }
        if (keepsRunningInBackground) keepAlive.start() else keepAlive.stop()
        emit(speed = 0.0)
    }

    override fun stopUpdating() {
        timer?.cancel()
        timer = null
        keepAlive.stop()
    }

    /**
     * After arrival, as for the device GPS: nothing left to guide, so the app need not keep
     * running in the background. The drive keeps reporting its end point.
     */
    internal fun enterArrivedMode() {
        keepAlive.stop()
    }

    private fun tick() {
        val route = route ?: return
        val speed = currentSpeed(route)
        distance = min(distance + speed * updateInterval * speedMultiplier, route.distance)
        emit(speed = if (distance >= route.distance) 0.0 else speed * speedMultiplier)
    }

    private fun emit(speed: Double) {
        val route = route ?: return
        val coordinate = route.geometry.coordinate(distance)
        val course = route.geometry.bearing(distance)
        val location = Location(PROVIDER_NAME).apply {
            latitude = coordinate.latitude
            longitude = coordinate.longitude
            altitude = 0.0
            accuracy = 5f
            verticalAccuracyMeters = 5f
            bearing = course.toFloat()
            bearingAccuracyDegrees = 5f
            this.speed = speed.toFloat()
            speedAccuracyMetersPerSecond = 1f
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }
        lastLocation = location
        lastCoordinate = coordinate
        locationHandler?.invoke(location)
    }

    /** The expected speed of the stretch being driven, eased down within 30 m of a turn. */
    private fun currentSpeed(route: NavigationRoute): Double {
        val maneuvers = route.maneuvers
        val current = maneuvers.lastOrNull { it.distanceFromStart <= distance } ?: maneuvers[0]
        var speed = route.profile.defaultSpeed
        if (current.distance > 0 && current.expectedTravelTime > 0) {
            speed = current.distance / current.expectedTravelTime
        }
        speed = min(max(speed, route.profile.defaultSpeed * 0.4), 30.0)
        val next = maneuvers.firstOrNull { it.distanceFromStart > distance }
        if (next != null && next.kind != Maneuver.Kind.CONTINUE && next.distanceFromStart - distance < 30) {
            speed *= 0.5
        }
        return speed
    }

    private companion object {
        const val PROVIDER_NAME = "yarrow-simulation"
    }
}
