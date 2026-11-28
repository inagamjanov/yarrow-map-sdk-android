// A ruler on the map: the host collects the points (taps, a dragged crosshair) and the SDK draws the
// measured path (a dashed line over a light casing, a dot at every vertex and, optionally, the
// distance at each vertex) plus the geodesic length to show beside it. Port of the iOS SDK's
// Map/YarrowMapController+Measurement.swift.
//
// The measurement sits over the map's lines, shapes and routes and under the SDK's markers and
// marker groups, so markers a host draws on the vertices (to drag them) stay on top of the path. Once
// drawn, an update only swaps the data of its two sources: it is called on every frame of a dragged
// vertex. Like every annotation it lives in a registry on the controller and is redrawn after a style
// switch.
//
// Lengths are geodesic (Vincenty's inverse formula on the WGS-84 ellipsoid, accurate to well under a
// millimeter at any map distance) rather than the spherical approximation used elsewhere, whose error
// (up to ~0.5 %) would show on a ruler that prints meters.
@file:JvmName("YarrowMapControllerMeasurement")

package uz.yarrow.map_sdk.map

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.map.annotations.AnnotationId
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.support.colorFromHex
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** How `YarrowMapController.setMeasurement` draws a measured path. */
data class MeasurementStyle(
    /** Line and vertex color (hex). */
    val color: String = "#FE6D00",
    /** Line width, in dp. */
    val lineWidth: Double = 3.0,
    /** Dash pattern in multiples of the line width; empty draws a solid line. */
    val dashPattern: List<Double> = listOf(2.0, 1.5),
    /**
     * A solid line under the dashes, [casingWidth] wider on each side, so the dashes read over any
     * base map (satellite included). `null` draws no casing.
     */
    val casingColor: String? = "#FFFFFF",
    val casingWidth: Double = 1.5,
    /** Radius of the vertex dots, in dp; 0 hides them. */
    val vertexRadius: Double = 5.0,
    /** Fill of the dots (hex); their ring uses [color]. */
    val vertexFillColor: String = "#FFFFFF",
    val vertexStrokeWidth: Double = 2.5,
    val labels: Labels = Labels.NONE,
    val labelColor: String = "#1A1A1A",
    val labelHaloColor: String = "#FFFFFF",
    val labelFontSize: Double = 12.0,
    /** Language of the label distances ("ru" / "uz" / "en"); `null` uses `YarrowMaps.language`. */
    val language: String? = null,
) {
    /** What each vertex is labeled with. */
    enum class Labels {
        /** No labels. */
        NONE,

        /** The length from the first point to the vertex ("1,2 км"), like a running total. */
        CUMULATIVE,

        /** The length of the segment ending at the vertex. */
        SEGMENT,
    }

    companion object {
        /** Brand-orange dashes on a white casing with white dots, no labels. */
        val STANDARD = MeasurementStyle()

        /** The standard look with the running total at every vertex after the first. */
        val LABELED = MeasurementStyle(labels = Labels.CUMULATIVE)
    }
}

/** The measured path on the map, kept for style reloads. */
internal class MeasurementState {
    var points: List<Coordinate> = emptyList()
    var style: MeasurementStyle? = null

    /**
     * The look the map's measurement layers were built with (`null`: none built yet). While it matches
     * [style], an update only swaps the sources' data.
     */
    var drawnStyle: MeasurementStyle? = null
}

private val YarrowMapController.measurement: MeasurementState
    get() = feature(MeasurementState::class) { MeasurementState() }

// --- Public API ---

/**
 * Draws a measured path through [points] (a dashed line with a dot at every vertex and, with
 * `style.labels`, the distance at each vertex) over the map's lines and shapes, under its markers.
 * Replaces the previous measurement; call it again as points are added or moved (cheap enough for
 * every frame of a drag). One point draws just its dot; an empty list clears. Survives style and
 * theme switches. Taps on the drawn path reach `onTap`, so the next point can be placed on top of it.
 *
 * ```
 * val ruler = mutableListOf<Coordinate>()
 * controller.onTap { coordinate ->
 *     ruler += coordinate
 *     controller.setMeasurement(ruler, MeasurementStyle.LABELED)
 *     lengthText = "${YarrowMapController.pathLength(ruler).roundToInt()} m"
 * }
 * ```
 */
fun YarrowMapController.setMeasurement(points: List<Coordinate>, style: MeasurementStyle = MeasurementStyle.STANDARD) {
    val valid = points.filter { it.isValid }
    if (valid.isEmpty()) {
        clearMeasurement()
        return
    }
    val state = measurement
    state.points = valid
    state.style = style
    renderMeasurement(this.style)
}

/** Removes the measurement drawn by [setMeasurement]. */
fun YarrowMapController.clearMeasurement() {
    featureOrNull(MeasurementState::class)?.let {
        it.points = emptyList()
        it.style = null
    }
    removeMeasurementArtifacts(style)
}

/** The points of the measurement on the map (empty when there is none). */
val YarrowMapController.measurementPoints: List<Coordinate>
    get() = featureOrNull(MeasurementState::class)?.takeIf { it.style != null }?.points ?: emptyList()

/**
 * The geodesic length of a path through [points], in meters: the sum of its segments on the WGS-84
 * ellipsoid. 0 for fewer than two points; invalid coordinates are skipped. Usable from any thread.
 */
fun YarrowMapController.Companion.pathLength(points: List<Coordinate>): Double {
    val valid = points.filter { it.isValid }
    var total = 0.0
    for (i in 1 until valid.size) total += Geodesy.distance(valid[i - 1], valid[i])
    return total
}

/** The geodesic distance between two coordinates, in meters (WGS-84 ellipsoid). Usable from any thread. */
fun YarrowMapController.Companion.geodesicDistance(a: Coordinate, b: Coordinate): Double = Geodesy.distance(a, b)

/**
 * The label of every vertex ("" for none): nothing at the first point, then the running total or the
 * segment length.
 */
internal fun YarrowMapController.Companion.measurementLabels(points: List<Coordinate>, style: MeasurementStyle): List<String> {
    var total = 0.0
    return points.mapIndexed { index, point ->
        if (index == 0) return@mapIndexed ""
        val segment = Geodesy.distance(points[index - 1], point)
        total += segment
        when (style.labels) {
            MeasurementStyle.Labels.NONE -> ""
            MeasurementStyle.Labels.CUMULATIVE -> MeasurementFormat.distance(total, style.language)
            MeasurementStyle.Labels.SEGMENT -> MeasurementFormat.distance(segment, style.language)
        }
    }
}

// --- Rendering ---

private object MeasurementId {
    const val LINE_SOURCE = "yarrow-measure-line-src"
    const val VERTEX_SOURCE = "yarrow-measure-vertex-src"
    const val CASING = "yarrow-measure-casing"
    const val LINE = "yarrow-measure-line"
    const val VERTICES = "yarrow-measure-vertices"
    const val LABELS = "yarrow-measure-labels"

    /** The vertex property holding its label; the `yarrow-` prefix also marks the features as the SDK's. */
    const val LABEL = "yarrow-measure-label"
    const val KIND = "yarrow-measure"
    val layers = listOf(CASING, LINE, VERTICES, LABELS)
}

/**
 * The SDK layers the measurement goes under: markers, marker groups and the navigation pins. Matched
 * by prefix; the navigation ids are the iOS ones.
 */
private val measurementAnchorPrefixes = listOf(
    AnnotationId.markerLayer(""), AnnotationId.groupSymbols(""),
    AnnotationId.groupClusters(""), AnnotationId.groupClusterText(""),
    "yarrow-nav-origin", "yarrow-nav-stops", "yarrow-nav-destination", "yarrow-nav-puck",
)

/** Draws the registered measurement (called by setMeasurement and after every style load). */
internal fun YarrowMapController.renderMeasurement(style: Style?) {
    style ?: return
    val state = featureOrNull(MeasurementState::class) ?: return
    val look = state.style ?: return
    val line = measurementLine(state.points)
    val vertices = FeatureCollection.fromFeatures(measurementVertices(state.points, look))

    // Already drawn with this look: swap the data in place. MapLibre keeps the old tiles on screen
    // until the new data is parsed; new sources would draw nothing for a few frames and fade every
    // label in from 0, per drag frame: a flickering path whose running totals never show.
    val lineSource = style.getSourceAs<GeoJsonSource>(MeasurementId.LINE_SOURCE)
    val vertexSource = style.getSourceAs<GeoJsonSource>(MeasurementId.VERTEX_SOURCE)
    if (state.drawnStyle == look && lineSource != null && vertexSource != null) {
        lineSource.setGeoJson(line)
        vertexSource.setGeoJson(vertices)
        return
    }

    // Built: the first draw, a new look (the layers depend on it) or a new map style.
    removeMeasurementArtifacts(style)
    style.addSource(GeoJsonSource(MeasurementId.LINE_SOURCE, line))
    style.addSource(GeoJsonSource(MeasurementId.VERTEX_SOURCE, vertices))

    // Each layer under the markers, in order: the last one added ends up just below them.
    val anchor = style.layers.firstOrNull { layer -> measurementAnchorPrefixes.any { layer.id.startsWith(it) } }?.id
    fun place(layer: Layer) {
        if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
    }

    val color = colorFromHex(look.color)
    val casingColor = look.casingColor
    if (casingColor != null && look.casingWidth > 0) {
        place(
            LineLayer(MeasurementId.CASING, MeasurementId.LINE_SOURCE).withProperties(
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineColor(colorFromHex(casingColor)),
                PropertyFactory.lineWidth((look.lineWidth + look.casingWidth * 2).toFloat()),
            )
        )
    }

    val pathProperties = mutableListOf<PropertyValue<*>>(
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        // Butt caps keep the dashes crisp; round caps would fill most of each gap.
        PropertyFactory.lineCap(if (look.dashPattern.isEmpty()) Property.LINE_CAP_ROUND else Property.LINE_CAP_BUTT),
        PropertyFactory.lineColor(color),
        PropertyFactory.lineWidth(look.lineWidth.toFloat()),
    )
    if (look.dashPattern.isNotEmpty()) {
        pathProperties += PropertyFactory.lineDasharray(look.dashPattern.map { it.toFloat() }.toTypedArray())
    }
    place(LineLayer(MeasurementId.LINE, MeasurementId.LINE_SOURCE).withProperties(*pathProperties.toTypedArray()))

    if (look.vertexRadius > 0) {
        place(
            CircleLayer(MeasurementId.VERTICES, MeasurementId.VERTEX_SOURCE).withProperties(
                PropertyFactory.circleRadius(look.vertexRadius.toFloat()),
                PropertyFactory.circleColor(colorFromHex(look.vertexFillColor)),
                PropertyFactory.circleStrokeColor(color),
                PropertyFactory.circleStrokeWidth(look.vertexStrokeWidth.toFloat()),
                // Flat on the map when the camera tilts, like the line.
                PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
            )
        )
    }

    if (look.labels != MeasurementStyle.Labels.NONE) {
        val labels = SymbolLayer(MeasurementId.LABELS, MeasurementId.VERTEX_SOURCE).withProperties(
            PropertyFactory.textField(Expression.get(MeasurementId.LABEL)),
            PropertyFactory.textColor(colorFromHex(look.labelColor)),
            PropertyFactory.textHaloColor(colorFromHex(look.labelHaloColor)),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textSize(look.labelFontSize.toFloat()),
            // Above the dot, clear of the line leaving it.
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
            PropertyFactory.textOffset(arrayOf(0f, -0.7f)),
            // The user asked for these numbers: never hidden by base-map labels or each other.
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true),
        )
        labels.setFilter(Expression.neq(Expression.get(MeasurementId.LABEL), Expression.literal("")))
        place(labels)
    }

    state.drawnStyle = look
}

internal fun YarrowMapController.removeMeasurementArtifacts(style: Style?) {
    style ?: return
    for (id in MeasurementId.layers) runCatching { style.removeLayer(id) }
    for (id in listOf(MeasurementId.LINE_SOURCE, MeasurementId.VERTEX_SOURCE)) runCatching { style.removeSource(id) }
    featureOrNull(MeasurementState::class)?.drawnStyle = null
}

private fun measurementLine(points: List<Coordinate>): FeatureCollection {
    // A single point has no line; an empty collection keeps the source valid.
    if (points.size < 2) return FeatureCollection.fromFeatures(emptyList<Feature>())
    val line = Feature.fromGeometry(LineString.fromLngLats(points.map { it.toPoint() }), null, MeasurementId.LINE)
    line.addStringProperty(MeasurementId.KIND, "line")
    return FeatureCollection.fromFeature(line)
}

private fun measurementVertices(points: List<Coordinate>, style: MeasurementStyle): List<Feature> {
    val labels = YarrowMapController.measurementLabels(points, style)
    return points.mapIndexed { index, point ->
        // Ids and properties are prefixed so tap dispatch never takes a vertex for a POI or a building.
        Feature.fromGeometry(point.toPoint(), null, "yarrow-measure-vertex-$index").apply {
            addStringProperty(MeasurementId.LABEL, labels[index])
        }
    }
}

// --- Distance text ---

/**
 * Distances for the ruler's labels, as the SDK's navigation formatter writes them: "350 м",
 * "1,2 км", "12 km" (Russian units in Russian, Latin ones otherwise; a decimal comma except in
 * English).
 */
internal object MeasurementFormat {

    fun distance(meters: Double, language: String?): String {
        val code = (language ?: YarrowMaps.language).lowercase().take(2)
        val lang = if (code == "uz" || code == "en") code else "ru"
        val m = max(meters, 0.0)
        val metreUnit = if (lang == "ru") "м" else "m"
        val kmUnit = if (lang == "ru") "км" else "km"
        if (m < 995) {
            val rounded = if (m < 100) Math.round(m / 5) * 5 else Math.round(m / 10) * 10
            return "$rounded $metreUnit"
        }
        val km = m / 1000
        if (km < 10) {
            val tenths = Math.round(km * 10)
            if (tenths % 10 == 0L) return "${tenths / 10} $kmUnit"
            val separator = if (lang == "en") "." else ","
            return "${tenths / 10}$separator${tenths % 10} $kmUnit"
        }
        return "${Math.round(km)} $kmUnit"
    }
}

// --- Geodesy ---

/** Distances on the WGS-84 ellipsoid. */
internal object Geodesy {

    private const val A = 6_378_137.0                    // semi-major axis, m
    private const val F = 1 / 298.257_223_563            // flattening
    private const val B = A * (1 - F)                    // semi-minor axis, m

    /**
     * Vincenty's inverse formula. It can fail to converge for nearly antipodal points (half way round
     * the Earth, never a map measurement); the spherical distance is used then.
     */
    fun distance(p1: Coordinate, p2: Coordinate): Double {
        val rad = PI / 180
        val l = (p2.longitude - p1.longitude) * rad
        val u1 = atan((1 - F) * tan(p1.latitude * rad))
        val u2 = atan((1 - F) * tan(p2.latitude * rad))
        val sinU1 = sin(u1)
        val cosU1 = cos(u1)
        val sinU2 = sin(u2)
        val cosU2 = cos(u2)

        var lambda = l
        var sinSigma = 0.0
        var cosSigma = 0.0
        var sigma = 0.0
        var cosSqAlpha = 0.0
        var cos2SigmaM = 0.0
        var converged = false
        for (iteration in 0 until 200) {
            val sinLambda = sin(lambda)
            val cosLambda = cos(lambda)
            val t1 = cosU2 * sinLambda
            val t2 = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda
            sinSigma = sqrt(t1 * t1 + t2 * t2)
            if (sinSigma == 0.0) return 0.0              // the same point
            cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda
            sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma
            cosSqAlpha = 1 - sinAlpha * sinAlpha
            // On the equator cos²α is 0 and the term drops out.
            cos2SigmaM = if (cosSqAlpha != 0.0) cosSigma - 2 * sinU1 * sinU2 / cosSqAlpha else 0.0
            val c = F / 16 * cosSqAlpha * (4 + F * (4 - 3 * cosSqAlpha))
            val previous = lambda
            lambda = l + (1 - c) * F * sinAlpha *
                (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
            if (abs(lambda - previous) < 1e-12) {
                converged = true
                break
            }
        }
        if (!converged) return sphericalDistance(p1, p2)

        val uSq = cosSqAlpha * (A * A - B * B) / (B * B)
        val bigA = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)))
        val bigB = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)))
        val deltaSigma = bigB * sinSigma * (cos2SigmaM + bigB / 4 *
            (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
                bigB / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)))
        return B * bigA * (sigma - deltaSigma)
    }

    /** Great-circle distance on the mean-radius sphere (haversine). */
    fun sphericalDistance(p1: Coordinate, p2: Coordinate): Double {
        val rad = PI / 180
        val lat1 = p1.latitude * rad
        val lat2 = p2.latitude * rad
        val dLat = lat2 - lat1
        val dLng = (p2.longitude - p1.longitude) * rad
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * 6_371_008.8 * asin(min(1.0, sqrt(h)))
    }
}
