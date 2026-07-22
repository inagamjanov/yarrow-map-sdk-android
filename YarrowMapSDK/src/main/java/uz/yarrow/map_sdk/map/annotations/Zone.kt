//
//  Zone.kt
//  YarrowMapSDK
//
//  A named, styled area on the map: service areas, park zones, delivery districts, or restricted
//  no-go regions. Also answers geometry questions for business rules (contains / intersects).
//

package uz.yarrow.map_sdk.map.annotations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import uz.yarrow.map_sdk.map.makePolygonFeature
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.map.toPoint
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.support.colorFromHex
import kotlin.math.max
import kotlin.math.min

/**
 * A named, styled area drawn on the map. Build one from the coordinates of its outline (three or
 * more) via [Zone.invoke], or as a circle via the center/radius overload. Both return `null` for
 * degenerate input. Zones answer geometry questions for business rules: [contains] reports whether a
 * point lies inside, [intersects] whether a path or route crosses the area.
 */
class Zone private constructor(
    /** Unique identifier. Adding another zone with the same id replaces this one. */
    val id: String,
    /** The outline of the area, in drawing order. Always contains at least 3 points. */
    val coordinates: List<Coordinate>,
    /** Rings cut out of the fill (holes). Rings with fewer than 3 points are ignored. */
    val holes: List<List<Coordinate>>,
    /** Optional label rendered at the center of the area. */
    val name: String?,
    val style: Style,
) {

    /** Visual appearance of a zone. Colors are hex strings, e.g. `"#2E7D32"`. */
    data class Style(
        val fillColor: String = "#FE6D00",
        val borderColor: String = "#FE6D00",
        val opacity: Double = 0.3,
        /** Fills the area with diagonal stripes instead of a solid color. */
        val hatched: Boolean = false,
        /** Draws the outline dashed instead of solid. */
        val dashedBorder: Boolean = false,
    ) {
        companion object {
            /** Solid orange fill with a solid border — a neutral default for service areas. */
            val STANDARD = Style()

            /** Red diagonal hatching with a dashed border — the conventional look for no-go areas. */
            val RESTRICTED = Style(
                fillColor = "#E53935", borderColor = "#E53935",
                opacity = 0.55, hatched = true, dashedBorder = true,
            )
        }
    }

    /** The point the label is rendered at — the centroid of the outline. */
    val center: Coordinate
        get() = Coordinate(
            latitude = coordinates.sumOf { it.latitude } / coordinates.size,
            longitude = coordinates.sumOf { it.longitude } / coordinates.size,
        )

    // MARK: Geometry

    /** Whether a coordinate lies inside the zone. Points inside a hole do not count. */
    fun contains(coordinate: Coordinate): Boolean {
        if (!GeoMath.pointInRing(coordinate, coordinates)) return false
        return holes.none { GeoMath.pointInRing(coordinate, it) }
    }

    /** Whether a path enters or crosses the zone. */
    fun intersects(path: List<Coordinate>): Boolean {
        if (path.isEmpty()) return false
        if (path.any { contains(it) }) return true
        // A path can also clip the area between two outside points, so every path segment is tested
        // against every ring edge (outline and holes). Rings are treated as closed.
        val rings = (listOf(coordinates) + holes).filter { it.size >= 3 }
        for (i in 0 until path.size - 1) {
            for (ring in rings) {
                for (j in ring.indices) {
                    if (GeoMath.segmentsIntersect(path[i], path[i + 1], ring[j], ring[(j + 1) % ring.size])) {
                        return true
                    }
                }
            }
        }
        return false
    }

    /** Whether any leg of a route passes through the zone. */
    fun intersects(route: Route): Boolean = route.legs.any { intersects(it.coordinates) }

    companion object {
        private const val LOG_TAG = "YarrowSDK-Zone"

        /**
         * Creates a zone from the coordinates of its outline. Returns `null` when [coordinates] has
         * fewer than 3 points — an area needs at least a triangle.
         */
        operator fun invoke(
            id: String,
            coordinates: List<Coordinate>,
            name: String? = null,
            style: Style = Style.STANDARD,
            holes: List<List<Coordinate>> = emptyList(),
        ): Zone? {
            if (coordinates.size < 3) {
                Log.e(LOG_TAG, "'$id' needs at least 3 coordinates, got ${coordinates.size}")
                return null
            }
            return Zone(id, coordinates, holes, name, style)
        }

        /** Creates a circular zone around a center point. Returns `null` when [radius] is not positive. */
        operator fun invoke(
            id: String,
            center: Coordinate,
            radius: Double,
            name: String? = null,
            style: Style = Style.STANDARD,
        ): Zone? {
            if (radius <= 0) {
                Log.e(LOG_TAG, "'$id' needs a positive radius")
                return null
            }
            return Zone(id, Circle.ring(center, radius), emptyList(), name, style)
        }
    }
}

// MARK: - Geometry helpers
internal object GeoMath {

    /** Ray-casting point-in-polygon test (even-odd rule) on raw lat/lng values. */
    fun pointInRing(point: Coordinate, ring: List<Coordinate>): Boolean {
        if (ring.size < 3) return false
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.latitude > point.latitude) != (b.latitude > point.latitude)) {
                val slope = (b.longitude - a.longitude) * (point.latitude - a.latitude) /
                    (b.latitude - a.latitude) + a.longitude
                if (point.longitude < slope) inside = !inside
            }
            j = i
        }
        return inside
    }

    /** Result of projecting a point onto a segment: distance in meters and position `t` ∈ 0…1. */
    data class SegmentProjection(val distanceMeters: Double, val t: Double)

    /**
     * Projects [p] onto the segment [a]–[b] using a local equirectangular approximation (accurate
     * at map scale). Returns the perpendicular distance and the normalized position along the segment.
     */
    fun projectOnSegment(p: Coordinate, a: Coordinate, b: Coordinate): SegmentProjection {
        val cosLat = kotlin.math.cos(Math.toRadians(p.latitude))
        val metersPerDegLat = 110_540.0
        val metersPerDegLng = 111_320.0 * cosLat
        val px = (p.longitude - a.longitude) * metersPerDegLng
        val py = (p.latitude - a.latitude) * metersPerDegLat
        val bx = (b.longitude - a.longitude) * metersPerDegLng
        val by = (b.latitude - a.latitude) * metersPerDegLat
        val lengthSq = bx * bx + by * by
        val t = if (lengthSq <= 0.0) 0.0 else ((px * bx + py * by) / lengthSq).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return SegmentProjection(distanceMeters = kotlin.math.sqrt(dx * dx + dy * dy), t = t)
    }

    /** Meters from [point] to the nearest point on [path]. Returns MAX_VALUE for paths with < 2 points. */
    fun distanceToPathMeters(point: Coordinate, path: List<Coordinate>): Double {
        if (path.size < 2) return Double.MAX_VALUE
        var best = Double.MAX_VALUE
        for (i in 0 until path.size - 1) {
            val d = projectOnSegment(point, path[i], path[i + 1]).distanceMeters
            if (d < best) best = d
        }
        return best
    }

    /** Segment intersection via orientation signs. Collinear touching counts as a hit. */
    fun segmentsIntersect(p1: Coordinate, p2: Coordinate, q1: Coordinate, q2: Coordinate): Boolean {
        fun orientation(a: Coordinate, b: Coordinate, c: Coordinate): Double =
            (b.longitude - a.longitude) * (c.latitude - a.latitude) -
                (b.latitude - a.latitude) * (c.longitude - a.longitude)

        fun onSegment(a: Coordinate, b: Coordinate, c: Coordinate): Boolean =
            min(a.latitude, b.latitude) <= c.latitude && c.latitude <= max(a.latitude, b.latitude) &&
                min(a.longitude, b.longitude) <= c.longitude && c.longitude <= max(a.longitude, b.longitude)

        val o1 = orientation(p1, p2, q1)
        val o2 = orientation(p1, p2, q2)
        val o3 = orientation(q1, q2, p1)
        val o4 = orientation(q1, q2, p2)
        if ((o1 > 0) != (o2 > 0) && (o3 > 0) != (o4 > 0) &&
            o1 != 0.0 && o2 != 0.0 && o3 != 0.0 && o4 != 0.0
        ) {
            return true
        }
        if (o1 == 0.0 && onSegment(p1, p2, q1)) return true
        if (o2 == 0.0 && onSegment(p1, p2, q2)) return true
        if (o3 == 0.0 && onSegment(q1, q2, p1)) return true
        if (o4 == 0.0 && onSegment(q1, q2, p2)) return true
        return false
    }
}

// MARK: - Rendering
internal fun renderZone(style: Style?, zone: Zone) {
    val s = style ?: return
    if (zone.coordinates.size < 3) return

    removeZoneArtifacts(s, zone.id)

    val feature = makePolygonFeature(zone.coordinates, zone.holes).apply {
        addStringProperty(FeatureProp.ZONE, zone.id)
    }
    s.addSource(GeoJsonSource(AnnotationId.zoneSource(zone.id), feature))

    val fill = FillLayer(AnnotationId.zoneFill(zone.id), AnnotationId.zoneSource(zone.id))
    if (zone.style.hatched) {
        val patternName = AnnotationId.ZONE_PATTERN_IMAGE + "-" + zone.id
        s.addImage(patternName, hatchPatternBitmap(colorFromHex(zone.style.fillColor)))
        fill.setProperties(
            PropertyFactory.fillPattern(patternName),
            PropertyFactory.fillOpacity(zone.style.opacity.toFloat()),
        )
    } else {
        fill.setProperties(
            PropertyFactory.fillColor(colorFromHex(zone.style.fillColor)),
            PropertyFactory.fillOpacity(zone.style.opacity.toFloat()),
        )
    }
    s.addLayer(fill)

    val border = LineLayer(AnnotationId.zoneStroke(zone.id), AnnotationId.zoneSource(zone.id))
    val borderProps = mutableListOf<PropertyValue<*>>(
        PropertyFactory.lineColor(colorFromHex(zone.style.borderColor)),
        PropertyFactory.lineWidth(2f),
    )
    if (zone.style.dashedBorder) borderProps += PropertyFactory.lineDasharray(arrayOf(2f, 1.5f))
    border.setProperties(*borderProps.toTypedArray())
    s.addLayer(border)

    val name = zone.name
    if (!name.isNullOrEmpty()) {
        val labelFeature = Feature.fromGeometry(zone.center.toPoint()).apply {
            addStringProperty(FeatureProp.ZONE, zone.id)
        }
        s.addSource(GeoJsonSource(AnnotationId.zoneLabelSource(zone.id), labelFeature))
        val label = SymbolLayer(AnnotationId.zoneLabel(zone.id), AnnotationId.zoneLabelSource(zone.id))
            .withProperties(
                PropertyFactory.textField(name),
                PropertyFactory.textColor(colorFromHex(zone.style.borderColor)),
                PropertyFactory.textHaloColor(Color.WHITE),
                PropertyFactory.textHaloWidth(1.4f),
                PropertyFactory.textSize(13f),
            )
        s.addLayer(label)
    }
}

internal fun removeZoneArtifacts(style: Style?, id: String) {
    val s = style ?: return
    removeLayersAndSource(
        s, AnnotationId.zoneSource(id),
        listOf(AnnotationId.zoneFill(id), AnnotationId.zoneStroke(id)),
    )
    removeLayersAndSource(s, AnnotationId.zoneLabelSource(id), listOf(AnnotationId.zoneLabel(id)))
    runCatching { s.removeImage(AnnotationId.ZONE_PATTERN_IMAGE + "-" + id) }
}

/** A seamless 45° stripe tile used as the fill pattern for hatched zones. */
private fun hatchPatternBitmap(color: Int, tile: Int = 12, lineWidth: Float = 3f): Bitmap {
    val bitmap = Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = lineWidth
        strokeCap = Paint.Cap.SQUARE
        style = Paint.Style.STROKE
    }
    val t = tile.toFloat()
    // Slope-1 stripes with period `tile`: the center diagonal plus one phase-shifted line on each
    // side keeps the tile seamless when repeated.
    var offset = -t
    while (offset <= t * 2) {
        canvas.drawLine(offset - t / 2, t + t / 2, offset + t + t / 2, -t / 2, paint)
        offset += t
    }
    return bitmap
}
