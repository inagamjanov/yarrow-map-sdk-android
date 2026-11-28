// Shared look of the drop-in navigation UI: brand accent, card surfaces and button styles. Port of
// the iOS SDK's Navigation/UI/NavigationUIStyle.swift.
//
// Surfaces are solid (not translucent) because the cards float over light, dark and satellite maps
// alike: a blur over satellite imagery turns into a noisy brown that no text colour reads well on.
// In dark mode cards use the "elevated" grey rather than pure black so they still separate from a
// dark base map, and a hairline border takes over from the shadow, which is invisible on dark
// backgrounds. The colours are the iOS system colours they resolve to on iOS 26.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Light or dark for the SDK's navigation UI (`NavigationOverlay`, `ManeuverBanner`, ...), like
 * the SwiftUI color scheme the iOS components resolve their colours from. `null` (the default)
 * follows `isSystemInDarkTheme()`; provide your app's own theme when it differs from the system's:
 *
 * ```
 * CompositionLocalProvider(LocalYarrowDarkTheme provides appIsDark) { NavigationOverlay(...) }
 * ```
 */
val LocalYarrowDarkTheme: ProvidableCompositionLocal<Boolean?> = compositionLocalOf { null }

/** The colours of the navigation UI for one appearance. */
@Immutable
internal data class NavigationColors(
    /** Primary card surface: white in light mode, elevated grey in dark mode. */
    val cardBackground: Color,
    /** Secondary surface inside a card (the banner's "Then" strip). */
    val cardSecondaryBackground: Color,
    /** A maneuver tile's fill in a list: translucent, so it reads on whatever card hosts the list. */
    val tileBackground: Color,
    /** Hairline around cards and round buttons; mostly visible in dark mode. */
    val hairline: Color,
    /** Red of the End button. */
    val destructive: Color,
    /** Primary text. */
    val label: Color,
    /** Secondary text. */
    val secondaryLabel: Color,
    /** List dividers. */
    val separator: Color,
    /** The speed gauge's scale. */
    val gaugeTrack: Color,
    /** The hairline of the material speed badge. */
    val materialStroke: Color,
    /** The material speed badge's (solid, translucent) surface. */
    val materialSurface: Color,
)

internal object NavigationUIStyle {

    /** The SDK brand orange, the default accent of every navigation component. */
    val brandColor = Color(0xFFFE6D00)

    /** Card corner radius (continuous corners). */
    val cornerRadius = 20.dp

    /** The diameter of the round buttons; the overlay lines the speed badge up with it. */
    val roundButtonDiameter = 48.dp

    /** Soft drop shadow shared by all floating elements. */
    val shadowColor = Color.Black.copy(alpha = 0.18f)

    /** Resolves a component's optional accent onto the brand default. */
    fun accent(color: Color?): Color = color ?: brandColor

    /** Transition timing for content changes (maneuver switch, state switch): iOS `.spring(response: 0.38, dampingFraction: 0.86)`. */
    fun <T> contentAnimation(): SpringSpec<T> = spring(dampingRatio = 0.86f, stiffness = 273.4f)

    private val light = NavigationColors(
        cardBackground = Color.White,
        cardSecondaryBackground = Color(0xFFF2F2F7),
        tileBackground = Color(0xFF767680).copy(alpha = 0.12f),
        hairline = Color.Black.copy(alpha = 0.06f),
        destructive = Color(0xFFFF383C),
        label = Color.Black,
        secondaryLabel = Color(0xFF3C3C43).copy(alpha = 0.6f),
        separator = Color(0xFF3C3C43).copy(alpha = 0.29f),
        gaugeTrack = Color.Black.copy(alpha = 0.12f),
        materialStroke = Color.Black.copy(alpha = 0.06f),
        materialSurface = Color.White.copy(alpha = 0.94f),
    )

    private val dark = NavigationColors(
        cardBackground = Color(0xFF1C1C1E),
        cardSecondaryBackground = Color(0xFF2C2C2E),
        tileBackground = Color(0xFF767680).copy(alpha = 0.24f),
        hairline = Color.White.copy(alpha = 0.12f),
        destructive = Color(0xFFFF4245),
        label = Color.White,
        secondaryLabel = Color(0xFFEBEBF5).copy(alpha = 0.6f),
        separator = Color(0xFF545458).copy(alpha = 0.6f),
        gaugeTrack = Color.White.copy(alpha = 0.12f),
        materialStroke = Color.White.copy(alpha = 0.06f),
        materialSurface = Color(0xFF1C1C1E).copy(alpha = 0.96f),
    )

    /** The colours of the current appearance ([LocalYarrowDarkTheme], else the system's). */
    @Composable
    @ReadOnlyComposable
    fun colors(): NavigationColors = if (LocalYarrowDarkTheme.current ?: isSystemInDarkTheme()) dark else light
}

// --- Card ---

/**
 * Wraps the content in a floating navigation card: solid adaptive background, continuous rounded
 * corners (content is clipped to them), a hairline border and a soft shadow. The whole card takes
 * touches, so a tap on its padding never pans the map below.
 */
@Composable
internal fun Modifier.navigationCard(cornerRadius: Dp = NavigationUIStyle.cornerRadius): Modifier {
    val colors = NavigationUIStyle.colors()
    val shape = remember(cornerRadius) { ContinuousRoundedShape(cornerRadius) }
    return this
        .softShadow(shape, radius = 12.dp, offsetY = 4.dp, color = NavigationUIStyle.shadowColor)
        .clip(shape)
        .background(colors.cardBackground)
        .border(0.5.dp, colors.hairline, shape)
        .chromeTouchSink(LocalChromeInteractive.current)
}

// --- Round button ---

/**
 * A 48 dp floating circle for icon-only controls (mute, overview). [isActive] fills it with the
 * accent to show a toggled-on state. iOS `NavigationRoundButtonStyle`.
 */
@Composable
internal fun NavigationRoundButton(
    onClick: () -> Unit,
    contentDescription: String,
    accent: Color,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    selected: Boolean? = null,
    diameter: Dp = NavigationUIStyle.roundButtonDiameter,
    icon: @Composable (tint: Color) -> Unit,
) {
    val colors = NavigationUIStyle.colors()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, tween(150, easing = EaseOut), label = "press")
    val fill by animateColorAsState(if (isActive) accent else colors.cardBackground, tween(200, easing = EaseInOut), label = "fill")
    val tint by animateColorAsState(if (isActive) Color.White else colors.label, tween(200, easing = EaseInOut), label = "tint")
    val interactive = LocalChromeInteractive.current
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .size(diameter)
            .softShadow(CircleShape, radius = 10.dp, offsetY = 3.dp, color = NavigationUIStyle.shadowColor)
            .clip(CircleShape)
            .background(fill)
            .border(0.5.dp, colors.hairline, CircleShape)
            .then(
                if (interactive) {
                    Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .semantics {
                this.contentDescription = contentDescription
                if (selected != null) this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        // A fixed box, so a glyph swap (mute / unmute) does not make the button jiggle.
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { icon(tint) }
    }
}

// --- Capsule button ---

internal val CapsuleShape = RoundedCornerShape(percent = 50)

/**
 * A filled capsule for text buttons (End / Done, Recenter, Settings), at least 44 dp tall. The
 * label style is the headline, one line. iOS `NavigationCapsuleButtonStyle`.
 */
@Composable
internal fun NavigationCapsuleButton(
    onClick: () -> Unit,
    fill: Color,
    modifier: Modifier = Modifier,
    foreground: Color = Color.White,
    floating: Boolean = false,
    content: @Composable RowScope.(TextStyle) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (pressed) 0.85f else 1f, tween(150, easing = EaseOut), label = "alpha")
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, tween(150, easing = EaseOut), label = "scale")
    val interactive = LocalChromeInteractive.current
    Row(
        modifier
            // Not an offscreen layer while pressed: it would clip the floating shadow.
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .then(
                if (floating) {
                    Modifier.softShadow(CapsuleShape, radius = 10.dp, offsetY = 3.dp, color = NavigationUIStyle.shadowColor)
                } else {
                    Modifier
                },
            )
            .clip(CapsuleShape)
            .background(fill)
            .then(
                if (interactive) {
                    Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .heightIn(min = 44.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        content(navText(NavTextStyle.HEADLINE, FontWeight.SemiBold, color = foreground))
    }
}
