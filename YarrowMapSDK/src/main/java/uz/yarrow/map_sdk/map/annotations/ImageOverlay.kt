//
//  ImageOverlay.kt
//  YarrowMapSDK
//
//  A ground overlay: a bitmap pinned to four geographic corners (e.g. a parking-lot scheme or a
//  floor plan placed on the map). Rendered with MapLibre's image source + raster layer.
//

package uz.yarrow.map_sdk.map.annotations

import android.graphics.Bitmap
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.ImageSource
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.map.toLatLng
import uz.yarrow.map_sdk.model.BBox
import uz.yarrow.map_sdk.model.Coordinate

// MARK: - ImageOverlay
data class ImageOverlay(
    val id: String,
    val image: Bitmap,
    val topLeft: Coordinate,
    val topRight: Coordinate,
    val bottomRight: Coordinate,
    val bottomLeft: Coordinate,
    val opacity: Double = 1.0,
) {
    companion object {
        /** Places the image axis-aligned over a bounding box. */
        fun fromBounds(id: String, image: Bitmap, bounds: BBox, opacity: Double = 1.0): ImageOverlay =
            ImageOverlay(
                id = id,
                image = image,
                topLeft = Coordinate(bounds.maxLatitude, bounds.minLongitude),
                topRight = Coordinate(bounds.maxLatitude, bounds.maxLongitude),
                bottomRight = Coordinate(bounds.minLatitude, bounds.maxLongitude),
                bottomLeft = Coordinate(bounds.minLatitude, bounds.minLongitude),
                opacity = opacity,
            )
    }
}

// MARK: - Rendering
internal fun renderImageOverlay(style: Style?, overlay: ImageOverlay) {
    val s = style ?: return

    removeImageOverlayArtifacts(s, overlay.id)

    val quad = LatLngQuad(
        overlay.topLeft.toLatLng(),
        overlay.topRight.toLatLng(),
        overlay.bottomRight.toLatLng(),
        overlay.bottomLeft.toLatLng(),
    )
    s.addSource(ImageSource(AnnotationId.imageSource(overlay.id), quad, overlay.image))
    s.addLayer(
        RasterLayer(AnnotationId.imageLayer(overlay.id), AnnotationId.imageSource(overlay.id))
            .withProperties(PropertyFactory.rasterOpacity(overlay.opacity.toFloat()))
    )
}

internal fun removeImageOverlayArtifacts(style: Style?, id: String) {
    removeLayersAndSource(style, AnnotationId.imageSource(id), listOf(AnnotationId.imageLayer(id)))
}
