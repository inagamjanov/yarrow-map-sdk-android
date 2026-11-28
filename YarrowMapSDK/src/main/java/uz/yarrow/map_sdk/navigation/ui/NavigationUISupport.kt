// Android-only helpers of the drop-in navigation UI, standing in for what SwiftUI gives the iOS
// components for free: continuous ("squircle") corners, soft Gaussian shadows, Dynamic Type caps
// and scaled metrics, the system text styles, rolling numeric text (`.contentTransition(.numericText())`),
// text that shrinks to fit (`.minimumScaleFactor`), and touch handling that lets the map between
// the cards keep its gestures.

package uz.yarrow.map_sdk.navigation.ui

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.yarrow.map_sdk.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// --- Continuous corners ---

/**
 * A rounded rectangle with continuous ("squircle") corners, like SwiftUI's
 * `RoundedRectangle(cornerRadius:style: .continuous)`: each corner eases into the straight edges
 * instead of meeting them at a circular arc's sharp change of curvature. The curve is Figma's
 * corner smoothing at 60 %, which matches the iOS shape.
 */
internal class ContinuousRoundedShape(private val cornerRadius: Dp, private val smoothing: Float = 0.6f) : Shape {

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = with(density) { cornerRadius.toPx() }
        return Outline.Generic(continuousRoundedRect(size.width, size.height, radius, smoothing))
    }

    override fun equals(other: Any?): Boolean =
        other is ContinuousRoundedShape && other.cornerRadius == cornerRadius && other.smoothing == smoothing

    override fun hashCode(): Int = 31 * cornerRadius.hashCode() + smoothing.hashCode()
}

/** The outline of a [width] x [height] rectangle whose corners are continuous curves of [radius]. */
private fun continuousRoundedRect(width: Float, height: Float, radius: Float, smoothing: Float): Path {
    val path = Path()
    if (width <= 0f || height <= 0f) return path
    val budget = min(width, height) / 2
    val r = min(radius, budget).toDouble()
    if (r <= 0.0) {
        path.addRect(Rect(0f, 0f, width, height))
        return path
    }
    // Figma's corner smoothing: the curve takes p along each edge, a cubic easing into a circular
    // arc of (90 - 90 x smoothing) degrees centred on the diagonal.
    val corner = squircleCorner(r, min(smoothing.toDouble(), budget / r - 1), budget.toDouble())
    val p = corner.p.toFloat()
    val a = corner.a.toFloat()
    val b = corner.b.toFloat()
    val c = corner.c.toFloat()
    val d = corner.d.toFloat()
    val arc = corner.arcDegrees.toFloat()
    val rf = r.toFloat()
    val w = width
    val h = height

    path.moveTo(w - p, 0f)
    // Top right.
    path.cubicTo(w - p + a, 0f, w - p + a + b, 0f, w - p + a + b + c, d)
    path.arcTo(Rect(w - 2 * rf, 0f, w, 2 * rf), -45f - arc / 2, arc, false)
    path.cubicTo(w, p - a - b, w, p - a, w, p)
    path.lineTo(w, h - p)
    // Bottom right.
    path.cubicTo(w, h - p + a, w, h - p + a + b, w - d, h - p + a + b + c)
    path.arcTo(Rect(w - 2 * rf, h - 2 * rf, w, h), 45f - arc / 2, arc, false)
    path.cubicTo(w - p + a + b, h, w - p + a, h, w - p, h)
    path.lineTo(p, h)
    // Bottom left.
    path.cubicTo(p - a, h, p - a - b, h, p - a - b - c, h - d)
    path.arcTo(Rect(0f, h - 2 * rf, 2 * rf, h), 135f - arc / 2, arc, false)
    path.cubicTo(0f, h - p + a + b, 0f, h - p + a, 0f, h - p)
    path.lineTo(0f, p)
    // Top left.
    path.cubicTo(0f, p - a, 0f, p - a - b, d, p - a - b - c)
    path.arcTo(Rect(0f, 0f, 2 * rf, 2 * rf), 225f - arc / 2, arc, false)
    path.cubicTo(p - a - b, 0f, p - a, 0f, p, 0f)
    path.close()
    return path
}

private class SquircleCorner(val p: Double, val a: Double, val b: Double, val c: Double, val d: Double, val arcDegrees: Double)

/** The measures of one smoothed corner (Figma's `getPathParamsForCorner`, smoothing not preserved). */
private fun squircleCorner(radius: Double, smoothing: Double, budget: Double): SquircleCorner {
    val s = max(smoothing, 0.0)
    val p = min((1 + s) * radius, budget)
    val arcMeasure = 90 * (1 - s)
    val arcSectionLength = sin(radians(arcMeasure / 2)) * radius * sqrt(2.0)
    val angleAlpha = (90 - arcMeasure) / 2
    val p3ToP4Distance = radius * tan(radians(angleAlpha / 2))
    val angleBeta = 45 * s
    val c = p3ToP4Distance * cos(radians(angleBeta))
    val d = c * tan(radians(angleBeta))
    val b = (p - arcSectionLength - c - d) / 3
    return SquircleCorner(p = p, a = 2 * b, b = b, c = c, d = d, arcDegrees = arcMeasure)
}

private fun radians(degrees: Double): Double = degrees * PI / 180

// --- Shadows ---

/**
 * A soft drop shadow under [shape], like SwiftUI's `.shadow(color:radius:x:y:)`: a Gaussian blur
 * whose standard deviation is [radius], offset down by [offsetY]. Drawn with a shadow layer (API
 * 28+, where hardware rendering supports it); older versions get an elevation shadow.
 */
internal fun Modifier.softShadow(shape: Shape, radius: Dp, offsetY: Dp, color: Color): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val path = Path().apply {
                when (outline) {
                    is Outline.Generic -> addPath(outline.path)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Rectangle -> addRect(outline.rect)
                }
            }.asAndroidPath()
            // Skia's blur radius for a standard deviation: sigma = 0.57735 x radius + 0.5. The shape
            // itself is transparent: only its shadow shows. (A shadow layer's alpha is its colour's,
            // whatever the paint's: fade such a shadow with an offscreen layer, not ModulateAlpha.)
            val sigma = radius.toPx()
            val blur = max((sigma - 0.5f) / 0.57735f, 0.1f)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = android.graphics.Color.TRANSPARENT
                setShadowLayer(blur, 0f, offsetY.toPx(), color.toArgb())
            }
            onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawPath(path, paint) } }
        }
    } else {
        shadow(elevation = radius / 2, shape = shape, clip = false)
    }

// --- Touches ---

/**
 * `false` while the chrome sits invisible under the maneuver-list panel: no click, gesture or
 * touch sink is attached, so the invisible chrome neither takes touches nor blocks the map.
 */
internal val LocalChromeInteractive = compositionLocalOf { true }

/**
 * Takes the touches that start on the element (iOS `.contentShape`), so the map underneath never
 * sees them. Without it Compose passes a touch between components straight to the map.
 */
internal fun Modifier.chromeTouchSink(enabled: Boolean): Modifier =
    if (!enabled) this else pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false) } }

// --- Dynamic Type ---

/** iOS Dynamic Type caps, as font scales (body size at the cap / 17). */
internal object DynamicTypeCap {
    /** `.accessibility1`: 28 / 17. */
    const val ACCESSIBILITY_1 = 1.65f

    /** `.accessibility2`: 33 / 17. */
    const val ACCESSIBILITY_2 = 1.94f
}

/** `.dynamicTypeSize(...cap)`: the font scale of [content] is at most [max]. */
@Composable
internal fun CapFontScale(max: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    if (density.fontScale <= max) {
        content()
    } else {
        CompositionLocalProvider(LocalDensity provides Density(density.density, max), content = content)
    }
}

/** `@ScaledMetric(relativeTo:)`: [base] scaled like text of size [relativeTo] (evaluate inside the cap). */
@Composable
@ReadOnlyComposable
internal fun scaledMetric(base: Dp, relativeTo: TextUnit): Dp = with(LocalDensity.current) {
    base * (relativeTo.toPx() / relativeTo.value.dp.toPx())
}

/** `.system(size:)`: a text size that ignores the user's font scale. */
@Composable
@ReadOnlyComposable
internal fun fixedSp(size: Dp): TextUnit = with(LocalDensity.current) { size.toSp() }

/** iOS `dynamicTypeSize.isAccessibilitySize` (the accessibility sizes start above xxxLarge, 1.35). */
@Composable
@ReadOnlyComposable
internal fun isAccessibilitySize(): Boolean = LocalDensity.current.fontScale > 1.35f

/** iOS Reduce Motion: the system's "Remove animations". */
internal fun areAnimationsEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

// --- Text ---

/**
 * The iOS text styles at the default ("Large") content size: size and line height in sp (the line
 * height of SF Pro at that size, so cards measure as on iOS).
 */
internal enum class NavTextStyle(val size: Float, val lineHeight: Float) {
    LARGE_TITLE(34f, 40.6f),
    TITLE2(22f, 26.2f),
    TITLE3(20f, 23.9f),
    HEADLINE(17f, 20.3f),
    BODY(17f, 20.3f),
    SUBHEADLINE(15f, 17.9f),
}

/** The rounded face (iOS SF Pro Rounded) bundled with the SDK. */
internal val RoundedFontFamily = FontFamily(
    Font(R.font.ios_rounded_regular, FontWeight.Normal),
    Font(R.font.ios_rounded_medium, FontWeight.Medium),
    Font(R.font.ios_rounded_semibold, FontWeight.SemiBold),
    Font(R.font.ios_rounded_bold, FontWeight.Bold),
    Font(R.font.ios_rounded_heavy, FontWeight.Black),
)

/** A text style of the navigation UI. [tabular] is SwiftUI's `.monospacedDigit()`. */
internal fun navText(
    style: NavTextStyle,
    weight: FontWeight = FontWeight.Normal,
    rounded: Boolean = false,
    tabular: Boolean = false,
    color: Color = Color.Unspecified,
): TextStyle = TextStyle(
    color = color,
    fontFamily = if (rounded) RoundedFontFamily else FontFamily.Default,
    fontWeight = weight,
    fontSize = style.size.sp,
    lineHeight = style.lineHeight.sp,
    fontFeatureSettings = if (tabular) "tnum" else null,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

/** [style] scaled by [factor] (size and line height). */
internal fun TextStyle.scaled(factor: Float): TextStyle =
    if (factor == 1f) this else copy(fontSize = fontSize * factor, lineHeight = lineHeight * factor)

/**
 * `.lineLimit(maxLines).minimumScaleFactor(minScale)`: [text] in [style], shrunk down to
 * [minScale] of its size when it does not fit [maxLines] lines at full size, then ellipsized.
 */
@Composable
internal fun FittedText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    minScale: Float = 1f,
) {
    if (minScale >= 1f) {
        BasicText(text, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    BoxWithConstraints(modifier) {
        val fitted = fittedTextStyle(text, style, constraints.maxWidth, maxLines, minScale)
        // Centred text is centred in the whole width it is given.
        val width = if (style.textAlign == TextAlign.Center) Modifier.fillMaxWidth() else Modifier
        BasicText(text, width, style = fitted, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * [style] shrunk (in steps of 2.5 %, down to [minScale]) until [text] fits [maxWidth] px in
 * [maxLines] lines.
 */
@Composable
internal fun fittedTextStyle(text: String, style: TextStyle, maxWidth: Int, maxLines: Int, minScale: Float): TextStyle {
    val measurer = rememberTextMeasurer()
    return remember(text, style, maxWidth, maxLines, minScale) {
        if (maxWidth == Constraints.Infinity || text.isEmpty()) return@remember style
        var scale = 1f
        var candidate = style
        while (true) {
            candidate = style.scaled(scale)
            val result = measurer.measure(
                text, candidate, maxLines = maxLines, softWrap = maxLines > 1,
                constraints = Constraints(maxWidth = maxWidth),
            )
            if (!result.hasVisualOverflow || scale <= minScale) break
            scale = max(scale - 0.025f, minScale)
        }
        candidate
    }
}

/** One slot of a rolling number: a single digit, or a run of anything else. */
internal data class NumericSlot(val text: String, val isDigit: Boolean)

/** [text] cut into rolling slots: each digit alone, each run of non-digits together ("1,2 км" -> 1 | , | 2 | " км"). */
internal fun numericSlots(text: String): List<NumericSlot> {
    val slots = ArrayList<NumericSlot>()
    val run = StringBuilder()
    for (char in text) {
        if (char.isDigit()) {
            if (run.isNotEmpty()) {
                slots += NumericSlot(run.toString(), isDigit = false)
                run.clear()
            }
            slots += NumericSlot(char.toString(), isDigit = true)
        } else {
            run.append(char)
        }
    }
    if (run.isNotEmpty()) slots += NumericSlot(run.toString(), isDigit = false)
    return slots
}

/**
 * Whether [from] and [to] have the same shape (the same slots, digit for digit), so the change
 * rolls the digits that changed; otherwise the whole text cross-fades ("990 м" -> "1 км").
 */
internal fun rollsInPlace(from: String, to: String): Boolean {
    val a = numericSlots(from)
    val b = numericSlots(to)
    return a.size == b.size && a.indices.all { a[it].isDigit == b[it].isDigit && (a[it].isDigit || a[it].text == b[it].text) }
}

/**
 * `.contentTransition(.numericText())`: digits that change roll vertically (the new one comes in
 * from below, or from above with [countsDown]) and fade, the rest stays put. A change in the
 * text's shape cross-fades it as a whole.
 */
@Composable
internal fun RollingText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    countsDown: Boolean = false,
    slideSpec: FiniteAnimationSpec<IntOffset> = tween(300, easing = EaseInOut),
    fadeSpec: FiniteAnimationSpec<Float> = tween(300, easing = EaseInOut),
) {
    val slots = remember(text) { numericSlots(text) }
    AnimatedContent(
        targetState = slots,
        modifier = modifier,
        contentKey = { current -> current.map { if (it.isDigit) "#" else it.text } },
        transitionSpec = { fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec) using SizeTransform(clip = false) },
        label = "numericText",
    ) { current ->
        Row {
            current.forEach { slot ->
                if (!slot.isDigit) {
                    BasicText(slot.text, style = style, maxLines = 1, softWrap = false)
                } else {
                    AnimatedContent(
                        targetState = slot.text,
                        transitionSpec = {
                            val direction = if (countsDown) -1 else 1
                            (slideInVertically(slideSpec) { height -> height / 2 * direction } + fadeIn(fadeSpec)) togetherWith
                                (slideOutVertically(slideSpec) { height -> -height / 2 * direction } + fadeOut(fadeSpec)) using
                                SizeTransform(clip = false)
                        },
                        label = "numericSlot",
                    ) { digit -> BasicText(digit, style = style, maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}
