package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.smallPictures
import io.github.abuctf.yomu.library.higher
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Choice as Tabs
import io.github.abuctf.yomu.look.EDGE
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.band
import io.github.abuctf.yomu.look.costStays
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.rememberTouch
import io.github.abuctf.yomu.look.track
import io.github.abuctf.yomu.look.upTo
import kotlin.math.abs
import yomu.comic.NumberOrder
import yomu.comic.numberLabel
import yomu.source.ChapterKey

/** What somebody has picked so far. The chapters go by [Plan.Item.id], because the list can get longer while it is open. */
@Stable
internal class Picking {
    var byOne by mutableStateOf(false)

    /** Null as long as nobody has moved one of them. */
    var ends by mutableStateOf<Pair<String, String>?>(null)

    /** The next tap on a chapter is for the end, and not for the beginning. */
    var toIsNext by mutableStateOf(false)

    /** Null until somebody taps on one of them. Before that it is what lies between the two ends. */
    var loose by mutableStateOf<Set<String>?>(null)

    fun anew(from: Pair<String, String>) {
        byOne = false
        ends = from
        toIsNext = false
        loose = null
    }

    fun save(): List<Any?> = listOf(byOne, toIsNext, ends?.first, ends?.second, loose?.let(::ArrayList))

    fun restore(from: List<Any?>) {
        byOne = from[0] == true
        toIsNext = from[1] == true
        ends = (from[2] as String?)?.let { it to from[3] as String }
        loose = (from[4] as List<*>?)?.mapTo(LinkedHashSet()) { it as String }
    }
}

/** "25" for "٢٥". Some keyboards write the digits of their own language, and the point too. */
internal fun String.plainDigits(): String = map { c -> if (c == '٫') '.' else Character.digit(c, 10).let { if (it < 0) c else '0' + it } }.joinToString("")

/**
 * The chapter that somebody means with the number they typed, or null.
 * Every season can have a chapter 5. Then it is the first one that isn't before [notBefore], or else the one closest to [near].
 */
internal fun placeOf(all: List<String?>, typed: String, near: Int, notBefore: Int? = null): Int? {
    val number = numberLabel(typed.plainDigits().trim().replace(',', '.').trim('.').ifEmpty { return null })
    val those = all.indices.filter { all[it] == number }
    val from = notBefore ?: 0
    if (notBefore != null) those.firstOrNull { it >= from }?.let { return it }
    // More than there are is the last one, of the season that somebody is in.
    val rest = (from..all.lastIndex).filter { all[it] != null }
    val most = rest.maxWithOrNull { a, b -> NumberOrder.compare(all[a], all[b]) }
    val isMore = most != null && number.toBigDecimalOrNull() != null && NumberOrder.compare(number, all[most]) > 0
    if (isMore && (notBefore != null || those.isEmpty())) return rest.filter { all[it] == all[most] }.minBy { abs(it - near) }
    return those.minByOrNull { abs(it - near) }
}

/** The same, but a number that there isn't leads to the nearest one, and to the lower of two that are as near. Without any numbers the chapters are counted through. */
internal fun nearestOf(all: List<String?>, typed: String, near: Int): Int? {
    placeOf(all, typed, near)?.let { return it }
    val wanted = typed.plainDigits().trim().replace(',', '.').trim('.').toBigDecimalOrNull() ?: return null
    val known = all.indices.mapNotNull { i -> all[i]?.toBigDecimalOrNull()?.let { i to it } }
    if (known.isEmpty()) return if (all.isEmpty()) null else (wanted.toInt() - 1).coerceIn(all.indices)
    return known.minWith(compareBy({ (it.second - wanted).abs() }, { it.second }, { abs(it.first - near) })).first
}

/** "Which chapters?": from here to there, or one by one. It begins with the chapters [from] one to another. What is here can't be picked. Without a way back it is the first that somebody sees, and then the [title] and [more] are here. */
@Composable
internal fun WhichChapters(plan: Plan, picking: Picking, from: Pair<Int, Int>, room: Room, waits: Boolean, onBack: (() -> Unit)?, onStorage: () -> Unit, title: String?, more: @Composable () -> Unit, onTake: (picked: Set<ChapterKey>, here: Set<ChapterKey>) -> Unit) {
    val all = plan.chapters
    val places = remember(all) { HashMap<String, Int>().apply { all.forEachIndexed { i, item -> putIfAbsent(item.id, i) } } }
    // These read what is so now, and not what was drawn: a tap on a chapter also ends the typing, and that can have moved something.
    fun endsNow(): Pair<Int, Int> {
        val first = picking.ends?.let { places[it.first] } ?: return from
        val last = picking.ends?.let { places[it.second] } ?: return from
        return minOf(first, last) to maxOf(first, last)
    }
    fun pickedNow(): Set<Int> = (if (picking.byOne) picking.loose?.mapNotNull(places::get) else null).let { it ?: endsNow().run { first..second } }.filterTo(HashSet()) { !all[it].here }
    fun put(first: Int, last: Int) {
        picking.ends = all[first].id to all[last].id
    }
    val numbers = remember(all) { all.map { it.number } }
    val ends = endsNow()
    val picked = remember(all, from, picking.byOne, picking.ends, picking.loose) { pickedNow() }
    val focus = LocalFocusManager.current
    /** The one to scroll to. */
    var show by remember { mutableStateOf<Int?>(null) }
    fun tap(i: Int) {
        focus.clearFocus()
        // That ended the typing, and the list has to stay where the finger is.
        show = null
        if (picking.byOne) {
            val now = picking.loose ?: pickedNow().mapTo(LinkedHashSet()) { all[it].id }
            picking.loose = all[i].id.let { if (it in now) now - it else now + it }
        } else {
            val (first, last) = endsNow()
            if (picking.toIsNext) put(minOf(first, i), maxOf(first, i)) else put(i, maxOf(i, last))
            picking.toIsNext = !picking.toIsNext
        }
    }
    // Numbers fit on tiles. Names need a row of their own.
    val hasTiles = remember(all) { all.count { it.number == null } * 5 <= all.size }
    val step = if (all.size <= 60) all.size else if (all.size < 400) 50 else 100
    val blocks = remember(all) { all.indices.chunked(step) }
    var open by rememberSaveable(step, stateSaver = listSaver<Set<Int>, Int>({ it.toList() }, { it.toSet() })) { mutableStateOf(setOf(ends.first / step)) }

    /** Where both were when somebody began to type. On the way to 120 there is a 1 and a 12, and those must not take the other one along for good. */
    var before by remember { mutableStateOf(ends) }
    fun type(isTo: Boolean, text: String) {
        val (first, last) = before
        val at = placeOf(numbers, text, near = if (isTo) last else first, notBefore = first.takeIf { isTo })
        if (at == null) put(first, last) else if (isTo) put(minOf(first, at), at) else put(at, maxOf(at, last))
    }
    fun typed(isTo: Boolean) {
        // The next tap on a chapter is for the other one.
        picking.toIsNext = !isTo
        val at = endsNow().let { if (isTo) it.second else it.first }
        open = open + at / step
        show = at
    }

    val head = @Composable {
        if (onBack == null && title != null) Text(title, Type.small, light.soft, Modifier.fillMaxWidth().padding(horizontal = 16.dp), lines = 2, align = TextAlign.Center)
        // As high as "How many chapters?", because one comes in place of the other. The way back is higher than a line of words, and goes up by what it has more.
        Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 39.dp), Alignment.TopCenter) {
            if (onBack != null) IconButton(Icons.back, "Back", Modifier.align(Alignment.TopStart).higher(9.dp), sign = Modifier.ink(start = 3.5.dp), onClick = onBack)
            Heading("Which chapters?", modifier = Modifier.padding(horizontal = 52.dp), align = TextAlign.Center)
        }
        if (onBack == null) more()
        Tabs(listOf(Triple(false, "From and to", null), Triple(true, "One by one", null)), picking.byOne, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp), even = true) { now ->
            focus.clearFocus()
            picking.byOne = now
        }
        if (!picking.byOne) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), Arrangement.spacedBy(6.dp)) {
            for (isTo in listOf(false, true)) End(
                if (isTo) "To" else "From", all[if (isTo) ends.second else ends.first], picking.toIsNext == isTo, Modifier.weight(1f), onTurn = { picking.toIsNext = isTo },
                onBegin = { before = endsNow() }, onType = { type(isTo, it) }, onDone = { typed(isTo) },
            )
        }
    }
    val chosen = remember(all, picked) { picked.sorted().map { all[it] } }
    val bytes = plan.bytes(chosen)
    val isTooMuch = bytes != null && bytes > room.left - Plan.SPARE
    val cost = @Composable {
        val words = when {
            chosen.isEmpty() -> "Nothing is chosen yet"
            isTooMuch -> "That is ${sizeWords(bytes)}. ${sizeWords(room.free)} are free${if (room.promised > 0) ", ${sizeWords(room.promised)} of that for what is on its way" else ""}, and Yomu leaves ${sizeWords(Plan.SPARE)} for everything else on your phone."
            else -> costWords(bytes, room) + if (waits) " Waits for Wi-Fi." else ""
        }
        Text(words, Type.small, if (isTooMuch) light.text else light.soft, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), align = TextAlign.Center)
    }
    // On a phone that lies on its side, or with large text on a low one, there is no room for anything that stays where it is, except the button.
    val isLow = !costStays()
    val shift = if (isLow) 1 else 0

    Column(Modifier.fillMaxWidth()) {
        if (!isLow) head()
        BoxWithConstraints(Modifier.weight(1f, fill = false).padding(top = if (isLow) 0.dp else 8.dp)) {
            val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
            val across = if (hasTiles) ((maxWidth - 32.dp + 8.dp) / (48.dp * scale + 8.dp)).toInt().coerceIn(3, 12) else 1
            fun lineOf(block: Int) = shift + (0 until block).sumOf { 1 + if (it in open) (blocks[it].size + across - 1) / across else 0 }
            fun rowOf(i: Int) = if (blocks.size == 1) shift + i / across else lineOf(i / step) + 1 + i % step / across
            // The list begins where the first chosen one is, not at chapter 1. It stands clear of the line of its block.
            val clear = with(LocalDensity.current) { 64.dp.roundToPx() }
            val list = if (blocks.size == 1) rememberLazyListState(if (isLow) 0 else (rowOf(ends.first) - 1).coerceAtLeast(0)) else rememberLazyListState(if (isLow) 0 else rowOf(ends.first), if (isLow) 0 else -clear)
            fun isStuck(block: Int) = list.firstVisibleItemIndex.let { it > lineOf(block) || it == lineOf(block) && list.firstVisibleItemScrollOffset > 0 }
            val pictures = smallPictures(remember(all) { if (all.size <= 400) all.map { it.picture } else emptyList() })
            // Whoever types a number wants to see it.
            LaunchedEffect(show) {
                val row = rowOf(show ?: return@LaunchedEffect)
                val covered = if (blocks.size == 1) 0 else list.layoutInfo.visibleItemsInfo.firstOrNull { it.contentType == "block" }?.size ?: 0
                if (list.layoutInfo.run { visibleItemsInfo.none { it.index == row && it.offset >= covered && it.offset + it.size <= viewportEndOffset } }) if (blocks.size == 1) list.animateScrollToItem((row - 1).coerceAtLeast(0)) else list.animateScrollToItem(row, -clear)
                show = null
            }
            val side = if (hasTiles) 16.dp else 0.dp
            LazyColumn(Modifier.fillMaxWidth().edges(list, top = blocks.size == 1), list, PaddingValues(bottom = EDGE)) {
                if (isLow) item(key = "head") {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        head()
                        cost()
                    }
                }
                blocks.forEachIndexed { number, block ->
                    val isOpen = blocks.size == 1 || number in open
                    // It stays in sight above its chapters, so nobody has to guess which ones these are, and that there are others before them.
                    if (blocks.size > 1) stickyHeader(key = "block $number", contentType = "block") {
                        BlockLine(all, block, picked, isOpen, Modifier.band { if (isOpen && isStuck(number)) 1f else 0f }) {
                            if (isOpen && isStuck(number)) list.requestScrollToItem(lineOf(number))
                            open = if (isOpen) open - number else open + number
                        }
                    }
                    if (isOpen) items(block.chunked(across), key = { it.first() }) { row ->
                        if (hasTiles) Row(Modifier.padding(horizontal = side, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                            for (i in row) Tile(all[i], i in picked, end = if (picking.byOne) null else if (i == ends.first) false else if (i == ends.second) true else null, does = if (picking.byOne) null else if (picking.toIsNext) "end here" else "begin here", all[i].takeIf { it.here }?.picture?.let(pictures::get), Modifier.weight(1f)) { tap(i) }
                            repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                        } else PickLine(all[row.single()], row.single() in picked) { tap(row.single()) }
                    }
                }
            }
        }
        if (!isLow) cost()
        else if (isTooMuch) {
            // The words about it have scrolled away, and the button is another one now.
            val fits = room.left - Plan.SPARE
            Text("${sizeWords(bytes)} don’t fit. ${if (fits > 0) "${sizeWords(fits)} are free for this." else "There is no room left for more."}", Type.small, light.text, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), align = TextAlign.Center)
        }
        val end = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp).wrapContentWidth().wide()
        when {
            chosen.isEmpty() -> Button("Pick a chapter first", end, kind = ButtonKind.QUIET) {}
            isTooMuch -> Button("Open Storage", end, onClick = onStorage)
            else -> Button("Download ${countWords(chosen.size, "chapter")}", end) {
                // What lies between the two ends was meant as well.
                val here = if (picking.byOne) emptyList() else endsNow().run { first..second }.map { all[it] }.filter { it.here }
                onTake(chosen.mapNotNullTo(HashSet()) { it.key }, here.mapNotNullTo(HashSet()) { it.key })
            }
        }
    }
}

private val tile = RoundedCornerShape(14.dp)
/** So dark that white becomes 118, and a white number can be read on it. */
private val darker = ColorFilter.tint(Color.Black.copy(alpha = 0.537f), BlendMode.SrcAtop)

/** A square with its number. The two ends of a range have a ring inside, and [end] is true for the last one of it. One that is here shows its [picture], if it has one. */
@Composable
private fun Tile(item: Plan.Item, on: Boolean, end: Boolean?, does: String?, picture: ImageBitmap?, modifier: Modifier, onTap: () -> Unit) {
    val state = stateWords(item, on) + if (!on || end == null) "" else if (end) ", the last one" else ", the first one"
    val touch = rememberTouch()
    val front = if (on) light.onLamp else light.text
    Box(
        modifier.heightIn(min = 48.dp).clip(tile)
            .background(if (on) light.lamp else if (item.here) light.button else Color.Transparent)
            .then(if (on || item.here) Modifier else Modifier.border(light.outline, light.line, tile))
            .toggleable(on, null, press(if (on) On.LAMP else On.LINE, tile), enabled = !item.here, role = Role.Checkbox) {
                touch.step()
                onTap()
            }
            .clearAndSetSemantics {
                contentDescription = item.label
                stateDescription = state
                if (does != null) onClick(does, null)
            },
        Alignment.Center,
    ) {
        // Neither of these makes the square any larger.
        if (picture != null) Image(picture, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, colorFilter = darker)
        if (end != null) Box(Modifier.matchParentSize().padding(4.dp).border(2.dp, if (on) light.onLamp else light.line, RoundedCornerShape(10.dp)))
        Text(item.number ?: item.label.take(3), Type.strong, front, lines = 1)
    }
}

private fun stateWords(item: Plan.Item, on: Boolean) = when {
    item.coming != null -> "On its way"
    item.here -> "On this phone"
    on -> "Chosen"
    item.read -> "Read"
    else -> "Not chosen"
}

/** "101 to 200", with a bar that shows what is chosen in it. */
@Composable
private fun BlockLine(all: List<Plan.Item>, block: List<Int>, picked: Set<Int>, isOpen: Boolean, modifier: Modifier, onTap: () -> Unit) = Column(modifier.padding(horizontal = 16.dp)) {
    val count = block.count { it in picked }
    val name = (all[block.first()].number ?: "${block.first() + 1}") + " to " + (all[block.last()].number ?: "${block.last() + 1}")
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (isOpen) "Fold up" else "Unfold", onClick = onTap).heightIn(min = 52.dp)
            .semantics(mergeDescendants = true) { stateDescription = if (count == 0) "Nothing chosen" else "$count chosen" },
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Text(name, Type.section.upTo(1.2f), modifier = Modifier.widthIn(min = 112.dp))
        val light = light
        val track = track
        Canvas(Modifier.weight(1f).height(12.dp).clip(Shapes.round)) {
            drawRect(track)
            val wide = size.width / block.size
            block.forEachIndexed { i, at -> if (at in picked) drawRect(light.lamp, Offset(i * wide, 0f), Size(wide + 0.5f, size.height)) }
        }
        Icon(if (isOpen) Icons.up else Icons.down)
    }
}

/** For chapters that have names instead of numbers. */
@Composable
private fun PickLine(item: Plan.Item, on: Boolean, onTap: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (on) light.button else Color.Transparent).toggleable(on, enabled = !item.here, role = Role.Checkbox) { onTap() }
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(6.dp)
        Box(Modifier.size(24.dp).then(if (on) Modifier.background(light.lamp, shape) else Modifier.border(2.dp, light.line, shape)), Alignment.Center) { if (on) Icon(Icons.check, color = light.onLamp, size = 18.dp) }
        Column(Modifier.weight(1f)) {
            Text(item.title ?: item.label, Type.name, if (item.here || item.read) light.soft else light.text, lines = 2)
            val words = if (item.here) stateWords(item, false) else "Read".takeIf { item.read }
            if (words != null) Text(words, Type.small, light.soft)
        }
    }
}

/** One end of the range, with its number to type over. The one with the strong frame is the one that a tap on a chapter moves. */
@Composable
private fun End(label: String, item: Plan.Item, isNext: Boolean, modifier: Modifier, onTurn: () -> Unit, onBegin: () -> Unit, onType: (String) -> Unit, onDone: () -> Unit) {
    val now = item.number ?: item.title.orEmpty()
    val field = remember { Typing(now) }
    var typing by remember { mutableStateOf(false) }
    var hasTyped by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(now, typing) { if (!typing) field.show(now) }
    LaunchedEffect(typing) { if (typing) field.settle() }
    val ask = remember { FocusRequester() }
    val shape = Shapes.round
    val canType = item.number != null
    val turn by rememberUpdatedState(onTurn)
    Row(
        // A finger can hit the whole box. A screen reader only gets the field in it, or the box if there is nothing to type.
        modifier.clip(shape).background(light.button).then(if (isNext) Modifier.border(2.dp, light.text, shape) else Modifier).pointerInput(canType) {
            detectTapGestures {
                turn()
                if (canType) ask.requestFocus()
            }
        }.then(
            if (canType) Modifier else Modifier.clearAndSetSemantics {
                role = Role.RadioButton
                selected = isNext
                contentDescription = "$label chapter"
                stateDescription = now
                onClick {
                    turn()
                    true
                }
            },
        ).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Text(label, color = light.soft, modifier = Modifier.clearAndSetSemantics {})
        if (canType) BasicTextField(
            field.value,
            {
                if (field.take(it)) {
                    hasTyped = true
                    onType(field.value.text)
                }
            },
            Modifier.weight(1f).semantics {
                contentDescription = "$label chapter"
                stateDescription = field.value.text
            }.focusRequester(ask).onFocusChanged {
                if (it.isFocused && !typing) {
                    hasTyped = false
                    onTurn()
                    onBegin()
                    field.begin()
                } else if (!it.isFocused && typing && hasTyped) onDone()
                typing = it.isFocused
            },
            textStyle = Type.section.upTo(1.2f).copy(color = light.lamp, textAlign = TextAlign.End), singleLine = true, cursorBrush = SolidColor(light.text),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { focus.clearFocus() },
        ) else Text(now, Type.strong, modifier = Modifier.weight(1f), lines = 2, align = TextAlign.End)
    }
}
