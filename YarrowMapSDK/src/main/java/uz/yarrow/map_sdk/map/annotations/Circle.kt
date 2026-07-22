//
//  Circle.kt
//  YarrowMapSDK
//
//  A circular overlay with a radius in metres. Rendered as a geodesic polygon so the radius stays
//  accurate at every latitude and zoom, unlike a screen-point circle layer.
//

package uz.yarrow.map_sdk.map.annotations

import uz.yarrow.map_sdk.model.Coordinate

// MARK: - Circle
data class Circle(
    val id: String,
    val center: Coordinate,
    /** Radius in metres. */
    val radius: Double,
    val fillColor: String = "#FE6D00",
    val strokeColor: String? = "#FE6D00",
    val strokeWidth: Double = 2.0,
    val opacity: Double = 0.2,
) {
    /** The circle's outline as a closed polygon ring. */
    val ring: List<Coordinate>
        get() = ring(center, radius)

    /**
     * The polygon this circle renders as. The render id is prefixed so a Circle and a Polygon sharing
     * a public id never collide in the style.
     */
    internal val polygon: Polygon
        get() = Polygon(
            id = AnnotationId.CIRCLE_PREFIX + id, coordinates = ring, fillColor = fillColor,
            strokeColor = strokeColor, strokeWidth = strokeWidth, opacity = opacity,
        )

    companion object {
        /** A closed geodesic ring approximating a circle. 72 segments appear round at any zoom. */
        internal fun ring(center: Coordinate, radius: Double, segments: Int = 72): List<Coordinate> {
            if (radius <= 0 || segments < 3) return emptyList()
            val points = (0 until segments).map { i ->
                center.destination(meters = radius, bearing = i * 360.0 / segments)
            }.toMutableList()
            points.firstOrNull()?.let { points.add(it) }
            return points
        }
    }
}
