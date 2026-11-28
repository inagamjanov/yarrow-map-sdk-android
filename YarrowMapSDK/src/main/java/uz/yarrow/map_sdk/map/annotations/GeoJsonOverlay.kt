// Renders an arbitrary GeoJSON document (geometry, Feature, or FeatureCollection) as a single
// overlay, applying one style across its polygon, line, and point geometry.

package uz.yarrow.map_sdk.map.annotations

import android.graphics.Color
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.sources.GeoJsonSource
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.support.colorFromHex

/** A GeoJSON document rendered on the map as a single styled overlay. */
data class GeoJsonOverlay(
    val id: String,
    /** A GeoJSON string: a geometry, a Feature, or a FeatureCollection. */
    val geoJson: String,
    val style: Style = Style.STANDARD,
) {
    /** An overlay from UTF-8 GeoJSON bytes (a file or a network response body). */
    constructor(id: String, data: ByteArray, style: Style = Style.STANDARD) :
        this(id, String(data, Charsets.UTF_8), style)

    /** The document as UTF-8 bytes. */
    val data: ByteArray
        get() = geoJson.toByteArray(Charsets.UTF_8)

    /** One style for the whole document, split by geometry type. */
    data class Style(
        // Polygons
        val fillColor: String = "#FE6D00",
        val fillOpacity: Double = 0.2,
        // Lines (and polygon outlines)
        val lineColor: String = "#FE6D00",
        val lineWidth: Double = 3.0,
        // Points
        val pointColor: String = "#FE6D00",
        val pointRadius: Double = 5.0,
        /**
         * Data-driven fill: name of a feature property to read (e.g. `"availability"`). When set
         * together with [fillColorMap], each polygon is filled with the color mapped from its
         * property value; unmatched values fall back to [fillColor].
         */
        val fillColorProperty: String? = null,
        /** Property value -> hex color, used when [fillColorProperty] is set. */
        val fillColorMap: Map<String, String> = emptyMap(),
    ) {
        companion object {
            val STANDARD = Style()
        }
    }
}

/** Recognized top-level GeoJSON `type` members. */
private val GEOJSON_TYPES = setOf(
    "FeatureCollection", "Feature",
    "Point", "MultiPoint", "LineString", "MultiLineString",
    "Polygon", "MultiPolygon", "GeometryCollection",
)

/**
 * Parses the overlay's GeoJSON and adds its source and layers to the style. Throws
 * [YarrowError.Decoding] if the data is not valid GeoJSON.
 */
internal fun renderGeoJsonOverlay(style: Style?, overlay: GeoJsonOverlay) {
    val s = style ?: return

    // Fail loudly on malformed or non-GeoJSON input rather than silently rendering nothing.
    // MapLibre's GeoJsonSource(id, String) does not throw for well-formed-but-non-GeoJSON JSON, so
    // the top-level `type` member is validated here to honor the documented Decoding contract.
    val source = try {
        val root = JsonParser.parseString(overlay.geoJson) as? JsonObject
            ?: throw IllegalArgumentException("GeoJSON root must be a JSON object")
        val type = root.get("type")?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("Missing GeoJSON \"type\" member")
        if (type !in GEOJSON_TYPES) throw IllegalArgumentException("Unknown GeoJSON type \"$type\"")
        GeoJsonSource(AnnotationId.geoJsonSource(overlay.id), overlay.geoJson)
    } catch (e: Exception) {
        throw YarrowError.Decoding("Invalid GeoJSON: ${e.message}")
    }

    removeGeoJsonOverlayArtifacts(s, overlay.id)
    s.addSource(source)

    // Uniform fill, or data-driven fill keyed on a feature property (e.g. live availability).
    val fillColorValue: PropertyValue<*> = overlay.style.fillColorProperty
        ?.takeIf { overlay.style.fillColorMap.isNotEmpty() }
        ?.let { property ->
            val stops = overlay.style.fillColorMap
                .map { (value, hex) -> Expression.stop(value, Expression.color(colorFromHex(hex))) }
                .toTypedArray()
            PropertyFactory.fillColor(
                Expression.match(
                    Expression.toString(Expression.get(property)),
                    Expression.color(colorFromHex(overlay.style.fillColor)),
                    *stops,
                )
            )
        }
        ?: PropertyFactory.fillColor(colorFromHex(overlay.style.fillColor))

    s.addLayer(
        FillLayer(AnnotationId.geoJsonFill(overlay.id), AnnotationId.geoJsonSource(overlay.id))
            .withProperties(
                fillColorValue,
                PropertyFactory.fillOpacity(overlay.style.fillOpacity.toFloat()),
            )
    )

    s.addLayer(
        LineLayer(AnnotationId.geoJsonLine(overlay.id), AnnotationId.geoJsonSource(overlay.id))
            .withProperties(
                PropertyFactory.lineColor(colorFromHex(overlay.style.lineColor)),
                PropertyFactory.lineWidth(overlay.style.lineWidth.toFloat()),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            )
    )

    // Restrict to Point geometries; without this predicate the circle layer also draws a circle at
    // every vertex of line and polygon features.
    val points = CircleLayer(AnnotationId.geoJsonCircle(overlay.id), AnnotationId.geoJsonSource(overlay.id))
        .withProperties(
            PropertyFactory.circleColor(colorFromHex(overlay.style.pointColor)),
            PropertyFactory.circleRadius(overlay.style.pointRadius.toFloat()),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(1.5f),
        )
    points.setFilter(Expression.eq(Expression.geometryType(), Expression.literal("Point")))
    s.addLayer(points)
}

internal fun removeGeoJsonOverlayArtifacts(style: Style?, id: String) {
    removeLayersAndSource(
        style, AnnotationId.geoJsonSource(id),
        listOf(AnnotationId.geoJsonFill(id), AnnotationId.geoJsonLine(id), AnnotationId.geoJsonCircle(id)),
    )
}
