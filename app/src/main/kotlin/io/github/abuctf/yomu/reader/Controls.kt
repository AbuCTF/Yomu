package io.github.abuctf.yomu.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.library.ChapterLine
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.InkTheme
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.Slider
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import yomu.comic.Shape

@Composable
fun ReaderTopBar(title: String, more: String, modifier: Modifier = Modifier, onBack: () -> Unit) {
    Row(
        modifier.fillMaxWidth().background(ink.ground).statusBarsPadding().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)).padding(start = 4.dp, end = 16.dp, bottom = 4.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        IconButton(Icons.back, "Back to the series", onClick = onBack)
        Column(Modifier.weight(1f)) {
            Heading(title, Type.strong, lines = 1)
            Text(more, Type.tiny, ink.second, lines = 2)
        }
    }
}

/** What the bar at the bottom shows about the place in the chapter. */
data class Where(val part: Float, val left: String?, val right: String, val spoken: String)

@Composable
fun ReaderBottomBar(
    where: Where,
    backwards: Boolean,
    hasPrevious: Boolean,
    hasNext: Boolean,
    lightOpen: Boolean,
    prefs: Prefs,
    modifier: Modifier = Modifier,
    onSeek: (Float) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onChapters: () -> Unit,
    onLight: () -> Unit,
    onReading: () -> Unit,
    onPrefs: ((Prefs) -> Prefs) -> Unit,
    /** For a strip. */
    onRoll: (() -> Unit)? = null,
    /** For a book. */
    onTwoPages: (() -> Unit)? = null,
) {
    Box(modifier.fillMaxWidth(), Alignment.BottomCenter) {
        Column(
            Modifier
                .widthIn(max = 600.dp)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .background(ink.ground)
                .navigationBarsPadding()
                .padding(8.dp),
        ) {
            if (lightOpen) {
                Column(Modifier.padding(horizontal = 8.dp)) { LightSliders(prefs, onPrefs) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Read from right to left, the next chapter is on the left.
                val back = @Composable { side: ImageVector -> IconButton(side, "Previous chapter", enabled = hasPrevious, onClick = onPrevious) }
                val on = @Composable { side: ImageVector -> IconButton(side, "Next chapter", enabled = hasNext, onClick = onNext) }
                if (backwards) on(Icons.left) else back(Icons.left)
                val start = where.left
                val texts = if (backwards) where.right to start else start to where.right
                texts.first?.let { Text(it, Type.chip, if (backwards) ink.second else ink.ink, Modifier.widthIn(min = 28.dp).padding(horizontal = 4.dp), align = TextAlign.Center) }
                Slider(where.part, onSeek, "Place in the chapter", where.spoken, Modifier.weight(1f), backwards)
                texts.second?.let { Text(it, Type.chip, if (backwards || start == null) ink.ink else ink.second, Modifier.widthIn(min = if (start == null) 48.dp else 28.dp).padding(horizontal = 4.dp), align = TextAlign.Center) }
                if (backwards) back(Icons.right) else on(Icons.right)
            }
            Row(Modifier.padding(horizontal = 4.dp)) {
                BarButton(Icons.chapters, "Chapters", Modifier.weight(1f), onClick = onChapters)
                if (onRoll != null) BarButton(Icons.roll, "Auto-scroll", Modifier.weight(1f), onClick = onRoll)
                if (onTwoPages != null) BarButton(Icons.book, "Two pages", Modifier.weight(1f), on = prefs.twoPages, state = "On", onClick = onTwoPages)
                BarButton(Icons.light, "Light", Modifier.weight(1f), on = lightOpen, onClick = onLight)
                BarButton(Icons.sliders, "Reading", Modifier.weight(1f), onClick = onReading)
            }
        }
    }
}

@Composable
private fun BarButton(icon: ImageVector, label: String, modifier: Modifier, on: Boolean = false, state: String = "Open", onClick: () -> Unit) {
    Column(
        modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (on) ink.pressed else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (on) stateDescription = state }
            .padding(vertical = 4.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Icon(icon)
        // Four words side by side. The icon grows no further either, and TalkBack reads the word.
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.2f))) { Text(label, Type.tiny, ink.second, lines = 1, align = TextAlign.Center) }
    }
}

@Composable
private fun LightSliders(prefs: Prefs, onPrefs: ((Prefs) -> Prefs) -> Unit) {
    val light = Math.round(prefs.light * 100)
    SliderRow("Light", if (light == 100) "As bright as the phone" else "Darker than the phone, $light%", prefs.light) { to -> onPrefs { it.copy(light = to) } }
    val warmth = Math.round(prefs.warmth * 100)
    SliderRow("Warmth", if (warmth == 0) "Off" else "$warmth%", prefs.warmth) { to -> onPrefs { it.copy(warmth = to) } }
}

@Composable
private fun SliderRow(label: String, state: String, value: Float, onChange: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label)
            Text(state, Type.small, ink.second, Modifier.weight(1f), align = TextAlign.End)
        }
        Slider(value, onChange, label, state, Modifier.fillMaxWidth())
    }
}

/** A sheet from the bottom, in the look of whatever opened it. [scrim] is how dark the screen behind it gets. */
@Composable
fun Sheet(onClose: () -> Unit, scrim: Float = 0.6f, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = ink.raised,
        contentColor = ink.ink,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        scrimColor = Color.Black.copy(alpha = scrim),
        dragHandle = { Box(Modifier.padding(vertical = 16.dp).size(32.dp, 4.dp).background(ink.third, CircleShape)) },
    ) { content() }
}

@Composable
fun ReadingChoices(shape: Shape, rightToLeft: Boolean, prefs: Prefs, onShape: (Shape) -> Unit, onDirection: (Boolean) -> Unit, onPrefs: ((Prefs) -> Prefs) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp), Arrangement.spacedBy(16.dp)) {
            Heading("Reading", modifier = Modifier.alignByBaseline())
            Text("Kept for this series", Type.small, ink.second, Modifier.weight(1f).alignByBaseline(), align = TextAlign.End)
        }
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            Choice(listOf(Triple(Shape.STRIP, "Strip", Icons.strip), Triple(Shape.PAGES, "Pages", Icons.book)), shape, ground = ink.ground, onChoose = onShape)
            if (shape == Shape.PAGES) {
                Choice(listOf(Triple(false, "Left to right", null), Triple(true, "Right to left", null)), rightToLeft, ground = ink.ground, onChoose = onDirection)
            }
        }
        Text("For every series", Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp))
        Column(Modifier.padding(horizontal = 16.dp)) { LightSliders(prefs, onPrefs) }
        if (shape == Shape.STRIP) {
            SwitchRow("Tap to move down", prefs.tapToMove, more = if (prefs.tapToMove) "A tap in the middle shows the controls" else "Off: a tap only shows the controls") { on -> onPrefs { it.copy(tapToMove = on) } }
            SwitchRow("Flow into the next chapter", prefs.flow) { on -> onPrefs { it.copy(flow = on) } }
        } else {
            SwitchRow("Tap the sides to turn the page", prefs.tapToMove, more = if (prefs.tapToMove) "A tap in the middle shows the controls" else "Off: a tap only shows the controls") { on -> onPrefs { it.copy(tapToMove = on) } }
        }
        SwitchRow("Keep the screen on", prefs.keepScreenOn) { on -> onPrefs { it.copy(keepScreenOn = on) } }
        SwitchRow("Stay upright", prefs.stayUpright) { on -> onPrefs { it.copy(stayUpright = on) } }
    }
}

@Composable
fun ChapterPicker(rows: List<ChapterRow>, now: Long?, onPick: (ChapterRow) -> Unit) {
    val at = rows.indexOfFirst { it.chapter.id == now }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (at - 2).coerceAtLeast(0))
    Column {
        Heading(if (rows.size == 1) "1 chapter" else "${rows.size} chapters", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        LazyColumn(state = list) {
            itemsIndexed(rows, key = { _, row -> row.chapter.id }) { _, row -> ChapterLine(row, isHere = row.chapter.id == now, here = ink.pressed, onClick = { onPick(row) }) }
        }
    }
}

/** The reader keeps to the night colors, whatever the rest of the app looks like. */
@Composable
fun ReaderTheme(content: @Composable () -> Unit) = InkTheme(Night, content)
