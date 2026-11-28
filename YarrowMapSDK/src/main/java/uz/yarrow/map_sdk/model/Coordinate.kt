// Geographic value types. Coordinate is the SDK's public position type; MapLibre's LatLng
// stays internal to the map layer.

package uz.yarrow.map_sdk.model

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Coordinate(
    val latitude: Double,
    val longitude: Double,
) {
    /** Creates a coordinate from an Android [android.location.Location] fix. */
    constructor(location: android.location.Location) : this(location.latitude, location.longitude)

    /** Whether the coordinate is within valid latitude/longitude ranges. */
    val isValid: Boolean
        get() = latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            !latitude.isNaN() && !longitude.isNaN()

    /** The great-circle distance to another coordinate, in meters (haversine). */
    fun distance(to: Coordinate): Double {
        val earthRadius = 6_371_000.0
        val dLat = Math.toRadians(to.latitude - latitude)
        val dLng = Math.toRadians(to.longitude - longitude)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(latitude)) * cos(Math.toRadians(to.latitude)) *
            sin(dLng / 2) * sin(dLng / 2)
        return earthRadius * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    /**
     * The coordinate [meters] away along [bearing] (degrees clockwise from north). Uses a
     * spherical-earth approximation; sufficient for map-scale geometry such as circles.
     */
    fun destination(meters: Double, bearing: Double): Coordinate {
        val earthRadius = 6_371_000.0
        val angular = meters / earthRadius
        val bearingRad = Math.toRadians(bearing)
        val lat1 = Math.toRadians(latitude)
        val lng1 = Math.toRadians(longitude)
        val lat2 = asin(sin(lat1) * cos(angular) + cos(lat1) * sin(angular) * cos(bearingRad))
        val lng2 = lng1 + atan2(
            sin(bearingRad) * sin(angular) * cos(lat1),
            cos(angular) - sin(lat1) * sin(lat2),
        )
        return Coordinate(latitude = Math.toDegrees(lat2), longitude = Math.toDegrees(lng2))
    }
}

/**
 * A geographic bounding box for search constraints and camera fitting. To restrict a search to a
 * box, set `SearchOptions.boundingBox`, which serializes it in the search backend's own order.
 */
data class BBox(
    val minLatitude: Double,
    val minLongitude: Double,
    val maxLatitude: Double,
    val maxLongitude: Double,
) {
    /**
     * The box as `minLng,minLat,maxLng,maxLat`: GeoJSON / OGC order, for services that expect it.
     * It is NOT the order `GET /api/search/` accepts (that backend answers 502 to it): to restrict
     * a search to a box, set `SearchOptions.boundingBox` instead of passing this string as
     * `SearchOptions.bbox`.
     */
    val queryString: String
        get() = "$minLongitude,$minLatitude,$maxLongitude,$maxLatitude"

    val center: Coordinate
        get() = Coordinate((minLatitude + maxLatitude) / 2, (minLongitude + maxLongitude) / 2)

    fun contains(coordinate: Coordinate): Boolean =
        coordinate.latitude in minLatitude..maxLatitude &&
            coordinate.longitude in minLongitude..maxLongitude

    /** A box scaled about its center by the factor [by] (values below 1 shrink it), e.g. padding before fitting the camera. */
    fun scaled(by: Double): BBox {
        val halfLat = (maxLatitude - minLatitude) / 2 * by
        val halfLng = (maxLongitude - minLongitude) / 2 * by
        val c = center
        return BBox(
            minLatitude = c.latitude - halfLat, minLongitude = c.longitude - halfLng,
            maxLatitude = c.latitude + halfLat, maxLongitude = c.longitude + halfLng,
        )
    }

    companion object {
        /**
         * The smallest box containing all [coordinates], or `null` if the list is empty. Does not
         * handle geometry that spans the antimeridian.
         */
        fun containing(coordinates: List<Coordinate>): BBox? {
            val first = coordinates.firstOrNull() ?: return null
            var minLat = first.latitude
            var maxLat = first.latitude
            var minLng = first.longitude
            var maxLng = first.longitude
            for (c in coordinates.drop(1)) {
                minLat = minOf(minLat, c.latitude); maxLat = maxOf(maxLat, c.latitude)
                minLng = minOf(minLng, c.longitude); maxLng = maxOf(maxLng, c.longitude)
            }
            return BBox(minLat, minLng, maxLat, maxLng)
        }
    }
}
