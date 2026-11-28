// Central naming so the controller adds and removes the exact same source/layer ids, plus the
// feature-property keys tap dispatch uses to tell SDK annotations apart from base-style features.

package uz.yarrow.map_sdk.map.annotations

internal object AnnotationId {
    fun markerSource(id: String) = "yarrow-marker-src-$id"
    fun markerLayer(id: String) = "yarrow-marker-lyr-$id"

    /** Marker style-image name, namespaced so a marker id cannot collide with a base-style sprite. */
    fun markerImage(id: String) = "yarrow-marker-img-$id"

    fun lineSource(id: String) = "yarrow-line-src-$id"
    fun lineLayer(id: String) = "yarrow-line-lyr-$id"
    fun lineCasing(id: String) = "yarrow-line-casing-$id"

    fun polygonSource(id: String) = "yarrow-poly-src-$id"
    fun polygonFill(id: String) = "yarrow-poly-fill-$id"
    fun polygonStroke(id: String) = "yarrow-poly-stroke-$id"

    /** Circles render through the polygon pipeline under this prefix so a Circle and a Polygon
     *  with the same public id never collide. */
    const val CIRCLE_PREFIX = "yarrow-circle-"

    /** Route legs use a separate polyline namespace for the same reason. */
    const val ROUTE_LINE_PREFIX = "yarrow-route-line-"

    /** The markers `drawRoute` puts at the ends of the highlighted leg. */
    const val ROUTE_ORIGIN_MARKER = "yarrow-route-origin"
    const val ROUTE_DESTINATION_MARKER = "yarrow-route-destination"

    /** Prefix of the numbered stop markers `drawRoute` puts on a multi-stop route. */
    const val ROUTE_STOP_MARKER_PREFIX = "yarrow-route-stop-"

    /** The numbered marker `drawRoute` puts at intermediate stop [number] (1-based). */
    fun routeStopMarker(number: Int) = "$ROUTE_STOP_MARKER_PREFIX$number"

    fun groupSource(id: String) = "yarrow-group-src-$id"
    fun groupSymbols(id: String) = "yarrow-group-sym-$id"
    fun groupClusters(id: String) = "yarrow-group-cluster-$id"
    fun groupClusterText(id: String) = "yarrow-group-count-$id"
    fun groupIcon(groupId: String, name: String) = "yarrow-group-icon-$groupId-$name"

    fun zoneSource(id: String) = "yarrow-zone-src-$id"
    fun zoneFill(id: String) = "yarrow-zone-fill-$id"
    fun zoneStroke(id: String) = "yarrow-zone-stroke-$id"
    fun zoneLabel(id: String) = "yarrow-zone-label-$id"
    fun zoneLabelSource(id: String) = "yarrow-zone-label-src-$id"

    /** Base name for zone hatch-pattern images (each hatched zone registers its own tint). */
    const val ZONE_PATTERN_IMAGE = "yarrow-zone-hatch"

    fun geoJsonSource(id: String) = "yarrow-geojson-src-$id"
    fun geoJsonFill(id: String) = "yarrow-geojson-fill-$id"
    fun geoJsonLine(id: String) = "yarrow-geojson-line-$id"
    fun geoJsonCircle(id: String) = "yarrow-geojson-circle-$id"

    fun heatmapSource(id: String) = "yarrow-heat-src-$id"
    fun heatmapLayer(id: String) = "yarrow-heat-lyr-$id"

    fun imageSource(id: String) = "yarrow-img-src-$id"
    fun imageLayer(id: String) = "yarrow-img-lyr-$id"

    fun rasterSource(id: String) = "yarrow-raster-src-$id"
    fun rasterLayer(id: String) = "yarrow-raster-lyr-$id"

    /** Direction-arrow symbols rendered along a polyline. */
    fun lineArrows(id: String) = "yarrow-line-arrows-$id"
    fun lineArrowImage(id: String) = "yarrow-line-arrow-img-$id"

    /** Reserved marker id used by the controller's built-in callout bubble. */
    const val CALLOUT_MARKER = "yarrow-callout"

    /** Reserved marker id used by track playback. */
    const val TRACK_MARKER = "yarrow-track-puck"
}

/** Feature-property key carrying a heatmap point's weight. */
internal const val HEATMAP_WEIGHT_PROP = "yarrow-weight"

/** Feature-property keys carried by SDK annotation features for tap resolution. */
internal object FeatureProp {
    /** Markers, polylines, polygons and circles carry their public id here. */
    const val ID = "yarrow-id"

    /** Zone fill/label features carry their zone id here. */
    const val ZONE = "yarrow-zone"
}

/** Marker-group feature attribute keys. */
internal object GroupAttribute {
    const val GROUP = "yarrow-group"
    const val ITEM = "yarrow-item"
    const val ICON = "yarrow-icon"
    const val TITLE = "yarrow-title"
}
