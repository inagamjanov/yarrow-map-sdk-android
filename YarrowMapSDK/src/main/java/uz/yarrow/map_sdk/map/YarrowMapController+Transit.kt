// Map conveniences for TransitManager results: stops and live vehicles as marker groups. Built purely
// on the public marker-group API, so they inherit clustering, style-switch restore and
// `onGroupItemTap` without any transit-specific rendering code. Port of the iOS SDK's
// Map/YarrowMapController+Transit.swift.
@file:JvmName("YarrowMapControllerTransit")

package uz.yarrow.map_sdk.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import uz.yarrow.map_sdk.map.annotations.MarkerAnchor
import uz.yarrow.map_sdk.map.annotations.MarkerGroup
import uz.yarrow.map_sdk.map.annotations.MarkerLabel
import uz.yarrow.map_sdk.model.TransitStation
import uz.yarrow.map_sdk.model.TransitVehicle
import kotlin.math.ceil
import kotlin.math.floor

// --- Stations ---

/**
 * Displays stops as a clustered marker group. Items carry `userInfo["stationID"]` (and
 * `["stationName"]`), so an `onGroupItemTap` handler can open `TransitManager.arrivals(atStation)`.
 * Reusing the same [groupId] replaces the previous set.
 *
 * ```
 * controller.showTransitStations(transit.stations(bounds = controller.visibleBounds))
 * controller.onGroupItemTap { groupId, item ->
 *     val stationId = item.userInfo["stationID"]?.toIntOrNull() ?: return@onGroupItemTap
 *     scope.launch { showBoard(TransitManager().arrivals(atStation = stationId)) }
 * }
 * ```
 *
 * @param icon the stop pin (anchored at its bottom); `null` uses a built-in bus-stop badge.
 * @param showTitles draw each stop's name under its pin. Off by default, since stop names are long
 *   and dense in city centers.
 */
fun YarrowMapController.showTransitStations(
    stations: List<TransitStation>,
    groupId: String = "yarrow-transit-stations",
    icon: Bitmap? = null,
    showTitles: Boolean = false,
    clustering: MarkerGroup.Clustering? = MarkerGroup.Clustering.STANDARD,
) {
    val items = stations.map { station ->
        MarkerGroup.Item(
            id = "$groupId-${station.id}",
            coordinate = station.coordinate,
            title = station.name,
            userInfo = mapOf("stationID" to station.id.toString(), "stationName" to station.name),
        )
    }
    addMarkerGroup(
        MarkerGroup(
            id = groupId,
            items = items,
            icon = icon ?: TransitMarkerImages.station(markerScale),
            anchor = if (icon == null) MarkerAnchor.CENTER else MarkerAnchor.BOTTOM,
            titleStyle = if (showTitles) MarkerLabel("") else null,
            clustering = clustering,
        )
    )
}

/** Removes the stops added by [showTransitStations]. */
fun YarrowMapController.clearTransitStations(groupId: String = "yarrow-transit-stations") {
    removeMarkerGroup(groupId)
}

// --- Vehicles ---

/**
 * Displays live vehicles as a marker group, labeled with their route number. Call it again with
 * fresh `TransitManager.vehicles(routeId)` results to move them; the group is replaced in one pass.
 *
 * With the built-in icon, a vehicle that reports a finite heading gets a pointer on its badge,
 * quantized to 45° (a NaN or infinite heading shows the plain badge). The pointer is drawn relative
 * to the screen, so it is exact while the map is north-up. Items carry `userInfo["vehicleID"]`, plus
 * `"routeID"` and `"plateNumber"` when known.
 *
 * ```
 * while (isActive) {
 *     controller.showTransitVehicles(transit.vehicles(routeId = 3015))
 *     delay(5_000)
 * }
 * ```
 *
 * @param icon one image for every vehicle (no heading pointer), anchored at its center; `null` uses
 *   the built-in badge.
 * @param showRouteNumbers draw each vehicle's route number under it.
 * @param clustering off by default: live vehicles are few and should stay individually visible.
 */
fun YarrowMapController.showTransitVehicles(
    vehicles: List<TransitVehicle>,
    groupId: String = "yarrow-transit-vehicles",
    icon: Bitmap? = null,
    showRouteNumbers: Boolean = true,
    clustering: MarkerGroup.Clustering? = null,
) {
    val items = YarrowMapController.transitVehicleItems(vehicles, groupId, headingIcons = icon == null)
    addMarkerGroup(
        MarkerGroup(
            id = groupId,
            items = items,
            icon = icon ?: TransitMarkerImages.vehicle(heading = null, density = markerScale),
            icons = if (icon == null) TransitMarkerImages.vehicleHeadings(markerScale) else emptyMap(),
            anchor = MarkerAnchor.CENTER,
            titleStyle = if (showRouteNumbers) MarkerLabel("", fontSize = 11.0) else null,
            clustering = clustering,
        )
    )
}

/** Removes the vehicles added by [showTransitVehicles]. */
fun YarrowMapController.clearTransitVehicles(groupId: String = "yarrow-transit-vehicles") {
    removeMarkerGroup(groupId)
}

/**
 * The items [showTransitVehicles] draws. With [headingIcons], a vehicle whose heading is a finite
 * number points the matching built-in variant; any other gets the plain badge.
 */
internal fun YarrowMapController.Companion.transitVehicleItems(
    vehicles: List<TransitVehicle>,
    groupId: String,
    headingIcons: Boolean,
): List<MarkerGroup.Item> = vehicles.map { vehicle ->
    val info = linkedMapOf("vehicleID" to vehicle.id)
    vehicle.routeId?.let { info["routeID"] = it.toString() }
    vehicle.plateNumber?.let { info["plateNumber"] = it }
    MarkerGroup.Item(
        id = "$groupId-${vehicle.id}",
        coordinate = vehicle.coordinate,
        title = vehicle.routeNumber,
        icon = if (headingIcons) vehicle.heading?.let(TransitMarkerImages::headingKey) else null,
        userInfo = info,
    )
}

// --- Built-in images ---

/** Transit badges drawn at runtime, so no bundled asset is required. */
internal object TransitMarkerImages {

    /** Blue, iOS `UIColor(red: 0.13, green: 0.45, blue: 0.85)`. */
    const val STATION_COLOR: Int = 0xFF2173D9.toInt()

    /** Green, iOS `UIColor(red: 0.10, green: 0.62, blue: 0.35)`. */
    const val VEHICLE_COLOR: Int = 0xFF1A9E59.toInt()

    private const val WHITE: Int = 0xFFFFFFFF.toInt()

    /** Headings are quantized into eight 45° sectors, one icon variant each. */
    const val SECTOR_COUNT = 8

    /**
     * The icon variant for [heading], or `null` when it is not a finite number. A host-built
     * [TransitVehicle] can carry any value, so it is folded into `0 until 360` before becoming a
     * sector index: NaN, infinities and magnitudes like `1e300` never reach an integer conversion.
     */
    fun headingKey(heading: Double): String? {
        if (!heading.isFinite()) return null
        val folded = heading % 360.0
        val degrees = if (folded < 0) folded + 360.0 else folded
        val sector = floor((degrees + 22.5) / 45).toInt() % SECTOR_COUNT
        return "heading-$sector"
    }

    /**
     * Default-size badges, drawn once per screen density: the layers redraw on every poll and camera
     * rest, and re-rasterising the same 10 badges each time is main-thread work for nothing.
     */
    private val cache = HashMap<String, Bitmap>()
    private val headingIcons = HashMap<Float, Map<String, Bitmap>>()

    fun vehicleHeadings(density: Float): Map<String, Bitmap> = headingIcons.getOrPut(density) {
        (0 until SECTOR_COUNT).associate { sector -> "heading-$sector" to vehicle(heading = sector * 45.0, density = density) }
    }

    /** A blue bus-stop badge, [diameter] dp. */
    fun station(density: Float, diameter: Float = 20f): Bitmap = cache.getOrPut("station-$diameter@$density") {
        badge(diameter, canvasSize = diameter, color = STATION_COLOR, heading = null, density = density)
    }

    /** A green bus badge; with a [heading], a pointer outside the disc shows the travel direction. */
    fun vehicle(heading: Double?, density: Float, diameter: Float = 22f): Bitmap =
        cache.getOrPut("vehicle-$heading-$diameter@$density") {
            // The canvas leaves room for the pointer on every side so the icon stays centered on the
            // vehicle's position whatever the heading.
            badge(diameter, canvasSize = diameter + 12, color = VEHICLE_COLOR, heading = heading, density = density)
        }

    private fun badge(diameter: Float, canvasSize: Float, color: Int, heading: Double?, density: Float): Bitmap {
        val side = ceil(canvasSize * density).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bitmap.density = (density * 160).toInt()
        val canvas = Canvas(bitmap)
        val d = density
        val center = canvasSize / 2 * d
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        if (heading != null) {
            canvas.save()
            canvas.translate(center, center)
            canvas.rotate(heading.toFloat())
            val tip = -(diameter / 2 + 6) * d
            val base = -(diameter / 2 - 1) * d
            val pointer = Path().apply {
                moveTo(0f, tip)
                lineTo(5 * d, base)
                lineTo(-5 * d, base)
                close()
            }
            paint.color = color
            canvas.drawPath(pointer, paint)
            canvas.restore()
        }

        paint.color = WHITE
        canvas.drawCircle(center, center, diameter / 2 * d, paint)
        paint.color = color
        canvas.drawCircle(center, center, (diameter / 2 - 2) * d, paint)

        // The iOS `bus.fill` symbol at 0.45 × the diameter; a Material bus glyph in its 1.4 × em box.
        paint.color = WHITE
        canvas.drawPath(busGlyph(center, center, em = diameter * 0.45f * 1.4f * d), paint)
        return bitmap
    }

    /**
     * A bus seen from the front (body, windscreen, headlights, wheels), drawn from the 24-unit
     * Material "directions_bus" outline, [em] pixels per 24 units, its glyph box centered on
     * ([centerX], [centerY]).
     */
    private fun busGlyph(centerX: Float, centerY: Float, em: Float): Path {
        val unit = em / 24f
        // The glyph spans x 4..20 and y 2..21 of the 24-unit box: center it, not the box.
        val left = centerX - 12f * unit
        val top = centerY - 11.5f * unit
        fun x(value: Float) = left + value * unit
        fun y(value: Float) = top + value * unit
        return Path().apply {
            fillType = Path.FillType.EVEN_ODD
            moveTo(x(4f), y(16f))
            cubicTo(x(4f), y(16.88f), x(4.39f), y(17.67f), x(5f), y(18.22f))
            lineTo(x(5f), y(20f))
            cubicTo(x(5f), y(20.55f), x(5.45f), y(21f), x(6f), y(21f))
            lineTo(x(7f), y(21f))
            cubicTo(x(7.55f), y(21f), x(8f), y(20.55f), x(8f), y(20f))
            lineTo(x(8f), y(19f))
            lineTo(x(16f), y(19f))
            lineTo(x(16f), y(20f))
            cubicTo(x(16f), y(20.55f), x(16.45f), y(21f), x(17f), y(21f))
            lineTo(x(18f), y(21f))
            cubicTo(x(18.55f), y(21f), x(19f), y(20.55f), x(19f), y(20f))
            lineTo(x(19f), y(18.22f))
            cubicTo(x(19.61f), y(17.67f), x(20f), y(16.88f), x(20f), y(16f))
            lineTo(x(20f), y(6f))
            cubicTo(x(20f), y(2.5f), x(16.42f), y(2f), x(12f), y(2f))
            cubicTo(x(7.58f), y(2f), x(4f), y(2.5f), x(4f), y(6f))
            close()
            // The windscreen and the headlights, cut out of the body.
            addRect(x(6f), y(6f), x(18f), y(11f), Path.Direction.CW)
            addCircle(x(7.5f), y(15.5f), 1.5f * unit, Path.Direction.CW)
            addCircle(x(16.5f), y(15.5f), 1.5f * unit, Path.Direction.CW)
        }
    }
}
