//
//  Polyline.kt
//  YarrowMapSDK
//
//  Polyline model and its internal MapLibre line-layer rendering. Supports optional casing, dash
//  patterns, and opacity. Layers can be inserted below given layer ids so point annotations render
//  above the line.
//

package uz.yarrow.map_sdk.map.annotations

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.map.toPoint
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.colorFromHex

// MARK: - Polyline
data class Polyline(
    val id: String,
    val coordinates: List<Coordinate>,
    /** Hex, e.g. "#FE6D00". */
    val color: String = "#FE6D00",
    val width: Double = 5.0,
    /** Line opacity 0…1. */
    val opacity: Double = 1.0,
    /** Dash pattern in multiples of the line width (e.g. `[2, 1]`). `null` draws a solid line. */
    val dashPattern: List<Double>? = null,
    /** Optional casing rendered beneath the main line. `null` draws no casing. */
    val casing: Casing? = null,
    /** Draws small white arrows along the line pointing in coordinate order (one-way streets, flows). */
    val directionArrows: Boolean = false,
) {
    /** Casing style. `extraWidth` is added on each side, so the casing is `width + extraWidth * 2` wide. */
    data class Casing(
        val color: String = "#FFFFFF",
        val extraWidth: Double = 2.0,
    )
}

// MARK: - Rendering
internal fun renderPolyline(style: Style?, polyline: Polyline, belowLayerIds: List<String> = emptyList()) {
    val s = style ?: return
    if (polyline.coordinates.isEmpty()) return

    val sourceId = AnnotationId.lineSource(polyline.id)
    val layerId = AnnotationId.lineLayer(polyline.id)
    val casingId = AnnotationId.lineCasing(polyline.id)

    // Replace if it already exists — via removePolylineArtifacts so the arrows layer and image are
    // torn down too; a stale layer would keep the source alive and make the re-add throw.
    removePolylineArtifacts(s, polyline.id)

    val feature = Feature.fromGeometry(
        LineString.fromLngLats(polyline.coordinates.map { it.toPoint() })
    ).apply { addStringProperty(FeatureProp.ID, polyline.id) }
    s.addSource(GeoJsonSource(sourceId, feature))

    val anchor = belowLayerIds.firstOrNull { s.getLayer(it) != null }

    polyline.casing?.let { casing ->
        val casingLayer = LineLayer(casingId, sourceId).withProperties(
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineColor(colorFromHex(casing.color)),
            PropertyFactory.lineWidth((polyline.width + casing.extraWidth * 2).toFloat()),
            PropertyFactory.lineOpacity(polyline.opacity.toFloat()),
        )
        if (anchor != null) s.addLayerBelow(casingLayer, anchor) else s.addLayer(casingLayer)
    }

    val layer = LineLayer(layerId, sourceId).withProperties(
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        PropertyFactory.lineColor(colorFromHex(polyline.color)),
        PropertyFactory.lineWidth(polyline.width.toFloat()),
        PropertyFactory.lineOpacity(polyline.opacity.toFloat()),
    )
    polyline.dashPattern?.takeIf { it.isNotEmpty() }?.let { dash ->
        layer.setProperties(PropertyFactory.lineDasharray(dash.map { it.toFloat() }.toTypedArray()))
    }
    if (anchor != null) s.addLayerBelow(layer, anchor) else s.addLayer(layer)

    if (polyline.directionArrows) {
        val arrowImage = AnnotationId.lineArrowImage(polyline.id)
        s.addImage(arrowImage, arrowBitmap())
        val arrows = SymbolLayer(AnnotationId.lineArrows(polyline.id), sourceId).withProperties(
            PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
            PropertyFactory.symbolSpacing(60f),
            PropertyFactory.iconImage(arrowImage),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
        )
        if (anchor != null) s.addLayerBelow(arrows, anchor) else s.addLayer(arrows)
    }
}

internal fun removePolylineArtifacts(style: Style?, id: String) {
    removeLayersAndSource(
        style, AnnotationId.lineSource(id),
        listOf(AnnotationId.lineLayer(id), AnnotationId.lineCasing(id), AnnotationId.lineArrows(id)),
    )
    runCatching { style?.removeImage(AnnotationId.lineArrowImage(id)) }
}

/** A small white right-pointing chevron; symbol placement rotates it along the line direction. */
private fun arrowBitmap(size: Int = 18): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = size * 0.22f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val path = Path().apply {
        moveTo(size * 0.30f, size * 0.20f)
        lineTo(size * 0.72f, size * 0.50f)
        lineTo(size * 0.30f, size * 0.80f)
    }
    canvas.drawPath(path, paint)
    return bitmap
}
