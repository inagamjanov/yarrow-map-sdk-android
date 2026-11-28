// Shared plumbing of the navigation tests (port of the iOS TestSupport.swift): fixture loading
// (real routing responses captured from the live API), synthetic routes, a "driver" that turns
// distances along a route into fixes the way a phone would report them (course, speed,
// one-second timestamps), and the stub routing hosts.
//
// Android-only parts: a real single-thread executor installed as Dispatchers.Main, on which the
// tests run (runMain), so reroute coroutines resume on the same thread as the test body, the way
// iOS tests run on the main actor; the reroute rate-limit clock on the JVM clock; and
// MockWebServer stubs in place of the iOS URLProtocol stubs.

package uz.yarrow.map_sdk.navigation

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertTrue
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteDirection
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.RouteStep
import uz.yarrow.map_sdk.model.dto.RouteResponseDTO
import uz.yarrow.map_sdk.navigation.core.NavigationLocationIssue
import uz.yarrow.map_sdk.navigation.core.NavigationLocationProvider
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.RawFix
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.guidance.SpeechEngine
import uz.yarrow.map_sdk.navigation.guidance.VoiceGuidance
import uz.yarrow.map_sdk.navigation.guidance.VoiceInfo
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import uz.yarrow.map_sdk.testing.Fixtures
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.max

// --- Test environment ---

object NavigationTestSupport {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "test-main").apply { isDaemon = true }
    }

    /** The "main thread" of the navigation tests: Dispatchers.Main runs on it too. */
    val main: CoroutineDispatcher = executor.asCoroutineDispatcher()

    /**
     * Installs the JVM seams (before any navigator is created) and points every host at a closed
     * local port, so a reroute request fails fast and deterministically instead of reaching the
     * live API, also for a request a test leaves in flight. Language "ru": the navigation strings
     * follow `YarrowMaps.language`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun install() {
        Dispatchers.setMain(main)
        NavigationManager.defaultMonotonicMillis = { System.nanoTime() / 1_000_000 }
        // Never a TextToSpeech in a JVM test.
        FakeSpeechEngine.install()
        configureUnreachableHosts()
    }

    fun configureUnreachableHosts() {
        YarrowMaps.configure(
            YarrowMaps.Configuration(
                accessToken = "test",
                language = "ru",
                hosts = YarrowMaps.Hosts(gateway = "http://127.0.0.1:9/api/", gis = "http://127.0.0.1:9/"),
                fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY,
            )
        )
    }
}

/** Runs a test body on the test main thread (iOS: `@MainActor`), blocking until it is done. */
fun runMain(block: suspend CoroutineScope.() -> Unit) {
    runBlocking(NavigationTestSupport.main) { block() }
}

/** An expectation: fulfilled by an event, awaited with a timeout (iOS `XCTestExpectation`). */
class Expectation(private val description: String) {
    private val deferred = CompletableDeferred<Unit>()
    fun fulfill() {
        deferred.complete(Unit)
    }

    suspend fun await(timeoutSeconds: Long = 20) {
        try {
            withTimeout(TimeUnit.SECONDS.toMillis(timeoutSeconds)) { deferred.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("timed out waiting for: $description")
        }
    }
}

// --- Fixtures ---

internal object RouteFixtures {

    /**
     * Decodes the fixture's `data` object: the same payload `Transport` hands to
     * `RouteResponseDTO` after unwrapping the `{success, message, data}` envelope.
     */
    fun responseDTO(name: String): RouteResponseDTO = decodeData(Fixtures.text(name))

    fun route(name: String): Route = responseDTO(name).mapped()

    fun navigationRoute(name: String, profile: RouteProfile = RouteProfile.CAR): NavigationRoute =
        NavigationRoute(route(name), profile = profile)

    fun decodeData(envelope: String): RouteResponseDTO {
        val data = JsonParser.parseString(envelope).asJsonObject.get("data")
        return Gson().fromJson(data, RouteResponseDTO::class.java)
    }
}

// --- Synthetic routes ---

object SyntheticRoute {

    /** Guliston, inside the area the backend covers. */
    val origin = Coordinate(latitude = 40.4995, longitude = 68.7813)

    /** A polyline that starts at [from] and walks the given (bearing, metres) legs. */
    fun polyline(from: Coordinate = origin, legs: List<Pair<Double, Double>>, vertexSpacing: Double = 100.0): List<Coordinate> {
        val points = mutableListOf(from)
        var current = from
        for ((bearing, meters) in legs) {
            // Intermediate vertices, as real road geometry has them.
            val count = max(ceil(meters / vertexSpacing).toInt(), 1)
            repeat(count) {
                current = current.destination(meters = meters / count, bearing = bearing)
                points += current
            }
        }
        return points
    }

    /** A `Route` with a single leg ("Route 1") and optional turn-by-turn steps. */
    fun route(coordinates: List<Coordinate>, steps: List<RouteStep>? = null, duration: Double = 0.0): Route {
        val geometry = RouteGeometry(coordinates)
        val leg = Route.Leg(id = 1, coordinates = coordinates, distance = geometry.length, duration = duration, summary = "Route 1")
        val directions = steps?.let { listOf(RouteDirection(identifier = "Route 1", steps = it)) } ?: emptyList()
        return Route(legs = listOf(leg), directions = directions)
    }

    fun step(modifierKey: String, modifier: String? = null, street: String = "", distance: Double, duration: Double): RouteStep =
        RouteStep(
            instruction = "", toStreet = street, modifier = modifier ?: modifierKey,
            modifierKey = modifierKey, distance = distance, duration = duration,
        )
}

/** Swift `stride(from:to:by:)`: start + i * step while below [to]. */
fun stride(from: Double, to: Double, by: Double): List<Double> {
    val values = ArrayList<Double>()
    var i = 0
    while (true) {
        val value = from + i * by
        if (value >= to) break
        values += value
        i += 1
    }
    return values
}

/** Swift `stride(from:through:by:)`: start + i * step up to and including [through]. */
fun strideThrough(from: Double, through: Double, by: Double): List<Double> {
    val values = ArrayList<Double>()
    var i = 0
    while (true) {
        val value = from + i * by
        if (value > through) break
        values += value
        i += 1
    }
    return values
}

// --- Driver ---

/** Produces location fixes along a route, one second apart. */
internal class RouteDriver(val route: NavigationRoute, var clock: Long = 1_750_000_000_000L) {

    var horizontalAccuracy = 5.0

    /**
     * A fix [at] metres along the route, optionally pushed [offset] metres sideways ([side] is
     * added to the route bearing: +90 right, -90 left). Advances the clock by [interval] seconds.
     */
    fun fix(
        at: Double,
        speed: Double,
        offset: Double = 0.0,
        side: Double = 90.0,
        course: Double? = null,
        interval: Double = 1.0,
    ): RawFix {
        clock += (interval * 1000).toLong()
        val bearing = route.geometry.bearing(at)
        var coordinate = route.geometry.coordinate(at)
        if (offset > 0) coordinate = coordinate.destination(meters = offset, bearing = bearing + side)
        return location(coordinate, course = course ?: bearing, speed = speed, timeMs = clock, accuracy = horizontalAccuracy)
    }

    /** A fix at an arbitrary coordinate. Advances the clock by [interval] seconds. */
    fun fix(at: Coordinate, course: Double, speed: Double, interval: Double = 1.0): RawFix {
        clock += (interval * 1000).toLong()
        return location(at, course = course, speed = speed, timeMs = clock, accuracy = horizontalAccuracy)
    }

    /** A sideways point and the side it lies on. */
    data class OffRoutePoint(val coordinate: Coordinate, val side: Double)

    /**
     * The point [offset] metres sideways from [at] whose nearest route segment is at least
     * [minimum] metres away (tries the right side, then the left): a route that winds back past
     * the spot would otherwise make "150 m off" a lie.
     */
    fun offRoutePoint(at: Double, offset: Double, minimum: Double): OffRoutePoint? {
        val bearing = route.geometry.bearing(at)
        val base = route.geometry.coordinate(at)
        for (side in listOf(90.0, -90.0)) {
            val candidate = base.destination(meters = offset, bearing = bearing + side)
            val projection = route.geometry.project(candidate)
            if (projection != null && projection.distanceFromRoute >= minimum) return OffRoutePoint(candidate, side)
        }
        return null
    }

    companion object {
        fun location(coordinate: Coordinate, course: Double, speed: Double, timeMs: Long, accuracy: Double = 5.0): RawFix =
            RawFix(coordinate = coordinate, horizontalAccuracy = accuracy, course = course, speed = speed, timestampMs = timeMs)
    }
}

// --- Assertions ---

fun assertCoordinate(a: Coordinate, b: Coordinate, within: Double, message: String = "") {
    val distance = RouteGeometry.distance(a, b)
    assertTrue("$a is $distance m from $b. $message", distance <= within)
}

/** A prompt in every language: the voice may fall back from Russian, and prompts follow the voice. */
internal fun everyLanguage(prompt: (NavigationLocalizer) -> String): Set<String> =
    NavigationLocalizer.Language.entries.map { prompt(NavigationLocalizer(it)) }.toSet()

// --- Stub routing host (NavigationRobustnessTests) ---

/**
 * Serves the captured `route_gw` routing response for every request, or, per [response], a
 * failure or the out-of-coverage stub. Configures `YarrowMaps` against itself; [close] points the
 * SDK back at the unreachable hosts.
 */
class RoutingStub : AutoCloseable {

    enum class Response {
        /** The captured `route_gw` response. */
        ROUTE,

        /** The request fails as it does without a connection. */
        OFFLINE,

        /** A well-formed response without a route (what routing answers outside its coverage). */
        NO_ROUTE,

        /** The captured `route_tash` response: the 10 m stub routing answers with, far away. */
        OUT_OF_COVERAGE_STUB,

        /** HTTP 500. */
        SERVER_ERROR,
    }

    @Volatile
    var response = Response.ROUTE

    /** Milliseconds before each response. */
    @Volatile
    var delayMs = 0L

    private val count = AtomicInteger(0)
    val requestCount: Int get() = count.get()

    private val server = MockWebServer()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                count.incrementAndGet()
                val mode = response
                if (delayMs > 0) Thread.sleep(delayMs)
                return when (mode) {
                    Response.ROUTE -> json(Fixtures.text("route_gw"))
                    Response.OFFLINE -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    Response.NO_ROUTE -> json(NO_ROUTE_BODY)
                    Response.OUT_OF_COVERAGE_STUB -> json(Fixtures.text("route_tash"))
                    Response.SERVER_ERROR -> json("""{"success":false,"message":"Internal server error"}""", status = 500)
                }
            }
        }
        startStub(server)
    }

    override fun close() {
        server.shutdown()
        NavigationTestSupport.configureUnreachableHosts()
    }
}

/**
 * Gateway-shaped routing responses for a stretch `a` -> `b`: an L north / south to `b`'s latitude,
 * then east / west to `b`, with a vertex every 50 m, both ends exactly at the requested points.
 * Steps: a departure along the first leg, a turn onto the second, and the zero-length arrival.
 * Every step takes 1 s per 10 m.
 */
object StretchStub {

    fun route(from: Coordinate, to: Coordinate, summary: String = "Route 1"): Route =
        RouteFixtures.decodeData(response(from, to, summary)).mapped()

    fun response(from: Coordinate, to: Coordinate, summary: String = "Route 1"): String {
        val corner = Coordinate(latitude = to.latitude, longitude = from.longitude)
        val points = mutableListOf(from)
        val legs = ArrayList<Pair<Double, String>>()
        for ((end, street) in listOf(
            corner to "${(from.latitude * 10_000).toInt()} meridian",
            to to "${(to.latitude * 10_000).toInt()} parallel",
        )) {
            val start = points.last()
            val length = RouteGeometry.distance(start, end)
            if (length < 1) continue
            val count = max(ceil(length / 50).toInt(), 1)
            for (i in 1 until count) points += RouteGeometry.interpolate(start, end, i.toDouble() / count)
            points += end
            legs += length to street
        }
        val northward = to.latitude >= from.latitude
        val eastward = to.longitude >= from.longitude
        val turn = if (northward == eastward) "right" else "left"
        val steps = ArrayList<Map<String, Any>>()
        legs.forEachIndexed { index, (meters, street) ->
            val modifier = if (index == 0) "straight" else turn
            steps += mapOf(
                "modifier" to modifier, "modifier_key" to modifier, "to_street" to street,
                "distance" to meters, "duration" to meters / 10, "instruction" to "stretch $index",
            )
        }
        steps += mapOf(
            "modifier" to "right", "modifier_key" to "right", "to_street" to (legs.lastOrNull()?.second ?: ""),
            "instruction" to "arrive",
        )
        val total = legs.sumOf { it.first }
        val feature = mapOf(
            "type" to "Feature",
            "geometry" to mapOf("coordinates" to points.map { mapOf("lat" to it.latitude, "lng" to it.longitude) }),
            "properties" to mapOf("id" to 1, "description" to summary, "distance" to total, "duration" to total / 10 / 60),
        )
        val body = mapOf(
            "success" to true, "message" to "ok",
            "data" to mapOf(
                "path" to mapOf("type" to "FeatureCollection", "features" to listOf(feature)),
                "directions" to mapOf("routes" to listOf(mapOf("identifier" to summary, "properties" to steps))),
            ),
        )
        return Gson().toJson(body)
    }
}

/**
 * Answers every routing request with a synthesized stretch between its two coordinates, or, per
 * [handler], a failure, and records the coordinates of each request.
 */
class StretchStubServer : AutoCloseable {

    sealed class Reply {
        /** `StretchStub` between the requested points. */
        data object Route : Reply()

        /** `StretchStub` between these points instead: routing snapped the requested ones onto the road. */
        data class Between(val start: Coordinate, val end: Coordinate) : Reply()

        /** A well-formed response without a route. */
        data object NoRoute : Reply()

        /** A route between points 30 km north of the requested ones (routing outside coverage). */
        data object FarAway : Reply()

        /** An HTTP error status. */
        data class Status(val code: Int) : Reply()

        /** The request fails as it does without a connection. */
        data object Offline : Reply()
    }

    private val recorded = Collections.synchronizedList(ArrayList<List<Coordinate>>())

    /** The coordinates of every request so far, in arrival order. */
    val requests: List<List<Coordinate>> get() = synchronized(recorded) { recorded.toList() }

    @Volatile
    var handler: ((List<Coordinate>) -> Reply)? = null

    /** Milliseconds before each response. */
    @Volatile
    var delayMs = 0L

    private val server = MockWebServer()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val coordinates = coordinates(request)
                recorded += coordinates
                val reply = if (coordinates.size == 2) handler?.invoke(coordinates) ?: Reply.Route else Reply.Status(502)
                if (delayMs > 0) Thread.sleep(delayMs)
                return when (reply) {
                    Reply.Route -> json(StretchStub.response(coordinates[0], coordinates[1]))
                    is Reply.Between -> json(StretchStub.response(reply.start, reply.end))
                    Reply.FarAway -> json(
                        StretchStub.response(
                            coordinates[0].destination(meters = 30_000.0, bearing = 0.0),
                            coordinates[1].destination(meters = 30_000.0, bearing = 0.0),
                        )
                    )
                    Reply.NoRoute -> json(NO_ROUTE_BODY)
                    is Reply.Status -> json("""{"detail":"Routing service unavailable"}""", status = reply.code)
                    Reply.Offline -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
            }
        }
        startStub(server)
    }

    override fun close() {
        server.shutdown()
        NavigationTestSupport.configureUnreachableHosts()
    }

    /** The `coordinates` of a `RoutingRequest` body. */
    private fun coordinates(request: RecordedRequest): List<Coordinate> = runCatching {
        val body = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        body.getAsJsonArray("coordinates").map {
            val point = it.asJsonObject
            Coordinate(point.get("lat").asDouble, point.get("lng").asDouble)
        }
    }.getOrDefault(emptyList())

    companion object {
        /** Whether a request carried exactly these coordinates (JSON round trip: within a centimetre). */
        fun request(request: List<Coordinate>, isEqualTo: List<Coordinate>): Boolean =
            request.size == isEqualTo.size &&
                request.zip(isEqualTo).all { (a, b) -> RouteGeometry.distance(a, b) < 0.01 }
    }
}

private const val NO_ROUTE_BODY =
    """{"success":true,"message":"ok","data":{"path":{"type":"FeatureCollection","features":[]},"directions":[]}}"""

/**
 * A JSON response that closes its connection: no connection is reused, so OkHttp never retries a
 * request on a stale one and every request is counted once.
 */
private fun json(body: String, status: Int = 200): MockResponse =
    MockResponse().setResponseCode(status)
        .setHeader("Content-Type", "application/json")
        .setHeader("Connection", "close")
        .setBody(body)

/** Starts a stub on an IP literal (one route: a failed request is never retried on another address). */
private fun startStub(server: MockWebServer) {
    server.start(InetAddress.getByName("127.0.0.1"), 0)
    val base = "http://127.0.0.1:${server.port}"
    YarrowMaps.configure(
        YarrowMaps.Configuration(
            accessToken = "test",
            language = "ru",
            hosts = YarrowMaps.Hosts(gateway = "$base/api/", gis = "$base/"),
            fallback = YarrowMaps.FallbackPolicy.GATEWAY_ONLY,
        )
    )
}

// --- Stub location provider ---

/** A custom location source that reports a failure on demand, with or without a reason. */
class StubLocationProvider : NavigationLocationProvider {
    override var locationHandler: ((android.location.Location) -> Unit)? = null
    override var failureHandler: ((YarrowError) -> Unit)? = null
    override val lastLocation: android.location.Location? = null
    override var locationIssue: NavigationLocationIssue? = null
        private set

    override fun startUpdating() {}

    override fun stopUpdating() {}

    fun fail(issue: NavigationLocationIssue?) {
        locationIssue = issue
        failureHandler?.invoke(YarrowError.LocationUnavailable("unavailable"))
    }
}

// --- Fake speech engine ---

/**
 * A speech engine the test drives: [finishInit] reports the engine ready (or failed) with the
 * given voices, [finishAll] finishes every utterance. Records what it was asked to speak.
 */
internal class FakeSpeechEngine(private val listener: SpeechEngine.Listener) : SpeechEngine {

    class Utterance(val text: String, val queueMode: Int, val utteranceId: String, val voice: String?)

    val spoken = mutableListOf<Utterance>()
    private var installed: List<VoiceInfo> = emptyList()
    private var voice: String? = null
    var stops = 0
    var isShutDown = false

    override val voices: List<VoiceInfo> get() = installed

    override fun speak(text: String, queueMode: Int, volume: Float, utteranceId: String) {
        spoken += Utterance(text, queueMode, utteranceId, voice)
    }

    override fun stop() {
        stops += 1
    }

    override fun setVoice(name: String?) {
        voice = name
    }

    override fun setSpeechRate(rate: Float) = Unit

    override fun shutdown() {
        isShutDown = true
    }

    fun finishInit(success: Boolean, voices: List<VoiceInfo> = emptyList()) {
        installed = voices
        listener.onInit(success)
    }

    fun finishAll() {
        for (utterance in spoken.toList()) listener.onUtteranceEnded(utterance.utteranceId)
    }

    companion object {
        /** Every fake engine created since the last [reset]. */
        val created = mutableListOf<FakeSpeechEngine>()

        fun reset() {
            created.clear()
        }

        fun install() {
            VoiceGuidance.engineFactory = { _, listener -> FakeSpeechEngine(listener).also { created += it } }
        }
    }
}
