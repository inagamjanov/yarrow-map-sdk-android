// The whole route as a list of its maneuvers, the "steps" view of Apple Maps / Yandex: each
// maneuver's arrow, what to do, the street it leads onto and how far it is, with every
// intermediate stop and the arrival as rows of their own. Port of the iOS SDK's
// Navigation/UI/ManeuverList.swift.
//
// Two sources:
//  - a prepared NavigationRoute (the route preview or planner, before driving): each row shows the
//    distance from the previous maneuver, the way a printed itinerary reads;
//  - a live NavigationManager: rows count down from the current position, the maneuvers already
//    behind are dimmed (or hidden), the next one is highlighted and kept in view, and a reroute
//    replaces the rows. NavigationOverlay opens this list when the banner is tapped.
//
// The rows are computed by ManeuverListModel (pure, tested); the composables only draw them.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.guidance.NavigationFormatter
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteProgress
import kotlin.math.max
import kotlin.math.roundToInt

// --- ManeuverListItem ---

/**
 * One row of a maneuver list: also what [NavigationRoute.maneuverListItems] returns, for a host
 * that draws the steps in its own style.
 */
data class ManeuverListItem(
    val maneuver: Maneuver,
    /**
     * What to do, without the street: "Поверните налево", "Промежуточная точка 2",
     * "Прибытие в пункт назначения", in the SDK language unless one was given.
     */
    val title: String,
    /**
     * The line under the title: the street the maneuver leads onto, or on the arrival row the
     * destination's name. `null` when there is nothing to add (an unnamed road, a stop).
     */
    val detail: String?,
    /** Metres the row shows: from the previous maneuver in a preview; from the current position in a live list (0 once passed). */
    val distance: Double,
    val status: Status,
) {

    /** Where the row stands relative to the current position (always [AHEAD] in a preview). */
    enum class Status {
        /** Behind the user: the maneuver was made (or the stop reached). */
        PASSED,

        /** The maneuver the user is heading to now: the banner's maneuver. */
        NEXT,

        /** Further ahead. */
        AHEAD,
    }

    /** The maneuver's index in `NavigationRoute.maneuvers`. */
    val id: Int
        get() = maneuver.index

    /** Whether the row shows its distance: not for the departure of a preview (where the route starts), nor once passed. */
    val showsDistance: Boolean
        get() = status != Status.PASSED && !(maneuver.kind == Maneuver.Kind.DEPART && distance < 1)
}

/**
 * The route's maneuvers as list rows, as `ManeuverList(route)` shows them: each with its title,
 * street and the distance from the previous maneuver, for a host that renders the steps itself
 * (a planner sheet, a share text).
 *
 * @param destinationName shown under the arrival row.
 * @param language "ru" / "uz" / "en"; `null` uses `YarrowMaps.language`.
 */
@JvmOverloads
fun NavigationRoute.maneuverListItems(destinationName: String? = null, language: String? = null): List<ManeuverListItem> =
    ManeuverListModel.items(this, destinationName, NavigationLocalizer(language))

/**
 * [NavigationRoute.maneuverListItems] for one alternative of a routing response ([leg], the primary
 * by default): empty when the leg has no usable geometry.
 */
@JvmOverloads
fun Route.maneuverListItems(
    leg: Route.Leg? = null,
    profile: RouteProfile = RouteProfile.CAR,
    destinationName: String? = null,
    language: String? = null,
): List<ManeuverListItem> {
    val prepared = try {
        NavigationRoute(this, leg, profile)
    } catch (_: YarrowError) {
        return emptyList()
    }
    return prepared.maneuverListItems(destinationName, language)
}

// --- ManeuverListModel ---

/** Builds the rows. Internal for tests. */
internal object ManeuverListModel {

    /** A preview: every row ahead, each with the distance from the previous maneuver. */
    fun items(route: NavigationRoute, destinationName: String?, localizer: NavigationLocalizer): List<ManeuverListItem> {
        var previous = 0.0
        return route.maneuvers.map { maneuver ->
            val distance = max(maneuver.distanceFromStart - previous, 0.0)
            previous = maneuver.distanceFromStart
            item(maneuver, distance, ManeuverListItem.Status.AHEAD, destinationName, localizer)
        }
    }

    /**
     * A live list: rows behind the current position are passed, the upcoming maneuver is next,
     * and distances count from the position. Without progress yet (before the first fix) every
     * row is ahead, measured from the start. After arrival every row before the arrival is passed
     * and the arrival is next.
     */
    fun items(
        route: NavigationRoute,
        progress: RouteProgress?,
        arrived: Boolean,
        destinationName: String?,
        localizer: NavigationLocalizer,
    ): List<ManeuverListItem> {
        // The progress's own route when it has one: during a reroute `route` may already be the
        // new route while the progress still measures the old one.
        val measured = progress?.route ?: route
        val traveled = progress?.distanceTraveled ?: 0.0
        val arrivalIndex = measured.maneuvers.lastOrNull()?.index ?: 0
        val nextIndex = when {
            arrived -> arrivalIndex
            // `upcomingManeuver` is null only past the arrival point, before the engine arrives.
            progress != null -> progress.upcomingManeuver?.index ?: arrivalIndex
            else -> 0
        }
        return measured.maneuvers.map { maneuver ->
            val status: ManeuverListItem.Status
            val distance: Double
            when {
                progress == null && !arrived -> {
                    status = ManeuverListItem.Status.AHEAD
                    distance = maneuver.distanceFromStart
                }
                maneuver.index < nextIndex -> {
                    status = ManeuverListItem.Status.PASSED
                    distance = 0.0
                }
                maneuver.index == nextIndex -> {
                    status = ManeuverListItem.Status.NEXT
                    distance = when {
                        arrived -> 0.0
                        // The banner's own figure, so the two never disagree.
                        progress != null && progress.upcomingManeuver?.index == maneuver.index -> progress.distanceToUpcomingManeuver
                        else -> max(maneuver.distanceFromStart - traveled, 0.0)
                    }
                }
                else -> {
                    status = ManeuverListItem.Status.AHEAD
                    distance = max(maneuver.distanceFromStart - traveled, 0.0)
                }
            }
            item(maneuver, distance, status, destinationName, localizer)
        }
    }

    private fun item(
        maneuver: Maneuver,
        distance: Double,
        status: ManeuverListItem.Status,
        destinationName: String?,
        localizer: NavigationLocalizer,
    ): ManeuverListItem {
        val title: String
        val detail: String?
        when (maneuver.kind) {
            Maneuver.Kind.ARRIVE -> {
                title = localizer.instruction(maneuver)
                detail = destinationName?.takeUnless { it.isBlankOfSpaces() }
            }
            Maneuver.Kind.WAYPOINT -> {
                // A stop is named, not a street: its `street` is the road the trip continues on.
                title = localizer.stopName(maneuver.stopNumber)
                detail = null
            }
            else -> {
                title = localizer.shortInstruction(maneuver)
                detail = maneuver.street
            }
        }
        return ManeuverListItem(maneuver, title, detail, distance, status)
    }

    /** Swift `trimmingCharacters(in: .whitespaces).isEmpty`: only spaces and tabs (not newlines). */
    private fun String.isBlankOfSpaces(): Boolean =
        all { it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
}

// --- ManeuverList ---

/**
 * A route's maneuvers as a list before driving: arrow, instruction, street and the distance from
 * the previous maneuver per row, with the intermediate stops and the arrival as rows of their own.
 *
 * ```
 * ManeuverList(route = NavigationRoute(route, leg, RouteProfile.CAR), accentColor = Color(0xFFFE6D00))
 * ```
 *
 * The list scrolls by itself; pass `scrolls = false` to place the rows in a scrolling container of
 * your own (a sheet). Rows have no background, so the list sits on any surface.
 *
 * @param route the route, e.g. `NavigationRoute(route, leg, RouteProfile.CAR)`.
 * @param accentColor tint of the maneuver tiles; `null` uses the SDK brand orange.
 * @param destinationName shown under the arrival row.
 * @param scrolls wrap the rows in a vertical scroll; `false` for a host scroll container.
 */
@Composable
fun ManeuverList(
    route: NavigationRoute,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    destinationName: String? = null,
    scrolls: Boolean = true,
) {
    // The tiles scale with the text; past this size a row's two lines no longer fit beside them.
    CapFontScale(DynamicTypeCap.ACCESSIBILITY_2) {
        val items = ManeuverListModel.items(route, destinationName, NavigationLocalizer())
        ManeuverListRows(items, accentColor, scrolls, modifier)
    }
}

/**
 * A live session's maneuvers: past maneuvers dimmed (or hidden), the next one highlighted and kept
 * in view, distances from the current position; updates as the drive progresses and after a
 * reroute.
 *
 * ```
 * ManeuverList(navigator = navigator, accentColor = Color(0xFFFE6D00))
 * ```
 *
 * @param navigator the session; its `destinationName` is shown under the arrival row.
 * @param accentColor tint of the tiles and of the next maneuver's row; `null` uses the SDK brand orange.
 * @param hidesPassedManeuvers drop the maneuvers already behind instead of dimming them.
 * @param scrolls wrap the rows in a vertical scroll that keeps the next maneuver in view; `false`
 *   for a host scroll container.
 */
@Composable
fun ManeuverList(
    navigator: NavigationManager,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    hidesPassedManeuvers: Boolean = false,
    scrolls: Boolean = true,
) {
    CapFontScale(DynamicTypeCap.ACCESSIBILITY_2) {
        LiveManeuverList(navigator, accentColor, hidesPassedManeuvers, scrolls, modifier)
    }
}

/**
 * The live rows. Scrolling, they take the height their rows need up to the height they are given
 * (the overlay's panel fits them that way).
 */
@Composable
internal fun LiveManeuverList(
    navigator: NavigationManager,
    accentColor: Color?,
    hidesPassed: Boolean,
    scrolls: Boolean,
    modifier: Modifier = Modifier,
) {
    val progress by navigator.progress.collectAsStateWithLifecycle()
    val route by navigator.route.collectAsStateWithLifecycle()
    val state by navigator.state.collectAsStateWithLifecycle()
    val shown = progress?.route ?: route
    val items = if (shown == null) {
        emptyList()
    } else {
        val all = ManeuverListModel.items(
            shown, progress, arrived = state == NavigationManager.State.ARRIVED,
            destinationName = navigator.destinationName, localizer = NavigationLocalizer(),
        )
        if (hidesPassed) all.filter { it.status != ManeuverListItem.Status.PASSED } else all
    }
    ManeuverListRows(items, accentColor, scrolls, modifier)
}

@Composable
private fun ManeuverListRows(
    items: List<ManeuverListItem>,
    accentColor: Color?,
    scrolls: Boolean,
    modifier: Modifier,
) {
    // The row kept in view: the next maneuver.
    val nextId = items.firstOrNull { it.status == ManeuverListItem.Status.NEXT }?.id
    if (!scrolls) {
        RowsColumn(items, accentColor, modifier.fillMaxWidth())
        return
    }
    val scroll = rememberScrollState()
    val rowBounds = remember { mutableStateMapOf<Int, IntRange>() }
    var viewportHeight by remember { mutableIntStateOf(0) }
    Box(
        modifier
            .fillMaxWidth()
            .onSizeChanged { viewportHeight = it.height },
    ) {
        RowsColumn(
            items, accentColor,
            Modifier
                .fillMaxWidth()
                .verticalScroll(scroll),
            onRowPlaced = { id, top, bottom -> rowBounds[id] = top..bottom },
        )
    }
    // Keep a sliver of the passed rows above the next one, so the list still reads as a route: the
    // next row's point 15 % down is lined up with the viewport's.
    val nextBounds = nextId?.let { rowBounds[it] }
    var placedNext by remember { mutableIntStateOf(-1) }
    LaunchedEffect(nextId, viewportHeight, nextBounds) {
        val id = nextId ?: return@LaunchedEffect
        val bounds = nextBounds ?: return@LaunchedEffect
        if (viewportHeight <= 0) return@LaunchedEffect
        val target = scrollTarget(bounds, viewportHeight, scroll)
        if (placedNext < 0) {
            scroll.scrollTo(target)
        } else if (placedNext != id) {
            scroll.animateScrollTo(target, NavigationUIStyle.contentAnimation())
        }
        placedNext = id
    }
}

private fun scrollTarget(row: IntRange, viewportHeight: Int, scroll: ScrollState): Int {
    val height = row.last - row.first
    val target = (row.first + 0.15f * (height - viewportHeight)).roundToInt()
    return target.coerceIn(0, max(scroll.maxValue, 0))
}

@Composable
private fun RowsColumn(
    items: List<ManeuverListItem>,
    accentColor: Color?,
    modifier: Modifier,
    onRowPlaced: ((id: Int, top: Int, bottom: Int) -> Unit)? = null,
) {
    val colors = NavigationUIStyle.colors()
    val inset = with(LocalDensity.current) { 6.dp.roundToPx() }
    Column(modifier.padding(vertical = 6.dp)) {
        items.forEachIndexed { index, item ->
            key(item.id) {
                ManeuverListRow(
                    item, accentColor,
                    Modifier.onGloballyPositioned { coordinates ->
                        // Positions inside the column's padding; the scroll counts from the content's top.
                        val top = coordinates.positionInParent().y.roundToInt() + inset
                        onRowPlaced?.invoke(item.id, top, top + coordinates.size.height)
                    },
                )
                if (index < items.size - 1) {
                    // Hidden around the next row, whose highlight separates it.
                    val hidden = item.status == ManeuverListItem.Status.NEXT ||
                        items[index + 1].status == ManeuverListItem.Status.NEXT
                    val dividerAlpha by animateFloatAsState(if (hidden) 0f else 1f, NavigationUIStyle.contentAnimation(), label = "divider")
                    Hairline(
                        colors.separator,
                        Modifier
                            .padding(start = 64.dp)
                            .alpha(dividerAlpha),
                    )
                }
            }
        }
    }
}

/** A one-pixel divider. */
@Composable
internal fun Hairline(color: Color, modifier: Modifier = Modifier) {
    val height = with(LocalDensity.current) { 1f.toDp() }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(color),
    )
}

@Composable
private fun ManeuverListRow(item: ManeuverListItem, accentColor: Color?, modifier: Modifier) {
    val colors = NavigationUIStyle.colors()
    val accent = NavigationUIStyle.accent(accentColor)
    val isNext = item.status == ManeuverListItem.Status.NEXT
    val spring = NavigationUIStyle.contentAnimation<Color>()
    val highlight by animateColorAsState(if (isNext) accent.copy(alpha = 0.12f) else accent.copy(alpha = 0f), spring, label = "highlight")
    val tileFill by animateColorAsState(if (isNext) accent else colors.tileBackground, spring, label = "tile")
    val glyphColor by animateColorAsState(if (isNext) Color.White else accent, spring, label = "glyph")
    val distanceColor by animateColorAsState(if (isNext) accent else colors.secondaryLabel, spring, label = "distance")
    val rowAlpha by animateFloatAsState(
        if (item.status == ManeuverListItem.Status.PASSED) 0.45f else 1f,
        NavigationUIStyle.contentAnimation(), label = "passed",
    )
    val tileSize = scaledMetric(40.dp, 17.sp)
    val highlightShape = remember { ContinuousRoundedShape(14.dp) }
    val tileShape = remember { ContinuousRoundedShape(10.dp) }
    val localizer = NavigationLocalizer()
    val description = rowAccessibilityText(item, localizer)

    Row(
        modifier
            .fillMaxWidth()
            // SwiftUI's `.opacity` on a container fades each drawn element, not a flattened layer.
            .graphicsLayer {
                alpha = rowAlpha
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .drawBehind {
                // The next row's highlight, inset 4 dp from both sides.
                val side = 4.dp.toPx()
                val outline: Outline = highlightShape.createOutline(Size(size.width - side * 2, size.height), layoutDirection, this)
                translate(left = side) { drawOutline(outline, highlight) }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The tile: filled with the accent for the next maneuver, a quiet grey otherwise. A
        // numbered stop shows its number, as the map's stop markers do.
        Box(
            Modifier
                .size(tileSize)
                .background(tileFill, tileShape),
            contentAlignment = Alignment.Center,
        ) {
            val stopNumber = item.maneuver.stopNumber
            if (item.maneuver.kind == Maneuver.Kind.WAYPOINT && stopNumber != null) {
                BasicText(
                    "$stopNumber",
                    style = navText(NavTextStyle.BODY, FontWeight.Bold, rounded = true, color = glyphColor)
                        .copy(fontSize = fixedSp(tileSize * 0.45f), lineHeight = fixedSp(tileSize * 0.45f * 1.2f)),
                )
            } else {
                ManeuverIcon(item.maneuver, Modifier.size(tileSize * 0.62f), color = glyphColor)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                item.title,
                style = navText(NavTextStyle.BODY, if (isNext) FontWeight.SemiBold else FontWeight.Normal, color = colors.label),
            )
            item.detail?.let {
                BasicText(it, style = navText(NavTextStyle.SUBHEADLINE, color = colors.secondaryLabel), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (item.showsDistance) {
            RollingText(
                NavigationFormatter.distance(item.distance),
                navText(NavTextStyle.SUBHEADLINE, FontWeight.SemiBold, tabular = true, color = distanceColor),
                slideSpec = tween(300, easing = EaseInOut), fadeSpec = tween(300, easing = EaseInOut),
            )
        }
    }
}

/** "[Следующий манёвр, ]title, detail, distance[, Пройдено]". */
private fun rowAccessibilityText(item: ManeuverListItem, localizer: NavigationLocalizer): String {
    val parts = mutableListOf(item.title)
    item.detail?.let { parts += it }
    if (item.showsDistance) parts += NavigationFormatter.distance(item.distance)
    when (item.status) {
        ManeuverListItem.Status.NEXT -> parts.add(0, localizer.string(NavigationLocalizer.Key.NEXT_MANEUVER))
        ManeuverListItem.Status.PASSED -> parts += localizer.string(NavigationLocalizer.Key.PASSED_MANEUVER)
        ManeuverListItem.Status.AHEAD -> Unit
    }
    return parts.joinToString(", ")
}

// --- ManeuverListPanel ---

/**
 * The list as NavigationOverlay shows it when the banner is tapped: a card with a heading, the
 * distance and time left, a close button and the live list, as tall as its rows up to the space it
 * is given, ending in the banner's handle turned up. A tap or a pull up on it (or on the heading)
 * rolls the panel back into the banner.
 */
@Composable
internal fun ManeuverListPanel(
    navigator: NavigationManager,
    accentColor: Color?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CapFontScale(DynamicTypeCap.ACCESSIBILITY_2) {
        val colors = NavigationUIStyle.colors()
        val localizer = NavigationLocalizer()
        val hide = localizer.string(NavigationLocalizer.Key.HIDE_MANEUVER_LIST)
        Column(modifier.navigationCard()) {
            PanelHeader(navigator, localizer, colors, onClose)
            Hairline(colors.separator)
            Box(Modifier.weight(1f, fill = false)) {
                LiveManeuverList(navigator, accentColor, hidesPassed = false, scrolls = true)
            }
            Hairline(colors.separator)
            ManeuverListHandle(
                ManeuverListHandle.Direction.UP,
                Modifier
                    .padding(top = 4.dp)
                    .tapAndPull(ManeuverListHandle.Direction.UP, onTap = onClose, onPull = onClose)
                    .clearAndSetSemantics {
                        role = Role.Button
                        contentDescription = hide
                        onClick {
                            onClose()
                            true
                        }
                    },
            )
        }
    }
}

@Composable
private fun PanelHeader(navigator: NavigationManager, localizer: NavigationLocalizer, colors: NavigationColors, onClose: () -> Unit) {
    val progress by navigator.progress.collectAsStateWithLifecycle()
    val route by navigator.route.collectAsStateWithLifecycle()
    // "4,2 км · 12 мин" left to the destination.
    val summary = progress?.let {
        NavigationFormatter.distance(it.distanceRemaining) + " · " + NavigationFormatter.duration(it.durationRemaining)
    } ?: route?.let {
        NavigationFormatter.distance(it.distance) + " · " + NavigationFormatter.duration(it.expectedTravelTime)
    }
    Row(
        Modifier
            .fillMaxWidth()
            // The heading sits where the banner was: tapping it again closes the list.
            .tapAndPull(ManeuverListHandle.Direction.UP, onTap = onClose, onPull = onClose)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                localizer.string(NavigationLocalizer.Key.MANEUVER_LIST),
                Modifier.semantics { heading() },
                style = navText(NavTextStyle.HEADLINE, FontWeight.SemiBold, color = colors.label),
            )
            summary?.let {
                BasicText(it, style = navText(NavTextStyle.SUBHEADLINE, tabular = true, color = colors.secondaryLabel))
            }
        }
        CloseButton(localizer.string(NavigationLocalizer.Key.CLOSE), colors, onClose)
    }
}

/** A 32 dp disc with an x, in a 44 dp touch target; dims while pressed. */
@Composable
private fun CloseButton(label: String, colors: NavigationColors, onClose: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier
            .size(44.dp)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClose)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .alpha(if (pressed) 0.5f else 1f)
                .size(32.dp)
                .background(colors.cardSecondaryBackground, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            NavigationSymbolIcon(NavigationSymbol.XMARK, 14.dp, colors.secondaryLabel)
        }
    }
}
