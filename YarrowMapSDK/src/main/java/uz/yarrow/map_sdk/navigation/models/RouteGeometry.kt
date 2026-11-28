// Linear referencing over a route polyline. Navigation measures position as "metres from the
// start of the route"; this type converts between that measure and coordinates: point and
// bearing at a distance, projection of a location onto the line, and MapLibre `line-progress`
// fractions.

package uz.yarrow.map_sdk.navigation.models

import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

internal class RouteGeometry(input: List<Coordinate>) {

    /**
     * The polyline vertices, with invalid points and consecutive duplicates removed (zero-length
     * segments have no bearing and break projection).
     */
    val coordinates: List<Coordinate>

    /** Geodesic distance from the first vertex to each vertex, in metres (same count as [coordinates]). */
    val cumulative: DoubleArray

    /**
     * Cumulative length in Web-Mercator units. MapLibre's `line-progress` measures projected
     * length, so the traveled-route gradient is keyed on this rather than on metres.
     */
    private val projectedCumulative: DoubleArray

    /** Total geodesic length, in metres. */
    val length: Double
        get() = if (cumulative.isEmpty()) 0.0 else cumulative[cumulative.size - 1]

    init {
        val cleaned = ArrayList<Coordinate>(input.size)
        for (c in input) {
            if (!c.isValid) continue
            val last = cleaned.lastOrNull()
            if (last != null && last.latitude == c.latitude && last.longitude == c.longitude) continue
            cleaned += c
        }
        val cumulative = DoubleArray(cleaned.size)
        val projected = DoubleArray(cleaned.size)
        var total = 0.0
        var totalProjected = 0.0
        for (index in cleaned.indices) {
            if (index > 0) {
                val previous = cleaned[index - 1]
                val coordinate = cleaned[index]
                total += distance(previous, coordinate)
                val a = mercator(previous)
                val b = mercator(coordinate)
                totalProjected += hypot(b.first - a.first, b.second - a.second)
            }
            cumulative[index] = total
            projected[index] = totalProjected
        }
        this.coordinates = cleaned
        this.cumulative = cumulative
        this.projectedCumulative = projected
    }

    // --- Point / bearing at a distance ---

    /** The index `i` of the segment `coordinates[i] -> coordinates[i + 1]` containing [atDistance]. */
    fun segmentIndex(atDistance: Double): Int {
        if (coordinates.size <= 1) return 0
        val d = min(max(atDistance, 0.0), length)
        // Binary search for the last vertex whose cumulative distance is <= d.
        var low = 0
        var high = cumulative.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (cumulative[mid] <= d) low = mid else high = mid - 1
        }
        return min(low, coordinates.size - 2)
    }

    /** The coordinate [atDistance] metres along the route (clamped to the route's ends). */
    fun coordinate(atDistance: Double): Coordinate {
        val first = coordinates.firstOrNull() ?: return Coordinate(0.0, 0.0)
        if (coordinates.size <= 1) return first
        val d = min(max(atDistance, 0.0), length)
        val i = segmentIndex(d)
        val span = cumulative[i + 1] - cumulative[i]
        val t = if (span > 0) (d - cumulative[i]) / span else 0.0
        return interpolate(coordinates[i], coordinates[i + 1], t)
    }

    /**
     * The direction of travel at [atDistance], in degrees clockwise from north. With a positive
     * [lookAhead] the bearing is taken along the chord to the point that far ahead, which rounds
     * off the heading jump at a vertex (smoother puck / camera rotation through turns).
     */
    fun bearing(atDistance: Double, lookAhead: Double = 0.0): Double {
        if (coordinates.size <= 1) return 0.0
        if (lookAhead > 0) {
            val from = coordinate(atDistance)
            val to = coordinate(min(atDistance + lookAhead, length))
            if (distance(from, to) > 1) return bearing(from, to)
        }
        val i = segmentIndex(atDistance)
        return bearing(coordinates[i], coordinates[i + 1])
    }

    /** The fraction (0..1) of MapLibre's `line-progress` at [atDistance] metres along the route. */
    fun lineProgress(atDistance: Double): Double {
        if (coordinates.size <= 1 || projectedCumulative.isEmpty()) return 0.0
        val total = projectedCumulative[projectedCumulative.size - 1]
        if (total <= 0) return 0.0
        val d = min(max(atDistance, 0.0), length)
        val i = segmentIndex(d)
        val span = cumulative[i + 1] - cumulative[i]
        val t = if (span > 0) (d - cumulative[i]) / span else 0.0
        val projected = projectedCumulative[i] + t * (projectedCumulative[i + 1] - projectedCumulative[i])
        return min(max(projected / total, 0.0), 1.0)
    }

    /** The vertices between two distances along the route, with interpolated end points. */
    fun slice(from: Double, to: Double): List<Coordinate> {
        if (coordinates.size <= 1 || to <= from) return emptyList()
        val a = max(from, 0.0)
        val b = min(to, length)
        if (b <= a) return emptyList()
        val result = mutableListOf(coordinate(a))
        for (index in cumulative.indices) {
            val d = cumulative[index]
            if (d > a && d < b) result += coordinates[index]
        }
        result += coordinate(b)
        return result
    }

    // --- Projection ---

    /** A location projected onto the route. */
    data class Projection(
        /** The closest point on the route. */
        val coordinate: Coordinate,
        /** Metres from the route start to [coordinate]. */
        val distanceAlong: Double,
        /** Metres between the projected location and the route. */
        val distanceFromRoute: Double,
        /** Index of the segment the point lies on. */
        val segmentIndex: Int,
        /** Bearing of that segment, degrees clockwise from north. */
        val segmentBearing: Double,
    )

    /**
     * Projects [location] onto the closest segment of the route.
     *
     * @param range restricts the search to segments overlapping this span of distances along the
     *   route. Navigation searches a window around the last known position so a route that
     *   doubles back on the same road snaps to the right pass.
     * @param course the device's direction of travel. Segments pointing the opposite way (more
     *   than 100 degrees off) are penalised, which disambiguates the two directions of a road.
     */
    fun project(
        location: Coordinate,
        range: ClosedFloatingPointRange<Double>? = null,
        course: Double? = null,
    ): Projection? {
        if (coordinates.size <= 1) return null
        val first: Int
        val last: Int
        if (range != null) {
            first = segmentIndex(range.start)
            last = segmentIndex(range.endInclusive)
        } else {
            first = 0
            last = coordinates.size - 2
        }
        if (first > last) return null

        // Local equirectangular frame centred on the location: metres east (x) / north (y).
        val metresPerDegree = EARTH_RADIUS * PI / 180
        val cosLat = cos(location.latitude * PI / 180)
        fun localX(c: Coordinate) = (c.longitude - location.longitude) * metresPerDegree * cosLat
        fun localY(c: Coordinate) = (c.latitude - location.latitude) * metresPerDegree

        var best: Projection? = null
        var bestScore = Double.POSITIVE_INFINITY
        for (i in first..last) {
            val ax = localX(coordinates[i])
            val ay = localY(coordinates[i])
            val bx = localX(coordinates[i + 1])
            val by = localY(coordinates[i + 1])
            val dx = bx - ax
            val dy = by - ay
            val lengthSquared = dx * dx + dy * dy
            var t = if (lengthSquared > 0) -(ax * dx + ay * dy) / lengthSquared else 0.0
            t = min(max(t, 0.0), 1.0)
            val px = ax + t * dx
            val py = ay + t * dy
            val distance = hypot(px, py)
            val segmentBearing = bearing(coordinates[i], coordinates[i + 1])
            var score = distance
            if (course != null && angleDifference(course, segmentBearing) > 100) score += 30
            if (score < bestScore) {
                bestScore = score
                val along = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                best = Projection(
                    coordinate = interpolate(coordinates[i], coordinates[i + 1], t),
                    distanceAlong = along,
                    distanceFromRoute = distance,
                    segmentIndex = i,
                    segmentBearing = segmentBearing,
                )
            }
        }
        return best
    }

    /** A polyline vertex: its index in [coordinates] and its distance along the route. */
    data class Vertex(val index: Int, val distance: Double)

    /**
     * The vertex closest to [near] metres along the route, if one lies within [tolerance] metres.
     * Turns happen at vertices, so maneuver points snap to them.
     */
    fun vertex(near: Double, tolerance: Double): Vertex? {
        if (cumulative.isEmpty()) return null
        // The first vertex at or beyond `near`.
        var low = 0
        var high = cumulative.size - 1
        while (low < high) {
            val mid = (low + high) / 2
            if (cumulative[mid] < near) low = mid + 1 else high = mid
        }
        var bestIndex = low
        if (low > 0 && abs(cumulative[low - 1] - near) < abs(cumulative[low] - near)) bestIndex = low - 1
        val gap = abs(cumulative[bestIndex] - near)
        return if (gap <= tolerance) Vertex(bestIndex, cumulative[bestIndex]) else null
    }

    companion object {
        const val EARTH_RADIUS = 6_371_008.8

        /** Great-circle (haversine) distance in metres. */
        fun distance(a: Coordinate, b: Coordinate): Double {
            val lat1 = a.latitude * PI / 180
            val lat2 = b.latitude * PI / 180
            val dLat = lat2 - lat1
            val dLng = (b.longitude - a.longitude) * PI / 180
            val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
            return 2 * EARTH_RADIUS * asin(min(1.0, sqrt(h)))
        }

        /** Initial bearing from [a] to [b], degrees clockwise from north in 0 until 360. */
        fun bearing(a: Coordinate, b: Coordinate): Double {
            val lat1 = a.latitude * PI / 180
            val lat2 = b.latitude * PI / 180
            val dLng = (b.longitude - a.longitude) * PI / 180
            val y = sin(dLng) * cos(lat2)
            val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
            return normalized(atan2(y, x) * 180 / PI)
        }

        /** Absolute difference between two bearings, 0..180 degrees. */
        fun angleDifference(a: Double, b: Double): Double {
            val diff = abs(normalized(a) - normalized(b))
            return if (diff > 180) 360 - diff else diff
        }

        /** Normalises an angle into 0 until 360 (Kotlin `%` on Double has Swift's `truncatingRemainder` sign rule). */
        fun normalized(degrees: Double): Double {
            val r = degrees % 360.0
            return if (r < 0) r + 360 else r
        }

        /** Linear interpolation between two coordinates, accurate at route-segment scale. */
        fun interpolate(a: Coordinate, b: Coordinate, t: Double): Coordinate = Coordinate(
            latitude = a.latitude + (b.latitude - a.latitude) * t,
            longitude = a.longitude + (b.longitude - a.longitude) * t,
        )

        private fun mercator(c: Coordinate): Pair<Double, Double> {
            val lat = min(max(c.latitude, -85.05112878), 85.05112878) * PI / 180
            return Pair(c.longitude * PI / 180, ln(tan(PI / 4 + lat / 2)))
        }
    }
}
