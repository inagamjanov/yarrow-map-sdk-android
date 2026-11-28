// Marker model and its MapLibre symbol-layer rendering. The public API only exposes Bitmap and
// MarkerAnchor, never MapLibre types. Re-adding an existing id updates the marker in place.

package uz.yarrow.map_sdk.map.annotations

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import uz.yarrow.map_sdk.map.toPoint
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.colorFromHex
import kotlin.math.max
import kotlin.math.pow

data class Marker(
    val id: String,
    val image: Bitmap,
    val coordinate: Coordinate,
    val rotation: Float = 0f,
    val anchor: MarkerAnchor = MarkerAnchor.CENTER,
    val rotatesWithMap: Boolean = false,
    val allowsOverlap: Boolean = true,
    /** Optional text label rendered beneath the marker icon. */
    val label: MarkerLabel? = null,
    /**
     * Grow the marker from its anchor point when it is first added. Applies to the initial add only;
     * moves and style-switch restores render at full size.
     */
    val popIn: Boolean = false,
    /**
     * Long-press the marker to pick it up, drag to move, release to drop (pickup-pin adjustment).
     * The same as `YarrowMapController.setMarkerDraggable(id, true)` for as long as this marker is
     * on the map. Drag events are delivered through `YarrowMapController.onMarkerDrag`.
     */
    val draggable: Boolean = false,
)

/** A marker's text label. The halo keeps the text legible over any base map. */
data class MarkerLabel(
    val text: String,
    val textColor: String = "#1A1A1A",
    val haloColor: String = "#FFFFFF",
    val fontSize: Double = 12.0,
)

enum class MarkerAnchor {
    CENTER, TOP, BOTTOM, LEFT, RIGHT, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT;

    /** The MapLibre style `icon-anchor` string this anchor maps to. */
    internal val styleValue: String
        get() = when (this) {
            CENTER -> "center"
            TOP -> "top"
            BOTTOM -> "bottom"
            LEFT -> "left"
            RIGHT -> "right"
            TOP_LEFT -> "top-left"
            TOP_RIGHT -> "top-right"
            BOTTOM_LEFT -> "bottom-left"
            BOTTOM_RIGHT -> "bottom-right"
        }
}

internal fun renderMarker(style: Style?, marker: Marker) {
    val s = style ?: return
    val sourceId = AnnotationId.markerSource(marker.id)
    val layerId = AnnotationId.markerLayer(marker.id)

    s.addImage(AnnotationId.markerImage(marker.id), marker.image)

    val feature = Feature.fromGeometry(marker.coordinate.toPoint()).apply {
        addStringProperty(FeatureProp.ID, marker.id)
    }

    // If the source already exists, update the marker in place.
    val existing = s.getSourceAs<GeoJsonSource>(sourceId)
    if (existing != null) {
        existing.setGeoJson(feature)
        (s.getLayer(layerId) as? SymbolLayer)?.let { applyMarkerProperties(marker, it) }
        return
    }

    s.addSource(GeoJsonSource(sourceId, feature))
    val layer = SymbolLayer(layerId, sourceId)
    applyMarkerProperties(marker, layer)
    if (marker.popIn) layer.setProperties(PropertyFactory.iconSize(0.01f))
    s.addLayer(layer)

    if (marker.popIn) popInMarker(s, layerId)
}

/**
 * Grows a newly added marker from its anchor to full size (~0.26 s, ease-out-back). MapLibre has no
 * built-in layer-add animation, so the icon scale is stepped manually on the main thread. A step
 * that fires after a style switch finds the old style dead and does nothing. Internal so other
 * symbol layers (the area highlight's name pill) can spring in the same way.
 */
internal fun popInMarker(style: Style, layerId: String) {
    val handler = Handler(Looper.getMainLooper())
    val steps = 13
    val durationMs = 260.0
    for (step in 1..steps) {
        val t = step.toDouble() / steps
        // Ease-out-back: a small overshoot that settles at exactly 1.
        val c1 = 1.70158
        val c3 = c1 + 1
        val scale = 1 + c3 * (t - 1).pow(3.0) + c1 * (t - 1).pow(2.0)
        handler.postDelayed({
            runCatching {
                (style.getLayer(layerId) as? SymbolLayer)
                    ?.setProperties(PropertyFactory.iconSize(max(0.01, scale).toFloat()))
            }
        }, (durationMs * t).toLong())
    }
}

private fun applyMarkerProperties(marker: Marker, layer: SymbolLayer) {
    val props = mutableListOf<PropertyValue<*>>(
        PropertyFactory.iconImage(AnnotationId.markerImage(marker.id)),
        PropertyFactory.iconSize(1f),
        PropertyFactory.iconRotate(marker.rotation),
        PropertyFactory.iconAnchor(marker.anchor.styleValue),
        PropertyFactory.iconAllowOverlap(marker.allowsOverlap),
        PropertyFactory.iconRotationAlignment(
            if (marker.rotatesWithMap) Property.ICON_ROTATION_ALIGNMENT_MAP
            else Property.ICON_ROTATION_ALIGNMENT_VIEWPORT
        ),
    )
    val label = marker.label
    if (label != null) {
        props += PropertyFactory.textField(label.text)
        props += PropertyFactory.textColor(colorFromHex(label.textColor))
        props += PropertyFactory.textHaloColor(colorFromHex(label.haloColor))
        props += PropertyFactory.textHaloWidth(1.2f)
        props += PropertyFactory.textSize(label.fontSize.toFloat())
        props += PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP)
        props += PropertyFactory.textOffset(arrayOf(0f, 0.8f))
        props += PropertyFactory.textOptional(true)
    } else {
        // In-place updates (same id) reuse the layer; clear any label set by a previous marker.
        props += PropertyFactory.textField("")
    }
    layer.setProperties(*props.toTypedArray())
}

/** The marker at another coordinate, at full size (a moved marker doesn't pop in again). */
internal fun Marker.moved(to: Coordinate): Marker = copy(coordinate = to, popIn = false)

/** Removes a marker's layer, source, and registered style image. */
internal fun removeMarkerArtifacts(style: Style?, id: String) {
    removeLayersAndSourceForMarker(style, id)
}

private fun removeLayersAndSourceForMarker(style: Style?, id: String) {
    val s = style ?: return
    runCatching { s.removeLayer(AnnotationId.markerLayer(id)) }
    runCatching { s.removeSource(AnnotationId.markerSource(id)) }
    runCatching { s.removeImage(AnnotationId.markerImage(id)) }
}
