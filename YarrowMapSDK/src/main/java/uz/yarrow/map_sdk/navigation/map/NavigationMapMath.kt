// The pure math of the navigation map renderer (NavigationMapRenderer.kt), kept apart from
// MapLibre so it runs in JVM tests: the puck's glide between fixes, the following camera's
// speed-adaptive zoom, where the traveled part of the route line ends, the overview's flat fit,
// and the camera transitions' interpolation. Port of the iOS renderer's `Tuning` constants and
// the helpers of NavigationMapRenderer.swift.

package uz.yarrow.map_sdk.navigation.map

import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteGeometry
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sinh

/** The renderer's constants (iOS `NavigationMapRenderer.Tuning`). Durations in seconds. */
internal object NavigationTuning {
    /** Duration of the animated move into following / overview. */
    const val TRANSITION_DURATION = 0.8

    /** Should a transition never report its end, following starts this long after it was due. */
    const val TRANSITION_SAFETY_MARGIN = 0.5

    /** Bounds of the per-fix puck animation (about the interval between fixes). */
    const val MINIMUM_ANIMATION = 0.3
    const val MAXIMUM_ANIMATION = 1.5

    /** A fix this far (m) from the displayed puck is jumped to, not animated. */
    const val TELEPORT_DISTANCE = 1_500.0

    /** Blend from where the entry transition landed to the live puck. */
    const val HANDOFF_DURATION = 0.35

    /** Time constant of the speed-adaptive zoom low-pass. */
    const val ZOOM_SMOOTHING = 1.5

    /** Zoom changes smaller than this are not written; the low-pass counts as converged. */
    const val ZOOM_EPSILON = 0.0005

    /** Speed-adaptive following zoom: close at crawling speed, wide at highway speed (m/s). */
    const val SLOW_ZOOM = 17.5
    const val FAST_ZOOM = 15.8
    const val FOOT_ZOOM = 17.8
    const val SLOW_SPEED = 4.0
    const val FAST_SPEED = 25.0

    /**
     * MapLibre bakes `line-gradient` into a 256-texel ramp over the whole line and samples it
     * linearly, so the traveled boundary is a blend one texel long. Pulling the stop back by half
     * a texel centres the blend on the puck (short routes); on long routes 1.5 texels keep the
     * whole blend behind it, so the route ahead never looks partly traveled.
     */
    const val GRADIENT_TEXELS = 256.0
    const val GRADIENT_LAG_SHORT = 0.5
    const val GRADIENT_LAG_LONG = 1.5

    /** Texel length (m) above which the long-route lag applies. */
    const val GRADIENT_SHORT_TEXEL = 12.0

    /** Stop changes smaller than this cannot move the baked ramp; they are not written. */
    const val GRADIENT_STEP = 1.0 / 1024

    /** Casing extra width per side, in dp. */
    const val CASING_EXTRA_WIDTH = 2.0

    /** Route opacity while a reroute is in flight: the old line is no longer authoritative. */
    const val REROUTING_OPACITY = 0.45

    /** The grey of the trip's start and the stops reached when `traveledRouteColor` is `null`. */
    const val PASSED_MARKER_COLOR = "#AEB4BE"

    /** The flattening back to north-up when navigation stops. */
    const val STOP_FLATTEN_DURATION = 0.6

    /** The frame loop's target rate (iOS: preferred 30 fps). */
    const val FRAME_RATE = 30.0

    /** The longest frame step the zoom low-pass integrates over. */
    const val MAXIMUM_FRAME_STEP = 0.25
}

/** What the puck shows at one instant. */
internal data class PuckState(
    val coordinate: Coordinate,
    /** Degrees clockwise from north. */
    val course: Double,
    /** Metres along [routeId]'s geometry (the last on-route value while off it). */
    val distanceAlong: Double,
    /** Whether [coordinate] lies on the route geometry (so motion can follow it). */
    val isOnRoute: Boolean,
    val routeId: UUID?,
)

/** The puck's motion between fixes. */
internal object PuckMotion {

    /** Signed smallest rotation from [from] to [to], in -180..180 degrees. */
    fun shortestDelta(from: Double, to: Double): Double {
        var delta = (to - from) % 360.0
        if (delta > 180) delta -= 360 else if (delta < -180) delta += 360
        return delta
    }

    /** Whether two puck states draw identically (same position and course). */
    fun isSameSpot(a: PuckState, b: PuckState): Boolean =
        abs(a.coordinate.latitude - b.coordinate.latitude) < 1e-9 &&
            abs(a.coordinate.longitude - b.coordinate.longitude) < 1e-9 &&
            abs(shortestDelta(a.course, b.course)) < 0.05

    /** The per-fix animation length for fixes [sinceLastFix] seconds apart. */
    fun animationDuration(sinceLastFix: Double): Double =
        min(max(sinceLastFix, NavigationTuning.MINIMUM_ANIMATION), NavigationTuning.MAXIMUM_ANIMATION)

    /**
     * The puck [t] (0..1) of the way from [a] to [b]: along [route]'s geometry while both ends
     * are on it, so the puck rounds corners instead of cutting across them; in a straight line
     * otherwise.
     */
    fun interpolate(a: PuckState, b: PuckState, t: Double, route: NavigationRoute?): PuckState {
        val sameRoute = a.routeId != null && a.routeId == b.routeId
        val along = if (sameRoute) a.distanceAlong + (b.distanceAlong - a.distanceAlong) * t else b.distanceAlong
        val course = RouteGeometry.normalized(a.course + shortestDelta(a.course, b.course) * t)
        val followsRoute = sameRoute && a.isOnRoute && b.isOnRoute
        val coordinate = if (followsRoute && route != null && route.id == b.routeId) {
            route.geometry.coordinate(along)
        } else {
            RouteGeometry.interpolate(a.coordinate, b.coordinate, t)
        }
        // A point part-way through a straight-line move is not on the geometry: a new animation
        // starting from it must move in a straight line too, or the puck would jump onto the line.
        return PuckState(coordinate, course, along, isOnRoute = followsRoute, routeId = b.routeId)
    }

    /** A stand-in for the puck before the first progress: the route start, facing along it. */
    fun routeStart(route: NavigationRoute): PuckState =
        PuckState(
            coordinate = route.origin, course = route.geometry.bearing(0.0, lookAhead = 15.0),
            distanceAlong = 0.0, isOnRoute = true, routeId = route.id,
        )
}

/** The running glide from what is on screen to the latest fix. */
internal class PuckAnimation {
    var from: PuckState? = null
    var to: PuckState? = null

    /** Start time and length, in seconds. */
    var start = 0.0
    var duration = 0.0

    /** The puck at [time]: the animation evaluated at that instant (clamped to its end). */
    fun state(time: Double, route: NavigationRoute?): PuckState? {
        val to = to ?: return null
        val from = from
        if (from == null || duration <= 0) return to
        val t = min(max((time - start) / duration, 0.0), 1.0)
        return if (t >= 1) to else PuckMotion.interpolate(from, to, t, route)
    }

    /** Whether the puck is still gliding at [time]. */
    fun isRunning(time: Double): Boolean = duration > 0 && time < start + duration

    fun clear() {
        from = null
        to = null
        duration = 0.0
    }
}

/** The following camera. */
internal object FollowCameraMath {

    /** The following zoom: [fixedZoom], or by speed (m/s): closer when slow, wider when fast. */
    fun preferredZoom(fixedZoom: Double?, profile: RouteProfile?, speed: Double): Double {
        fixedZoom?.let { return it }
        if (profile == RouteProfile.FOOT) return NavigationTuning.FOOT_ZOOM
        val span = NavigationTuning.FAST_SPEED - NavigationTuning.SLOW_SPEED
        val t = min(max((speed - NavigationTuning.SLOW_SPEED) / span, 0.0), 1.0)
        return NavigationTuning.SLOW_ZOOM + (NavigationTuning.FAST_ZOOM - NavigationTuning.SLOW_ZOOM) * t
    }

    /** One frame of the zoom: its value after [dt] seconds, and whether it caught up with [preferred]. */
    data class ZoomStep(val zoom: Double, val converged: Boolean)

    /**
     * One frame of the speed-adaptive zoom low-pass from [current] towards [preferred]: speed
     * changes every fix, the zoom should drift, not pump. A fixed zoom ([isFixed]) applies at once.
     */
    fun smoothZoom(current: Double?, preferred: Double, dt: Double, isFixed: Boolean): ZoomStep {
        var zoom = current ?: preferred
        if (isFixed) {
            zoom = preferred
        } else if (dt > 0) {
            zoom += (preferred - zoom) * (1 - exp(-dt / NavigationTuning.ZOOM_SMOOTHING))
        }
        // Converged below what a camera write would show: land on it, so frames can stop.
        val converged = abs(preferred - zoom) < NavigationTuning.ZOOM_EPSILON
        if (converged) zoom = preferred
        return ZoomStep(zoom, converged)
    }

    /** The smoothstep ease of the handoff blend. */
    fun smoothstep(t: Double): Double {
        val u = min(max(t, 0.0), 1.0)
        return u * u * (3 - 2 * u)
    }
}

/** Where the traveled part of the route line ends. */
internal object TraveledGradient {

    /**
     * The `line-progress` stop between the traveled and the remaining colours for
     * [traveledDistance] metres along [route]: 0 before any progress, else the Mercator line
     * progress there pulled back by the texel lag (see [NavigationTuning.GRADIENT_TEXELS]).
     */
    fun stop(route: NavigationRoute?, traveledDistance: Double): Double {
        if (route == null || traveledDistance <= 0) return 0.0
        val texel = route.distance / NavigationTuning.GRADIENT_TEXELS
        val lag = if (texel <= NavigationTuning.GRADIENT_SHORT_TEXEL) {
            NavigationTuning.GRADIENT_LAG_SHORT
        } else {
            NavigationTuning.GRADIENT_LAG_LONG
        }
        val fraction = route.geometry.lineProgress(traveledDistance)
        return max(fraction - lag / NavigationTuning.GRADIENT_TEXELS, 0.0)
    }

    /** Whether moving the stop from [applied] to [stop] can change the drawn ramp. */
    fun needsWrite(applied: Double?, stop: Double): Boolean =
        applied == null || abs(applied - stop) >= NavigationTuning.GRADIENT_STEP
}

/**
 * Edge insets in dp (iOS points), physical: [left] / [right] whatever the layout direction, like
 * `MapPadding`'s leading / trailing.
 */
internal data class EdgeInsets(val top: Double = 0.0, val left: Double = 0.0, val bottom: Double = 0.0, val right: Double = 0.0)

/** The overview's framing: flat and north up, never the current tilt and rotation. */
internal object FlatCameraFit {

    /** MapLibre's world size at zoom 0, in dp (512-dp tiles). */
    private const val WORLD = 512.0

    data class Fit(val center: Coordinate, val zoom: Double)

    /**
     * The center and zoom that frame [points] in a [width] x [height] dp view inside [insets]
     * (the camera padding the result is shown with), clamped to [minZoom]..[maxZoom]. The center
     * is the Mercator center of the points' bounds: the camera padding centres it in the inset
     * viewport. `null` without points.
     */
    fun fit(
        points: List<Coordinate>,
        width: Double,
        height: Double,
        insets: EdgeInsets,
        minZoom: Double,
        maxZoom: Double,
    ): Fit? {
        if (points.isEmpty()) return null
        val xs = points.map { worldX(it.longitude) }
        val ys = points.map { worldY(it.latitude) }
        val spanX = xs.max() - xs.min()
        val spanY = ys.max() - ys.min()
        // Padding larger than the view (e.g. landscape with portrait padding) must not produce
        // NaN: keep at least 1 dp.
        val availableWidth = max(width - insets.left - insets.right, 1.0)
        val availableHeight = max(height - insets.top - insets.bottom, 1.0)
        val scaleX = if (spanX > 0) availableWidth / spanX else Double.POSITIVE_INFINITY
        val scaleY = if (spanY > 0) availableHeight / spanY else Double.POSITIVE_INFINITY
        val zoom = log2(min(scaleX, scaleY)).let { if (it.isNaN()) maxZoom else min(max(it, minZoom), maxZoom) }
        val center = Coordinate(
            latitude = latitude((ys.max() + ys.min()) / 2),
            longitude = (xs.max() + xs.min()) / 2 / WORLD * 360 - 180,
        )
        return Fit(center, zoom)
    }

    private fun worldX(longitude: Double): Double = (longitude + 180) / 360 * WORLD

    private fun worldY(latitude: Double): Double {
        val s = sin(min(max(latitude, -85.05112878), 85.05112878) * PI / 180)
        return (0.5 - ln((1 + s) / (1 - s)) / (4 * PI)) * WORLD
    }

    private fun latitude(worldY: Double): Double = atan(sinh(PI * (1 - 2 * worldY / WORLD))) * 180 / PI
}

/**
 * A camera the renderer writes: center, zoom, bearing, tilt and padding (px, MapLibre order left,
 * top, right, bottom). Interpolated by the camera transitions.
 */
internal data class CameraValues(
    val center: Coordinate,
    val zoom: Double,
    val bearing: Double,
    val tilt: Double,
    val padding: List<Double>,
) {
    companion object {

        /**
         * [t] (0..1) of the way from [a] to [b]: the center linearly in Web Mercator (as MapLibre
         * eases), zoom, tilt and padding linearly, the bearing the short way round.
         */
        fun interpolate(a: CameraValues, b: CameraValues, t: Double): CameraValues {
            val ax = (a.center.longitude + 180) / 360
            var bx = (b.center.longitude + 180) / 360
            if (bx - ax > 0.5) bx -= 1.0 else if (ax - bx > 0.5) bx += 1.0
            val x = ax + (bx - ax) * t
            val y = mercatorY(a.center.latitude) + (mercatorY(b.center.latitude) - mercatorY(a.center.latitude)) * t
            var longitude = x * 360 - 180
            if (longitude > 180) longitude -= 360 else if (longitude < -180) longitude += 360
            val padding = List(4) { index ->
                val from = a.padding.getOrElse(index) { 0.0 }
                from + (b.padding.getOrElse(index) { 0.0 } - from) * t
            }
            return CameraValues(
                center = Coordinate(latitude = latitudeFromMercator(y), longitude = longitude),
                zoom = a.zoom + (b.zoom - a.zoom) * t,
                bearing = RouteGeometry.normalized(a.bearing + PuckMotion.shortestDelta(a.bearing, b.bearing) * t),
                tilt = a.tilt + (b.tilt - a.tilt) * t,
                padding = padding,
            )
        }

        private fun mercatorY(latitude: Double): Double {
            val s = sin(min(max(latitude, -85.05112878), 85.05112878) * PI / 180)
            return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
        }

        private fun latitudeFromMercator(y: Double): Double = atan(sinh(PI * (1 - 2 * y))) * 180 / PI
    }
}
