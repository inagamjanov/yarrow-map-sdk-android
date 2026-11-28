// Bridges between the SDK's value types and MapLibre-Android geometry, plus shared
// layer/source teardown. Keeps MapLibre types out of the public API.

package uz.yarrow.map_sdk.map

import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import uz.yarrow.map_sdk.model.Coordinate

internal fun Coordinate.toLatLng(): LatLng = LatLng(latitude, longitude)

internal fun LatLng.toCoordinate(): Coordinate = Coordinate(latitude, longitude)

internal fun Coordinate.toPoint(): Point = Point.fromLngLat(longitude, latitude)

internal fun Point.toCoordinate(): Coordinate = Coordinate(latitude(), longitude())

/**
 * A screen position in pixels of the map view (x right, y down). A plain value type rather than
 * `android.graphics.PointF`, so the drag logic that uses it runs in JVM unit tests.
 */
internal data class ScreenPoint(val x: Float, val y: Float)

/** Reads a string property from a queried feature, or `null` if absent or not a string. */
internal fun Feature.stringProperty(key: String): String? {
    val element = properties()?.get(key) ?: return null
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
    return element.asString
}

/**
 * Whether a feature was drawn by the SDK (markers, groups, shapes, zones, the ruler, ...): SDK
 * features carry `yarrow-*` properties; base-map tile features and host GeoJSON don't. MapLibre
 * Android returns every feature id as a string, so the id can't tell them apart as it does on iOS.
 */
internal fun Feature.isSdkFeature(): Boolean =
    properties()?.keySet()?.any { it.startsWith("yarrow-") } == true

/** The smallest difference between two angles in degrees, 0..180. */
internal fun angleDifference(a: Double, b: Double): Double {
    val normalizedA = (a % 360.0).let { if (it < 0) it + 360.0 else it }
    val normalizedB = (b % 360.0).let { if (it < 0) it + 360.0 else it }
    val difference = kotlin.math.abs(normalizedA - normalizedB)
    return if (difference > 180.0) 360.0 - difference else difference
}

/** Removes the given layers (if present) and then the source, ignoring anything already gone. */
internal fun removeLayersAndSource(style: Style?, sourceId: String, layerIds: List<String>) {
    val s = style ?: return
    for (layerId in layerIds) runCatching { s.removeLayer(layerId) }
    runCatching { s.removeSource(sourceId) }
}

/** A closed ring of points (first point repeated at the end) for GeoJSON polygon geometry. */
internal fun closedRing(coordinates: List<Coordinate>): List<Point> {
    if (coordinates.isEmpty()) return emptyList()
    val points = coordinates.map { it.toPoint() }.toMutableList()
    val first = points.first()
    val last = points.last()
    if (first.latitude() != last.latitude() || first.longitude() != last.longitude()) {
        points.add(first)
    }
    return points
}

/** Builds a polygon feature with an outer ring and optional holes (rings with < 3 points dropped). */
internal fun makePolygonFeature(outer: List<Coordinate>, holes: List<List<Coordinate>>): Feature {
    val rings = mutableListOf(closedRing(outer))
    holes.filter { it.size >= 3 }.forEach { rings.add(closedRing(it)) }
    return Feature.fromGeometry(Polygon.fromLngLats(rings))
}
