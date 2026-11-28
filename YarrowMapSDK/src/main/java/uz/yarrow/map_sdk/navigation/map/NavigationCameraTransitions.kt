// The navigation camera's animated moves (into following, into the overview, the flattening when
// navigation stops). Android-only: iOS animates `MLNMapView.setCamera(_:withDuration:...)` with
// an ease-in-ease-out curve, which also animates the content inset set just before. MapLibre
// Android's own `easeCamera` has no ease-in-out curve, so the move is driven here, one
// `moveCamera` per frame, interpolating center, zoom, bearing (the short way), tilt and padding.
//
// As on iOS, a running move ends early when the user touches the map (a gesture starts) or the
// controller starts another camera move (YarrowMapController.cameraCommandHooks); its completion
// runs either way.

package uz.yarrow.map_sdk.navigation.map

import android.view.Choreographer
import androidx.compose.animation.core.EaseInOut
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import uz.yarrow.map_sdk.map.MapPadding
import uz.yarrow.map_sdk.model.Coordinate

/** At most one running camera move per map controller. Main thread only. */
internal class NavigationCameraTransitions {

    private var running: Transition? = null

    /** Whether a move is running. */
    val isRunning: Boolean
        get() = running != null

    /**
     * Moves [map]'s camera to [target] over [durationSeconds], ease-in-ease-out, then calls
     * [completion]: also when the move is cut short. Ends a move already running first.
     */
    fun start(map: MapLibreMap, target: CameraValues, durationSeconds: Double, completion: () -> Unit) {
        cancel()
        val from = map.cameraPosition.toCameraValues()
        if (from == null || durationSeconds <= 0) {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(target.toCameraPosition()))
            completion()
            return
        }
        val transition = Transition(map, from, target, (durationSeconds * 1e9).toLong(), completion)
        running = transition
        transition.begin()
    }

    /** Ends the running move where it is; its completion runs unless [runsCompletion] is `false`. */
    fun cancel(runsCompletion: Boolean = true) {
        val transition = running ?: return
        running = null
        transition.end(runsCompletion)
    }

    private inner class Transition(
        private val map: MapLibreMap,
        private val from: CameraValues,
        private val to: CameraValues,
        private val durationNanos: Long,
        private val completion: () -> Unit,
    ) : Choreographer.FrameCallback {

        private var startNanos = 0L
        private var ended = false
        private val gestureListener = MapLibreMap.OnCameraMoveStartedListener { reason ->
            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && running === this) cancel()
        }

        fun begin() {
            startNanos = System.nanoTime()
            map.addOnCameraMoveStartedListener(gestureListener)
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (ended) return
            val t = ((frameTimeNanos - startNanos).toDouble() / durationNanos).coerceIn(0.0, 1.0)
            val eased = EaseInOut.transform(t.toFloat()).toDouble()
            val camera = if (t >= 1) to else CameraValues.interpolate(from, to, eased)
            runCatching { map.moveCamera(CameraUpdateFactory.newCameraPosition(camera.toCameraPosition())) }
            if (t >= 1) {
                if (running === this) running = null
                end(runsCompletion = true)
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun end(runsCompletion: Boolean) {
            if (ended) return
            ended = true
            Choreographer.getInstance().removeFrameCallback(this)
            map.removeOnCameraMoveStartedListener(gestureListener)
            if (runsCompletion) completion()
        }
    }
}

/** MapLibre's camera as [CameraValues]; `null` without a target. */
internal fun CameraPosition.toCameraValues(): CameraValues? {
    val target = target ?: return null
    val padding = padding?.takeIf { it.size == 4 }?.toList() ?: listOf(0.0, 0.0, 0.0, 0.0)
    return CameraValues(Coordinate(target.latitude, target.longitude), zoom, bearing, tilt, padding)
}

internal fun CameraValues.toCameraPosition(): CameraPosition =
    CameraPosition.Builder()
        .target(LatLng(center.latitude, center.longitude))
        .zoom(zoom)
        .bearing(bearing)
        .tilt(tilt)
        .padding(padding[0], padding[1], padding[2], padding[3])
        .build()

/** A [MapPadding] (px) in MapLibre's camera order: left, top, right, bottom. */
internal fun MapPadding.cameraPadding(): List<Double> =
    listOf(leading.toDouble(), top.toDouble(), trailing.toDouble(), bottom.toDouble())
