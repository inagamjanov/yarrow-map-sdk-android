//
//  Heatmap.kt
//  YarrowMapSDK
//
//  A density heatmap over a set of (optionally weighted) points, rendered with MapLibre's heatmap
//  layer and its default blue→red density ramp.
//

package uz.yarrow.map_sdk.map.annotations

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.android.style.sources.GeoJsonSource
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.map.toPoint
import uz.yarrow.map_sdk.model.Coordinate

// MARK: - Heatmap
data class Heatmap(
    val id: String,
    val points: List<Point>,
    /** Influence radius of each point, in screen pixels. */
    val radius: Double = 30.0,
    /** Global intensity multiplier (turn up for sparse data). */
    val intensity: Double = 1.0,
    val opacity: Double = 0.8,
) {
    /** A single heatmap sample; [weight] scales its contribution (1.0 = normal). */
    data class Point(val coordinate: Coordinate, val weight: Double = 1.0)

    companion object {
        /** Convenience for unweighted points. */
        fun fromCoordinates(
            id: String,
            coordinates: List<Coordinate>,
            radius: Double = 30.0,
            intensity: Double = 1.0,
            opacity: Double = 0.8,
        ): Heatmap = Heatmap(id, coordinates.map { Point(it) }, radius, intensity, opacity)
    }
}

// MARK: - Rendering
internal fun renderHeatmap(style: Style?, heatmap: Heatmap) {
    val s = style ?: return

    removeHeatmapArtifacts(s, heatmap.id)

    val features = heatmap.points.map { point ->
        Feature.fromGeometry(point.coordinate.toPoint()).apply {
            addNumberProperty(HEATMAP_WEIGHT_PROP, point.weight)
        }
    }
    s.addSource(GeoJsonSource(AnnotationId.heatmapSource(heatmap.id), FeatureCollection.fromFeatures(features)))

    val layer = HeatmapLayer(AnnotationId.heatmapLayer(heatmap.id), AnnotationId.heatmapSource(heatmap.id))
        .withProperties(
            PropertyFactory.heatmapRadius(heatmap.radius.toFloat()),
            PropertyFactory.heatmapIntensity(heatmap.intensity.toFloat()),
            PropertyFactory.heatmapOpacity(heatmap.opacity.toFloat()),
            PropertyFactory.heatmapWeight(Expression.get(HEATMAP_WEIGHT_PROP)),
        )
    s.addLayer(layer)
}

internal fun removeHeatmapArtifacts(style: Style?, id: String) {
    removeLayersAndSource(style, AnnotationId.heatmapSource(id), listOf(AnnotationId.heatmapLayer(id)))
}
