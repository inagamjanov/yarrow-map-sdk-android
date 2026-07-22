//
//  RouteTracker.kt
//  YarrowMapSDK
//
//  Progress tracking along a fetched Route: distance covered/remaining, ETA share, the current
//  turn-by-turn step, and off-route detection. Pure logic — feed it location updates and drive your
//  own guidance UI (the building block for lightweight navigation without a full nav engine).
//

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.map.annotations.GeoMath
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteStep

class RouteTracker(
    val route: Route,
    /** Distance from the route line beyond which the position counts as off-route. */
    private val offRouteToleranceMeters: Double = 50.0,
) {

    data class Progress(
        val distanceCoveredMeters: Double,
        val distanceRemainingMeters: Double,
        /** Remaining share of the route's reported duration, in seconds. */
        val durationRemainingSeconds: Double,
        /** 0…1 along the primary leg. */
        val fraction: Double,
        val isOffRoute: Boolean,
        /** The nearest point on the route to the reported location. */
        val nearestPoint: Coordinate,
        /** The active turn-by-turn step, when the route carries directions. */
        val currentStep: RouteStep?,
    )

    private val path: List<Coordinate> = route.primary?.coordinates ?: emptyList()

    /** cumulative[i] = meters from the start to path[i]. */
    private val cumulative: DoubleArray = DoubleArray(path.size).also { cumulative ->
        for (i in 1 until path.size) {
            cumulative[i] = cumulative[i - 1] + path[i - 1].distance(path[i])
        }
    }

    private val totalMeters: Double = if (path.isEmpty()) 0.0 else cumulative.last()
    private val steps: List<RouteStep> = route.directions.firstOrNull()?.steps ?: emptyList()

    /** Total length of the tracked (primary) leg, in meters. */
    val totalDistanceMeters: Double
        get() = totalMeters

    /** Computes progress for a location sample. */
    fun update(location: Coordinate): Progress {
        if (path.size < 2 || totalMeters <= 0.0) {
            return Progress(0.0, 0.0, route.primary?.duration ?: 0.0, 0.0, true, location, null)
        }

        var bestDistance = Double.MAX_VALUE
        var covered = 0.0
        var nearest = path.first()
        for (i in 0 until path.size - 1) {
            val projection = GeoMath.projectOnSegment(location, path[i], path[i + 1])
            if (projection.distanceMeters < bestDistance) {
                bestDistance = projection.distanceMeters
                val segment = cumulative[i + 1] - cumulative[i]
                covered = cumulative[i] + projection.t * segment
                nearest = lerp(path[i], path[i + 1], projection.t)
            }
        }

        val fraction = (covered / totalMeters).coerceIn(0.0, 1.0)
        val remaining = totalMeters - covered
        val duration = route.primary?.duration ?: 0.0
        return Progress(
            distanceCoveredMeters = covered,
            distanceRemainingMeters = remaining,
            durationRemainingSeconds = duration * (1.0 - fraction),
            fraction = fraction,
            isOffRoute = bestDistance > offRouteToleranceMeters,
            nearestPoint = nearest,
            currentStep = stepAt(covered),
        )
    }

    /** The step whose distance window contains [coveredMeters]. */
    private fun stepAt(coveredMeters: Double): RouteStep? {
        if (steps.isEmpty()) return null
        var accumulated = 0.0
        for (step in steps) {
            accumulated += step.distance
            if (coveredMeters <= accumulated) return step
        }
        return steps.last()
    }

    private fun lerp(a: Coordinate, b: Coordinate, t: Double): Coordinate = Coordinate(
        latitude = a.latitude + (b.latitude - a.latitude) * t,
        longitude = a.longitude + (b.longitude - a.longitude) * t,
    )
}
