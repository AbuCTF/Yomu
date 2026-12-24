package io.github.abuctf.yomu.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.upTo
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import yomu.source.ChapterKey

/** What the phone has to say about a download: how fast it is, how much room there is, and whether it would have to use mobile data. [promised] is the part of the room that is for what is on its way already. */
class Room(val free: Long, val bytesPerSecond: Long, val waitsForWifi: Boolean = false, val promised: Long = 0) {
    val left: Long get() = free - promised
}

/** What somebody has decided in the sheet. Who picks exact chapters makes no [choice] for the series. */
class Wish(val picked: Set<ChapterKey>, val choice: Choice?, val onMobile: Boolean)

/** What somebody has done in the sheet so far. It lives outside of it, because a sheet is made anew when the phone is turned or the size of the text changes. */
@Stable
class HowState {
    internal var isPicking by mutableStateOf(false)
    internal var count by mutableStateOf<Int?>(null)
    internal var stay by mutableStateOf<Boolean?>(null)
    internal var newToo by mutableStateOf<Boolean?>(null)
    internal val picking = Picking()

    internal fun save(): List<Any?> = listOf(isPicking, count, stay, newToo) + picking.save()

    internal fun restore(from: List<Any?>) {
        isPicking = from[0] == true
        count = from[1] as Int?
        stay = from[2] as Boolean?
        newToo = from[3] as Boolean?
        picking.restore(from.drop(4))
    }

    companion object {
        val Saver = listSaver<HowState, Any?>({ it.save() }, { HowState().apply { restore(it) } })
    }
}

/** A field whose first digit replaces what stands there. */
@Stable
internal class Typing(text: String) {
    var value by mutableStateOf(TextFieldValue(text))
        private set
    private var isNew = false

    fun show(text: String) {
        value = TextFieldValue(text, TextRange(text.length))
    }

    /** Somebody has just come to it. */
    fun begin() {
        value = value.copy(selection = TextRange(0, value.text.length))
        isNew = true
    }

    /** The tap is over. From now on the same text again is a key: "1" over the "1" of 12. */
    suspend fun settle() {
        withFrameNanos {}
        isNew = false
    }

    /** Whether the text is another one now. */
    fun take(new: TextFieldValue): Boolean {
        val isOther = new.text != value.text
        // The tap that brings somebody here also puts the cursor where the finger was, and that comes last.
        if (isOther || !isNew) value = new
        isNew = false
        return isOther
    }
}

/**
 * "How many chapters?", for every series. The number means new chapters, and nothing goes because of it.
 * [plan] is null as long as the source hasn't answered. Then [trouble] says why, once that is known. [title] is for where the screen behind it doesn't say it.
 */
@Composable
fun HowSheet(
    plan: Plan?, room: Room, useMobile: Boolean, onUseMobile: (Boolean) -> Unit, onTake: (Wish) -> Unit, onStorage: () -> Unit, onClose: () -> Unit,
    title: String? = null, trouble: Pair<String, String>? = null, onTrouble: () -> Unit = {}, state: HowState = rememberSaveable(saver = HowState.Saver) { HowState() }, more: @Composable () -> Unit = {},
) {
    // The plan changes while the sheet is open: a chapter arrives, or somebody takes another source. What was chosen stays.
    var isPicking by state::isPicking
    var count by state::count
    var stay by state::stay
    var newToo by state::newToo
    val most = plan?.fits(room.left) ?: 0
    val now = (count ?: plan?.wished ?: 1).coerceIn(1, most.coerceAtLeast(1))
    val asks = room.waitsForWifi && plan?.isLocal == false
    val scroll = rememberScrollState()
    Sheet(onClose) {
        if (plan != null && (isPicking || plan.left.isEmpty()) && plan.chapters.any { !it.here }) {
            val canGoBack = plan.left.isNotEmpty()
            BackHandler(canGoBack) { isPicking = false }
            val start = plan.leftAt.take(now).ifEmpty { listOf(plan.chapters.indexOfFirst { !it.here }) }
            // Who hasn't seen the question about mobile data hasn't said yes to it.
            val onMobile = asks && useMobile && canGoBack
            WhichChapters(plan, state.picking, start.first() to start.last(), room, waits = asks && !onMobile, onBack = { isPicking = false }.takeIf { canGoBack }, onStorage, title, more) { onTake(Wish(it, null, onMobile)) }
            return@Sheet
        }
        val chosen = remember(plan, now) { plan?.left.orEmpty().take(now) }
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll)) {
                if (title != null) Text(title, Type.small, ink.second, Modifier.padding(horizontal = 16.dp), lines = 2)
                Heading("How many chapters?", Type.section, modifier = Modifier.padding(horizontal = 16.dp))
                more()
                when {
                    trouble != null -> Text(trouble.first, color = ink.second, modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp))
                    plan == null -> Text("Asking for its chapters", color = ink.second, modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
                    plan.left.isEmpty() -> Text(if (plan.chapters.any { it.coming != null }) "Every chapter is on this phone or on its way" else if (plan.chapters.size == 1) "Its only chapter is on this phone already" else "All ${plan.chapters.size} chapters are on this phone already", color = ink.second, modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
                    most == 0 -> Text("Not enough space", Type.screen, ink.needsYou, Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
                    else -> {
                        Number(now, most, if (plan.ready > 0) "more, ${plan.ready} unread ${if (plan.ready == 1) "is" else "are"} here" else if (now == 1) "new chapter" else "new chapters") { count = it }
                        Amounts(Plan.amounts(plan.left.size).filter { it < most }, now, most, if (most == plan.left.size) "All $most" else if (most == 1) "1 fits" else "$most fit") { count = it }
                        val at = remember(plan, now) { plan.leftAt.take(now) }
                        // On a small phone the switches count for more.
                        if (LocalWindowInfo.current.containerDpSize.height >= 700.dp) {
                            val marks = remember(plan, at) { at.toHashSet().let { some -> plan.chapters.mapIndexed { i, item -> item.mark(i in some) } } }
                            SeriesPicture(marks, remember(plan) { plan.chapters.map { it.number } }, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
                        }
                        Span(remember(plan, at) { spanWords(plan.chapters, at) { it.here } }) {
                            state.picking.anew(chosen.first().id to chosen.last().id)
                            isPicking = true
                        }
                        if (asks) Column(Modifier.padding(horizontal = 16.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                            Option("Use mobile data", plan.bytes(chosen)?.let { "About ${sizeWords(it)}" }, Icons.download, useMobile) { onUseMobile(true) }
                            Option("Wait for Wi-Fi", "Starts by itself on Wi-Fi", Icons.offline, !useMobile) { onUseMobile(false) }
                        } else {
                            val whole = most == plan.left.size
                            if (now < plan.left.size) SwitchRow("Stay this far ahead", stay ?: plan.chosen?.first ?: whole, more = "Finish one and the next one downloads") { stay = it }
                            if (!plan.finished) SwitchRow("Get new chapters too", newToo ?: plan.chosen?.second ?: whole, more = "When they come out") { newToo = it }
                        }
                    }
                }
            }
            // There is more above it than fits.
            if (scroll.canScrollForward) Divider()
            val end = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)
            if (trouble != null) Button(trouble.second, end, kind = ButtonKind.QUIET, height = 56.dp, onClick = onTrouble)
            else if (plan != null && plan.left.isNotEmpty()) {
                val whole = most == plan.left.size
                Text(
                    if (most == 0) "${sizeWords(room.free)} free. ${if (room.promised > 0) "${sizeWords(room.promised)} of that is for what is on its way, and " else ""}Yomu leaves ${sizeWords(Plan.SPARE)} for everything else on your phone."
                    else if (asks) "You’re on mobile data. Yomu remembers what you choose." else costWords(plan.bytes(chosen), room),
                    Type.small, ink.second, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), align = TextAlign.Center,
                )
                if (most == 0) Button("Open Storage", end, height = 56.dp, onClick = onStorage)
                else Button("Download ${countWords(now, "chapter")}", end, height = 56.dp) {
                    val keep = if (now == plan.left.size) Keep.ALL else if (stay ?: plan.chosen?.first ?: whole) Keep.NEXT else Keep.PICKED
                    onTake(Wish(chosen.mapNotNullTo(HashSet()) { it.key }, Choice(keep, newToo ?: plan.chosen?.second ?: whole, now), asks && useMobile))
                }
            }
        }
    }
}

/** "About 96 MB and 4 min. 38 GB free." Nothing is said about what isn't known. */
internal fun costWords(bytes: Long?, room: Room): String {
    val time = if (bytes != null && room.bytesPerSecond > 0) timeWords(bytes * 1000 / room.bytesPerSecond) else null
    return listOfNotNull(bytes?.let { "About ${sizeWords(it)}${if (time != null) " and $time" else ""}." }, "${sizeWords(room.free)} free.".takeIf { room.free < Long.MAX_VALUE }).joinToString(" ")
}

internal fun Plan.Item.mark(isChosen: Boolean) = when {
    isChosen -> Mark.CHOSEN
    coming != null -> Mark.COMING
    here && !read -> Mark.HERE
    read -> Mark.READ
    else -> Mark.AWAY
}

/** The number, to step up and down and to type over. */
@Composable
private fun Number(now: Int, most: Int, below: String, onChange: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    val field = remember { Typing("$now") }
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(now, typing) { if (!typing) field.show("$now") }
    LaunchedEffect(typing) { if (typing) field.settle() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Step(minus = true, now, now > 1) { by ->
            focus.clearFocus()
            onChange((now - by).coerceAtLeast(1))
        }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // As wide as its digits, so that the line below is too.
            Column(Modifier.width(IntrinsicSize.Min).widthIn(min = 56.dp)) {
                BasicTextField(
                    field.value,
                    { new ->
                        val isOther = field.take(new.copy(new.text.filter(Char::isDigit).trimStart('0').take(5)))
                        val wished = field.value.text.toIntOrNull()
                        if (isOther && wished != null) {
                            // More than there are isn't a number to stop at on the way to another one, so it is the last one at once.
                            if (wished > most) field.show("$most")
                            onChange(wished.coerceAtMost(most))
                        }
                    },
                    Modifier.fillMaxWidth().semantics {
                        contentDescription = "How many new chapters"
                        stateDescription = field.value.text
                    }.onFocusChanged {
                        if (it.isFocused) field.begin()
                        typing = it.isFocused
                    },
                    textStyle = (if (most > 999) Type.countSmall else Type.count).upTo(1.12f).copy(color = ink.ink, textAlign = TextAlign.Center), singleLine = true, cursorBrush = SolidColor(ink.ink),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { focus.clearFocus() },
                )
                Box(Modifier.fillMaxWidth().height(2.dp).background(ink.third))
            }
        }
        Step(minus = false, now, now < most) { by ->
            focus.clearFocus()
            onChange((now + by).coerceAtMost(most))
        }
    }
    Text(below, Type.small, ink.second, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), align = TextAlign.Center)
}

/** A tap is one step. Who holds it gets there faster and faster. */
@Composable
private fun Step(minus: Boolean, now: Int, can: Boolean, onStep: (Int) -> Unit) {
    val step by rememberUpdatedState(onStep)
    val on by rememberUpdatedState(can)
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    Box(
        Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed)
            .semantics {
                role = Role.Button
                contentDescription = if (minus) "One fewer" else "One more"
                // Said again after every step.
                stateDescription = countWords(now, "chapter")
                if (!can) disabled()
                onClick {
                    if (on) step(1)
                    on
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    var steps = 0
                    val held = scope.launch {
                        delay(400)
                        while (on) {
                            step(if (steps < 8) 1 else if (steps < 20) 5 else 10)
                            steps++
                            touch.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                            delay(110)
                        }
                    }
                    // Null if the finger went on to scroll the sheet.
                    val up = waitForUpOrCancellation()
                    held.cancel()
                    if (up != null && steps == 0 && on) {
                        up.consume()
                        step(1)
                        touch.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                }
            },
        Alignment.Center,
    ) { Icon(if (minus) Icons.minus else Icons.add, color = if (can) ink.ink else ink.third) }
}

@Composable
private fun Amounts(amounts: List<Int>, now: Int, most: Int, all: String, onChoose: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    val one = @Composable { count: Int, label: String, modifier: Modifier ->
        val on = count == now
        Box(
            modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(if (on) ink.ink else ink.pressed).selectable(on, role = Role.RadioButton) {
                focus.clearFocus()
                onChoose(count)
            }.padding(horizontal = 4.dp),
            Alignment.Center,
        ) { Text(label, Type.strong, if (on) ink.onInk else ink.ink, lines = 1) }
    }
    val rows = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp).selectableGroup()
    if (LocalDensity.current.fontScale < 1.3f) Row(rows, Arrangement.spacedBy(8.dp)) {
        for (count in amounts) one(count, "$count", Modifier.weight(1f))
        one(most, all, Modifier.weight(if (amounts.isEmpty()) 1f else 1.7f))
    } else Column(rows, Arrangement.spacedBy(8.dp)) {
        if (amounts.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { for (count in amounts) one(count, "$count", Modifier.weight(1f)) }
        one(most, all, Modifier.fillMaxWidth())
    }
}

/** Which ones that are, and the way to choose others. */
@Composable
private fun Span(words: String, onPick: () -> Unit) {
    val pick = @Composable { start: Dp ->
        Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onPick).heightIn(min = 48.dp).padding(start = start), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            Text("Pick exact ones", Type.chip)
            Icon(Icons.right, color = ink.second, size = 20.dp)
        }
    }
    if (LocalDensity.current.fontScale < 1.3f) Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(words, Type.strong, modifier = Modifier.weight(1f), lines = 2)
        pick(8.dp)
    } else Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp)) {
        Text(words, Type.strong)
        pick(0.dp)
    }
}

/** One of a few ways, with a frame around the one that was chosen. */
@Composable
internal fun Option(label: String, more: String?, icon: ImageVector? = null, chosen: Boolean, value: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (chosen) ink.pressed else Color.Transparent).border(if (chosen) 2.dp else 1.dp, if (chosen) ink.ink else ink.read, shape)
            .selectable(chosen, role = Role.RadioButton, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon)
        Column(Modifier.weight(1f)) {
            Text(label, Type.strong)
            if (more != null) Text(more, Type.small, ink.second)
        }
        if (value != null) Text(value, Type.chip, ink.second)
    }
}

/** How many of the next chapters stay ready. [start] is where the words above it begin. */
@Composable
fun Counts(counts: List<Int>, chosen: Int?, modifier: Modifier = Modifier, start: Dp, onChoose: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = start, end = 12.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for (count in counts) Chip("$count", count == chosen, Modifier.semantics { contentDescription = "The next $count" }) { onChoose(count) }
    }
}
