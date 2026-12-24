package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.ArrivingMark
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.WaitingMark
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.titleHeight
import yomu.source.ChapterKey

/** From here to there, or one by one. Chapters that are on the phone can't be picked. */
@Composable
fun PickScreen(plan: Plan, room: Room, onTake: (Set<ChapterKey>) -> Unit, onClose: () -> Unit) {
    val all = plan.chapters
    fun between(from: Int, to: Int): Set<Int> = (from..to).filterTo(HashSet()) { !all[it].here }
    // It starts with what "keep the next ones ready" would take.
    val start = remember(plan) { (plan.next(plan.ahead).ifEmpty { plan.missing.take(plan.ahead) }).let { next -> all.indexOf(next.firstOrNull()) to all.indexOf(next.lastOrNull()) } }
    var ends by rememberSaveable(plan.chapters.size, stateSaver = listSaver({ listOf(it.first, it.second) }, { it[0] to it[1] })) { mutableStateOf(start.first.coerceAtLeast(0) to start.second.coerceAtLeast(0)) }
    var picked by rememberSaveable(plan.chapters.size, stateSaver = listSaver<Set<Int>, Int>({ it.toList() }, { it.toSet() })) { mutableStateOf(between(ends.first, ends.second)) }
    fun choose(from: Int, to: Int) {
        ends = minOf(from, to) to maxOf(from, to)
        picked = between(ends.first, ends.second)
    }

    val safe = safeArea()
    val side = LocalLayoutDirection.current
    val list = rememberLazyListState((ends.first - 1).coerceAtLeast(0))
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side))) {
        Row(Modifier.padding(top = safe.calculateTopPadding()).fillMaxWidth().heightIn(min = titleHeight()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Icons.close, "Close", onClick = onClose)
            Heading("Pick chapters", Type.screen, lines = 1)
        }
        val head = @Composable {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Scrolls along, so that the first and the last chapter can be seen before the button is pressed.
                    End("From", all, ends.first, ends.second, Modifier.weight(1f)) { at, other -> choose(at, maxOf(at, other)) }
                    End("To", all, ends.second, ends.first, Modifier.weight(1f)) { at, other -> choose(minOf(at, other), at) }
                }
                RangeSlider(all, ends.first, ends.second, picked.isNotEmpty(), Modifier.fillMaxWidth().padding(top = 8.dp)) { from, to ->
                    focus.clearFocus()
                    choose(from, to)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Text(if (picked.isEmpty()) "None picked" else "${picked.size} of ${plan.missing.size} picked", Type.small, ink.second, Modifier.weight(1f))
                    Button("All", kind = ButtonKind.QUIET, height = 40.dp) {
                        focus.clearFocus()
                        choose(0, all.size - 1)
                    }
                    Button("None", kind = ButtonKind.QUIET, height = 40.dp) {
                        focus.clearFocus()
                        picked = emptySet()
                    }
                }
            }
        }
        // On a phone that lies on its side there would be no room left for the chapters, so the head scrolls away with them. The keyboard doesn't count, or it would close itself.
        val low = LocalWindowInfo.current.containerDpSize.height < 480.dp
        LaunchedEffect(low) { if (low) list.scrollToItem(0) }
        Column(Modifier.weight(1f).widthIn(max = 720.dp)) {
            if (!low) head()
            LaunchedEffect(ends) { if (!low && list.layoutInfo.visibleItemsInfo.none { it.index == ends.first }) list.scrollToItem((ends.first - 1).coerceAtLeast(0)) }
            LazyColumn(Modifier.weight(1f), list, PaddingValues(bottom = 8.dp)) {
                if (low) item { head() }
                itemsIndexed(all) { i, item ->
                    PickLine(item, i in picked) { on -> picked = if (on) picked + i else picked - i }
                }
            }
            Divider()
            TakeButton(plan, picked.sorted().map { all[it] }, room, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + safe.calculateBottomPadding())) { onTake(picked.mapNotNullTo(HashSet()) { all[it].key }) }
        }
    }
}

@Composable
private fun PickLine(item: Plan.Item, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (on) ink.raised else Color.Transparent).toggleable(on, enabled = !item.here, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(6.dp)
        Box(Modifier.size(24.dp).then(if (on) Modifier.background(ink.ink, shape) else Modifier.border(2.dp, if (item.here) ink.line else ink.third, shape)), Alignment.Center) { if (on) Icon(Icons.check, color = ink.ground, size = 18.dp) }
        // Pale is only what was read. That a chapter can't be picked is what its box says.
        val color = if (item.read) ink.third else ink.ink
        if (item.number != null) Text(item.number, Type.strong, color, Modifier.widthIn(min = 28.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title ?: item.label, Type.strong, color, lines = 2)
            val words = listOfNotNull("Read".takeIf { item.read }, item.coming?.let { now -> now.pageWords()?.takeIf { now.done > 0 } ?: "On its way" }).joinToString(", ")
            if (words.isNotEmpty()) Text(words, Type.small, ink.second)
        }
        if (item.here) Box(Modifier.size(48.dp, 24.dp), Alignment.Center) {
            val now = item.coming
            when {
                now != null && now.done > 0 && now.total > 0 -> ArrivingMark(now.done.toFloat() / now.total)
                now != null -> WaitingMark(description = "On its way")
                else -> ReadyMark(description = "On this phone")
            }
        }
    }
}

/**
 * One end of the range, with its number to type over. A chapter without a number shows its title, and the slider finds it.
 * [onChange] also gets the [other] end as it was before anybody typed: on the way to 120 there is a 1, and that must not pull it along.
 */
@Composable
private fun End(label: String, all: List<Plan.Item>, at: Int, other: Int, modifier: Modifier, onChange: (Int, Int) -> Unit) {
    val now = all.getOrNull(at)?.let { it.number ?: it.title }.orEmpty()
    var text by remember { mutableStateOf(TextFieldValue(now)) }
    var typing by remember { mutableStateOf(false) }
    var held by remember { mutableIntStateOf(other) }
    LaunchedEffect(now, typing) { if (!typing) text = TextFieldValue(now) }
    val focus = LocalFocusManager.current
    val ask = remember { FocusRequester() }
    Row(
        // A finger can hit the whole box. A screen reader only gets the field in it.
        modifier.clip(RoundedCornerShape(12.dp)).background(ink.pressed).pointerInput(Unit) { detectTapGestures { ask.requestFocus() } }.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, Type.tiny, ink.second, Modifier.clearAndSetSemantics {})
            BasicTextField(
                text,
                { new ->
                    text = new
                    val number = new.text.trim()
                    val found = all.indexOfFirst { it.number == number }
                    if (found >= 0 && found != at) onChange(found, held)
                },
                Modifier.fillMaxWidth().semantics { contentDescription = "$label chapter" }.focusRequester(ask).onFocusChanged {
                    if (it.isFocused && !typing) held = other
                    typing = it.isFocused
                    // So that the first digit replaces what stands there.
                    if (it.isFocused) text = text.copy(selection = TextRange(0, text.text.length))
                },
                textStyle = Type.title.copy(color = ink.ink), singleLine = true, cursorBrush = SolidColor(ink.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { focus.clearFocus() },
            )
        }
        Icon(Icons.down, color = ink.third)
    }
}

@Composable
private fun RangeSlider(all: List<Plan.Item>, from: Int, to: Int, isPicked: Boolean, modifier: Modifier, onChange: (Int, Int) -> Unit) {
    val change by rememberUpdatedState(onChange)
    val now by rememberUpdatedState(from to to)
    val last = (all.size - 1).coerceAtLeast(1)
    // Neighbours of the same kind are one piece, or hundreds of chapters would be hundreds of slivers.
    val pieces = remember(all) {
        buildList {
            var start = 0
            for (i in 1..all.size) if (i == all.size || kind(all[i]) != kind(all[start])) {
                add(Triple(start, i, kind(all[start])))
                start = i
            }
        }
    }
    val (read, ready, ground, front) = listOf(ink.read, ink.ready, ink.ground, ink.ink)
    Canvas(
        modifier.height(48.dp).clearAndSetSemantics { contentDescription = "${all.count { it.read }} read, ${all.count { it.here }} on this phone, ${all.count { !it.here }} not here" }.pointerInput(all.size) {
            val edge = 10.dp.toPx()
            fun at(x: Float) = Math.round((x - edge) / (size.width - 2 * edge) * last).coerceIn(0, all.size - 1)
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val first = at(down.position.x)
                // The nearer end moves. It can be pulled over the other one, which then stays where it is.
                val fixed = if (Math.abs(first - now.first) < Math.abs(first - now.second) || first < now.first) now.second else now.first
                change(minOf(fixed, first), maxOf(fixed, first))
                horizontalDrag(down.id) {
                    val here = at(it.position.x)
                    change(minOf(fixed, here), maxOf(fixed, here))
                    it.consume()
                }
            }
        },
    ) {
        val edge = 10.dp.toPx()
        val wide = size.width - 2 * edge
        val bar = 12.dp.toPx()
        val top = (size.height - bar) / 2
        val round = CornerRadius(bar / 2)
        val gap = 2.dp.toPx()
        fun x(i: Int) = edge + wide * i / last
        // Every piece is at least as wide as it is high, and the long ones give what that takes.
        val free = size.width - gap * (pieces.size - 1)
        val least = minOf(bar, free / pieces.size)
        val wished = pieces.map { (start, end) -> (free * (end - start) / all.size).coerceAtLeast(least) }
        val over = wished.sum() - free
        val spare = wished.sumOf { (it - least).toDouble() }.toFloat()
        var left = 0f
        pieces.forEachIndexed { i, (_, _, kind) ->
            val piece = Size(if (spare > 0f) wished[i] - over * (wished[i] - least) / spare else wished[i], bar)
            if (kind == 2) drawRoundRect(read, Offset(left, top), piece, round, Stroke(1.dp.toPx())) else drawRoundRect(if (kind == 0) read else ready, Offset(left, top), piece, round)
            left += piece.width + gap
        }
        if (isPicked) drawRect(front, Offset(x(from), top), Size(x(to) - x(from), bar))
        val thumb = Size(20.dp.toPx(), 28.dp.toPx())
        val halo = 2.dp.toPx()
        for (at in listOf(x(from), x(to))) {
            drawRoundRect(ground, Offset(at - thumb.width / 2 - halo, (size.height - thumb.height) / 2 - halo), Size(thumb.width + 2 * halo, thumb.height + 2 * halo), CornerRadius(8.dp.toPx()))
            drawRoundRect(front, Offset(at - thumb.width / 2, (size.height - thumb.height) / 2), thumb, CornerRadius(6.dp.toPx()))
        }
    }
}

private fun kind(item: Plan.Item) = if (item.read) 0 else if (item.here) 1 else 2
