// Value types for camera state, orientation, padding, the logo and user tracking (iOS
// CameraPosition.swift). Keeps MapLibre types (CameraPosition, CameraMode) out of the public map API.

package uz.yarrow.map_sdk.map

import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.min

data class CameraPosition(
    val center: Coordinate,
    val zoom: Double,
    /** Camera tilt in degrees (0 = straight down / flat). */
    val pitch: Double = 0.0,
    /** Camera rotation in degrees clockwise from north (0 = north up). */
    val heading: Double = 0.0,
) {
    companion object {
        /** The default camera position, centered on Tashkent. */
        val TASHKENT = CameraPosition(
            center = Coordinate(41.30376258786552, 69.24790462429463),
            zoom = 12.0,
        )
    }
}

/** How the camera follows the user's location. */
enum class UserTrackingMode { NONE, FOLLOW, FOLLOW_WITH_HEADING }

/**
 * A camera state change delivered by `YarrowMapController.onCameraChange`. Fires only for user-driven
 * gestures (pan, zoom, rotate, tilt), never for programmatic `animateCamera(...)` moves; hosts rely on
 * this to exit follow mode on user interaction.
 */
data class CameraChange(
    val center: Coordinate,
    val zoom: Double,
    /** Camera rotation in degrees clockwise from north (0 = north up). */
    val heading: Double,
    /** Camera tilt in degrees (0 = straight down). */
    val pitch: Double,
) {
    /** The same as [heading]: the map's rotation in degrees clockwise from north. */
    val bearing: Double
        get() = heading
}

/**
 * The map's rotation and tilt, delivered by `YarrowMapController.onBearingChange`: what a compass
 * button needs.
 */
class CameraOrientation(bearing: Double, pitch: Double) {

    /**
     * Rotation in degrees clockwise from north, in `0 until 360` (0 = north up). Rotate a compass
     * needle by `-bearing`.
     */
    val bearing: Double = (bearing % 360.0).let { if (it < 0) it + 360.0 else it }

    /** Tilt in degrees (0 = straight down). */
    val pitch: Double = pitch

    /** North up and flat, within half a degree: hide the compass then. */
    val isNorthUp: Boolean
        get() = min(bearing, 360.0 - bearing) < 0.5 && pitch < 0.5

    override fun equals(other: Any?): Boolean =
        other is CameraOrientation && other.bearing == bearing && other.pitch == pitch

    override fun hashCode(): Int = 31 * bearing.hashCode() + pitch.hashCode()

    override fun toString(): String = "CameraOrientation(bearing=$bearing, pitch=$pitch)"
}

/**
 * Where the Yarrow logo sits in the map's bottom-left corner (`YarrowMapController.setLogoPlacement`).
 * Values are in pixels, like [MapPadding].
 */
sealed class LogoPlacement {

    /** The default spot: 8 dp in from the left edge, 8 dp above the bottom safe area. */
    data object Standard : LogoPlacement()

    /**
     * Centered in the strip between the bottom of the screen and a floating bottom card that rests
     * [cardGap] pixels above the bottom safe area, [leading] pixels in from the left edge, so the
     * logo stays in plain sight under the card instead of behind it. Where that strip is too short
     * for the logo (no gesture-bar inset), the [Standard] spot.
     */
    data class BelowFloatingCard(val cardGap: Int, val leading: Int) : LogoPlacement()
}

/**
 * Edge insets, in pixels, applied when fitting the camera to bounds, e.g. to keep framed
 * content clear of a bottom sheet or floating controls. `leading` is the left edge and `trailing`
 * the right one, whatever the layout direction.
 */
data class MapPadding(
    val top: Int = 0,
    val leading: Int = 0,
    val bottom: Int = 0,
    val trailing: Int = 0,
) {
    /** Creates padding with the same inset on all four edges. */
    constructor(all: Int) : this(top = all, leading = all, bottom = all, trailing = all)

    companion object {
        val ZERO = MapPadding()

        /** The default padding for fitting the camera to content. */
        val STANDARD = MapPadding(all = 48)
    }
}

/**
 * The user gestures the map responds to. All gestures default to enabled except pitch (tilt), which
 * is off to match the SDK's flat-map default.
 */
data class GestureOptions(
    val zoom: Boolean = true,
    val scroll: Boolean = true,
    val rotate: Boolean = true,
    val pitch: Boolean = false,
) {
    companion object {
        val ALL = GestureOptions(zoom = true, scroll = true, rotate = true, pitch = true)

        /** Disables all gestures, for a non-interactive map. */
        val NONE = GestureOptions(zoom = false, scroll = false, rotate = false, pitch = false)
    }
}
