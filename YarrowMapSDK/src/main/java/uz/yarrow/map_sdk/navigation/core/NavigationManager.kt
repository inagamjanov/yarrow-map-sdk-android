// Turn-by-turn navigation engine. UI-free: it consumes locations, matches them to the route and
// publishes progress (StateFlows plus listener callbacks); the map renderer and the drop-in UI
// build on it.
//
//     val navigator = NavigationManager(context)
//     navigator.start(to = destination)            // routes from the device location
//
// Per location update the engine:
//  1. snaps the fix onto the route, searching a window around the last position first (a route
//     that doubles back on itself must snap to the right pass) and penalising segments that
//     point against the direction of travel;
//  2. detects leaving the route (distance beyond an accuracy-aware threshold on consecutive
//     fixes) or driving it the wrong way, and reroutes from the current position;
//  3. publishes RouteProgress (distance / time remaining, ETA, the upcoming maneuver) and feeds
//     voice guidance;
//  4. detects reaching each intermediate stop of a multi-stop route (announced; the trip goes
//     on), then arrival at the destination.
//
// A reroute runs from the current position through the stops not reached yet to the destination,
// also when the user drives on along the route past a stop without reaching it (the turn to a
// stop up a side street was missed): the stop is not counted, and the new route leads back to it.

package uz.yarrow.map_sdk.navigation.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.guidance.VoiceGuidance
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationLocation
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import uz.yarrow.map_sdk.navigation.models.RouteProgress
import uz.yarrow.map_sdk.service.RoutingManager
import java.lang.ref.WeakReference
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Date
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The turn-by-turn navigation engine. Main-thread only.
 *
 * State is published as `StateFlow`s ([state], [route], [progress], [location], ...) for
 * observers such as Compose, and as listener callbacks ([onProgress], [onStateChange], ...) for
 * code that is not.
 *
 * @param context enables the device location source, spoken prompts and keeping the screen on.
 *   An Activity context also lets [Options.keepsScreenOn] apply to that activity right away.
 *   Without a context (the other constructor) the navigator works with the simulated, manual and
 *   custom location sources, and its prompts only reach `voice.onPrompt`.
 * @param options engine options; see [Options].
 */
class NavigationManager(context: Context?, options: Options = Options()) {

    /** A navigator without a Context: no device location, no speech; see the primary constructor. */
    constructor(options: Options = Options()) : this(null, options)

    // --- Types ---

    enum class State(val rawValue: String) {
        /** Not navigating. */
        IDLE("idle"),

        /** Following a route. */
        NAVIGATING("navigating"),

        /**
         * A new route is being requested: the user left the route, drove it the wrong way, went
         * on past a stop without reaching it, or [reroute] was called.
         */
        REROUTING("rerouting"),

        /** At the destination. Locations still update; call [stop] to finish. */
        ARRIVED("arrived"),
    }

    /** Where locations come from. */
    sealed class LocationSource {
        /** The device GPS ([DeviceLocationProvider]); needs a navigator created with a Context. */
        data object Device : LocationSource()

        /** A simulated drive along the route ([SimulatedLocationProvider]), sped up by the factor. */
        data class Simulation(val speedMultiplier: Double = 1.0) : LocationSource()

        /** The host feeds fixes through [update]. */
        data object Manual : LocationSource()

        /** A custom provider. */
        data class Custom(val provider: NavigationLocationProvider) : LocationSource()
    }

    /** Why a reroute request failed ([rerouteFailure]), so UI can say more than "off route". */
    enum class RerouteFailure {
        /**
         * The routing service cannot be reached: no internet connection, the connection dropped
         * or timed out, or the host could not be found or connected to.
         */
        OFFLINE,

        /**
         * The routing service has no route from the current position: it lies outside the area
         * routing covers, or away from the road network.
         */
        NO_ROUTE,

        /** Anything else: a server error, an unreadable response. */
        OTHER;

        internal companion object {
            /**
             * Classifies a failed routing request. `Transport` reports every transport-level
             * failure as [YarrowError.Network], and each of them means the routing service could
             * not be reached, so all read as offline. A bare `IOException` (e.g. from a custom
             * routing call) is classified by its type. [YarrowError.NoResults] is what routing
             * throws for a response without a usable route, [YarrowError.OutsideCoverage] for one
             * snapped to a road kilometres away, and a reroute throws `NoResults` for a route that
             * doesn't run from here to the destination: the position is outside routing coverage.
             */
            fun from(error: Throwable): RerouteFailure = when (error) {
                is YarrowError.Network -> OFFLINE
                is YarrowError.NoResults, is YarrowError.OutsideCoverage -> NO_ROUTE
                is YarrowError -> OTHER
                is UnknownHostException, is ConnectException, is NoRouteToHostException,
                is SocketTimeoutException, is PortUnreachableException, is SocketException -> OFFLINE
                else -> OTHER
            }
        }
    }

    /**
     * Engine options. The thresholds and [rerouteEnabled] apply immediately; [locationSource],
     * [voiceGuidanceEnabled], [keepsScreenOn] and [allowsBackgroundLocationUpdates] take effect
     * at the next start.
     */
    data class Options(
        var locationSource: LocationSource = LocationSource.Device,
        /** Speak turn-by-turn prompts. */
        var voiceGuidanceEnabled: Boolean = true,
        /** Request a new route automatically when the user leaves the current one. */
        var rerouteEnabled: Boolean = true,
        /**
         * Distance from the route (m) beyond which the user counts as off route. `null` picks a
         * per-mode default (car 45, bicycle 35, foot 30); poor GPS accuracy widens it.
         */
        var offRouteThreshold: Double? = null,
        /** Distance to the destination (m), and to each stop, at which it counts as reached. */
        var arrivalThreshold: Double = 20.0,
        /**
         * Keep receiving locations with the screen off. Needs the host's foreground service of
         * type `location` (see [needsBackgroundExecution]).
         */
        var allowsBackgroundLocationUpdates: Boolean = true,
        /**
         * Keep the screen on while navigating (`FLAG_KEEP_SCREEN_ON` on the activity the
         * navigator was created with, when its Context is one, and on activities resumed while
         * navigating). Restored on arrival or [stop].
         */
        var keepsScreenOn: Boolean = true,
    )

    // --- Published state ---

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _route = MutableStateFlow<NavigationRoute?>(null)

    /** The route being navigated (replaced on reroute). */
    val route: StateFlow<NavigationRoute?> = _route.asStateFlow()

    private val _progress = MutableStateFlow<RouteProgress?>(null)

    /** Latest progress along [route]. */
    val progress: StateFlow<RouteProgress?> = _progress.asStateFlow()

    private val _location = MutableStateFlow<NavigationLocation?>(null)

    /** Latest matched location (also published while off route and after arrival). */
    val location: StateFlow<NavigationLocation?> = _location.asStateFlow()

    private val _isOffRoute = MutableStateFlow(false)

    /** Whether the user is currently off the route. */
    val isOffRoute: StateFlow<Boolean> = _isOffRoute.asStateFlow()

    private val _isVoiceMuted = MutableStateFlow(false)

    /** Whether spoken prompts are muted; change it with [setVoiceMuted]. */
    val isVoiceMuted: StateFlow<Boolean> = _isVoiceMuted.asStateFlow()

    private val _lastError = MutableStateFlow<YarrowError?>(null)

    /** The last error (failed start or reroute, unavailable location); cleared when navigation starts. */
    val lastError: StateFlow<YarrowError?> = _lastError.asStateFlow()

    private val _locationIssue = MutableStateFlow<NavigationLocationIssue?>(null)

    /**
     * Why the location source cannot deliver usable fixes (access denied, or precise location
     * off) when it can tell ([NavigationLocationProvider.locationIssue]; the device source always
     * does). Set with [lastError] = [YarrowError.LocationUnavailable] by a failure during a
     * session, and cleared with it as soon as a usable fix arrives.
     */
    val locationIssue: StateFlow<NavigationLocationIssue?> = _locationIssue.asStateFlow()

    private val _rerouteFailure = MutableStateFlow<RerouteFailure?>(null)

    /**
     * Why the latest reroute failed, while the user still needs a new route (off the route,
     * driving it the wrong way, or past a stop not reached); `null` otherwise. Kept across the
     * automatic retries (one every 8 s while the user stays off the route) and updated by each;
     * cleared when a reroute succeeds, the user is back on the route, on arrival, and when the
     * session starts or stops.
     */
    val rerouteFailure: StateFlow<RerouteFailure?> = _rerouteFailure.asStateFlow()

    private val _nextStopIndex = MutableStateFlow<Int?>(null)

    /**
     * Index in `route.stops` of the next intermediate stop not reached yet; `null` when the route
     * has no stops or every one is behind. Advances as each is reached ([onStopReached]) and keeps
     * its value across reroutes: a reroute never skips a stop that was not reached. A stop the user
     * drives on past along the route without reaching it (a missed turn to it) stays next.
     */
    val nextStopIndex: StateFlow<Int?> = _nextStopIndex.asStateFlow()

    private val _tripOrigin = MutableStateFlow<Coordinate?>(null)

    /**
     * Where the trip began: the first point of the route [start] was given. Kept across reroutes
     * (a recalculated route starts wherever the user was); `null` while idle.
     */
    val tripOrigin: StateFlow<Coordinate?> = _tripOrigin.asStateFlow()

    private val _needsBackgroundExecution = MutableStateFlow(false)

    /**
     * Android only: whether the session needs the app kept running with the screen off: the
     * location source keeps the trip going (device GPS with background updates allowed, or a
     * simulated drive) or a voice prompt is being spoken. A host foreground service of type
     * `location`, started from the foreground at the trip's start, stays up while this is
     * `true`; the SDK starts no service itself.
     */
    val needsBackgroundExecution: StateFlow<Boolean> = _needsBackgroundExecution.asStateFlow()

    /** A display name for the destination, shown by the drop-in UI on arrival. Optional. */
    var destinationName: String? = null

    var options: Options = options

    /** Voice prompts. Configure language / rate / audio focus handling here. */
    val voice: VoiceGuidance = VoiceGuidance(context)

    /** Whether a navigation session is running (any state but [State.IDLE]). */
    val isActive: Boolean
        get() = _state.value != State.IDLE

    /** The intermediate stops still ahead, in order (`route.stops` from [nextStopIndex] on). */
    val remainingStops: List<Coordinate>
        get() {
            val route = _route.value ?: return emptyList()
            val next = _nextStopIndex.value ?: return emptyList()
            return if (next < route.stops.size) route.stops.subList(next, route.stops.size) else emptyList()
        }

    /** Metres along the route from the current position to the next stop; `null` without one. */
    val distanceToNextStop: Double?
        get() {
            val route = _route.value ?: return null
            val next = _nextStopIndex.value ?: return null
            val at = route.stopDistances.getOrNull(next) ?: return null
            return max(at - (_progress.value?.distanceTraveled ?: 0.0), 0.0)
        }

    // --- Private state ---

    private val appContext: Context? = context?.applicationContext ?: context
    private val activityRef = WeakReference(ScreenOnOwnership.activity(context))
    private var provider: NavigationLocationProvider? = null
    private var providerHold: BackgroundHold? = null
    private var lastRawLocation: RawFix? = null
    private var lastDistanceAlong = 0.0

    /** The previous on-route fix's unclamped projection (wrong-way detection). */
    private var lastProjectedAlong = 0.0
    private var offRouteFixes = 0
    private var offRouteSince: Long? = null
    private var backwardDistance = 0.0
    private var rerouteTask: Job? = null
    private var lastRerouteAttempt: Long? = null
    private var lastUpcomingIndex: Int? = null

    /** When the last fix was matched onto the route (bounds how far the next one may advance). */
    private var lastMatchedTimestamp: Long? = null

    /**
     * False until a fix first matches the route. Routing snaps the origin to the nearest road, so
     * a start in a courtyard or car park is tens of metres "off route": that approach must not
     * count as leaving the route (it would reroute to the same road point in a loop).
     */
    private var hasJoinedRoute = false
    private var closestApproach = Double.POSITIVE_INFINITY

    /** A far jump along the route waiting for a second fix to confirm it. */
    private var pendingJumpAlong: Double? = null

    /**
     * Whether the arrival was already the upcoming maneuver on an earlier fix: arrival must be
     * reached by sequential progress, not by one fix snapping onto the route's final stretch.
     */
    private var arrivalWasUpcoming = false

    /** The fix before the latest one, for estimating a missing speed. */
    private var previousRawLocation: RawFix? = null

    /** This session holds the shared keep-screen-on override. */
    private var holdsIdleTimer = false

    /** Bumped by `start(route)` and [stop], so an in-flight `start(to)` can tell it was superseded. */
    private var sessionGeneration = 0
    private val logTag = "YarrowSDK-Navigation"

    /** The clock of the reroute rate limit, in milliseconds (monotonic). */
    internal var monotonicMillis: () -> Long = defaultMonotonicMillis

    private val scope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    // Event handlers.
    private var progressHandler: ((RouteProgress) -> Unit)? = null
    private var maneuverHandler: ((Maneuver) -> Unit)? = null
    private var offRouteHandler: ((NavigationLocation) -> Unit)? = null
    private var rerouteHandler: ((NavigationRoute) -> Unit)? = null
    private var rerouteFailedHandler: ((YarrowError) -> Unit)? = null
    private var arriveHandler: (() -> Unit)? = null
    private var stopReachedHandler: ((Int) -> Unit)? = null
    private var stateHandler: ((State) -> Unit)? = null

    /** SDK-internal subscribers (the map renderer), notified synchronously in assignment order. */
    private val observers = ArrayList<NavigationObserver>()

    init {
        context?.let { ScreenOnOwnership.install(it) }
        voice.promptHold.onChange = { refreshBackgroundExecution() }
    }

    // --- Start / stop ---

    /** Starts navigating a prepared route. Replaces any running session. */
    fun start(route: NavigationRoute) {
        teardownSession()
        sessionGeneration += 1
        setLastError(null)
        _rerouteFailure.value = null
        voice.isEnabled = options.voiceGuidanceEnabled
        voice.isMuted = _isVoiceMuted.value
        voice.reset(route)
        // Before the route: subscribers to `route` then already see the matching stop and start.
        setNextStopIndex(firstStop(route))
        setTripOrigin(route.origin)
        setRoute(route)
        resetMatching()
        lastRerouteAttempt = null
        setState(State.NAVIGATING)
        applyIdleTimer()

        // Publish progress at the route start (so UI has data before the first fix) and announce
        // it BEFORE the provider starts: a synchronous provider (simulation) delivers its first
        // fix inside startUpdating(), which would otherwise be announced twice.
        val initial = makeProgress(route, startLocation(route), along = 0.0)
        publish(initial)
        if (initial.upcomingManeuver?.kind == Maneuver.Kind.ARRIVE) arrivalWasUpcoming = true
        voice.announceStart(initial)
        // A stop at the very start. Its handler may end or replace this session: then no location
        // source is started for it.
        if (!reachStops(along = 0.0, previous = 0.0, raw = null)) return

        val provider = makeProvider(route.profile)
        this.provider = provider
        bindBackgroundHold(provider)
        provider?.locationHandler = { location -> process(RawFix.from(location)) }
        provider?.failureHandler = { error -> providerFailed(error) }
        provider?.routeDidChange(route)
        provider?.startUpdating()
        if (provider == null && options.locationSource == LocationSource.Device) {
            providerFailed(
                YarrowError.LocationUnavailable(
                    "The device location source needs a Context: create the navigator with NavigationManager(context, options)."
                )
            )
        }
        Log.i(logTag, "started: ${route.distance.toInt()} m, ${route.maneuvers.size} maneuvers, ${route.stops.size} stops")
    }

    /**
     * Starts navigating an alternative of a routing response ([leg] defaults to the primary).
     *
     * @throws YarrowError.NoResults when the leg has fewer than two distinct points.
     */
    @Throws(YarrowError::class)
    @JvmOverloads
    fun start(route: Route, leg: Route.Leg? = null, profile: RouteProfile = RouteProfile.CAR) {
        start(NavigationRoute(route, leg, profile))
    }

    /**
     * Requests a route to [to] and starts navigating it.
     *
     * @param from where to route from. `null` uses the device location (asking for permission
     *   through [DeviceLocationProvider.permissionRequester] if needed, then waiting up to 15 s
     *   for an accurate fix); throws [YarrowError.LocationUnavailable] when there is none.
     * @throws CancellationException when the calling coroutine is cancelled or [stop] is called
     *   before the route arrives. Failures are also published as [lastError].
     */
    suspend fun start(to: Coordinate, from: Coordinate? = null, profile: RouteProfile = RouteProfile.CAR): NavigationRoute =
        start(to, emptyList(), from, profile)

    /**
     * Requests a route to [to] through [via], in order, and starts navigating it. Reaching a stop
     * is announced ([onStopReached]) and the trip goes on; it ends at [to]. Up to
     * `RoutingManager.MAX_WAYPOINTS - 2` stops.
     *
     * @param from where to route from; `null` uses the device location, as for the other `start(to)`.
     * @throws CancellationException when the calling coroutine is cancelled or [stop] is called
     *   before the route arrives. Failures are also published as [lastError].
     */
    suspend fun start(
        to: Coordinate,
        via: List<Coordinate>,
        from: Coordinate? = null,
        profile: RouteProfile = RouteProfile.CAR,
    ): NavigationRoute = withContext(Dispatchers.Main.immediate) {
        val generation = sessionGeneration
        setLastError(null)
        try {
            val origin = from ?: currentDeviceLocation()
            checkNotSuperseded(generation)
            val response = RoutingManager().route(listOf(origin) + via + listOf(to), profile)
            checkNotSuperseded(generation)
            val route = NavigationRoute(response, profile = profile)
            start(route)
            route
        } catch (error: YarrowError) {
            if (!currentCoroutineContext().isActive || generation != sessionGeneration) {
                throw CancellationException("The navigation session was stopped or replaced.")
            }
            setLastError(error)
            throw error
        }
    }

    /** Throws when the coroutine was cancelled or [stop] / another start ran meanwhile. */
    private suspend fun checkNotSuperseded(generation: Int) {
        currentCoroutineContext().ensureActive()
        if (generation != sessionGeneration) {
            throw CancellationException("The navigation session was stopped or replaced.")
        }
    }

    /** Ends the session: stops location updates and voice, clears route and progress. */
    fun stop() {
        sessionGeneration += 1 // also cancels an in-flight start(to)
        if (_state.value == State.IDLE && _route.value == null) return
        teardownSession()
        setRoute(null)
        setProgress(null)
        _location.value = null
        _isOffRoute.value = false
        _rerouteFailure.value = null
        setNextStopIndex(null)
        setTripOrigin(null)
        setState(State.IDLE)
        Log.i(logTag, "stopped")
    }

    /**
     * Feeds a location fix. Required with [LocationSource.Manual]; accepted with any source. Set
     * the fix's accuracy and time; set its speed and bearing only when known.
     */
    fun update(location: Location) {
        process(RawFix.from(location))
    }

    /** Feeds a fix without an `android.location.Location` (the JVM test seam). */
    internal fun update(fix: RawFix) {
        process(fix)
    }

    /** Requests a new route from the current position now (skipping the 8 s limit). */
    fun reroute() {
        val raw = lastRawLocation ?: return
        lastRerouteAttempt = null
        requestReroute(raw)
    }

    /** Mutes or unmutes spoken prompts (they still reach `voice.onPrompt`). */
    fun setVoiceMuted(muted: Boolean) {
        _isVoiceMuted.value = muted
        voice.isMuted = muted
    }

    // --- Events ---
    // Each call replaces the previous handler of that kind, and the navigator keeps it for its
    // lifetime. Register handlers before `start`: the first progress and upcoming maneuver are
    // published synchronously inside it.

    /** Called with every progress update. */
    fun onProgress(handler: ((RouteProgress) -> Unit)?) {
        progressHandler = handler
    }

    /** Called when the upcoming maneuver changes (a maneuver was passed, or a new route started). */
    fun onManeuverChange(handler: ((Maneuver) -> Unit)?) {
        maneuverHandler = handler
    }

    /** Called when the user leaves the route. */
    fun onOffRoute(handler: ((NavigationLocation) -> Unit)?) {
        offRouteHandler = handler
    }

    /** Called with the new route after an automatic or requested reroute. */
    fun onReroute(handler: ((NavigationRoute) -> Unit)?) {
        rerouteHandler = handler
    }

    /** Called when a reroute request fails (it is retried while the user stays off route). */
    fun onRerouteFailed(handler: ((YarrowError) -> Unit)?) {
        rerouteFailedHandler = handler
    }

    /** Called once when the destination is reached. */
    fun onArrive(handler: (() -> Unit)?) {
        arriveHandler = handler
    }

    /**
     * Called once per intermediate stop reached, with its index in `route.stops`. The trip goes
     * on to the next stop or the destination. The handler may call [stop] or start again.
     */
    fun onStopReached(handler: ((Int) -> Unit)?) {
        stopReachedHandler = handler
    }

    /** Called on every state change. */
    fun onStateChange(handler: ((State) -> Unit)?) {
        stateHandler = handler
    }

    // --- SDK-internal observers ---

    /**
     * Subscribes an SDK-internal consumer (the map renderer) to the values Combine sinks follow on
     * iOS, synchronously and in assignment order (a `StateFlow` collector would conflate and run
     * later). Replays the current values: trip origin, route, progress, state, next stop.
     */
    internal fun addObserver(observer: NavigationObserver) {
        observers += observer
        observer.tripOriginDidChange(_tripOrigin.value)
        observer.routeDidChange(_route.value)
        observer.progressDidChange(_progress.value)
        observer.stateDidChange(_state.value)
        observer.nextStopDidChange(_nextStopIndex.value)
    }

    internal fun removeObserver(observer: NavigationObserver) {
        observers -= observer
    }

    private fun setRoute(value: NavigationRoute?) {
        _route.value = value
        for (observer in observers.toList()) observer.routeDidChange(value)
    }

    private fun setProgress(value: RouteProgress?) {
        _progress.value = value
        for (observer in observers.toList()) observer.progressDidChange(value)
    }

    private fun setNextStopIndex(value: Int?) {
        _nextStopIndex.value = value
        for (observer in observers.toList()) observer.nextStopDidChange(value)
    }

    private fun setTripOrigin(value: Coordinate?) {
        _tripOrigin.value = value
        for (observer in observers.toList()) observer.tripOriginDidChange(value)
    }

    // --- Location processing ---

    private fun process(raw: RawFix) {
        val route = _route.value ?: return
        if (_state.value == State.IDLE) return
        if (raw.horizontalAccuracy < 0 || !raw.coordinate.isValid) return
        if (raw.horizontalAccuracy > MAX_USABLE_ACCURACY) return
        lastRawLocation?.let { if (raw.timestampMs < it.timestampMs) return } // out of order
        lastRawLocation = raw
        // Location works again after a provider failure (permission granted, precise location on).
        if (_lastError.value is YarrowError.LocationUnavailable) setLastError(null)

        val coordinate = raw.coordinate
        // Sources without a speed (e.g. a host's own fixes): estimate it from the previous fix,
        // or the snapping window would not grow with the distance really covered.
        var speed = max(raw.speed, 0.0)
        if (raw.speed < 0) {
            previousRawLocation?.let { previous ->
                val dt = (raw.timestampMs - previous.timestampMs) / 1000.0
                if (dt > 0) speed = RouteGeometry.distance(previous.coordinate, coordinate) / dt
            }
        }
        previousRawLocation = raw
        // Below walking pace the device course is noise; the last matched course still tells the
        // two directions of a road apart (a car waiting at a light on a U-turn route).
        val deviceCourse = if (raw.course >= 0 && speed > 1.5) raw.course else null
        val courseHint = deviceCourse ?: if (hasJoinedRoute) _location.value?.course else null
        val threshold = offRouteThreshold(raw, route.profile)

        // 1. Snap within the distance the user can plausibly have covered since the last match,
        //    then (if that fails) against the whole route.
        val elapsed = ((raw.timestampMs - (lastMatchedTimestamp ?: raw.timestampMs)) / 1000.0).coerceIn(1.0, 120.0)
        val reach = max(speed, 3.0) * elapsed * 2 + 40
        val windowStart = max(lastDistanceAlong - 60, 0.0)
        val windowEnd = min(lastDistanceAlong + (if (hasJoinedRoute) reach else max(reach, 250.0)), route.distance)
        var projection = route.geometry.project(coordinate, windowStart..max(windowEnd, windowStart), courseHint)
        var fromGlobalSearch = false
        if (projection == null || projection.distanceFromRoute > threshold) {
            val global = route.geometry.project(coordinate, course = courseHint)
            if (global != null && global.distanceFromRoute + 5 < (projection?.distanceFromRoute ?: Double.POSITIVE_INFINITY)) {
                projection = global
                fromGlobalSearch = true
            }
        }
        if (projection == null) return

        var onRoute = projection.distanceFromRoute <= threshold
        // Matched onto a distant part of the route instead of driven there (a confirmed jump, or
        // a first fix far along it): the stops in between were not passed.
        val previousAlong = lastDistanceAlong
        val jumped = fromGlobalSearch && abs(projection.distanceAlong - previousAlong) > 100

        // A jump to a distant part of the route needs a second fix to agree: one drifting fix
        // must not skip a U-turn, arrive early, or (jumping back) look like wrong-way driving.
        if (onRoute && fromGlobalSearch && hasJoinedRoute && abs(projection.distanceAlong - lastDistanceAlong) > 100) {
            val tolerance = max(80.0, 2 * speed * elapsed)
            val pending = pendingJumpAlong
            if (pending != null && abs(projection.distanceAlong - pending) < tolerance) {
                pendingJumpAlong = null
                lastProjectedAlong = projection.distanceAlong // a confirmed jump is not a backward run
            } else {
                pendingJumpAlong = projection.distanceAlong
                onRoute = false
            }
        } else if (onRoute) {
            pendingJumpAlong = null
        }

        if (onRoute) {
            hasJoinedRoute = true
            lastMatchedTimestamp = raw.timestampMs
            offRouteFixes = 0
            offRouteSince = null
            if (_isOffRoute.value) {
                _isOffRoute.value = false
                _rerouteFailure.value = null
                // Back on the route before a reroute landed: keep the current route. Only a
                // reroute caused by leaving the route is dropped: a wrong-way or reroute()
                // request is made while on the route, and the next fix would cancel it.
                if (_state.value == State.REROUTING) {
                    rerouteTask?.cancel()
                    rerouteTask = null
                    setState(State.NAVIGATING)
                }
            }

            // Small backward jitter is GPS noise; a sustained backward run is wrong-way driving.
            // The run is measured between consecutive fixes, not against the held position: a
            // fix resting a few metres behind it (a car waiting at a light) would otherwise be
            // counted again on every update and "drive backwards" 50 m in ~10 s.
            val delta = projection.distanceAlong - lastDistanceAlong
            val step = projection.distanceAlong - lastProjectedAlong
            lastProjectedAlong = projection.distanceAlong
            var along = projection.distanceAlong
            if (delta < 0 && delta > -25) along = lastDistanceAlong
            if (step < -3) backwardDistance += -step else if (step > 3) backwardDistance = 0.0
            lastDistanceAlong = along
            // Driving the route the right way again: a reroute that failed while the user was on
            // it (a wrong-way run, reroute()) is moot. Not while a retry is in flight, so its
            // failure continues the streak instead of being announced again, nor past a missed
            // stop, which still needs the route back to it.
            if (step > 3 && _state.value == State.NAVIGATING && _rerouteFailure.value != null && !isNextStopMissed(along)) {
                _rerouteFailure.value = null
            }

            val snapped = if (along == projection.distanceAlong) projection.coordinate else route.geometry.coordinate(along)
            val lookAhead = min(max(speed * 2, 8.0), 25.0)
            val matched = NavigationLocation(
                coordinate = snapped, rawCoordinate = coordinate,
                course = route.geometry.bearing(along, lookAhead),
                speed = speed, horizontalAccuracy = raw.horizontalAccuracy, timestamp = Date(raw.timestampMs),
                isOnRoute = true, distanceFromRoute = projection.distanceFromRoute, distanceAlongRoute = along,
            )
            val progress = makeProgress(route, matched, along)
            publish(progress)

            val arrivalReachedInOrder = arrivalWasUpcoming
            // The arrival is next, or already behind (a last turn a few metres before the
            // destination can be skipped between two fixes): the next fix may arrive.
            if (progress.upcomingManeuver?.kind == Maneuver.Kind.ARRIVE || progress.upcomingManeuver == null) {
                arrivalWasUpcoming = true
            }

            // Guidance continues during a wrong-way / requested reroute (the user is on the route).
            val state = _state.value
            if (state == State.NAVIGATING || state == State.REROUTING) {
                if (state == State.NAVIGATING && backwardDistance > 50 && options.rerouteEnabled) {
                    Log.i(logTag, "driving against the route: rerouting")
                    backwardDistance = 0.0
                    requestReroute(raw)
                } else {
                    // Stops first: the trip ends at the destination only once every stop is behind.
                    if (!reachStops(along = along, previous = if (jumped) null else previousAlong, raw = raw)) return
                    if (isNextStopMissed(along) && options.rerouteEnabled) {
                        // Gone on along the route past a stop without reaching it (the turn to it
                        // was missed): the route ahead leaves the stop out, so its prompts would
                        // mislead. A reroute through the stops left leads back to it.
                        Log.i(logTag, "stop ${(_nextStopIndex.value ?: 0) + 1} missed: rerouting")
                        requestReroute(raw)
                    } else if (arrivalReachedInOrder && _nextStopIndex.value == null && hasArrived(progress, raw)) {
                        arrive()
                    } else {
                        voice.update(progress)
                    }
                }
            }
        } else {
            // An unconfirmed jump is neither on nor off the route yet: keep the last matched
            // position on screen and wait for the next fix.
            if (pendingJumpAlong != null && projection.distanceFromRoute <= threshold) return

            val course = if (raw.course >= 0) raw.course else (_location.value?.course ?: 0.0)
            val matched = NavigationLocation(
                coordinate = coordinate, rawCoordinate = coordinate, course = course, speed = speed,
                horizontalAccuracy = raw.horizontalAccuracy, timestamp = Date(raw.timestampMs), isOnRoute = false,
                distanceFromRoute = projection.distanceFromRoute, distanceAlongRoute = lastDistanceAlong,
            )
            publish(makeProgress(route, matched, lastDistanceAlong))

            val state = _state.value
            if (state != State.NAVIGATING && state != State.REROUTING) return
            // Reached a stop from beside the road (a car park); a route that returns to its start
            // (home -> shop -> home) does not arrive while stops are left.
            if (!reachStops(along = null, previous = null, raw = raw)) return
            if (_nextStopIndex.value == null && hasArrived(null, raw)) {
                arrive()
                return
            }

            // Heading to the start of the route (from a courtyard / car park) is not a detour,
            // unless the user is moving away from it.
            if (!hasJoinedRoute) {
                val toOrigin = RouteGeometry.distance(coordinate, route.origin)
                closestApproach = min(closestApproach, toOrigin)
                if (toOrigin <= max(threshold * 4, 200.0) && toOrigin <= closestApproach + 60) {
                    offRouteFixes = 0
                    offRouteSince = null
                    return
                }
            }

            // Confirm on consecutive fixes (one GPS spike is not a detour), or at once when far off.
            offRouteFixes += 1
            if (offRouteSince == null) offRouteSince = raw.timestampMs
            val since = offRouteSince ?: raw.timestampMs
            val sustained = offRouteFixes >= 2 && (raw.timestampMs - since) / 1000.0 >= 2
            if (!sustained && projection.distanceFromRoute <= threshold * 3) return
            if (!_isOffRoute.value) {
                _isOffRoute.value = true
                offRouteHandler?.invoke(matched)
                Log.i(logTag, "off route (${projection.distanceFromRoute.toInt()} m)")
            }
            if (options.rerouteEnabled) requestReroute(raw)
        }
    }

    /** Off-route distance for a fix: the configured / per-mode threshold, widened for poor accuracy. */
    private fun offRouteThreshold(raw: RawFix, profile: RouteProfile): Double {
        val base = options.offRouteThreshold ?: when (profile) {
            RouteProfile.CAR -> 45.0
            RouteProfile.BICYCLE -> 35.0
            RouteProfile.FOOT -> 30.0
        }
        return max(base, min(raw.horizontalAccuracy, 100.0) * 0.75 + 10)
    }

    private fun hasArrived(progress: RouteProgress?, raw: RawFix): Boolean {
        val route = _route.value ?: return false
        if (progress != null && progress.distanceRemaining <= options.arrivalThreshold) return true
        // The straight-line check catches a destination just off the polyline's end. While the
        // fix is matched onto the route it only applies near the end: a route can pass within
        // metres of its destination long before reaching it (the opposite carriageway of a
        // divided road, a loop around the block).
        if (progress != null && progress.distanceRemaining > max(options.arrivalThreshold * 5, 100.0)) return false
        return RouteGeometry.distance(raw.coordinate, route.destination) <= options.arrivalThreshold
    }

    // --- Intermediate stops ---

    /** The index of the first stop a route still leads through, `null` when none is left. */
    private fun firstStop(route: NavigationRoute): Int? =
        if (route.reachedStopCount < route.stops.size) route.reachedStopCount else null

    /**
     * Marks the next stops reached. On the route ([along] given) a stop is reached within
     * `arrivalThreshold` of it along the route, or once driven past (a stop passed between two
     * fixes still counts) from [previous], the position matched before this fix, at or before
     * it. [previous] is `null` for a fix matched onto a distant part of the route: a stop jumped
     * over that way was missed (the turn to it was not taken) and stays next. Off the route
     * ([along] `null`) a stop is reached when the fix is that close to it, as requested or as
     * snapped onto the road, while the last matched position is near it along the route. Several
     * stops reached together are announced once, for the last of them.
     *
     * @return `false` when an [onStopReached] handler ended or replaced the session: the caller
     *   must not go on with this fix.
     */
    private fun reachStops(along: Double?, previous: Double?, raw: RawFix?): Boolean {
        val route = _route.value ?: return true
        val state = _state.value
        if (state != State.NAVIGATING && state != State.REROUTING) return true
        val threshold = options.arrivalThreshold
        val reached = ArrayList<Int>()
        while (true) {
            val next = _nextStopIndex.value ?: break
            val at = route.stopDistances.getOrNull(next) ?: break
            val isReached = when {
                along != null ->
                    along >= at - threshold && (along <= at + threshold || (previous ?: Double.POSITIVE_INFINITY) <= at)
                raw != null && at - lastDistanceAlong <= max(threshold * 5, 100.0) -> {
                    val fix = raw.coordinate
                    val gap = min(
                        RouteGeometry.distance(fix, route.stops[next]),
                        route.stopCoordinate(next)?.let { RouteGeometry.distance(fix, it) } ?: Double.POSITIVE_INFINITY,
                    )
                    gap <= threshold
                }
                else -> false
            }
            if (!isReached) break
            setNextStopIndex(if (next + 1 < route.stops.size) next + 1 else null)
            reached += next
            Log.i(logTag, "stop ${next + 1} of ${route.stops.size} reached")
        }
        val last = reached.lastOrNull() ?: return true
        // Said before the handlers run: one may end the session, and nothing may be spoken after.
        voice.announceStopReached(number = if (route.stops.size > 1) last + 1 else null, following = turnAround(last, route))
        val generation = sessionGeneration
        for (index in reached) {
            stopReachedHandler?.invoke(index)
            if (sessionGeneration != generation || _route.value?.id != route.id) return false
        }
        return true
    }

    /**
     * Whether the next stop lies behind [along] on the route although it was not reached: the
     * driver went on along the route past it (missed the turn to a stop up a side street).
     */
    private fun isNextStopMissed(along: Double): Boolean {
        val route = _route.value ?: return false
        val next = _nextStopIndex.value ?: return false
        val at = route.stopDistances.getOrNull(next) ?: return false
        return along > at + options.arrivalThreshold
    }

    /**
     * The U-turn a route makes right at stop [index], if it leaves the stop back the way it came
     * (`RoutingManager` adds one where it does): said with the stop's announcement, as it shares
     * the stop's point and is never the upcoming maneuver on its own.
     */
    private fun turnAround(index: Int, route: NavigationRoute): Maneuver? {
        val stop = route.maneuvers.firstOrNull { it.kind == Maneuver.Kind.WAYPOINT && it.stopIndex == index } ?: return null
        val next = route.maneuver(at = stop.index + 1) ?: return null
        if (next.kind != Maneuver.Kind.UTURN) return null
        if (next.distanceFromStart - stop.distanceFromStart > options.arrivalThreshold) return null
        return next
    }

    private fun arrive() {
        val state = _state.value
        if (state != State.NAVIGATING && state != State.REROUTING) return
        rerouteTask?.cancel()
        rerouteTask = null
        _rerouteFailure.value = null // no new route is needed any more
        setNextStopIndex(null)
        setState(State.ARRIVED)
        voice.announceArrival()
        // Guidance is over: no more background location, and the screen may turn off again. The
        // puck keeps following in the foreground until the host calls stop(). (The arrival
        // prompt still finishes: the voice keeps needsBackgroundExecution up until it is spoken.)
        (provider as? DeviceLocationProvider)?.enterArrivedMode()
        (provider as? SimulatedLocationProvider)?.enterArrivedMode()
        restoreIdleTimer()
        arriveHandler?.invoke()
        Log.i(logTag, "arrived")
    }

    // --- Progress ---

    private fun makeProgress(route: NavigationRoute, location: NavigationLocation, along: Double): RouteProgress {
        val maneuvers = route.maneuvers
        var stepIndex = 0
        for (maneuver in maneuvers) {
            if (maneuver.distanceFromStart <= along + 1) stepIndex = maneuver.index
        }
        val upcoming = maneuvers.getOrNull(stepIndex + 1)
        val distanceToUpcoming = upcoming?.let { max(it.distanceFromStart - along, 0.0) } ?: 0.0

        // A second maneuver right behind the upcoming one is announced with it ("...then right").
        var following: Maneuver? = null
        if (upcoming != null) {
            val next = maneuvers.getOrNull(upcoming.index + 1)
            if (next != null && next.distanceFromStart - upcoming.distanceFromStart <= chainDistance(route.profile)) {
                following = next
            }
        }

        val distanceRemaining = max(route.distance - along, 0.0)
        val current = maneuvers[stepIndex]
        val leftInStretch = max(current.distanceFromStart + current.distance - along, 0.0)
        var duration = if (current.distance > 0) current.expectedTravelTime * leftInStretch / current.distance else 0.0
        for (maneuver in maneuvers.drop(stepIndex + 1)) duration += maneuver.expectedTravelTime
        if (duration <= 0 && route.distance > 0) {
            duration = route.expectedTravelTime * distanceRemaining / route.distance
        }

        return RouteProgress(
            route = route, location = location, distanceTraveled = along,
            distanceRemaining = distanceRemaining, durationRemaining = duration,
            expectedArrival = Date(System.currentTimeMillis() + (duration * 1000).toLong()),
            stepIndex = stepIndex, upcomingManeuver = upcoming,
            distanceToUpcomingManeuver = distanceToUpcoming, followingManeuver = following,
        )
    }

    private fun chainDistance(profile: RouteProfile): Double = when (profile) {
        RouteProfile.CAR -> 120.0
        RouteProfile.BICYCLE -> 60.0
        RouteProfile.FOOT -> 30.0
    }

    private fun publish(progress: RouteProgress) {
        _location.value = progress.location
        setProgress(progress)
        progressHandler?.invoke(progress)
        val upcoming = progress.upcomingManeuver
        if (upcoming != null && upcoming.index != lastUpcomingIndex) {
            lastUpcomingIndex = upcoming.index
            maneuverHandler?.invoke(upcoming)
        }
    }

    /** A synthetic on-route location at the route start, used before the first real fix. */
    private fun startLocation(route: NavigationRoute) = NavigationLocation(
        coordinate = route.origin, rawCoordinate = route.origin,
        course = route.geometry.bearing(0.0, lookAhead = 15.0), speed = 0.0,
        horizontalAccuracy = 0.0, timestamp = Date(), isOnRoute = true,
        distanceFromRoute = 0.0, distanceAlongRoute = 0.0,
    )

    // --- Rerouting ---

    private fun requestReroute(raw: RawFix) {
        val route = _route.value ?: return
        if (rerouteTask != null) return
        val state = _state.value
        if (state != State.NAVIGATING && state != State.REROUTING) return
        // Rate-limit: one request every 8 s while the user stays off route.
        val now = monotonicMillis()
        lastRerouteAttempt?.let { if (now - it < REROUTE_INTERVAL_MS) return }
        lastRerouteAttempt = now
        setState(State.REROUTING)

        val origin = raw.coordinate
        val destination = route.destination
        val profile = route.profile
        // Through every stop not reached yet: a reroute never skips one.
        val nextStop = _nextStopIndex.value
        val reachedStops = route.stops.take(nextStop ?: route.stops.size)
        val remainingStops = route.stops.drop(reachedStops.size)
        // Where this route reaches each of them: the new one must reach them there too.
        val stopPoints = remainingStops.indices.map { route.stopCoordinate(reachedStops.size + it) ?: remainingStops[it] }
        Log.i(logTag, "rerouting (${remainingStops.size} stops left)")
        // Dispatchers.Main, not .immediate: like a Swift Task, the body never runs inside this
        // call (a synchronous failure would otherwise clear rerouteTask before it is assigned).
        rerouteTask = scope.launch(Dispatchers.Main) {
            runReroute(origin, destination, profile, nextStop, reachedStops, remainingStops, stopPoints)
        }
    }

    private suspend fun runReroute(
        origin: Coordinate,
        destination: Coordinate,
        profile: RouteProfile,
        nextStop: Int?,
        reachedStops: List<Coordinate>,
        remainingStops: List<Coordinate>,
        stopPoints: List<Coordinate>,
    ) {
        // Only the request and its validation are guarded: a host handler run by applyReroute
        // (onReroute, onProgress, ...) that throws is the host's bug, never a reroute failure.
        val fresh: NavigationRoute = try {
            val response = RoutingManager().route(listOf(origin) + remainingStops + listOf(destination), profile)
            val built = NavigationRoute(response, profile = profile, reachedStops = reachedStops)
            // Outside its coverage routing answers with a stub a few metres long somewhere else
            // instead of an error. Installed, it would replace the destination and be
            // "recalculated" every 8 s while the user stays off it: it is no route from here.
            if (!isRoute(built, origin, stopPoints, destination)) throw YarrowError.NoResults
            built
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!currentCoroutineContext().isActive) return
            rerouteTask = null
            val failure = e as? YarrowError ?: YarrowError.Network(e.message ?: e.toString())
            setLastError(failure)
            // Before the state change, so onStateChange handlers already see the reason.
            noteRerouteFailure(RerouteFailure.from(e))
            if (_state.value == State.REROUTING) setState(State.NAVIGATING)
            rerouteFailedHandler?.invoke(failure)
            Log.e(logTag, "reroute failed: ${failure.message}")
            return
        }
        if (!currentCoroutineContext().isActive || _state.value != State.REROUTING) return
        // A stop was reached while the request was in flight: this route leads back to it. Ask
        // again from here, through the stops still left.
        if (_nextStopIndex.value != nextStop) {
            rerouteTask = null
            lastRerouteAttempt = null
            lastRawLocation?.let { requestReroute(it) }
            if (rerouteTask == null && _state.value == State.REROUTING) setState(State.NAVIGATING)
            return
        }
        applyReroute(fresh)
    }

    /** Publishes why a reroute failed. Only the first failure of a streak is announced. */
    private fun noteRerouteFailure(failure: RerouteFailure) {
        val startsStreak = _rerouteFailure.value == null
        _rerouteFailure.value = failure
        if (startsStreak) voice.announceRerouteFailure()
    }

    private fun applyReroute(fresh: NavigationRoute) {
        rerouteTask = null
        setRoute(fresh)
        resetMatching()
        _isOffRoute.value = false
        _rerouteFailure.value = null
        voice.reset(fresh)
        provider?.routeDidChange(fresh)
        setState(State.NAVIGATING)
        voice.announceReroute()
        rerouteHandler?.invoke(fresh)
        val raw = lastRawLocation
        if (raw != null) {
            lastRawLocation = null // let the same fix be matched against the new route
            process(raw)
        } else {
            publish(makeProgress(fresh, startLocation(fresh), along = 0.0))
        }
        if (fresh.maneuvers.size <= 2) arrivalWasUpcoming = true
    }

    // --- Session plumbing ---

    private fun makeProvider(profile: RouteProfile): NavigationLocationProvider? = when (val source = options.locationSource) {
        LocationSource.Device -> appContext?.let {
            DeviceLocationProvider(it, profile, allowsBackgroundUpdates = options.allowsBackgroundLocationUpdates)
        }
        // Through the screen-off like a real trip, unless background updates are opted out.
        is LocationSource.Simulation -> SimulatedLocationProvider(
            speedMultiplier = source.speedMultiplier,
            keepsRunningInBackground = options.allowsBackgroundLocationUpdates,
        )
        LocationSource.Manual -> null
        is LocationSource.Custom -> source.provider
    }

    /** Follows the background flag of the provider's type (a custom SimulatedLocationProvider counts too). */
    private fun bindBackgroundHold(provider: NavigationLocationProvider?) {
        providerHold?.onChange = null
        providerHold = when (provider) {
            is DeviceLocationProvider -> provider.backgroundHold
            is SimulatedLocationProvider -> provider.keepAlive.hold
            else -> null
        }
        providerHold?.onChange = { refreshBackgroundExecution() }
        refreshBackgroundExecution()
    }

    private fun refreshBackgroundExecution() {
        _needsBackgroundExecution.value = providerHold?.isActive == true || voice.promptHold.isActive
    }

    private fun providerFailed(error: YarrowError) {
        // The reason first: lastError observers find the matching reason already in place.
        if (error is YarrowError.LocationUnavailable) _locationIssue.value = provider?.locationIssue
        setLastError(error)
        Log.e(logTag, "location provider failed: ${error.message}")
    }

    /** `locationIssue` explains a LocationUnavailable error and never outlives it. */
    private fun setLastError(error: YarrowError?) {
        _lastError.value = error
        if (_locationIssue.value != null && error !is YarrowError.LocationUnavailable) _locationIssue.value = null
    }

    /**
     * Resets route matching for a new route. The reroute rate limit (`lastRerouteAttempt`) is
     * deliberately kept: a user still off the fresh route must not trigger a request per fix.
     */
    private fun resetMatching() {
        lastDistanceAlong = 0.0
        lastProjectedAlong = 0.0
        offRouteFixes = 0
        offRouteSince = null
        backwardDistance = 0.0
        lastUpcomingIndex = null
        lastMatchedTimestamp = null
        hasJoinedRoute = false
        closestApproach = Double.POSITIVE_INFINITY
        pendingJumpAlong = null
        arrivalWasUpcoming = false
        previousRawLocation = null
    }

    private fun teardownSession() {
        rerouteTask?.cancel()
        rerouteTask = null
        provider?.stopUpdating()
        provider?.locationHandler = null
        provider?.failureHandler = null
        provider = null
        bindBackgroundHold(null)
        lastRawLocation = null
        voice.endSession()
        restoreIdleTimer()
    }

    private fun setState(newState: State) {
        if (_state.value == newState) return
        _state.value = newState
        for (observer in observers.toList()) observer.stateDidChange(newState)
        stateHandler?.invoke(newState)
    }

    private fun applyIdleTimer() {
        if (!options.keepsScreenOn || holdsIdleTimer || appContext == null) return
        holdsIdleTimer = true
        ScreenOnOwnership.acquire(activityRef.get())
    }

    private fun restoreIdleTimer() {
        if (!holdsIdleTimer) return
        holdsIdleTimer = false
        ScreenOnOwnership.release()
    }

    // --- Device location (for start(to)) ---

    /**
     * The route origin for `start(to)`: a fresh, accurate fix (<= 100 m, under 15 s old). The
     * 15 s budget only counts once the user has answered the permission prompt; when it runs
     * out, the best usable fix seen so far is taken.
     */
    private suspend fun currentDeviceLocation(): Coordinate {
        fun usable(location: Location): Boolean =
            location.hasAccuracy() && location.accuracy >= 0 && location.accuracy <= MAX_USABLE_ACCURACY &&
                ageSeconds(location) < 15

        (options.locationSource as? LocationSource.Custom)?.provider?.lastLocation?.let {
            if (usable(it)) return Coordinate(it.latitude, it.longitude)
        }
        val context = appContext ?: throw YarrowError.LocationUnavailable(
            "No device location without a Context: create the navigator with NavigationManager(context, options), or pass from."
        )
        cachedDeviceLocation(context)?.let {
            if (usable(it) && it.accuracy <= 50) return Coordinate(it.latitude, it.longitude)
        }
        val probe = DeviceLocationProvider(context, allowsBackgroundUpdates = false)
        try {
            return suspendCancellableCoroutine { continuation ->
                var best: Location? = null
                var waited = 0
                var ticker: Job? = null
                fun finish(result: Result<Coordinate>) {
                    ticker?.cancel()
                    ticker = null
                    if (continuation.isActive) continuation.resumeWith(result)
                }
                continuation.invokeOnCancellation { ticker?.cancel() }
                probe.locationHandler = { location ->
                    if (usable(location)) {
                        if (location.accuracy <= 50) {
                            finish(Result.success(Coordinate(location.latitude, location.longitude)))
                        } else if (best?.let { location.accuracy < it.accuracy } != false) {
                            best = location
                        }
                    }
                }
                probe.failureHandler = { error -> finish(Result.failure(error)) }
                // Counted only once the permission is decided: the budget starts after the prompt.
                ticker = scope.launch {
                    while (true) {
                        delay(1_000)
                        if (probe.authorizationStatus == AuthorizationStatus.NOT_DETERMINED) continue
                        waited += 1
                        if (waited < ORIGIN_FIX_TIMEOUT_SECONDS) continue
                        val fix = best
                        finish(
                            if (fix != null) {
                                Result.success(Coordinate(fix.latitude, fix.longitude))
                            } else {
                                Result.failure(YarrowError.LocationUnavailable("No accurate location fix within 15 seconds."))
                            }
                        )
                        break
                    }
                }
                probe.startUpdating() // may fail synchronously (access denied)
            }
        } finally {
            probe.stopUpdating()
        }
    }

    /** The fused provider's cached fix, or `null` (without permission too: never prompts). */
    @SuppressLint("MissingPermission")
    private suspend fun cachedDeviceLocation(context: Context): Location? {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return null
        return try {
            suspendCancellableCoroutine { continuation ->
                LocationServices.getFusedLocationProviderClient(context).lastLocation
                    .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                    .addOnFailureListener { if (continuation.isActive) continuation.resume(null) }
            }
        } catch (_: SecurityException) {
            null
        }
    }

    internal companion object {

        /**
         * Fixes less accurate than this (cell / Wi-Fi positions, approximate location) are not
         * used for guidance decisions: one such fix is hundreds of metres off and would force a
         * reroute.
         */
        const val MAX_USABLE_ACCURACY = 100.0

        /**
         * How far a reroute response may start from the position it was requested from, or end
         * from the destination. Routing snaps both ends to the nearest road (metres to tens of
         * metres in town, a few hundred off-road), while its out-of-coverage stub lies
         * kilometres away.
         */
        const val MAX_REROUTE_ENDPOINT_GAP = 1_000.0

        private const val REROUTE_INTERVAL_MS = 8_000L
        private const val ORIGIN_FIX_TIMEOUT_SECONDS = 15

        /** The default reroute rate-limit clock; tests swap it before creating navigators. */
        @Volatile
        var defaultMonotonicMillis: () -> Long = { SystemClock.elapsedRealtime() }

        /**
         * Whether a routing response really runs from [from] to [to] (both ends within
         * [MAX_REROUTE_ENDPOINT_GAP]), and by each stop still ahead within the same gap of [via]:
         * where the route it replaces reaches them, as [to] is where that route ends. Not the
         * stops as requested: routing snaps a stop to the nearest road, which may lie up to
         * `RoutingManager.DEFAULT_MAX_ENDPOINT_GAP` from it, and the trip was planned that way.
         */
        fun isRoute(
            route: NavigationRoute,
            from: Coordinate,
            via: List<Coordinate> = emptyList(),
            to: Coordinate,
        ): Boolean {
            if (RouteGeometry.distance(route.origin, from) > MAX_REROUTE_ENDPOINT_GAP) return false
            if (RouteGeometry.distance(route.destination, to) > MAX_REROUTE_ENDPOINT_GAP) return false
            val ahead = route.stops.indices.drop(route.reachedStopCount)
            if (ahead.size != via.size) return false
            return ahead.zip(via).all { (index, expected) ->
                val point = route.stopCoordinate(index) ?: return@all false
                RouteGeometry.distance(point, expected) <= MAX_REROUTE_ENDPOINT_GAP
            }
        }
    }
}

/**
 * The SDK-internal synchronous subscription to a navigator's state (see
 * `NavigationManager.addObserver`), for the map renderer.
 */
internal interface NavigationObserver {
    fun tripOriginDidChange(origin: Coordinate?) {}
    fun routeDidChange(route: NavigationRoute?) {}
    fun progressDidChange(progress: RouteProgress?) {}
    fun stateDidChange(state: NavigationManager.State) {}
    fun nextStopDidChange(index: Int?) {}
}

/**
 * The fields of a fix the engine reads, with CoreLocation's "invalid" conventions (negative =
 * unknown), so the engine runs on the JVM without `android.location.Location`.
 */
internal data class RawFix(
    val coordinate: Coordinate,
    /** Metres; < 0 = invalid. */
    val horizontalAccuracy: Double,
    /** Degrees clockwise from north; < 0 = unknown. */
    val course: Double,
    /** m/s; < 0 = unknown. */
    val speed: Double,
    /** Wall-clock time of the fix (`Location.time`), in milliseconds. */
    val timestampMs: Long,
) {
    companion object {
        fun from(location: Location) = RawFix(
            coordinate = Coordinate(location.latitude, location.longitude),
            horizontalAccuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else -1.0,
            course = if (location.hasBearing()) location.bearing.toDouble() else -1.0,
            speed = if (location.hasSpeed()) location.speed.toDouble() else -1.0,
            timestampMs = location.time,
        )
    }
}
