//
//  CameraTypes.kt
//  YarrowMapSDK
//
//  Value types for camera state and user tracking. These keep MapLibre types (CameraPosition,
//  CameraMode) out of the public map API.
//

package uz.yarrow.map_sdk.map

import uz.yarrow.map_sdk.model.Coordinate

// MARK: - CameraPosition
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

// MARK: - UserTrackingMode
/** How the camera follows the user's location. */
enum class UserTrackingMode { NONE, FOLLOW, FOLLOW_WITH_HEADING }

// MARK: - CameraChange
/**
 * A camera state change delivered by `YarrowMapController.onCameraChange`. Fires only for user-driven
 * gestures (pan, zoom, rotate), never for programmatic `animateCamera(...)` moves.
 */
data class CameraChange(
    val center: Coordinate,
    val zoom: Double,
    /** Camera rotation in degrees clockwise from north (0 = north up). */
    val heading: Double,
    /** Camera tilt in degrees (0 = straight down). */
    val pitch: Double,
)

// MARK: - MapPadding
/**
 * Edge insets, in pixels, applied when fitting the camera to bounds — for example, to keep framed
 * content clear of a bottom sheet or floating controls.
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

// MARK: - GestureOptions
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

// MARK: - BuildingFeature
/** A building polygon selected by a tap on the map. */
data class BuildingFeature(val identifier: String?)
