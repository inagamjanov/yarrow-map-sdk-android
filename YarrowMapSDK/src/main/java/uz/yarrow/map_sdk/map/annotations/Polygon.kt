//
//  Polygon.kt
//  YarrowMapSDK
//
//  Polygon annotation model and its MapLibre fill/stroke rendering. Supports interior rings (holes)
//  and reports taps through `YarrowMapController.onPolygonTap`.
//

package uz.yarrow.map_sdk.map.annotations

import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import uz.yarrow.map_sdk.map.makePolygonFeature
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.colorFromHex

// MARK: - Polygon
/** A filled polygon overlay with an optional stroke. */
data class Polygon(
    val id: String,
    val coordinates: List<Coordinate>,
    val fillColor: String = "#FE6D00",
    val strokeColor: String? = "#FE6D00",
    val strokeWidth: Double = 2.0,
    val opacity: Double = 0.2,
    /** Interior rings subtracted from the fill (holes). Each ring requires at least 3 coordinates. */
    val interiorRings: List<List<Coordinate>> = emptyList(),
)

// MARK: - Rendering
internal fun renderPolygon(style: Style?, polygon: Polygon) {
    val s = style ?: return
    if (polygon.coordinates.size < 3) return

    val sourceId = AnnotationId.polygonSource(polygon.id)
    val fillId = AnnotationId.polygonFill(polygon.id)
    val strokeId = AnnotationId.polygonStroke(polygon.id)

    removeLayersAndSource(s, sourceId, listOf(fillId, strokeId))

    val feature = makePolygonFeature(polygon.coordinates, polygon.interiorRings).apply {
        addStringProperty(FeatureProp.ID, polygon.id)
    }
    s.addSource(GeoJsonSource(sourceId, feature))

    s.addLayer(
        FillLayer(fillId, sourceId).withProperties(
            PropertyFactory.fillColor(colorFromHex(polygon.fillColor)),
            PropertyFactory.fillOpacity(polygon.opacity.toFloat()),
        )
    )

    polygon.strokeColor?.let { strokeColor ->
        s.addLayer(
            LineLayer(strokeId, sourceId).withProperties(
                PropertyFactory.lineColor(colorFromHex(strokeColor)),
                PropertyFactory.lineWidth(polygon.strokeWidth.toFloat()),
                PropertyFactory.lineOpacity(1f),
            )
        )
    }
}

internal fun removePolygonArtifacts(style: Style?, id: String) {
    removeLayersAndSource(
        style, AnnotationId.polygonSource(id),
        listOf(AnnotationId.polygonFill(id), AnnotationId.polygonStroke(id)),
    )
}
