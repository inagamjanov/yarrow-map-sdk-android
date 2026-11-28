// The user's current speed, as a round speedometer: whole km/h in the middle, the unit in the gap
// at the bottom, and a gauge arc around them that fills with the accent towards full scale. Port
// of the iOS SDK's Navigation/UI/SpeedIndicator.swift.
//
//  - SpeedIndicator: driven by a navigation session (`NavigationLocation.speed`), shown while
//    navigating; NavigationOverlay places it under the banner, level with the mute button. Its
//    full scale follows the travel mode (car 120, bicycle 40, on foot 12 km/h).
//  - SpeedBadge: the same speedometer for any speed source, e.g. the host's own location client on
//    a browse map, on the SDK's card, a material-like surface, or a surface of the host's own.
//
// Below walking pace GPS speed is noise, so the badge reads 0 rather than flickering 1..4. The
// digits roll from one value to the next and the arc eases after them, so a 1 Hz location stream
// reads as a moving needle rather than a ticking counter.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import kotlin.math.max
import kotlin.math.min

/**
 * A round speedometer with the current navigation speed in km/h. Shown while a session is running
 * and a location is known; renders nothing otherwise (and after arrival).
 *
 * ```
 * SpeedIndicator(navigator)
 * ```
 *
 * `NavigationOverlay` places it under the banner on the leading side, level with the mute button.
 *
 * @param navigator the navigation session whose speed to show.
 * @param accentColor tint of the gauge arc and the unit; `null` uses the SDK brand orange.
 * @param maxSpeed the gauge's full scale, in km/h; `null` follows the route's travel mode: 120 by
 *   car, 40 by bicycle, 12 on foot.
 */
@Composable
fun SpeedIndicator(
    navigator: NavigationManager,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    maxSpeed: Double? = null,
) {
    val state by navigator.state.collectAsStateWithLifecycle()
    val location by navigator.location.collectAsStateWithLifecycle()
    val route by navigator.route.collectAsStateWithLifecycle()
    val visible = state == NavigationManager.State.NAVIGATING || state == NavigationManager.State.REROUTING
    SpeedBadge(
        speed = if (visible) location?.speed else null,
        modifier = modifier,
        accentColor = accentColor,
        maxSpeed = maxSpeed ?: SpeedIndicator.fullScale(route?.profile),
    )
}

/** Internal helpers of [SpeedIndicator] (iOS static members). */
internal object SpeedIndicator {

    /** Diameter of the badge. */
    val diameter: Dp = SpeedBadge.DEFAULT_DIAMETER

    /** The full scale for a travel mode: a walk fills the arc as a drive at 120 km/h does. */
    fun fullScale(profile: RouteProfile?): Double = when (profile) {
        RouteProfile.FOOT -> 12.0
        RouteProfile.BICYCLE -> 40.0
        RouteProfile.CAR, null -> SpeedBadge.DEFAULT_MAX_SPEED
    }
}

/** The defaults and surfaces of the `SpeedBadge` composable. */
object SpeedBadge {

    /** What the badge is drawn on. */
    enum class Surface {
        /**
         * A solid adaptive card (white / elevated grey) with a hairline and a soft shadow: the
         * navigation UI's look; reads over any base map, satellite included.
         */
        CARD,

        /** A translucent surface with a hairline and a soft shadow, for map chrome of that kind. */
        MATERIAL,

        /** Nothing: the host puts a surface of its own behind the badge (e.g. its buttons' background). */
        PLAIN,
    }

    /** The default diameter. */
    val DEFAULT_DIAMETER: Dp = 58.dp

    /** The default full scale of the gauge, in km/h. */
    const val DEFAULT_MAX_SPEED: Double = 120.0
}

/**
 * A round speedometer for any speed source: whole km/h (the digits roll as the value changes) over
 * the unit, in the SDK language, inside a 250 degree gauge arc (open at the bottom, where the unit
 * sits) that fills with the accent up to [maxSpeed]. Renders nothing while [speed] is `null`, and
 * animates in and out.
 *
 * ```
 * SpeedBadge(speed = location.speed)                                  // m/s
 * SpeedBadge(speed, diameter = 48.dp, surface = SpeedBadge.Surface.PLAIN)
 * SpeedBadge(speed, maxSpeed = 60.0)                                  // a city scale
 * ```
 *
 * @param speed ground speed in m/s; `null` hides the badge.
 * @param accentColor tint of the gauge arc and the unit; `null` uses the SDK brand orange.
 * @param diameter badge size (at least 36 dp); the text and the arc scale with it.
 * @param maxSpeed the speed, in km/h, that fills the arc (faster stays full).
 * @param surface what the badge is drawn on.
 */
@Composable
fun SpeedBadge(
    speed: Double?,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    diameter: Dp = SpeedBadge.DEFAULT_DIAMETER,
    maxSpeed: Double = SpeedBadge.DEFAULT_MAX_SPEED,
    surface: SpeedBadge.Surface = SpeedBadge.Surface.CARD,
) {
    val side = max(diameter, 36.dp)
    val scale = max(maxSpeed, 1.0)
    // The last speed shown, so the gauge keeps its reading while it animates out.
    val shown = remember { SpeedHolder() }
    if (speed != null) shown.value = speed
    Box(modifier) {
        AnimatedVisibility(
            visible = speed != null,
            enter = scaleIn(NavigationUIStyle.contentAnimation(), initialScale = 0.85f) + fadeIn(NavigationUIStyle.contentAnimation()),
            exit = scaleOut(NavigationUIStyle.contentAnimation(), targetScale = 0.85f) + fadeOut(NavigationUIStyle.contentAnimation()),
            label = "speedBadge",
        ) {
            SpeedGauge(
                kmh = NavigationLocalizer.speedValue(shown.value),
                accentColor = accentColor,
                diameter = side,
                maxSpeed = scale,
                modifier = Modifier.badgeSurface(surface),
            )
        }
    }
}

private class SpeedHolder(var value: Double = 0.0)

@Composable
private fun Modifier.badgeSurface(surface: SpeedBadge.Surface): Modifier {
    val colors = NavigationUIStyle.colors()
    val interactive = LocalChromeInteractive.current
    return when (surface) {
        // Not clipped: the digits roll past the face's edge unclipped, as on iOS.
        SpeedBadge.Surface.CARD -> this
            .softShadow(CircleShape, radius = 10.dp, offsetY = 3.dp, color = NavigationUIStyle.shadowColor)
            .background(colors.cardBackground, CircleShape)
            .border(0.5.dp, colors.hairline, CircleShape)
            .chromeTouchSink(interactive)
        SpeedBadge.Surface.MATERIAL -> this
            .softShadow(CircleShape, radius = 7.dp, offsetY = 2.dp, color = Color.Black.copy(alpha = 0.12f))
            .background(colors.materialSurface, CircleShape)
            .border(0.5.dp, colors.materialStroke, CircleShape)
            .chromeTouchSink(interactive)
        SpeedBadge.Surface.PLAIN -> this.chromeTouchSink(interactive)
    }
}

/** The arc's sweep and where it starts, clockwise from 3 o'clock: 250 degrees centred on the top, a 110 degree gap at the bottom. */
private const val SWEEP_DEGREES = 250f
private const val START_DEGREES = 90f + (360f - SWEEP_DEGREES) / 2

/** The badge's face: the arc, the digits and the unit. */
@Composable
private fun SpeedGauge(kmh: Int, accentColor: Color?, diameter: Dp, maxSpeed: Double, modifier: Modifier) {
    val colors = NavigationUIStyle.colors()
    val accent = NavigationUIStyle.accent(accentColor)
    val localizer = NavigationLocalizer()
    val fraction by animateFloatAsState(min(kmh / maxSpeed, 1.0).toFloat(), tween(600, easing = EaseOut), label = "fraction")
    // At rest the scale stays empty: no stray cap at its start.
    val arcAlpha by animateFloatAsState(if (kmh > 0) 1f else 0f, tween(600, easing = EaseOut), label = "arcAlpha")
    // The digits roll up when faster, down when slower.
    val previous = remember { mutableIntStateOf(kmh) }
    val countsDown = kmh < previous.intValue
    SideEffect { previous.intValue = kmh }
    // The gradient (lighter at the start of the scale, full accent towards its end) is fixed to
    // the scale, so it stays put as the arc grows. In the arc's frame: -10 to 260 degrees, the gap
    // (260 to 350) never drawn, the last 10 degrees leading into the start for the start cap.
    val brush = remember(accent) {
        val start = lerp(accent.copy(alpha = 0.7f), accent, 10f / 270f)
        Brush.sweepGradient(0f to start, 260f / 360f to accent, 350f / 360f to accent.copy(alpha = 0.7f), 1f to start)
    }
    val label = "${localizer.string(NavigationLocalizer.Key.SPEED)} $kmh ${localizer.string(NavigationLocalizer.Key.SPEED_UNIT)}"
    val density = LocalDensity.current
    Box(
        modifier
            .size(diameter)
            .clearAndSetSemantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(diameter)) {
            val d = size.minDimension
            val stroke = Stroke(width = max(d * 0.07f, 3.dp.toPx()), cap = StrokeCap.Round)
            val inset = d * 0.1f
            val topLeft = Offset(inset, inset)
            val arcSize = Size(d - 2 * inset, d - 2 * inset)
            rotate(START_DEGREES) {
                drawArc(colors.gaugeTrack, 0f, SWEEP_DEGREES, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
                if (arcAlpha > 0f && fraction > 0f) {
                    drawArc(brush, 0f, SWEEP_DEGREES * fraction, useCenter = false, topLeft = topLeft, size = arcSize, alpha = arcAlpha, style = stroke)
                }
            }
        }
        val digitSize = with(density) { (diameter * 0.36f).toSp() }
        val digits = "$kmh"
        val digitStyle = navText(NavTextStyle.BODY, FontWeight.Bold, rounded = true, tabular = true, color = colors.label)
            .copy(fontSize = digitSize, lineHeight = digitSize * 1.2f, textAlign = TextAlign.Center)
        val maxDigitsWidth = with(density) { (diameter * 0.66f).roundToPx() }
        RollingText(
            digits,
            fittedTextStyle(digits, digitStyle, maxDigitsWidth, maxLines = 1, minScale = 0.6f),
            Modifier
                .offset(y = -diameter * 0.04f)
                .width(diameter * 0.66f)
                .wrapContentWidth(),
            countsDown = countsDown,
            slideSpec = spring(dampingRatio = 0.9f, stiffness = 322.3f),
            fadeSpec = spring(dampingRatio = 0.9f, stiffness = 322.3f),
        )
        // In the arc's gap, clear of its round caps (a longer unit, "km/soat", shrinks to fit).
        val unitSize = with(density) { (diameter * 0.16f).toSp() }
        FittedText(
            localizer.string(NavigationLocalizer.Key.SPEED_UNIT),
            navText(NavTextStyle.BODY, FontWeight.Bold, rounded = true, color = accent)
                .copy(fontSize = unitSize, lineHeight = unitSize * 1.2f, textAlign = TextAlign.Center),
            Modifier
                .offset(y = diameter * 0.31f)
                .width(diameter * 0.56f),
            maxLines = 1,
            minScale = 0.6f,
        )
    }
}
