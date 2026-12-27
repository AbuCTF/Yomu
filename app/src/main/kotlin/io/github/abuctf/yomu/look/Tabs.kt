package io.github.abuctf.yomu.look

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Tab(val label: String, val icon: ImageVector) {
    LIBRARY("Library", Icons.shelf),
    DISCOVER("Discover", Icons.compass),
    DOWNLOADS("Downloads", Icons.download),
}

/** What the tabs cover of a screen that lies behind them, or have already taken from its side. */
private class Taken(val start: Dp, val bottom: Dp)

private val LocalTaken = compositionLocalOf { Taken(0.dp, 0.dp) }

/** The phone's own bars and a notch. The reader hides the bars, and coming back from it nothing should move when they show up again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun bars(): WindowInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)

/** How far the content of a screen has to stay away from its edges: the phone's own bars, a notch, the keyboard, the tabs. */
@Composable
fun safeArea(): PaddingValues {
    val safe = WindowInsets.safeDrawing.union(bars()).asPaddingValues()
    val taken = LocalTaken.current
    val side = LocalLayoutDirection.current
    return PaddingValues(
        start = (safe.calculateStartPadding(side) - taken.start).coerceAtLeast(0.dp),
        top = safe.calculateTopPadding(),
        end = safe.calculateEndPadding(side),
        bottom = maxOf(safe.calculateBottomPadding(), taken.bottom),
    )
}

/** How much a list keeps free after its last row: what [safeArea] says, the part that melts into the page, and the bar with "Undo" while it is there. */
@Composable
fun listEnd(): Dp = safeArea().calculateBottomPadding() + EDGE + LocalLowerEdge.current.notice

/** What a screen keeps at its lower edge. A message comes above it, and not over its buttons. [notice] is how much that message covers itself. */
class LowerEdge {
    var height by mutableStateOf(0.dp)
    var notice by mutableStateOf(0.dp)
}
val LocalLowerEdge = staticCompositionLocalOf { LowerEdge() }

/** How far a chapter has come that is on its way, from 0 to 1, and whether it waits for something. */
class Arriving(val part: Float, val waits: Boolean)

/** The one that arrives now, or null if none does. */
val LocalArriving = staticCompositionLocalOf<() -> Arriving?> { { null } }

/** Where a screen is. If the tabs [areThere], it goes on behind the bar, where it melts into the page, or stands beside the rail. The tabs themselves are the same ones for all screens, see [Tabs]. */
@Composable
fun WithTabs(areThere: Boolean, content: @Composable () -> Unit) {
    val light = light
    val bars = bars().asPaddingValues()
    val hasRail = hasRail()
    val rail = railWidth()
    val start = if (areThere && hasRail) bars.calculateStartPadding(LocalLayoutDirection.current) else 0.dp
    val bottom = if (areThere && !hasRail) barHeight() + bars.calculateBottomPadding() else 0.dp
    val room = if (!areThere) Modifier else if (hasRail) Modifier.padding(start = start + rail) else Modifier.drawWithCache {
        val high = size.height - (bottom + EDGE).toPx()
        // Below its beginning it is all page, so the same brush covers what lies behind the bar.
        val brush = Brush.verticalGradient(*BLACK_MELT, startY = size.height - bottom.toPx(), endY = high)
        onDrawWithContent {
            drawContent()
            melt(brush, light.page, Offset(0f, high), Size(size.width, size.height - high))
        }
    }
    CompositionLocalProvider(LocalTaken provides Taken(start, bottom)) { Box(Modifier.fillMaxSize().then(room)) { content() } }
}

/** The tabs of the whole app, over whatever screen is open: a bar below it on a phone, and a rail at its side where the screen is wide or low. [now] is the one that the screen belongs to. */
@Composable
fun BoxScope.Tabs(now: Tab, areThere: Boolean, busy: Boolean, onTab: (Tab) -> Unit) {
    // The words of the page that somebody leaves go first.
    val part by animateFloatAsState(if (areThere) 1f else 0f, if (areThere) tween(150, delayMillis = 70) else tween(100), label = "tabs")
    val isGone by remember { derivedStateOf { part == 0f } }
    if (isGone && !areThere) return
    val tap = { tab: Tab -> if (areThere) onTab(tab) }
    val all = Modifier.graphicsLayer { alpha = part }.selectableGroup().then(if (areThere) Modifier else Modifier.clearAndSetSemantics {})
    if (hasRail()) Column(
        all.align(Alignment.CenterStart).fillMaxHeight().windowInsetsPadding(bars().only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).width(railWidth()),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) { for (tab in Tab.entries) TabButton(tab, tab == now, busy, Modifier.fillMaxWidth()) { tap(tab) } }
    else Row(all.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(bars().only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = 8.dp)) {
        for (tab in Tab.entries) TabButton(tab, tab == now, busy, Modifier.weight(1f)) { tap(tab) }
    }
}

/** A phone on its side is wide enough and has no height to give away. */
@Composable
fun hasRail(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { size.width.toDp() >= 840.dp || size.width > size.height && size.height.toDp() < 480.dp }
}

/** Room for a comic and its chapters next to each other. */
@Composable
fun hasTwoSides(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { size.width.toDp() >= 840.dp && size.height.toDp() >= 480.dp }
}

private val BAR = 64.dp

/** "Downloads" has to fit into it, also in large letters. */
@Composable
private fun railWidth(): Dp = 88.dp + 40.dp * (LocalDensity.current.fontScale.coerceIn(1f, 1.5f) - 1)

/** The words in the bar grow up to one and a half, and it with them. */
@Composable
fun barHeight(): Dp = BAR + 16.dp * (LocalDensity.current.fontScale.coerceIn(1f, 1.5f) - 1)

@Composable
private fun TabButton(tab: Tab, on: Boolean, busy: Boolean, modifier: Modifier, onClick: () -> Unit) {
    // On the white of the tab that is open nobody could see it, and that screen says more about it anyway.
    val runs = busy && tab == Tab.DOWNLOADS && !on
    val touches = remember { MutableInteractionSource() }
    val light = light
    val white = animateFloatAsState(if (on) 1f else 0f, tween(150), label = "tab")
    Column(
        modifier.heightIn(min = BAR).selectable(on, touches, null, role = Role.Tab, onClick = onClick).padding(vertical = 6.dp).then(if (busy && tab == Tab.DOWNLOADS) Modifier.semantics { stateDescription = "Downloading" } else Modifier),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(60.dp, 32.dp).clip(Shapes.round).drawBehind { drawRect(light.text, alpha = white.value) }.indication(touches, press(if (on) On.WHITE else On.ROW, Shapes.round)), Alignment.Center) {
            if (runs) ArrivingRing() else Icon(tab.icon, color = lerp(light.text, light.onWhite, white.value))
        }
        // Three words have to fit side by side. The icon grows no further either, and TalkBack reads the word.
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.5f))) {
            Text(tab.label, if (on) Type.tabOn else Type.tiny, lines = 1, align = TextAlign.Center)
        }
    }
}

/** The arrow of the downloads, in a ring that fills. It is white while they wait for something. */
@Composable
private fun ArrivingRing() {
    val (light, track) = light to track
    val part = LocalArriving.current
    Box(
        Modifier.size(30.dp).drawBehind {
            val thick = 2.6.dp.toPx()
            val (at, box) = Offset(thick / 2, thick / 2) to Size(size.width - thick, size.height - thick)
            val now = part()
            drawArc(track, 0f, 360f, false, at, box, style = Stroke(thick))
            drawArc(if (now?.waits == true) light.text else light.lamp, -90f, 360f * (now?.part ?: 0f), false, at, box, style = Stroke(thick))
        },
        Alignment.Center,
    ) { Icon(Icons.download, size = 18.dp) }
}
