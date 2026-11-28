// Moving markers by long-press-and-drag: items of a marker group, single markers, and the origin /
// stop / destination markers drawRoute puts on a route, each opted in by the host. Port of the iOS
// SDK's Map/YarrowMapController+MarkerDrag.swift.
//
// While a drag runs the marker follows the finger (its map feature is moved in place, the registry
// with it, so a style reload keeps it where it was dropped), the map does not pan, and a haptic marks
// the pick-up and the drop. The host is told every step and decides what the new position means
// (re-route, re-geocode...). A press lifted without moving is no drop: it ends CANCELLED, so a host
// re-routing on ENDED never replaces a point with its own marker's position (a route's pins stand on
// the snapped road, not on the planned place).
//
// The press becomes a drag after 0.3 s, a shade before the map's own long press (onLongPress), and
// only on a draggable marker: anywhere else nothing happens and the map's long press (dropping a pin)
// goes ahead as before. Once a marker is picked up, MapLibre's gesture handling of that touch is
// cancelled, so the press does not also drop a pin, tap or pan.
@file:JvmName("YarrowMapControllerMarkerDrag")

package uz.yarrow.map_sdk.map

import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import uz.yarrow.map_sdk.map.annotations.AnnotationId
import uz.yarrow.map_sdk.map.annotations.FeatureProp
import uz.yarrow.map_sdk.map.annotations.GroupAttribute
import uz.yarrow.map_sdk.map.annotations.markerGroupFeatures
import uz.yarrow.map_sdk.map.annotations.moved
import uz.yarrow.map_sdk.map.annotations.movingItem
import uz.yarrow.map_sdk.model.Coordinate
import kotlin.math.hypot

/** A step of a marker drag. */
enum class MarkerDragPhase {
    /** The marker was picked up (a long press on it); the coordinate is where it stood. */
    BEGAN,

    /**
     * The finger moved; the coordinate is where the marker now is. Only once the finger has left the
     * pick-up spot (a few dp): a resting finger's jitter does not move the marker.
     */
    CHANGED,

    /** The marker was moved and dropped at the coordinate. */
    ENDED,

    /**
     * Nothing moved: the press was lifted where it picked the marker up, or the drag was interrupted
     * (a system gesture, the marker removed meanwhile). The marker is back where it stood, which the
     * coordinate reports.
     */
    CANCELLED,
}

/** Which marker of a drawn route is dragged (`YarrowMapController.onRouteMarkerDrag`). */
sealed class RouteMarkerRole {
    /** The route's start. */
    data object Origin : RouteMarkerRole()

    /** Intermediate stop [index] of the route's stops (0-based; the marker shows `index + 1`). */
    data class Stop(val index: Int) : RouteMarkerRole()

    /** The route's end. */
    data object Destination : RouteMarkerRole()
}

// --- Drag state (stored on the controller) ---

internal class MarkerDragState {

    /** What a drag moves. */
    sealed class Target {
        data class GroupItem(val groupId: String, val itemId: String) : Target()
        data class SingleMarker(val id: String) : Target()
        data class RoutePoint(val id: String, val role: RouteMarkerRole) : Target()
    }

    class ActiveDrag(
        val target: Target,
        /**
         * From the marker's point to the finger, in pixels, kept for the whole drag so the marker
         * does not jump under the fingertip.
         */
        val grabOffset: ScreenPoint,
        /** Where the marker stood: restored on cancel. */
        val origin: Coordinate,
        /** Where the finger picked the marker up. */
        val startPoint: ScreenPoint,
        var current: Coordinate,
    ) {
        /**
         * The finger has left the pick-up spot (more than the slop); until then the marker stays put
         * and a release is no drop.
         */
        var moved: Boolean = false
            private set

        /** Registers the finger at [point]; `true` once the drag has really started moving. */
        fun track(point: ScreenPoint, slop: Float = MOVE_SLOP_DP): Boolean {
            if (!moved && hypot(point.x - startPoint.x, point.y - startPoint.y) > slop) moved = true
            return moved
        }
    }

    val draggableGroups = mutableSetOf<String>()
    val groupHandlers = mutableMapOf<String, (String, MarkerDragPhase, Coordinate) -> Unit>()
    val draggableMarkers = mutableSetOf<String>()
    var markerHandler: ((String, MarkerDragPhase, Coordinate) -> Unit)? = null
    var routeMarkersDraggable = false
    var routeHandler: ((RouteMarkerRole, MarkerDragPhase, Coordinate) -> Unit)? = null
    var active: ActiveDrag? = null

    /** Whether anything is opted in by id (markers flagged `Marker.draggable` aside). */
    val hasDraggables: Boolean
        get() = draggableGroups.isNotEmpty() || draggableMarkers.isNotEmpty() || routeMarkersDraggable

    companion object {
        /**
         * How far (dp) the finger must leave the pick-up spot before the marker moves: past a
         * resting finger's jitter, well under any intended move.
         */
        const val MOVE_SLOP_DP = 3f

        /** How long (ms) a press rests on a draggable marker before it is picked up. */
        const val PICK_UP_DELAY_MS = 300L

        /** A press that wanders farther than this (dp) before the pick-up is no pick-up (a pan). */
        const val ALLOWABLE_MOVEMENT_DP = 10f

        /** Half the side (dp) of the square around the finger searched for a marker. */
        const val SEARCH_HALF_SIDE_DP = 12f
    }
}

// --- Public API ---

/**
 * Lets the user move the items of marker group [id] by long-pressing one and dragging it. The setting
 * belongs to the id: it applies to a group added later under it and outlives `removeMarkerGroup`.
 * Clustered bubbles are never dragged. Events: `onMarkerDrag(groupId) { itemId, phase, coordinate -> }`.
 */
fun YarrowMapController.setMarkerGroupDraggable(id: String, draggable: Boolean) {
    if (draggable) markerDrag.draggableGroups.add(id) else markerDrag.draggableGroups.remove(id)
    refreshMarkerDragOptIns()
}

/**
 * Lets the user move the single marker [id] (added with `addMarker`) by long-press-and-drag. The
 * setting belongs to the id, like [setMarkerGroupDraggable]. Events:
 * `onMarkerDrag { markerId, phase, coordinate -> }`.
 */
fun YarrowMapController.setMarkerDraggable(id: String, draggable: Boolean) {
    if (draggable) markerDrag.draggableMarkers.add(id) else markerDrag.draggableMarkers.remove(id)
    refreshMarkerDragOptIns()
}

/**
 * Lets the user drag the origin, stop and destination markers of the route drawn with `drawRoute` /
 * `addRoute`. The route line itself does not follow: re-route from the dropped position in
 * [onRouteMarkerDrag] and draw the result.
 */
fun YarrowMapController.setRouteMarkersDraggable(draggable: Boolean) {
    markerDrag.routeMarkersDraggable = draggable
    refreshMarkerDragOptIns()
}

/**
 * Called for every step of a drag of a drawn route's marker, with which marker it is.
 *
 * ```
 * controller.setRouteMarkersDraggable(true)
 * controller.onRouteMarkerDrag { role, phase, coordinate ->
 *     if (phase != MarkerDragPhase.ENDED) return@onRouteMarkerDrag
 *     when (role) {
 *         RouteMarkerRole.Origin -> plan.origin = coordinate
 *         is RouteMarkerRole.Stop -> plan.stops[role.index] = coordinate
 *         RouteMarkerRole.Destination -> plan.destination = coordinate
 *     }
 *     scope.launch { controller.drawRoute(RoutingManager().route(plan.origin, plan.destination)) }
 * }
 * ```
 */
fun YarrowMapController.onRouteMarkerDrag(handler: (role: RouteMarkerRole, phase: MarkerDragPhase, coordinate: Coordinate) -> Unit) {
    markerDrag.routeHandler = handler
}

/** Whether a marker is being dragged right now. */
val YarrowMapController.isDraggingMarker: Boolean
    get() = markerDrag.active != null

// --- Opt-ins and targets ---

/** Whether a press may pick a marker up: something is opted in, or a marker is flagged draggable. */
internal val YarrowMapController.hasDraggableMarkers: Boolean
    get() = markerDrag.hasDraggables || markers.values.any { it.draggable }

/** Called by every opt-in setter: switching the last one off mid-drag cancels that drag. */
internal fun YarrowMapController.refreshMarkerDragOptIns() {
    if (!hasDraggableMarkers && markerDrag.active != null) endMarkerDrag(cancelled = true)
}

/** The role of a `drawRoute` marker id. */
internal fun YarrowMapController.Companion.routeMarkerRole(id: String): RouteMarkerRole? = when {
    id == AnnotationId.ROUTE_ORIGIN_MARKER -> RouteMarkerRole.Origin
    id == AnnotationId.ROUTE_DESTINATION_MARKER -> RouteMarkerRole.Destination
    id.startsWith(AnnotationId.ROUTE_STOP_MARKER_PREFIX) ->
        id.removePrefix(AnnotationId.ROUTE_STOP_MARKER_PREFIX).toIntOrNull()
            ?.takeIf { it >= 1 }
            ?.let { RouteMarkerRole.Stop(it - 1) }
    else -> null
}

/**
 * The draggable marker under a screen point, if any: single markers first (they are drawn on top),
 * then the route's markers, then group items. Looks in a finger-sized square and takes the marker
 * nearest the touch.
 */
internal fun YarrowMapController.markerDragTarget(point: ScreenPoint): Pair<MarkerDragState.Target, Coordinate>? {
    val style = style ?: return null
    val half = MarkerDragState.SEARCH_HALF_SIDE_DP * density
    val area = RectF(point.x - half, point.y - half, point.x + half, point.y + half)

    fun nearest(layerIds: List<String>): Feature? {
        val layers = layerIds.filter { style.getLayer(it) != null }
        if (layers.isEmpty()) return null
        return map.queryRenderedFeatures(area, *layers.toTypedArray())
            .filter { it.geometry() is Point }
            .minByOrNull { feature ->
                val anchor = screenPointOf((feature.geometry() as Point).toCoordinate())
                hypot(anchor.x - point.x, anchor.y - point.y)
            }
    }

    val markerIds = markers.values.filter { it.draggable || it.id in markerDrag.draggableMarkers }.map { it.id }
    nearest(markerIds.map { AnnotationId.markerLayer(it) })?.let { feature ->
        val id = feature.stringProperty(FeatureProp.ID)
        if (id != null && markers.containsKey(id)) {
            return MarkerDragState.Target.SingleMarker(id) to (feature.geometry() as Point).toCoordinate()
        }
    }
    if (markerDrag.routeMarkersDraggable && currentRoute != null) {
        nearest(routePointIds.map { AnnotationId.markerLayer(it) })?.let { feature ->
            val id = feature.stringProperty(FeatureProp.ID)
            val role = id?.let { YarrowMapController.routeMarkerRole(it) }
            if (id != null && role != null) {
                return MarkerDragState.Target.RoutePoint(id, role) to (feature.geometry() as Point).toCoordinate()
            }
        }
    }
    val groupIds = markerDrag.draggableGroups.filter { markerGroups.containsKey(it) }
    nearest(groupIds.map { AnnotationId.groupSymbols(it) })?.let { feature ->
        val groupId = feature.stringProperty(GroupAttribute.GROUP)
        val itemId = feature.stringProperty(GroupAttribute.ITEM)
        val item = markerGroups[groupId]?.items?.firstOrNull { it.id == itemId }
        if (groupId != null && itemId != null && item != null) {
            return MarkerDragState.Target.GroupItem(groupId, itemId) to item.coordinate
        }
    }
    return null
}

// --- Drag steps ---

/** Picks up the draggable marker under [point], if any. Returns whether a drag began. */
internal fun YarrowMapController.beginMarkerDrag(point: ScreenPoint): Boolean {
    if (markerDrag.active != null) return false
    val (target, coordinate) = markerDragTarget(point) ?: return false
    val anchor = screenPointOf(coordinate)
    markerDrag.active = MarkerDragState.ActiveDrag(
        target = target,
        grabOffset = ScreenPoint(point.x - anchor.x, point.y - anchor.y),
        origin = coordinate,
        startPoint = point,
        current = coordinate,
    )
    // The map must not pan under the drag, whatever the gesture options say.
    options.suspendsPanning = true
    options.apply(map)
    mapView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    notifyMarkerDrag(target, MarkerDragPhase.BEGAN, coordinate)
    return true
}

/** The finger moved to [point]: the marker follows once it has left the pick-up spot. */
internal fun YarrowMapController.moveMarkerDrag(point: ScreenPoint) {
    val drag = markerDrag.active ?: return
    if (!markerDragTargetExists(drag.target)) {
        // Removed under the finger: nothing left to move.
        endMarkerDrag(cancelled = true)
        return
    }
    // Still on the pick-up spot: the marker stays where it stands.
    if (!drag.track(point, MarkerDragState.MOVE_SLOP_DP * density)) return
    val coordinate = coordinateAt(ScreenPoint(point.x - drag.grabOffset.x, point.y - drag.grabOffset.y))
    if (!coordinate.isValid) return
    drag.current = coordinate
    placeDraggedMarker(drag.target, coordinate)
    notifyMarkerDrag(drag.target, MarkerDragPhase.CHANGED, coordinate)
}

/**
 * The drag ends: dropped where it is, or, when [cancelled] or never moved, back where it stood.
 * Does nothing without a drag.
 */
internal fun YarrowMapController.endMarkerDrag(cancelled: Boolean) {
    val drag = markerDrag.active ?: return
    markerDrag.active = null
    options.suspendsPanning = false
    options.apply(map)
    // Lifted without moving (a press held a moment too long, or meant as a long press) is no drop:
    // the host must not take the marker's own spot for a new position.
    if (cancelled || !drag.moved) {
        if (drag.moved && markerDragTargetExists(drag.target)) placeDraggedMarker(drag.target, drag.origin)
        notifyMarkerDrag(drag.target, MarkerDragPhase.CANCELLED, drag.origin)
    } else {
        mapView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        notifyMarkerDrag(drag.target, MarkerDragPhase.ENDED, drag.current)
    }
}

private fun YarrowMapController.markerDragTargetExists(target: MarkerDragState.Target): Boolean = when (target) {
    is MarkerDragState.Target.GroupItem -> markerGroups[target.groupId]?.items?.any { it.id == target.itemId } == true
    is MarkerDragState.Target.SingleMarker -> markers.containsKey(target.id)
    is MarkerDragState.Target.RoutePoint -> target.id in routePointIds
}

/** Moves the marker's map feature (and its registry entry) to [coordinate]. */
private fun YarrowMapController.placeDraggedMarker(target: MarkerDragState.Target, coordinate: Coordinate) {
    when (target) {
        is MarkerDragState.Target.GroupItem -> {
            val group = markerGroups[target.groupId]?.movingItem(target.itemId, coordinate) ?: return
            markerGroups[target.groupId] = group
            // Only the features change; the icons registered for the group stay.
            style?.getSourceAs<GeoJsonSource>(AnnotationId.groupSource(target.groupId))
                ?.setGeoJson(FeatureCollection.fromFeatures(markerGroupFeatures(group)))
        }
        is MarkerDragState.Target.SingleMarker -> {
            val marker = markers[target.id] ?: return
            markers[target.id] = marker.moved(coordinate)
            moveMarkerGeometry(target.id, coordinate, null)
        }
        // Not in a registry: the host redraws the route from the new position.
        is MarkerDragState.Target.RoutePoint -> moveMarkerGeometry(target.id, coordinate, null)
    }
}

private fun YarrowMapController.notifyMarkerDrag(target: MarkerDragState.Target, phase: MarkerDragPhase, coordinate: Coordinate) {
    when (target) {
        is MarkerDragState.Target.GroupItem ->
            markerDrag.groupHandlers[target.groupId]?.invoke(target.itemId, phase, coordinate)
        is MarkerDragState.Target.SingleMarker -> {
            markerDrag.markerHandler?.invoke(target.id, phase, coordinate)
            // The 2.0 callbacks (onMarkerDragStart / onMarkerDrag / onMarkerDragEnd).
            when (phase) {
                MarkerDragPhase.BEGAN -> onMarkerDragStartHandler?.invoke(target.id, coordinate)
                MarkerDragPhase.CHANGED -> onMarkerDragMoveHandler?.invoke(target.id, coordinate)
                MarkerDragPhase.ENDED, MarkerDragPhase.CANCELLED -> onMarkerDragEndHandler?.invoke(target.id, coordinate)
            }
        }
        is MarkerDragState.Target.RoutePoint -> markerDrag.routeHandler?.invoke(target.role, phase, coordinate)
    }
}

// --- Touch handling ---

/**
 * Watches the map view's touches (its OnTouchListener, which runs before MapLibre's gesture
 * detectors): a press that rests 0.3 s on a draggable marker within a few dp picks it up; from then
 * on the touch belongs to the drag until it lifts. A second finger or a press that wanders off first
 * is a map gesture.
 */
internal class MarkerDragTouchHandler(private val controller: YarrowMapController) {

    private var down: ScreenPoint? = null
    private var last: ScreenPoint? = null

    /** A drag picked up in this touch owns it until the finger lifts (also after an aborted drag). */
    private var owning = false
    private val pickUp = Runnable { pickUpIfOnMarker() }

    fun onTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPickUp()
                owning = false
                down = ScreenPoint(event.x, event.y)
                last = down
                if (controller.hasDraggableMarkers) {
                    controller.mainHandler.postDelayed(pickUp, MarkerDragState.PICK_UP_DELAY_MS)
                }
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger is a map gesture (pinch, rotate), unless a drag already owns the touch.
                if (!owning) cancelPickUp()
                return owning
            }
            MotionEvent.ACTION_MOVE -> {
                val point = ScreenPoint(event.x, event.y)
                last = point
                if (owning) {
                    controller.moveMarkerDrag(point)
                    return true
                }
                val start = down
                val slop = MarkerDragState.ALLOWABLE_MOVEMENT_DP * controller.density
                if (start != null && hypot(point.x - start.x, point.y - start.y) > slop) cancelPickUp()
                return false
            }
            MotionEvent.ACTION_UP -> {
                cancelPickUp()
                if (!owning) return false
                owning = false
                controller.endMarkerDrag(cancelled = false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPickUp()
                if (!owning) return false
                owning = false
                controller.endMarkerDrag(cancelled = true)
                return true
            }
        }
        return owning
    }

    private fun cancelPickUp() {
        controller.mainHandler.removeCallbacks(pickUp)
    }

    private fun pickUpIfOnMarker() {
        val point = last ?: return
        if (!controller.beginMarkerDrag(point)) return
        owning = true
        // End MapLibre's handling of this touch: no pan, long press or tap alongside the drag.
        // onTouchEvent (not dispatchTouchEvent) bypasses this listener.
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, point.x, point.y, 0)
        controller.mapView.onTouchEvent(cancel)
        cancel.recycle()
    }
}
