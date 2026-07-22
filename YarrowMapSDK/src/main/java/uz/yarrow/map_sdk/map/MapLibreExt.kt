//
//  MapLibreExt.kt
//  YarrowMapSDK
//
//  Internal bridges between the SDK's value types and MapLibre-Android geometry, plus shared
//  layer/source teardown. Keeps MapLibre types out of the public API surface.
//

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
