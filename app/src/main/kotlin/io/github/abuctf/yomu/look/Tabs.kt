package io.github.abuctf.yomu.look

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class Tab(val label: String, val icon: ImageVector) {
    LIBRARY("Library", Icons.shelf),
    DISCOVER("Discover", Icons.search),
    DOWNLOADS("Downloads", Icons.download),
}

/** What the bar below a screen, or the one at its side, already keeps free. */
private class Taken(val start: Dp, val bottom: Dp)

private val LocalTaken = compositionLocalOf { Taken(0.dp, 0.dp) }

/** How far the content of a screen has to stay away from its edges: the phone's own bars, a notch, the keyboard. */
@Composable
fun safeArea(): PaddingValues {
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val taken = LocalTaken.current
    val side = LocalLayoutDirection.current
    return PaddingValues(
        start = (safe.calculateStartPadding(side) - taken.start).coerceAtLeast(0.dp),
        top = safe.calculateTopPadding(),
        end = safe.calculateEndPadding(side),
        bottom = (safe.calculateBottomPadding() - taken.bottom).coerceAtLeast(0.dp),
    )
}

/** One of the main screens. The bar is below it on a phone, and at its side where the screen is wide or low. */
@Composable
fun TabFrame(now: Tab, busy: Boolean, onTab: (Tab) -> Unit, content: @Composable () -> Unit) {
    // Who turns the phone or unfolds it still has the same screen before them, with the same sheet open.
    val latest by rememberUpdatedState(content)
    val screen = remember { movableContentOf { latest() } }
    Box(Modifier.fillMaxSize().background(ink.ground)) {
        val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        if (hasRail()) {
            val start = bars.asPaddingValues().calculateStartPadding(LocalLayoutDirection.current)
            Row {
                Column(
                    Modifier.fillMaxHeight().windowInsetsPadding(bars.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)).width(RAIL).padding(top = 8.dp).selectableGroup(),
                    Arrangement.spacedBy(12.dp),
                ) { for (tab in Tab.entries) TabButton(tab, tab == now, busy, Modifier.fillMaxWidth()) { onTab(tab) } }
                Box(Modifier.width(1.dp).fillMaxHeight().background(ink.line))
                CompositionLocalProvider(LocalTaken provides Taken(start, 0.dp)) { Box(Modifier.weight(1f)) { screen() } }
            }
        } else {
            val bottom = bars.asPaddingValues().calculateBottomPadding()
            Column {
                CompositionLocalProvider(LocalTaken provides Taken(0.dp, BAR + bottom)) { Box(Modifier.weight(1f)) { screen() } }
                Divider()
                Row(Modifier.fillMaxWidth().windowInsetsPadding(bars.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).padding(horizontal = 8.dp).selectableGroup()) {
                    for (tab in Tab.entries) TabButton(tab, tab == now, busy, Modifier.weight(1f)) { onTab(tab) }
                }
            }
        }
    }
}

/** A phone on its side is wide enough and has no height to give away. */
@Composable
fun hasRail(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { size.width.toDp() >= 840.dp || size.width > size.height && size.height.toDp() < 480.dp }
}

/** Room for the library and a series next to each other. */
@Composable
fun hasTwoSides(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { size.width.toDp() >= 840.dp && size.height.toDp() >= 480.dp }
}

/** With large text the bar grows. Then a screen keeps a little more free than it has to. */
val BAR = 64.dp
private val RAIL = 96.dp

@Composable
private fun TabButton(tab: Tab, on: Boolean, busy: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val runs = busy && tab == Tab.DOWNLOADS
    Column(
        modifier.heightIn(min = BAR).clip(RoundedCornerShape(16.dp)).selectable(on, role = Role.Tab, onClick = onClick).padding(vertical = 6.dp).then(if (runs) Modifier.semantics { stateDescription = "Downloading" } else Modifier),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(56.dp, 32.dp).clip(CircleShape).background(if (on) ink.pressed else androidx.compose.ui.graphics.Color.Transparent), Alignment.Center) {
            Icon(tab.icon, color = if (on) ink.ink else ink.second)
            if (runs) Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 9.dp).size(12.dp).clip(CircleShape).background(if (on) ink.pressed else ink.ground).padding(2.dp).clip(CircleShape).background(ink.ready))
        }
        // Three words have to fit side by side. The icon grows no further either, and TalkBack reads the word.
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.5f))) {
            Text(tab.label, Type.tiny, if (on) ink.ink else ink.second, lines = 1, align = TextAlign.Center)
        }
    }
}
