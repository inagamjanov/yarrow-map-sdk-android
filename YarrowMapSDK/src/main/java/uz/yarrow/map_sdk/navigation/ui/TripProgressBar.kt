// The bottom card of the drop-in navigation UI: arrival time, time and distance left, and the
// button that ends the trip. After arrival the summary turns into "You have arrived" and the red
// End button into an accent Done button. Port of the iOS SDK's Navigation/UI/TripProgressBar.swift.
//
// Ending a trip under way asks first ("End the route?"): the button sits where a thumb rests on a
// phone in a car mount, and one stray tap would drop the guidance. The question is a centred
// dialog, as the iOS alert.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.guidance.NavigationFormatter
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.RouteProgress

/**
 * The trip summary card: the ETA with an "Arrival" caption, the remaining duration and distance
 * ("12 мин · 5,4 км") and an End button, a Done button once the destination is reached. End asks
 * for confirmation while the trip is under way ([confirmsEnd]); Done ends at once. Shows
 * placeholders while there is no progress yet, and while the session has no location access (the
 * ETA would otherwise stay frozen at its last value).
 *
 * ```
 * TripProgressBar(navigator) {
 *     navigator.stop()
 *     onDismiss()
 * }
 * ```
 *
 * @param navigator the navigation session to summarise.
 * @param accentColor colour of the Done button; `null` uses the SDK brand orange.
 * @param confirmsEnd ask "End the route?" before ending a trip that is under way. Done, after
 *   arrival, and End before the session has started always end at once.
 * @param onEnd called when End / Done is tapped (and confirmed). Stop the navigator and dismiss
 *   your navigation screen here.
 */
@Composable
fun TripProgressBar(
    navigator: NavigationManager,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    confirmsEnd: Boolean = true,
    onEnd: () -> Unit,
) {
    // At accessibility text sizes a single row cannot hold the summary next to the button on a
    // phone: stack them instead of shrinking the text into ellipses. Read outside the cap.
    val stacked = isAccessibilitySize()
    CapFontScale(DynamicTypeCap.ACCESSIBILITY_1) {
        val colors = NavigationUIStyle.colors()
        val accent = NavigationUIStyle.accent(accentColor)
        val localizer = NavigationLocalizer()
        val state by navigator.state.collectAsStateWithLifecycle()
        val progress by navigator.progress.collectAsStateWithLifecycle()
        val lastError by navigator.lastError.collectAsStateWithLifecycle()
        val arrived = state == NavigationManager.State.ARRIVED
        // Without fixes the last progress is stale; placeholders beat an ETA that reads as live.
        val locationUnavailable = state == NavigationManager.State.NAVIGATING && lastError is YarrowError.LocationUnavailable
        val shown = if (locationUnavailable) null else progress
        var isConfirmingEnd by remember { mutableStateOf(false) }

        val summary: @Composable (Modifier) -> Unit = { summaryModifier ->
            // On arrival everything that changes animates with the same spring, as iOS's
            // `.animation(contentAnimation, value: arrived)` on the whole card.
            AnimatedContent(
                targetState = arrived,
                modifier = summaryModifier.semantics(mergeDescendants = true) { },
                contentAlignment = Alignment.CenterStart,
                transitionSpec = {
                    fadeIn(NavigationUIStyle.contentAnimation()) togetherWith fadeOut(NavigationUIStyle.contentAnimation()) using
                        SizeTransform(clip = false) { _, _ -> NavigationUIStyle.contentAnimation() }
                },
                label = "tripSummary",
            ) { isArrived ->
                if (isArrived) {
                    ArrivedSummary(navigator.destinationName, accent, localizer, colors)
                } else {
                    TripSummary(shown, localizer, colors)
                }
            }
        }
        val fill by animateColorAsState(if (arrived) accent else colors.destructive, NavigationUIStyle.contentAnimation(), label = "endFill")
        val button: @Composable (Modifier) -> Unit = { buttonModifier ->
            NavigationCapsuleButton(
                onClick = {
                    if (TripProgressBar.asksBeforeEnding(state, confirmsEnd)) isConfirmingEnd = true else onEnd()
                },
                fill = fill,
                modifier = buttonModifier,
            ) { style ->
                AnimatedContent(
                    targetState = arrived,
                    transitionSpec = {
                        fadeIn(NavigationUIStyle.contentAnimation()) togetherWith fadeOut(NavigationUIStyle.contentAnimation()) using
                            SizeTransform(clip = false) { _, _ -> NavigationUIStyle.contentAnimation() }
                    },
                    label = "endLabel",
                ) { isArrived ->
                    BasicText(
                        localizer.string(if (isArrived) NavigationLocalizer.Key.DONE else NavigationLocalizer.Key.END),
                        style = style, maxLines = 1,
                    )
                }
            }
        }
        val card = modifier
            .navigationCard()
            .heightIn(min = 68.dp)
            .padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
        if (stacked) {
            Column(card, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                summary(Modifier.fillMaxWidth())
                button(Modifier.fillMaxWidth())
            }
        } else {
            // In a row, the summary shrinks its text before the button gives up any width.
            Row(card, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                summary(Modifier.weight(1f))
                button(Modifier)
            }
        }

        if (isConfirmingEnd) {
            EndConfirmation(
                accent = accent, colors = colors, localizer = localizer,
                onConfirm = {
                    isConfirmingEnd = false
                    onEnd()
                },
                onCancel = { isConfirmingEnd = false },
            )
        }
    }
}

/** Internal logic of [TripProgressBar] (iOS static members). */
internal object TripProgressBar {

    /**
     * Whether tapping End in [state] asks first: only while guidance is under way. After arrival
     * there is nothing left to lose, and an idle session has no trip to end.
     */
    fun asksBeforeEnding(state: NavigationManager.State, confirmsEnd: Boolean): Boolean =
        confirmsEnd && (state == NavigationManager.State.NAVIGATING || state == NavigationManager.State.REROUTING)
}

@Composable
private fun TripSummary(progress: RouteProgress?, localizer: NavigationLocalizer, colors: NavigationColors) {
    val eta = progress?.let { NavigationFormatter.time(it.expectedArrival) } ?: "--:--"
    val remaining = progress?.let {
        NavigationFormatter.duration(it.durationRemaining) + " · " + NavigationFormatter.distance(it.distanceRemaining)
    } ?: "—"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            RollingText(
                eta,
                navText(NavTextStyle.TITLE2, FontWeight.Bold, rounded = true, tabular = true, color = colors.label),
                Modifier.alignBy(FirstBaseline),
            )
            Spacer(Modifier.width(6.dp))
            FittedText(
                localizer.string(NavigationLocalizer.Key.ARRIVAL),
                navText(NavTextStyle.SUBHEADLINE, color = colors.secondaryLabel),
                Modifier.alignBy(FirstBaseline),
                maxLines = 1, minScale = 0.75f,
            )
        }
        FittedText(
            remaining,
            navText(NavTextStyle.SUBHEADLINE, FontWeight.Medium, tabular = true, color = colors.secondaryLabel),
            maxLines = 1, minScale = 0.75f,
        )
    }
}

@Composable
private fun ArrivedSummary(destinationName: String?, accent: Color, localizer: NavigationLocalizer, colors: NavigationColors) {
    val name = destinationName?.takeIf { it.isNotEmpty() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // Decorative (`flag.checkered`, the title3 size).
        NavigationSymbolIcon(NavigationSymbol.FLAG_CHECKERED, scaledMetric(20.dp, 20.sp), accent)
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            FittedText(
                localizer.string(NavigationLocalizer.Key.ARRIVED),
                navText(NavTextStyle.HEADLINE, FontWeight.SemiBold, color = colors.label),
                maxLines = 1, minScale = 0.8f,
            )
            FittedText(
                name ?: localizer.string(NavigationLocalizer.Key.DESTINATION),
                navText(NavTextStyle.SUBHEADLINE, color = colors.secondaryLabel),
                maxLines = 1, minScale = 0.8f,
            )
        }
    }
}

/** "End the route?" with End (destructive) and Cancel. Not dismissed by a tap outside, as an iOS alert. */
@Composable
private fun EndConfirmation(
    accent: Color,
    colors: NavigationColors,
    localizer: NavigationLocalizer,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        containerColor = colors.cardBackground,
        title = {
            BasicText(
                localizer.string(NavigationLocalizer.Key.END_CONFIRMATION),
                style = navText(NavTextStyle.HEADLINE, FontWeight.SemiBold, color = colors.label),
            )
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                BasicText(
                    localizer.string(NavigationLocalizer.Key.CANCEL),
                    style = navText(NavTextStyle.BODY, FontWeight.SemiBold, color = accent),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                BasicText(
                    localizer.string(NavigationLocalizer.Key.END),
                    style = navText(NavTextStyle.BODY, color = colors.destructive),
                )
            }
        },
    )
}
