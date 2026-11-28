// Point markers rendered through one shared source and layer set (think MapBox's
// PointAnnotationManager). Per-item icons and titles are data-driven; optional clustering
// collapses nearby markers into count circles.

package uz.yarrow.map_sdk.map.annotations

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import uz.yarrow.map_sdk.map.removeLayersAndSource
import uz.yarrow.map_sdk.map.toPoint
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.colorFromHex
import kotlin.math.roundToInt

data class MarkerGroup(
    val id: String,
    val items: List<Item>,
    /** Default icon for items that don't name one. */
    val icon: Bitmap,
    /** Named icon variants, referenced by [Item.icon]. */
    val icons: Map<String, Bitmap> = emptyMap(),
    val anchor: MarkerAnchor = MarkerAnchor.BOTTOM,
    /** When set, each item's `title` is drawn under its icon in this style. */
    val titleStyle: MarkerLabel? = MarkerLabel(""),
    /** `null` disables clustering; all items render individually. */
    val clustering: Clustering? = Clustering(),
) {
    /**
     * A single marker in the group. `userInfo` is returned in tap callbacks so hosts can associate
     * their own identifiers with each item.
     */
    data class Item(
        val id: String,
        val coordinate: Coordinate,
        /** Title drawn below the icon when the group's `titleStyle` is set; included in tap callbacks. */
        val title: String? = null,
        /** Key into the group's `icons` map; `null` uses the group's default icon. */
        val icon: String? = null,
        val userInfo: Map<String, String> = emptyMap(),
    )

    /**
     * Clustering configuration. Markers within `radius` screen points of each other collapse into a
     * count circle at zoom levels up to `maxZoom`.
     */
    data class Clustering(
        val radius: Double = 50.0,
        val maxZoom: Double = 14.0,
        /** Bubble fill color (hex). */
        val color: String = "#FE6D00",
        /** Count text color (hex). */
        val textColor: String = "#FFFFFF",
    ) {
        companion object {
            val STANDARD = Clustering()
        }
    }
}

internal fun renderMarkerGroup(style: Style?, group: MarkerGroup) {
    val s = style ?: return

    removeMarkerGroupArtifacts(s, group)

    // Register the default icon + variants under group-scoped names.
    val defaultIconName = AnnotationId.groupIcon(group.id, "default")
    s.addImage(defaultIconName, group.icon)
    group.icons.forEach { (name, image) -> s.addImage(AnnotationId.groupIcon(group.id, name), image) }

    val collection = FeatureCollection.fromFeatures(markerGroupFeatures(group))

    val source = if (group.clustering != null) {
        val options = GeoJsonOptions()
            .withCluster(true)
            .withClusterRadius(group.clustering.radius.toInt())
            .withClusterMaxZoom(group.clustering.maxZoom.toInt())
        GeoJsonSource(AnnotationId.groupSource(group.id), collection, options)
    } else {
        GeoJsonSource(AnnotationId.groupSource(group.id), collection)
    }
    s.addSource(source)

    // Unclustered markers.
    val symbols = SymbolLayer(AnnotationId.groupSymbols(group.id), AnnotationId.groupSource(group.id))
    val symbolProps = mutableListOf<PropertyValue<*>>(
        PropertyFactory.iconImage(Expression.get(GroupAttribute.ICON)),
        PropertyFactory.iconAnchor(group.anchor.styleValue),
        PropertyFactory.iconAllowOverlap(true),
    )
    group.titleStyle?.let { titleStyle ->
        symbolProps += PropertyFactory.textField(Expression.get(GroupAttribute.TITLE))
        symbolProps += PropertyFactory.textColor(colorFromHex(titleStyle.textColor))
        symbolProps += PropertyFactory.textHaloColor(colorFromHex(titleStyle.haloColor))
        symbolProps += PropertyFactory.textHaloWidth(1.2f)
        symbolProps += PropertyFactory.textSize(titleStyle.fontSize.toFloat())
        symbolProps += PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP)
        symbolProps += PropertyFactory.textOffset(arrayOf(0f, 0.4f))
        symbolProps += PropertyFactory.textOptional(true)
    }
    symbols.setProperties(*symbolProps.toTypedArray())
    symbols.setFilter(Expression.not(Expression.has("point_count")))
    s.addLayer(symbols)

    val clustering = group.clustering ?: return

    // Cluster circles and count labels.
    val bubbles = CircleLayer(AnnotationId.groupClusters(group.id), AnnotationId.groupSource(group.id))
        .withProperties(
            PropertyFactory.circleColor(colorFromHex(clustering.color)),
            PropertyFactory.circleRadius(18f),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(2f),
        )
    bubbles.setFilter(Expression.has("point_count"))
    s.addLayer(bubbles)

    val counts = SymbolLayer(AnnotationId.groupClusterText(group.id), AnnotationId.groupSource(group.id))
        .withProperties(
            PropertyFactory.textField(Expression.toString(Expression.get("point_count_abbreviated"))),
            PropertyFactory.textColor(colorFromHex(clustering.textColor)),
            PropertyFactory.textSize(13f),
            // Allow overlap so text collision detection doesn't hide counts over dense clusters.
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true),
        )
    counts.setFilter(Expression.has("point_count"))
    s.addLayer(counts)
}

/**
 * One feature per item. The resolved icon name is stored as a feature attribute so a single symbol
 * layer renders all icon variants. Also used to move an item while it is dragged
 * (YarrowMapController+MarkerDrag.kt), without re-registering the icons.
 */
internal fun markerGroupFeatures(group: MarkerGroup): List<Feature> {
    val defaultIconName = AnnotationId.groupIcon(group.id, "default")
    return group.items.map { item ->
        // Icon keys that don't match a registered variant fall back to the group default rather
        // than rendering nothing.
        val iconName = if (item.icon != null && group.icons.containsKey(item.icon)) {
            AnnotationId.groupIcon(group.id, item.icon)
        } else {
            defaultIconName
        }
        Feature.fromGeometry(item.coordinate.toPoint()).apply {
            addStringProperty(GroupAttribute.GROUP, group.id)
            addStringProperty(GroupAttribute.ITEM, item.id)
            addStringProperty(GroupAttribute.ICON, iconName)
            addStringProperty(GroupAttribute.TITLE, item.title ?: "")
        }
    }
}

/** The group with one item moved; unchanged when it has no such item. */
internal fun MarkerGroup.movingItem(itemId: String, to: Coordinate): MarkerGroup {
    if (items.none { it.id == itemId }) return this
    return copy(items = items.map { if (it.id == itemId) it.copy(coordinate = to) else it })
}

internal fun removeMarkerGroupArtifacts(style: Style?, group: MarkerGroup) {
    val s = style ?: return
    removeLayersAndSource(
        s, AnnotationId.groupSource(group.id),
        listOf(
            AnnotationId.groupSymbols(group.id),
            AnnotationId.groupClusters(group.id),
            AnnotationId.groupClusterText(group.id),
        ),
    )
    runCatching { s.removeImage(AnnotationId.groupIcon(group.id, "default")) }
    group.icons.keys.forEach { runCatching { s.removeImage(AnnotationId.groupIcon(group.id, it)) } }
}

/**
 * Default marker image used by `showPlaces` when the host doesn't provide an icon: a 22 dp orange
 * disc with a 3 dp white ring, drawn at runtime at the screen density so no bundled asset is
 * required.
 */
internal fun defaultPoiPinBitmap(diameterDp: Float = 22f): Bitmap {
    val density = Resources.getSystem().displayMetrics.density.takeIf { it > 0f } ?: 1f
    val diameter = (diameterDp * density).roundToInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val radius = diameter / 2f
    paint.color = Color.WHITE
    canvas.drawCircle(radius, radius, radius, paint)
    paint.color = colorFromHex("#FE6D00")
    canvas.drawCircle(radius, radius, radius - 3f * density, paint)
    return bitmap
}
