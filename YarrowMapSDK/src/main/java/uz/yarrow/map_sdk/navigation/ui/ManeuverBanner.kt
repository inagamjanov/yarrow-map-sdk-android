// The top instruction card of the drop-in navigation UI: the upcoming maneuver's arrow, the
// distance to it and where it leads, plus a compact "Then ..." hint when a second maneuver follows
// right behind. Replaced by a status line while rerouting, off route (saying why when the reroute
// failed), without location access or precise location, or after arrival. Port of the iOS SDK's
// Navigation/UI/ManeuverBanner.swift.
//
// When the card opens the route's steps (NavigationOverlay), a chevron along its bottom edge says
// so (ManeuverListHandle), on the "Then" strip's grey when that strip shows, so the two form one
// footer, and a pull down opens them as a tap does.
//
// The card cross-fades its content only when the *maneuver* (or state) changes; the distance ticks
// down in place with a numeric roll, so a 1 Hz location stream does not make it flicker.

package uz.yarrow.map_sdk.navigation.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.navigation.core.NavigationLocationIssue
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.guidance.NavigationFormatter
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
// The model maneuver as RouteManeuver: the banner's phase has a case named Maneuver.
import uz.yarrow.map_sdk.navigation.models.Maneuver as RouteManeuver
import uz.yarrow.map_sdk.navigation.models.RouteProgress

/**
 * The upcoming-maneuver card: an accent tile with the maneuver arrow, the distance to the maneuver,
 * the street it leads onto and the instruction. Shows "Recalculating...", "Off route" and "You have
 * arrived" states; "Couldn't recalculate the route" with the reason (offline, no route here,
 * retrying) while off route after a failed reroute; and "Location unavailable" or "Precise location
 * is off" with a Settings button when the session loses usable locations (the guidance would
 * otherwise sit frozen as if live). Renders nothing while there is no progress to show.
 *
 * ```
 * Column(Modifier.padding(horizontal = 12.dp)) {
 *     ManeuverBanner(navigator)
 * }
 * ```
 *
 * @param navigator the navigation session to display.
 * @param accentColor colour of the maneuver tile; `null` uses the SDK brand orange.
 */
@Composable
fun ManeuverBanner(navigator: NavigationManager, modifier: Modifier = Modifier, accentColor: Color? = null) {
    // The font scale cap is set around the card, not inside it: the card's scaled tile size
    // resolves from the density the card is given, so a cap within it would let the tile grow.
    CapFontScale(DynamicTypeCap.ACCESSIBILITY_1) {
        ManeuverBannerCard(navigator, accentColor, onTap = null, modifier = modifier)
    }
}

/**
 * The card. [onTap]: a tap on the card (NavigationOverlay: open the maneuver list); `null` keeps it
 * inert. [onSize] reports the card's size (`null` while it renders nothing), for the camera
 * padding `YarrowNavigationView` fits to the overlay.
 */
@Composable
internal fun ManeuverBannerCard(
    navigator: NavigationManager,
    accentColor: Color?,
    onTap: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onSize: ((DpSize?) -> Unit)? = null,
) {
    val state by navigator.state.collectAsStateWithLifecycle()
    val progress by navigator.progress.collectAsStateWithLifecycle()
    val isOffRoute by navigator.isOffRoute.collectAsStateWithLifecycle()
    val lastError by navigator.lastError.collectAsStateWithLifecycle()
    val locationIssue by navigator.locationIssue.collectAsStateWithLifecycle()
    val rerouteFailure by navigator.rerouteFailure.collectAsStateWithLifecycle()
    val content = BannerContent.of(
        state = state,
        isLocationUnavailable = state == NavigationManager.State.NAVIGATING && lastError is YarrowError.LocationUnavailable,
        locationIssue = locationIssue,
        isOffRoute = isOffRoute,
        rerouteFailure = rerouteFailure,
        progress = progress,
    )
    val reportSize by rememberUpdatedState(onSize)
    if (content.phase == BannerContent.Phase.Empty) {
        SideEffect { reportSize?.invoke(null) }
        return
    }

    // Layout and visibility changes made in the same update as a phase change animate; the
    // others (a "Then" strip appearing while the same maneuver stays upcoming) apply at once.
    val previousPhase = remember { PhaseHolder(content.phase) }
    val phaseChanged = previousPhase.value != content.phase
    SideEffect { previousPhase.value = content.phase }

    val colors = NavigationUIStyle.colors()
    val accent = NavigationUIStyle.accent(accentColor)
    val localizer = NavigationLocalizer()
    val density = LocalDensity.current
    val tileSize = scaledMetric(64.dp, 28.sp)
    val interactive = LocalChromeInteractive.current

    // The handle sits right under the instruction unless a strip or button comes between: the
    // instruction's bottom margin then shrinks, so the chevron reads as the card's edge.
    val showsHandle = onTap != null
    val handleFollowsInstruction = showsHandle && content.following == null && !content.phase.isLocationUnavailable
    val shownFollowing = remember { ManeuverHolder() }
    content.following?.let { shownFollowing.value = it }

    Column(
        modifier
            .onSizeChanged { size -> reportSize?.invoke(with(density) { DpSize(size.width.toDp(), size.height.toDp()) }) }
            .navigationCard()
            // The whole card, "Then" strip and handle included; the Settings button keeps its own
            // taps. A pull down opens the steps too: the handle invites one.
            .then(
                if (onTap != null && interactive) {
                    Modifier.tapAndPull(ManeuverListHandle.Direction.DOWN, onTap = onTap, onPull = onTap)
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = if (handleFollowsInstruction) 4.dp else 14.dp)
                // One element for accessibility; the "Then" strip and the Settings button are their own.
                .semantics(mergeDescendants = true) {
                    if (onTap != null) {
                        role = Role.Button
                        onClick(label = localizer.string(NavigationLocalizer.Key.SHOW_MANEUVER_LIST)) {
                            onTap()
                            true
                        }
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BannerTile(content.phase, tileSize, accent)
            BannerTexts(content, navigator, localizer, colors, Modifier.weight(1f))
        }

        val stripVisible = content.following != null
        AnimatedVisibility(
            visible = stripVisible,
            enter = remember(stripVisible) { if (phaseChanged) contentEnter() else EnterTransition.None },
            exit = remember(stripVisible) { if (phaseChanged) contentExit() else ExitTransition.None },
        ) {
            shownFollowing.value?.let { ThenStrip(it, joinsHandle = showsHandle, localizer = localizer, colors = colors) }
        }

        val settingsVisible = content.phase.isLocationUnavailable
        AnimatedVisibility(
            visible = settingsVisible,
            enter = remember(settingsVisible) { if (phaseChanged) contentEnter() else EnterTransition.None },
            exit = remember(settingsVisible) { if (phaseChanged) contentExit() else ExitTransition.None },
        ) {
            SettingsButton(accent, localizer)
        }

        // Decorative to accessibility: the instruction element above has the action. Under the
        // "Then" strip it shares the strip's grey, so the two read as one footer along the card's edge.
        val joinsStrip = content.following != null
        AnimatedVisibility(
            visible = showsHandle,
            enter = remember(showsHandle) { if (phaseChanged) fadeIn(NavigationUIStyle.contentAnimation()) else EnterTransition.None },
            exit = remember(showsHandle) { if (phaseChanged) fadeOut(NavigationUIStyle.contentAnimation()) else ExitTransition.None },
        ) {
            ManeuverListHandle(
                ManeuverListHandle.Direction.DOWN,
                Modifier
                    .background(if (joinsStrip) colors.cardSecondaryBackground else Color.Transparent)
                    .padding(top = if (handleFollowsInstruction || joinsStrip) 0.dp else 4.dp)
                    .clearAndSetSemantics { },
                nudgesOnAppear = true,
            )
        }
    }
}

private fun contentEnter() =
    fadeIn(NavigationUIStyle.contentAnimation()) + expandVertically(NavigationUIStyle.contentAnimation(), expandFrom = Alignment.Top)

private fun contentExit() =
    fadeOut(NavigationUIStyle.contentAnimation()) + shrinkVertically(NavigationUIStyle.contentAnimation(), shrinkTowards = Alignment.Top)

/** A plain (not observed) holder: written after composition, read by the next one. */
private class PhaseHolder(var value: BannerContent.Phase)

/** The last "Then" maneuver, shown while its strip fades out. */
private class ManeuverHolder(var value: RouteManeuver? = null)

@Composable
private fun BannerTile(phase: BannerContent.Phase, tileSize: Dp, accent: Color) {
    val shape = remember { ContinuousRoundedShape(14.dp) }
    Box(
        Modifier
            .size(tileSize)
            .background(accent, shape),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = phase,
            contentAlignment = Alignment.Center,
            transitionSpec = {
                (fadeIn(NavigationUIStyle.contentAnimation()) + scaleIn(NavigationUIStyle.contentAnimation(), initialScale = 0.7f)) togetherWith
                    (fadeOut(NavigationUIStyle.contentAnimation()) + scaleOut(NavigationUIStyle.contentAnimation(), targetScale = 0.7f)) using
                    SizeTransform(clip = false)
            },
            label = "bannerTile",
        ) { shown -> TileGlyph(shown, tileSize) }
    }
}

@Composable
private fun TileGlyph(phase: BannerContent.Phase, tileSize: Dp) {
    val glyph = tileSize * 0.42f
    when (phase) {
        is BannerContent.Phase.Maneuver -> ManeuverIcon(phase.maneuver, Modifier.size(tileSize * 0.64f), color = Color.White)
        BannerContent.Phase.Arrived ->
            ManeuverIcon(RouteManeuver.Kind.ARRIVE, RouteManeuver.Direction.STRAIGHT, Modifier.size(tileSize * 0.64f), color = Color.White)
        BannerContent.Phase.Rerouting -> CircularProgressIndicator(
            modifier = Modifier.size(26.dp),
            color = Color.White,
            strokeWidth = 2.6.dp,
            trackColor = Color.Transparent,
            strokeCap = StrokeCap.Round,
        )
        BannerContent.Phase.OffRoute -> NavigationSymbolIcon(NavigationSymbol.WARNING, glyph, Color.White)
        is BannerContent.Phase.RerouteFailed -> NavigationSymbolIcon(
            if (phase.failure == NavigationManager.RerouteFailure.OFFLINE) NavigationSymbol.WIFI_OFF else NavigationSymbol.WARNING,
            glyph, Color.White,
        )
        is BannerContent.Phase.LocationUnavailable -> NavigationSymbolIcon(
            if (phase.issue == NavigationLocationIssue.PRECISE_LOCATION_OFF) NavigationSymbol.SCOPE else NavigationSymbol.LOCATION_SLASH,
            glyph, Color.White,
        )
        BannerContent.Phase.Empty -> Unit
    }
}

@Composable
private fun BannerTexts(
    content: BannerContent,
    navigator: NavigationManager,
    localizer: NavigationLocalizer,
    colors: NavigationColors,
    modifier: Modifier,
) {
    val rise = with(LocalDensity.current) { 10.dp.roundToPx() }
    val context = LocalContext.current
    // Keyed by phase: the outgoing and incoming text overlap during the cross-fade, and within
    // one phase the content updates in place (the distance rolls).
    AnimatedContent(
        targetState = content,
        modifier = modifier,
        contentKey = { it.phase },
        contentAlignment = Alignment.CenterStart,
        transitionSpec = {
            (fadeIn(NavigationUIStyle.contentAnimation()) + slideInVertically(NavigationUIStyle.contentAnimation()) { rise }) togetherWith
                fadeOut(NavigationUIStyle.contentAnimation()) using
                SizeTransform(clip = false) { _, _ -> NavigationUIStyle.contentAnimation() }
        },
        label = "bannerTexts",
    ) { shown ->
        when (val phase = shown.phase) {
            is BannerContent.Phase.Maneuver -> ManeuverTexts(phase.maneuver, shown.distance, navigator.destinationName, localizer, colors)
            BannerContent.Phase.Arrived -> StatusTexts(localizer.string(NavigationLocalizer.Key.ARRIVED), navigator.destinationName, colors)
            BannerContent.Phase.Rerouting -> StatusTexts(localizer.string(NavigationLocalizer.Key.REROUTING), null, colors)
            BannerContent.Phase.OffRoute -> StatusTexts(localizer.string(NavigationLocalizer.Key.OFF_ROUTE), null, colors)
            is BannerContent.Phase.RerouteFailed -> StatusTexts(
                localizer.string(NavigationLocalizer.Key.REROUTE_FAILED),
                localizer.string(BannerContent.detailKey(phase.failure, retries = navigator.options.rerouteEnabled)),
                colors,
            )
            is BannerContent.Phase.LocationUnavailable -> if (phase.issue == NavigationLocationIssue.PRECISE_LOCATION_OFF) {
                StatusTexts(
                    localizer.string(NavigationLocalizer.Key.PRECISE_LOCATION_OFF),
                    localizer.preciseLocationOffHint(NavigationLocalizer.hostAppName(context)),
                    colors,
                )
            } else {
                StatusTexts(
                    localizer.string(NavigationLocalizer.Key.LOCATION_UNAVAILABLE),
                    localizer.string(NavigationLocalizer.Key.LOCATION_UNAVAILABLE_HINT),
                    colors,
                )
            }
            BannerContent.Phase.Empty -> Unit
        }
    }
}

@Composable
private fun ManeuverTexts(
    maneuver: RouteManeuver,
    distance: Double,
    destinationName: String?,
    localizer: NavigationLocalizer,
    colors: NavigationColors,
) {
    val lines = BannerContent.lines(maneuver, destinationName, localizer)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        val distanceText = NavigationFormatter.distance(distance)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val style = fittedTextStyle(
                distanceText,
                navText(NavTextStyle.LARGE_TITLE, FontWeight.Bold, rounded = true, tabular = true, color = colors.label),
                constraints.maxWidth, maxLines = 1, minScale = 0.7f,
            )
            RollingText(distanceText, style)
        }
        FittedText(
            lines.primary,
            navText(NavTextStyle.TITLE3, FontWeight.SemiBold, color = colors.label),
            maxLines = 2, minScale = 0.85f,
        )
        lines.secondary?.let {
            BasicText(it, style = navText(NavTextStyle.SUBHEADLINE, color = colors.secondaryLabel), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StatusTexts(title: String, detail: String?, colors: NavigationColors) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FittedText(title, navText(NavTextStyle.TITLE3, FontWeight.SemiBold, color = colors.label), maxLines = 2, minScale = 0.85f)
        if (!detail.isNullOrEmpty()) {
            // Settings hints name the app and the switch; a third line beats an ellipsis.
            BasicText(detail, style = navText(NavTextStyle.SUBHEADLINE, color = colors.secondaryLabel), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** With [joinsHandle] the handle row follows on the same grey, so the strip's bottom margin shrinks. */
@Composable
private fun ThenStrip(following: RouteManeuver, joinsHandle: Boolean, localizer: NavigationLocalizer, colors: NavigationColors) {
    val then = localizer.string(NavigationLocalizer.Key.THEN)
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.cardSecondaryBackground)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (joinsHandle) 2.dp else 8.dp)
            .clearAndSetSemantics { contentDescription = then + ", " + localizer.shortInstruction(following) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(then, style = navText(NavTextStyle.SUBHEADLINE, FontWeight.SemiBold, color = colors.label))
        ManeuverIcon(following, Modifier.size(18.dp), color = colors.label)
    }
}

/** Opens the settings where location is granted. A row of its own, so accessibility exposes it as a button. */
@Composable
private fun SettingsButton(accent: Color, localizer: NavigationLocalizer) {
    val context = LocalContext.current
    NavigationCapsuleButton(
        onClick = { openLocationSettings(context) },
        fill = accent,
        modifier = Modifier
            .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
            .fillMaxWidth(),
    ) { style ->
        BasicText(localizer.string(NavigationLocalizer.Key.OPEN_SETTINGS), style = style, maxLines = 1)
    }
}

/**
 * The settings screen where location gets back: the app's details (its permissions) on iOS's
 * model, or the device's location switch when only that is off (the app's page cannot turn it on).
 */
private fun openLocationSettings(context: Context) {
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    val system = context.getSystemService(android.location.LocationManager::class.java)
    val hasPermission = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    val target = if (hasPermission && system != null && !LocationManagerCompat.isLocationEnabled(system)) {
        Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    } else {
        appDetails
    }
    try {
        context.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        runCatching { context.startActivity(appDetails.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

// --- BannerContent ---

/**
 * What the banner shows, derived from the navigator in one place so the view and its transition
 * key cannot disagree. Internal for tests.
 */
internal data class BannerContent(
    val phase: Phase,
    /** Metres to the maneuver (only meaningful in [Phase.Maneuver]). */
    val distance: Double,
    /** A closely following maneuver to hint at. */
    val following: RouteManeuver?,
) {

    sealed class Phase {
        /**
         * Guidance to this maneuver. Compared by value, so a reroute that yields a different
         * maneuver also cross-fades.
         */
        data class Maneuver(val maneuver: RouteManeuver) : Phase()

        data object Rerouting : Phase()

        data object OffRoute : Phase()

        /**
         * Off the route and the latest reroute failed for this reason; with automatic rerouting a
         * retry is due within 8 s (shown as [Rerouting] while it is in flight).
         */
        data class RerouteFailed(val failure: NavigationManager.RerouteFailure) : Phase()

        /** Usable locations were lost mid-session (why, when the source can tell); the last progress is stale. */
        data class LocationUnavailable(val issue: NavigationLocationIssue?) : Phase()

        data object Arrived : Phase()

        data object Empty : Phase()

        /** The Settings button shows under the status line. */
        val isLocationUnavailable: Boolean
            get() = this is LocationUnavailable

        val isManeuver: Boolean
            get() = this is Maneuver
    }

    /** The maneuver's two text lines: where it leads, then what to do there. */
    data class Lines(val primary: String, val secondary: String?)

    companion object {

        /** What [navigator] shows now (iOS `BannerContent(navigator:)`). */
        operator fun invoke(navigator: NavigationManager): BannerContent = of(
            state = navigator.state.value,
            isLocationUnavailable = navigator.isLocationUnavailable,
            locationIssue = navigator.locationIssue.value,
            isOffRoute = navigator.isOffRoute.value,
            rerouteFailure = navigator.rerouteFailure.value,
            progress = navigator.progress.value,
        )

        /** What the banner shows for these navigator values. */
        fun of(
            state: NavigationManager.State,
            isLocationUnavailable: Boolean,
            locationIssue: NavigationLocationIssue?,
            isOffRoute: Boolean,
            rerouteFailure: NavigationManager.RerouteFailure?,
            progress: RouteProgress?,
        ): BannerContent = when (state) {
            NavigationManager.State.ARRIVED -> BannerContent(Phase.Arrived, 0.0, null)
            NavigationManager.State.REROUTING -> BannerContent(Phase.Rerouting, 0.0, null)
            // Before the maneuver: without fixes the progress is the last one (or the synthetic one
            // published at the route start) and would read as live guidance.
            NavigationManager.State.IDLE, NavigationManager.State.NAVIGATING -> when {
                isLocationUnavailable -> BannerContent(Phase.LocationUnavailable(locationIssue), 0.0, null)
                // Without a failure the plain off-route state shows (rerouting disabled, or no
                // request has failed yet).
                isOffRoute -> BannerContent(rerouteFailure?.let { Phase.RerouteFailed(it) } ?: Phase.OffRoute, 0.0, null)
                progress != null -> {
                    // `upcomingManeuver` is null only once the arrival point is passed; keep
                    // showing the arrival until the engine switches to ARRIVED.
                    val upcoming = progress.upcomingManeuver
                    val maneuver = upcoming ?: progress.route.maneuvers.lastOrNull() ?: progress.currentStep
                    BannerContent(
                        Phase.Maneuver(maneuver),
                        distance = if (upcoming == null) 0.0 else progress.distanceToUpcomingManeuver,
                        following = if (upcoming == null) null else progress.followingManeuver,
                    )
                }
                else -> BannerContent(Phase.Empty, 0.0, null)
            }
        }

        /**
         * The line under "Couldn't recalculate the route": the cause when it is known. An
         * unexplained failure promises a retry only when one is due (automatic rerouting is on);
         * otherwise the host decides whether to try again, so the line just blames the service.
         */
        fun detailKey(failure: NavigationManager.RerouteFailure, retries: Boolean): NavigationLocalizer.Key = when (failure) {
            NavigationManager.RerouteFailure.OFFLINE -> NavigationLocalizer.Key.REROUTE_FAILED_OFFLINE
            NavigationManager.RerouteFailure.NO_ROUTE -> NavigationLocalizer.Key.REROUTE_FAILED_NO_ROUTE
            NavigationManager.RerouteFailure.OTHER ->
                if (retries) NavigationLocalizer.Key.REROUTE_FAILED_RETRY else NavigationLocalizer.Key.REROUTE_FAILED_SERVER
        }

        /**
         * Primary line = where the maneuver leads (the street, else the instruction); secondary =
         * what to do there. The secondary line drops the street (short instruction) because the
         * primary line already shows it.
         */
        fun lines(maneuver: RouteManeuver, destinationName: String?, localizer: NavigationLocalizer): Lines {
            if (maneuver.kind == RouteManeuver.Kind.ARRIVE) {
                return Lines(localizer.instruction(maneuver), destinationName?.takeIf { it.isNotEmpty() })
            }
            // A stop is named, not a street: its `street` is the road the trip continues on after it.
            if (maneuver.kind == RouteManeuver.Kind.WAYPOINT) return Lines(localizer.instruction(maneuver), null)
            maneuver.street?.let { return Lines(it, localizer.shortInstruction(maneuver)) }
            return Lines(localizer.instruction(maneuver), null)
        }
    }
}

/**
 * Whether the running session has lost usable device locations (permission denied, location off,
 * precise location off), so its progress no longer updates. Only while navigating: `lastError`
 * outlives `stop()`, and a stale one must not show on a screen that is being dismissed. The engine
 * clears `lastError` as soon as a usable fix arrives again.
 */
internal val NavigationManager.isLocationUnavailable: Boolean
    get() = state.value == NavigationManager.State.NAVIGATING && lastError.value is YarrowError.LocationUnavailable
