// The turn arrow of a maneuver, drawn from paths so every kind / direction combination has a glyph
// (icon sets have no sharp turns, and no roundabout exits by angle) and it scales crisply to any
// size. Port of the iOS SDK's Navigation/UI/ManeuverIcon.swift.
//
// Glyphs are built in abstract "glyph units" (stem width 0.17, stem 0.5 to 0.65 long, y pointing
// down) and fitted into the view's square at a fixed scale, so every glyph shares the same line
// weight whatever its shape; only glyphs wider than the reference extent shrink. The geometry is
// pure Kotlin (GlyphPath, ManeuverGlyph), so its bounds are unit-tested.
//
// Right-hand traffic: U-turns loop to the left and roundabouts are driven counter-clockwise.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.Maneuver
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A maneuver arrow: a thick rounded stem rising from the bottom that bends by the maneuver's
 * direction, ending in an arrowhead. Straight / depart / continue point up, U-turns loop back down
 * to the left, roundabouts show the ring with the exit taken, an intermediate stop shows a map
 * pin and the arrival a checkered flag.
 *
 * The icon fills the size you give it (it stays square and centred):
 *
 * ```
 * ManeuverIcon(Maneuver.Kind.TURN, Maneuver.Direction.SHARP_LEFT, Modifier.size(20.dp), color = Color.Black)
 * ```
 *
 * @param kind what the maneuver does.
 * @param direction which way it turns (`angle` sets the bend of the arrow).
 * @param color fill colour of the glyph.
 */
@Composable
fun ManeuverIcon(
    kind: Maneuver.Kind,
    direction: Maneuver.Direction,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    val label = NavigationLocalizer().instruction(kind, direction, street = null)
    val semantics = Modifier.clearAndSetSemantics {
        contentDescription = label
        role = Role.Image
    }
    if (kind == Maneuver.Kind.ARRIVE || kind == Maneuver.Kind.WAYPOINT) {
        // The symbol fills its box edge to edge, where the arrows keep a margin: shown at 80 %.
        BoxWithConstraints(modifier.then(semantics), contentAlignment = Alignment.Center) {
            val side = min(maxWidth, maxHeight)
            NavigationSymbolIcon(
                if (kind == Maneuver.Kind.ARRIVE) NavigationSymbol.FLAG_CHECKERED else NavigationSymbol.MAP_PIN,
                pointSize = side * 0.8f, tint = color,
            )
        }
        return
    }
    val glyph = remember(kind, direction) { ManeuverGlyph(kind, direction) }
    Spacer(
        modifier
            .then(semantics)
            .drawWithCache {
                val side = min(size.width, size.height)
                val placement = glyph.placement(size.width.toDouble(), size.height.toDouble())
                val stem = glyph.stem.toPath(placement)
                val head = glyph.head.toPath(placement)
                val secondary = if (glyph.secondary.isEmpty) null else glyph.secondary.toPath(placement)
                val scale = placement.scale.toFloat()
                val stemStroke = Stroke(ManeuverGlyph.LINE_WIDTH.toFloat() * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val roundingStroke = Stroke(ManeuverGlyph.HEAD_ROUNDING.toFloat() * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val secondaryStroke = Stroke(ManeuverGlyph.SECONDARY_LINE_WIDTH.toFloat() * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind {
                    if (side <= 0f) return@onDrawBehind
                    if (secondary != null) drawPath(secondary, color.copy(alpha = color.alpha * 0.35f), style = secondaryStroke)
                    // Stem and arrowhead overlap: drawn opaque into one layer at the colour's alpha,
                    // so a translucent colour still renders as one even shape.
                    val opaque = color.copy(alpha = 1f)
                    fun drawGlyph() {
                        drawPath(stem, opaque, style = stemStroke)
                        drawPath(head, opaque)
                        drawPath(head, opaque, style = roundingStroke)
                    }
                    if (color.alpha >= 1f) {
                        drawGlyph()
                    } else {
                        drawIntoCanvas { canvas ->
                            canvas.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = color.alpha })
                            drawGlyph()
                            canvas.restore()
                        }
                    }
                }
            },
    )
}

/** The icon of a maneuver. */
@Composable
fun ManeuverIcon(maneuver: Maneuver, modifier: Modifier = Modifier, color: Color = Color.White) {
    ManeuverIcon(maneuver.kind, maneuver.direction, modifier, color)
}

// --- Glyph geometry ---

/** A point in glyph units (y down). */
internal data class GlyphPoint(val x: Double, val y: Double) {
    operator fun plus(other: GlyphPoint) = GlyphPoint(x + other.x, y + other.y)
    operator fun minus(other: GlyphPoint) = GlyphPoint(x - other.x, y - other.y)
    operator fun times(factor: Double) = GlyphPoint(x * factor, y * factor)
}

/** An axis-aligned box in glyph units. */
internal data class GlyphRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val center: GlyphPoint get() = GlyphPoint((left + right) / 2, (top + bottom) / 2)

    fun inset(by: Double) = GlyphRect(left + by, top + by, right - by, bottom - by)

    fun union(other: GlyphRect) =
        GlyphRect(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))
}

/** Where a glyph is drawn: glyph point p goes to origin + (p - mid) x scale. */
internal data class GlyphPlacement(val originX: Double, val originY: Double, val mid: GlyphPoint, val scale: Double) {
    fun map(point: GlyphPoint): Offset =
        Offset((originX + (point.x - mid.x) * scale).toFloat(), (originY + (point.y - mid.y) * scale).toFloat())
}

/** Path operations in glyph units, with tight bounds (control points excluded, like SwiftUI's `Path.boundingRect`). */
internal class GlyphPath {

    private sealed class Op {
        data class MoveTo(val point: GlyphPoint) : Op()
        data class LineTo(val point: GlyphPoint) : Op()
        data class QuadTo(val control: GlyphPoint, val point: GlyphPoint) : Op()
        data class CubicTo(val control1: GlyphPoint, val control2: GlyphPoint, val point: GlyphPoint) : Op()
        data class Circle(val center: GlyphPoint, val radius: Double) : Op()
        data object Close : Op()
    }

    private val ops = ArrayList<Op>()

    val isEmpty: Boolean
        get() = ops.isEmpty()

    fun moveTo(point: GlyphPoint) {
        ops += Op.MoveTo(point)
    }

    fun lineTo(point: GlyphPoint) {
        ops += Op.LineTo(point)
    }

    fun quadTo(control: GlyphPoint, point: GlyphPoint) {
        ops += Op.QuadTo(control, point)
    }

    fun cubicTo(control1: GlyphPoint, control2: GlyphPoint, point: GlyphPoint) {
        ops += Op.CubicTo(control1, control2, point)
    }

    fun circle(center: GlyphPoint, radius: Double) {
        ops += Op.Circle(center, radius)
    }

    fun close() {
        ops += Op.Close
    }

    /** The box the path covers (curves by their extrema, not their control points); `null` when empty. */
    fun tightBounds(): GlyphRect? {
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        fun add(point: GlyphPoint) {
            left = min(left, point.x)
            top = min(top, point.y)
            right = max(right, point.x)
            bottom = max(bottom, point.y)
        }
        var current = GlyphPoint(0.0, 0.0)
        for (op in ops) {
            when (op) {
                is Op.MoveTo -> {
                    add(op.point)
                    current = op.point
                }
                is Op.LineTo -> {
                    add(op.point)
                    current = op.point
                }
                is Op.QuadTo -> {
                    add(op.point)
                    for (t in quadExtrema(current.x, op.control.x, op.point.x) + quadExtrema(current.y, op.control.y, op.point.y)) {
                        add(quadAt(current, op.control, op.point, t))
                    }
                    current = op.point
                }
                is Op.CubicTo -> {
                    add(op.point)
                    val roots = cubicExtrema(current.x, op.control1.x, op.control2.x, op.point.x) +
                        cubicExtrema(current.y, op.control1.y, op.control2.y, op.point.y)
                    for (t in roots) add(cubicAt(current, op.control1, op.control2, op.point, t))
                    current = op.point
                }
                is Op.Circle -> {
                    add(GlyphPoint(op.center.x - op.radius, op.center.y - op.radius))
                    add(GlyphPoint(op.center.x + op.radius, op.center.y + op.radius))
                }
                Op.Close -> Unit
            }
        }
        return if (left.isInfinite()) null else GlyphRect(left, top, right, bottom)
    }

    /** The path drawn at [placement]. */
    fun toPath(placement: GlyphPlacement): Path = Path().apply {
        for (op in ops) {
            when (op) {
                is Op.MoveTo -> placement.map(op.point).let { moveTo(it.x, it.y) }
                is Op.LineTo -> placement.map(op.point).let { lineTo(it.x, it.y) }
                is Op.QuadTo -> {
                    val control = placement.map(op.control)
                    val point = placement.map(op.point)
                    quadraticTo(control.x, control.y, point.x, point.y)
                }
                is Op.CubicTo -> {
                    val control1 = placement.map(op.control1)
                    val control2 = placement.map(op.control2)
                    val point = placement.map(op.point)
                    cubicTo(control1.x, control1.y, control2.x, control2.y, point.x, point.y)
                }
                is Op.Circle -> {
                    val center = placement.map(op.center)
                    val radius = (op.radius * placement.scale).toFloat()
                    addOval(Rect(center.x - radius, center.y - radius, center.x + radius, center.y + radius))
                }
                Op.Close -> close()
            }
        }
    }

    private companion object {
        fun quadExtrema(p0: Double, p1: Double, p2: Double): List<Double> {
            val denominator = p0 - 2 * p1 + p2
            if (abs(denominator) < 1e-12) return emptyList()
            val t = (p0 - p1) / denominator
            return if (t > 0 && t < 1) listOf(t) else emptyList()
        }

        fun cubicExtrema(p0: Double, p1: Double, p2: Double, p3: Double): List<Double> {
            // Roots of the derivative a t^2 + b t + c.
            val a = -p0 + 3 * p1 - 3 * p2 + p3
            val b = 2 * (p0 - 2 * p1 + p2)
            val c = p1 - p0
            val roots = if (abs(a) < 1e-12) {
                if (abs(b) < 1e-12) emptyList() else listOf(-c / b)
            } else {
                val discriminant = b * b - 4 * a * c
                if (discriminant < 0) {
                    emptyList()
                } else {
                    val s = sqrt(discriminant)
                    listOf((-b + s) / (2 * a), (-b - s) / (2 * a))
                }
            }
            return roots.filter { it > 0 && it < 1 }
        }

        fun quadAt(p0: GlyphPoint, control: GlyphPoint, p: GlyphPoint, t: Double): GlyphPoint {
            val u = 1 - t
            return p0 * (u * u) + control * (2 * u * t) + p * (t * t)
        }

        fun cubicAt(p0: GlyphPoint, c1: GlyphPoint, c2: GlyphPoint, p: GlyphPoint, t: Double): GlyphPoint {
            val u = 1 - t
            return p0 * (u * u * u) + c1 * (3 * u * u * t) + c2 * (3 * u * t * t) + p * (t * t * t)
        }
    }
}

/** Centre lines and arrowhead of one maneuver glyph, in glyph units (y down, stem base at y = 1). */
internal class ManeuverGlyph(kind: Maneuver.Kind, direction: Maneuver.Direction) {

    companion object {
        /** Stem width. */
        const val LINE_WIDTH = 0.17

        /** Width of de-emphasised lines (the roundabout ring). */
        const val SECONDARY_LINE_WIDTH = 0.1

        /** Arrowhead length along the direction of travel, and half its base width. */
        const val HEAD_LENGTH = 0.3
        const val HEAD_HALF_WIDTH = 0.25

        /** Width of the outline that rounds the arrowhead's corners. */
        const val HEAD_ROUNDING = 0.05

        /** Glyphs no larger than this (in either axis) are drawn at the same scale. */
        const val REFERENCE_EXTENT = 1.3
    }

    /** Centre line of the stem, stroked at [LINE_WIDTH]. */
    val stem = GlyphPath()

    /** De-emphasised centre lines, stroked at [SECONDARY_LINE_WIDTH]. */
    val secondary = GlyphPath()

    /** The arrowhead triangle, filled. */
    val head = GlyphPath()

    /** Everything the glyph covers, stroke widths included. */
    val bounds: GlyphRect

    init {
        when (kind) {
            Maneuver.Kind.UTURN -> buildUTurn()
            Maneuver.Kind.ROUNDABOUT -> buildRoundabout(direction.angle)
            Maneuver.Kind.TURN -> when (direction) {
                Maneuver.Direction.STRAIGHT -> buildStraight()
                Maneuver.Direction.UTURN -> buildUTurn()
                else -> buildTurn(direction.angle)
            }
            Maneuver.Kind.DEPART, Maneuver.Kind.CONTINUE, Maneuver.Kind.WAYPOINT, Maneuver.Kind.ARRIVE -> buildStraight()
        }
        var box = stem.tightBounds()!!.inset(-LINE_WIDTH / 2).union(head.tightBounds()!!.inset(-HEAD_ROUNDING / 2))
        secondary.tightBounds()?.let { box = box.union(it.inset(-SECONDARY_LINE_WIDTH / 2)) }
        bounds = box
    }

    /** The glyph fitted into the square centred in a [width] x [height] area. */
    fun placement(width: Double, height: Double): GlyphPlacement {
        val extent = maxOf(bounds.width, bounds.height, REFERENCE_EXTENT)
        val scale = min(width, height) / extent
        return GlyphPlacement(width / 2, height / 2, bounds.center, scale)
    }

    // --- Shapes ---

    private fun buildStraight() {
        stem.moveTo(GlyphPoint(0.0, 1.0))
        stem.lineTo(GlyphPoint(0.0, 0.34))
        arrowHead(GlyphPoint(0.0, 0.34), GlyphPoint(0.0, -1.0))
    }

    /** A stem going up that bends by [angle] degrees (negative = left) into the arrowhead. */
    private fun buildTurn(angle: Double) {
        val magnitude = abs(angle)
        // Sharper turns bend lower and run longer after the bend, so the arrowhead (which then
        // points back down) stays clear of the stem.
        val bendY = if (magnitude <= 60) 0.58 else if (magnitude <= 100) 0.5 else 0.36
        val exitLength = if (magnitude <= 100) 0.18 else 0.33
        val radius = 0.22

        val radians = angle * PI / 180
        val direction = GlyphPoint(sin(radians), -cos(radians))
        val corner = GlyphPoint(0.0, bendY)

        stem.moveTo(GlyphPoint(0.0, 1.0))
        stem.lineTo(GlyphPoint(0.0, bendY + radius))
        stem.quadTo(corner, corner + direction * radius)
        val base = corner + direction * (radius + exitLength)
        stem.lineTo(base)
        arrowHead(base, direction)
    }

    /** Up, a half loop to the left, and back down. */
    private fun buildUTurn() {
        val radius = 0.26
        val loopY = 0.5
        val centerX = -radius
        val k = radius * 0.5523 // cubic Bezier handle length for a quarter circle
        val top = loopY - radius

        stem.moveTo(GlyphPoint(0.0, 1.0))
        stem.lineTo(GlyphPoint(0.0, loopY))
        stem.cubicTo(GlyphPoint(0.0, loopY - k), GlyphPoint(centerX + k, top), GlyphPoint(centerX, top))
        stem.cubicTo(GlyphPoint(centerX - k, top), GlyphPoint(centerX - radius, loopY - k), GlyphPoint(centerX - radius, loopY))
        val base = GlyphPoint(centerX - radius, loopY + 0.12)
        stem.lineTo(base)
        arrowHead(base, GlyphPoint(0.0, 1.0))
    }

    /**
     * Entry from the bottom, counter-clockwise around the ring to the exit, then out radially. The
     * exit sits where [angle] points: 0 = straight across, +90 = first exit on the right.
     */
    private fun buildRoundabout(angle: Double) {
        // A ring wide enough to read as a ring next to the thick stroke.
        val center = GlyphPoint(0.0, 0.42)
        val radius = 0.28
        // Beyond +-135 degrees the exit would overlap the entry; clamp to keep the glyph readable.
        val exitAngle = min(max(angle, -135.0), 135.0)

        // Parametric angle on screen (y down): 90 is the bottom (entry), decreasing angles run
        // counter-clockwise. The exit for a heading of `exitAngle` sits at `exitAngle - 90`.
        val entryParam = 90.0
        val endParam = exitAngle - 90
        fun point(degrees: Double): GlyphPoint {
            val r = degrees * PI / 180
            return GlyphPoint(center.x + radius * cos(r), center.y + radius * sin(r))
        }

        // The entry merges into the ring with a curve instead of meeting it at a right angle: the
        // arc proper starts 35 degrees past the bottom of the ring, and the curve's control point
        // sits where the vertical stem meets the ring's tangent there.
        val blendParam = entryParam - 35
        val blend = point(blendParam)
        val b = blendParam * PI / 180
        val tangent = GlyphPoint(sin(b), -cos(b)) // counter-clockwise direction
        val control = GlyphPoint(0.0, blend.y + (blend.x / tangent.x) * -tangent.y)
        stem.moveTo(GlyphPoint(0.0, 1.0))
        stem.lineTo(GlyphPoint(0.0, control.y + 0.1))
        stem.quadTo(control, blend)
        // Sampled rather than an arc so the sweep direction cannot flip with the y-down space.
        val samples = 32
        for (i in 1..samples) {
            stem.lineTo(point(blendParam + (endParam - blendParam) * i / samples))
        }
        val exitPoint = point(endParam)
        val r = endParam * PI / 180
        val outward = GlyphPoint(cos(r), sin(r))
        val base = exitPoint + outward * 0.08
        stem.lineTo(base)
        arrowHead(base, outward)

        secondary.circle(center, radius)
    }

    /** A triangle whose base is centred on [base], pointing along [direction] (a unit vector). */
    private fun arrowHead(base: GlyphPoint, direction: GlyphPoint) {
        val normal = GlyphPoint(-direction.y, direction.x)
        head.moveTo(base + normal * HEAD_HALF_WIDTH)
        head.lineTo(base + direction * HEAD_LENGTH)
        head.lineTo(base + normal * -HEAD_HALF_WIDTH)
        head.close()
    }
}

// --- Preview ---

@Preview
@Composable
private fun ManeuverIconPreview() {
    val samples = listOf(
        Maneuver.Kind.DEPART to Maneuver.Direction.STRAIGHT, Maneuver.Kind.CONTINUE to Maneuver.Direction.STRAIGHT,
        Maneuver.Kind.TURN to Maneuver.Direction.SLIGHT_LEFT, Maneuver.Kind.TURN to Maneuver.Direction.LEFT,
        Maneuver.Kind.TURN to Maneuver.Direction.SHARP_LEFT, Maneuver.Kind.TURN to Maneuver.Direction.SLIGHT_RIGHT,
        Maneuver.Kind.TURN to Maneuver.Direction.RIGHT, Maneuver.Kind.TURN to Maneuver.Direction.SHARP_RIGHT,
        Maneuver.Kind.UTURN to Maneuver.Direction.UTURN, Maneuver.Kind.ROUNDABOUT to Maneuver.Direction.RIGHT,
        Maneuver.Kind.ROUNDABOUT to Maneuver.Direction.STRAIGHT, Maneuver.Kind.ROUNDABOUT to Maneuver.Direction.LEFT,
        Maneuver.Kind.ROUNDABOUT to Maneuver.Direction.SHARP_LEFT, Maneuver.Kind.ARRIVE to Maneuver.Direction.STRAIGHT,
    )
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        samples.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (kind, direction) ->
                    Box(
                        Modifier
                            .size(64.dp)
                            .background(NavigationUIStyle.brandColor, ContinuousRoundedShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        ManeuverIcon(kind, direction, Modifier.size(44.dp))
                    }
                }
            }
        }
    }
}
