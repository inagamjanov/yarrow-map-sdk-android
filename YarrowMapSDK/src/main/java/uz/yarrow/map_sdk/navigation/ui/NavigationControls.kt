// Map-side controls of the drop-in navigation UI: the trailing column of round buttons (voice mute,
// route overview) and the "Recenter" capsule that appears once the user pans the map away from the
// puck. Port of the iOS SDK's Navigation/UI/NavigationControls.swift.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.yarrow.map_sdk.map.NavigationCamera
import uz.yarrow.map_sdk.map.NavigationCameraMode
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer

/**
 * A vertical stack of round buttons: mute / unmute voice guidance (hidden when voice guidance is
 * off), and toggle between following the puck and the route overview (highlighted while the
 * overview is shown).
 *
 * ```
 * val camera = controller.startNavigation(navigator)
 * ...
 * NavigationControls(navigator, camera)
 * ```
 *
 * @param navigator the session whose voice guidance the mute button toggles.
 * @param camera the navigation camera returned by `YarrowMapController.startNavigation`.
 * @param accentColor fill of the overview button while active; `null` uses the SDK brand orange.
 */
@Composable
fun NavigationControls(
    navigator: NavigationManager,
    camera: NavigationCamera,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
) {
    val localizer = NavigationLocalizer()
    val accent = NavigationUIStyle.accent(accentColor)
    val state by navigator.state.collectAsStateWithLifecycle()
    val muted by navigator.isVoiceMuted.collectAsStateWithLifecycle()
    val mode by camera.mode.collectAsStateWithLifecycle()
    val inOverview = mode == NavigationCameraMode.OVERVIEW
    // With voice guidance off nothing is ever spoken: a speaker claiming sound is on, whose toggle
    // changes nothing audible, would mislead. The running session's setting (options only apply
    // from the next start).
    val voiceEnabled = if (state != NavigationManager.State.IDLE) navigator.voice.isEnabled else navigator.options.voiceGuidanceEnabled

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (voiceEnabled) {
            NavigationRoundButton(
                onClick = { navigator.setVoiceMuted(!muted) },
                contentDescription = localizer.string(if (muted) NavigationLocalizer.Key.UNMUTE else NavigationLocalizer.Key.MUTE),
                accent = accent,
            ) { tint ->
                NavigationSymbolIcon(if (muted) NavigationSymbol.SPEAKER_SLASH else NavigationSymbol.SPEAKER, 18.dp, tint)
            }
        }
        NavigationRoundButton(
            onClick = { camera.toggleOverview() },
            contentDescription = localizer.string(NavigationLocalizer.Key.OVERVIEW),
            accent = accent,
            isActive = inOverview,
            selected = inOverview,
        ) { tint ->
            NavigationSymbolIcon(NavigationSymbol.ROUTE, 18.dp, tint)
        }
    }
}

/**
 * A "Recenter" capsule that resumes following the puck. Visible only while the camera is not
 * following (the user panned, or the overview is shown); renders nothing otherwise.
 *
 * ```
 * RecenterButton(camera)
 * ```
 *
 * @param camera the navigation camera returned by `YarrowMapController.startNavigation`.
 * @param accentColor fill of the capsule; `null` uses the SDK brand orange.
 */
@Composable
fun RecenterButton(camera: NavigationCamera, modifier: Modifier = Modifier, accentColor: Color? = null) {
    val mode by camera.mode.collectAsStateWithLifecycle()
    // Stays in the hierarchy (zero-sized when hidden) so the button's appearance and removal
    // animate from the camera mode change.
    Box(modifier) {
        AnimatedVisibility(
            visible = mode != NavigationCameraMode.FOLLOWING,
            enter = scaleIn(NavigationUIStyle.contentAnimation(), initialScale = 0.85f) + fadeIn(NavigationUIStyle.contentAnimation()),
            exit = scaleOut(NavigationUIStyle.contentAnimation(), targetScale = 0.85f) + fadeOut(NavigationUIStyle.contentAnimation()),
            label = "recenter",
        ) {
            CapFontScale(DynamicTypeCap.ACCESSIBILITY_1) {
                NavigationCapsuleButton(
                    onClick = { camera.follow() },
                    fill = NavigationUIStyle.accent(accentColor),
                    floating = true,
                ) { style ->
                    NavigationSymbolIcon(
                        NavigationSymbol.LOCATION_NORTH, scaledMetric(17.dp, 17.sp), Color.White,
                        Modifier.clearAndSetSemantics { },
                    )
                    BasicText(NavigationLocalizer().string(NavigationLocalizer.Key.RECENTER), style = style, maxLines = 1)
                }
            }
        }
    }
}
