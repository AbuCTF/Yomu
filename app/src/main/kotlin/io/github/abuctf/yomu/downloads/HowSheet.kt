package io.github.abuctf.yomu.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.EDGE
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Spoken
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.chosen
import io.github.abuctf.yomu.look.costStays
import io.github.abuctf.yomu.look.aboveSheet
import io.github.abuctf.yomu.look.counting
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.isLow
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.now
import io.github.abuctf.yomu.look.onChosen
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.rememberTouch
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.upTo
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import yomu.source.ChapterKey

/** What the phone has to say about a download: how fast it is, how much room there is, and whether it would have to use mobile data or wait for a connection. [promised] is the part of the room that is for what is on its way already. */
class Room(val free: Long, val bytesPerSecond: Long, val waitsForWifi: Boolean = false, val promised: Long = 0, val isOffline: Boolean = false, val leadsHome: Boolean = false) {
    val left: Long get() = free - promised
}

/** What somebody has decided in the sheet. Who picks exact chapters makes no [choice] for the series. What is [here] already was meant too, and stays even if it was only opened to be read. */
class Wish(val picked: Set<ChapterKey>, val choice: Choice?, val onMobile: Boolean, val here: Set<ChapterKey> = emptySet()) {
    /** One that was here when the sheet was opened can be gone by now, and then it comes too. */
    val all: Set<ChapterKey> get() = picked + here
}

/** What somebody has done in the sheet so far. It lives outside of it, because a sheet is made anew when the phone is turned or the size of the text changes. */
@Stable
class HowState {
    internal var isPicking by mutableStateOf(false)
    internal var count by mutableStateOf<Int?>(null)
    internal var stay by mutableStateOf<Boolean?>(null)
    internal var newToo by mutableStateOf<Boolean?>(null)
    internal val picking = Picking()

    /** How high it was with its last plan, in pixels. */
    internal var high = 0

    /** The question about mobile data was on the screen, and the answer was yes. It isn't kept: who comes back later is on another connection, maybe. */
    internal var saidMobile by mutableStateOf(false)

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

/** "Which chapters?" comes in place of "How many chapters?" if somebody wants that, and by itself if only chapters before their place are missing. */
internal fun Plan?.asksWhich(state: HowState) = this != null && (state.isPicking || left.isEmpty()) && chapters.any { !it.here }

/** What a sheet says as long as there is no plan, and the button for that, if there is something to do about it. */
class Said(val words: String, val button: String? = null, val onButton: () -> Unit = {})

/**
 * "How many chapters?", for every series, or with [which] "Which chapters?". The number means new chapters, and nothing goes because of it.
 * [plan] is null as long as the source hasn't answered, and then there is [said]. [title] is for where the screen behind it doesn't say it. [moreHigh] is how high [more] is, at least about.
 */
@Composable
fun HowPage(
    which: Boolean, plan: Plan?, room: Room, useMobile: Boolean, onUseMobile: (Boolean) -> Unit, onTake: (Wish) -> Unit, onStorage: () -> Unit, state: HowState,
    title: String? = null, said: Said? = null, moreHigh: Dp = 0.dp, more: @Composable () -> Unit = {},
) {
    // While another source is asked it stays as high as it was. Otherwise it would go down and come up again.
    val least = if (plan == null) with(LocalDensity.current) { state.high.toDp() } else 0.dp
    Box(Modifier.fillMaxWidth().onSizeChanged { if (plan != null) state.high = it.height }.heightIn(min = least), propagateMinConstraints = true) {
        HowOrWhich(which, plan, room, useMobile, onUseMobile, onTake, onStorage, state, title, said, moreHigh, more)
    }
}

@Composable
private fun HowOrWhich(
    which: Boolean, plan: Plan?, room: Room, useMobile: Boolean, onUseMobile: (Boolean) -> Unit, onTake: (Wish) -> Unit, onStorage: () -> Unit, state: HowState,
    title: String?, said: Said?, moreHigh: Dp, more: @Composable () -> Unit,
) {
    @Suppress("NAME_SHADOWING") val plan = held(plan)
    @Suppress("NAME_SHADOWING") val room = held(room)
    // The plan changes while the sheet is open: a chapter arrives, or somebody takes another source. What was chosen stays.
    var isPicking by state::isPicking
    var count by state::count
    var stay by state::stay
    var newToo by state::newToo
    val most = plan?.fits(room.left) ?: 0
    val now = (count ?: plan?.wished ?: 1).coerceIn(1, most.coerceAtLeast(1))
    // Mobile data only leads to a server at home if there is a tunnel.
    val asks = room.waitsForWifi && plan != null && (!plan.isLocal || room.leadsHome)
    val scroll = rememberScrollState()
    if (which && plan != null) {
        val canGoBack = plan.left.isNotEmpty()
        BackHandler(canGoBack) { isPicking = false }
        val start = plan.leftAt.take(now).ifEmpty { listOf(plan.chapters.indexOfFirst { !it.here }.coerceAtLeast(0)) }
        // Who hasn't seen the question about mobile data hasn't said yes to it.
        val onMobile = asks && state.saidMobile && canGoBack
        WhichChapters(plan, state.picking, start.first() to start.last(), room, waits = asks && !onMobile, onBack = { isPicking = false }.takeIf { canGoBack }, onStorage, title, more) { some, here -> onTake(Wish(some, null, onMobile, here)) }
    } else {
        val chosen = remember(plan, now) { plan?.left.orEmpty().take(now) }
        val stays = costStays()
        val cost = @Composable { place: Modifier ->
            if (plan != null && plan.left.isNotEmpty()) Text(
                if (most == 0) "${sizeWords(room.free)} free. ${if (room.promised > 0) "${sizeWords(room.promised)} of that is for what is on its way, and " else ""}Yomu leaves ${sizeWords(Plan.SPARE)} for everything else on your phone."
                else costWords(plan.bytes(chosen), room, plan.takeIf { most < it.left.size }),
                Type.small, light.soft, place.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), align = TextAlign.Center,
            )
        }
        // Whoever is asked sees both answers, whatever has to scroll above them. While somebody types a number, or beside another app, there is only room for that.
        val answersStay = !isKeyboardOpen() && LocalWindowInfo.current.containerDpSize.let { maxOf(it.width, it.height) >= 480.dp }
        val answers = @Composable { if (asks && plan != null && plan.left.isNotEmpty() && most > 0) Answers(now, useMobile, onUseMobile) }
        // What can be done stands where the button to download was.
        Column(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f, fill = false).edges(scroll).verticalScroll(scroll)) {
                if (title != null) Text(title, Type.small, light.soft, Modifier.fillMaxWidth().padding(horizontal = 16.dp), lines = 2, align = TextAlign.Center)
                Heading("How many chapters?", modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), align = TextAlign.Center)
                more()
                when {
                    plan == null -> Said(said?.words.orEmpty())
                    plan.left.isEmpty() -> Said(if (plan.chapters.any { it.coming != null }) "Every chapter is on this phone or on its way" else if (plan.chapters.size == 1) "Its only chapter is on this phone already" else "All ${plan.chapters.size} chapters are on this phone already")
                    most == 0 -> BigText("Not enough space", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp), listOf(60, 46, 40), isHeading = false)
                    else -> {
                        val news = if (plan.ready > 0) "more" else if (now == 1) "new chapter" else "new chapters"
                        Number(now, most, if (now == most && most < plan.left.size) "$news, as many as fit" else if (plan.ready > 0) "$news, ${plan.ready} unread ${if (plan.ready == 1) "is" else "are"} here" else news) { count = it }
                        // On a small phone the keyboard leaves only a strip of them, without a word on it.
                        if (!isKeyboardOpen() || !isLow()) Amounts(Plan.amounts(plan.left.size).filter { it < most }, now, most, if (most == plan.left.size) "All $most" else if (most == 1) "1 fits" else "$most fit") { count = it }
                        val at = remember(plan, now) { plan.leftAt.take(now) }
                        // On a small phone the switches count for more, and with large text the question about mobile data.
                        val high = LocalWindowInfo.current.containerDpSize.height
                        // Where both switches would still be cut off, the tiles get lower, and those of a long series stand aside.
                        val left = high - aboveSheet() - WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() - WITHOUT - (if (title != null) 20.dp else 0.dp) - moreHigh + if (plan.finished) 64.dp else 0.dp
                        val tile = tileFor(plan.chapters.size, if (asks || textRoom != TextRoom.USUAL) Dp.Infinity else left, minOf(LocalWindowInfo.current.containerDpSize.width, 640.dp) - 32.dp)
                        if (tile != null && high >= if (asks && textRoom != TextRoom.USUAL) 900.dp else 700.dp) {
                            val marks = remember(plan, at) { at.toHashSet().let { some -> plan.chapters.mapIndexed { i, item -> item.mark(i in some) } } }
                            SeriesPicture(marks, remember(plan) { plan.chapters.map { it.number } }, Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp), remember(plan) { plan.chapters.map { it.picture } }, tile)
                        }
                        Span(remember(plan, at) { spanWords(plan.chapters, at) { it.here } }) {
                            state.picking.anew(chosen.first().id to chosen.last().id)
                            state.saidMobile = asks && useMobile
                            isPicking = true
                        }
                        if (!asks) {
                            val whole = most == plan.left.size
                            if (now < plan.left.size) SwitchRow("Stay this far ahead", stay ?: plan.chosen?.first ?: whole, more = "Keeps ${plan.ahead(now)} ready as you read") { stay = it }
                            if (!plan.finished) SwitchRow("Get new chapters too", newToo ?: plan.chosen?.second ?: whole, more = "When they come out") { newToo = it }
                        }
                    }
                }
                if (!answersStay) answers()
                if (!stays) cost(Modifier.padding(bottom = EDGE))
            }
            if (answersStay) answers()
            val end = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp).wrapContentWidth().wide()
            if (plan == null) said?.button?.let { Button(it, end, onClick = said.onButton) }
            else if (plan.left.isNotEmpty()) {
                val whole = most == plan.left.size
                if (stays) cost(Modifier)
                if (most == 0) Button("Open Storage", end, onClick = onStorage)
                else Button("Download ${countWords(now, "chapter")}", end) {
                    val keep = if (now == plan.left.size) Keep.ALL else if (stay ?: plan.chosen?.first ?: whole) Keep.NEXT else Keep.PICKED
                    // A finished series has no switch for it, and never gets any. Whoever is asked about mobile data sees no switches at all.
                    onTake(Wish(chosen.mapNotNullTo(HashSet()) { it.key }, Choice(keep, newToo ?: plan.chosen?.second ?: (whole && !plan.finished), now, isSeen = !asks), asks && useMobile, plan.hereAmong(now)))
                }
            }
        }
    }
}

/** How high this sheet is with both switches and without the picture of its series. */
private val WITHOUT = 588.dp

@Composable
internal fun isKeyboardOpen(): Boolean {
    val (keyboard, density) = WindowInsets.ime to LocalDensity.current
    return remember(keyboard, density) { derivedStateOf { keyboard.getBottom(density) > 0 } }.value
}

/** What to do on mobile data. On a phone on its side the two stand beside each other, and where the text needs the room for more important things they say only the most important. */
@Composable
private fun Answers(now: Int, useMobile: Boolean, onUseMobile: (Boolean) -> Unit) {
    val isShort = textRoom == TextRoom.HUGE || textRoom == TextRoom.LARGE && LocalWindowInfo.current.containerDpSize.height < 700.dp
    val mobile = @Composable { place: Modifier -> Option("Use mobile data", if (now == 1) "Only for this chapter" else "Only for these $now chapters", Icons.download, useMobile, place, isShort = isShort) { onUseMobile(true) } }
    val wait = @Composable { place: Modifier -> Option("Wait for Wi-Fi", "Starts by itself on Wi-Fi", Icons.wifi, !useMobile, place, isShort = isShort) { onUseMobile(false) } }
    val both = Modifier.fillMaxWidth().padding(horizontal = 16.dp).selectableGroup()
    if (isLying() && LocalWindowInfo.current.containerDpSize.width >= 480.dp) Row(both, Arrangement.spacedBy(8.dp)) {
        mobile(Modifier.weight(1f))
        wait(Modifier.weight(1f))
    } else Column(both, Arrangement.spacedBy(8.dp)) {
        mobile(Modifier)
        wait(Modifier)
    }
}

/** Instead of a number, one sentence. */
@Composable
private fun Said(words: String) = Box(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 24.dp), Alignment.Center) { if (words.isNotEmpty()) Text(words, color = light.soft, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center) }

/** "About 96 MB and 4 min. 38 GB free." Nothing is said about what isn't known. If not all of [tooMuch] fits, that is said too. Without internet nobody knows how long it takes. */
internal fun costWords(bytes: Long?, room: Room, tooMuch: Plan? = null): String {
    val time = if (bytes != null && room.bytesPerSecond > 0 && !room.isOffline) timeWords(bytes * 1000 / room.bytesPerSecond) else null
    val all = tooMuch?.bytes(tooMuch.left)
    return listOfNotNull(
        bytes?.let { "About ${sizeWords(it)}${if (time != null) " and $time" else ""}." },
        "Starts when you’re online.".takeIf { room.isOffline },
        if (all != null && bytes != null) "Leaves ${sizeWords((room.left - bytes).coerceAtLeast(0))} free. All ${"%,d".format(Locale.ENGLISH, tooMuch.left.size)} need ${sizeWords(all)}."
        else "${sizeWords(room.free)} free.".takeIf { room.free < Long.MAX_VALUE },
    ).joinToString(" ")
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
    val style = (if (most > 999) Type.countSmall else Type.count).upTo(1.08f).now().counting()
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(now, typing) { if (!typing) field.show("$now") }
    LaunchedEffect(typing) { if (typing) field.settle() }
    // The line shows that somebody types. A ground behind digits as large as these would lie over the words around them.
    val line = if (typing) light.text else light.line
    val marks = TextSelectionColors(light.lamp, Color.Transparent)
    Layout(
        {
            // As wide as its digits, so that the line below is too.
            Box(Modifier.width(IntrinsicSize.Min).widthIn(min = 64.dp)) { CompositionLocalProvider(LocalTextSelectionColors provides marks) { BasicTextField(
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
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp).semantics {
                        contentDescription = "How many new chapters"
                        stateDescription = field.value.text
                    }.onFocusChanged {
                        if (it.isFocused) field.begin()
                        typing = it.isFocused
                    },
                    textStyle = style.copy(color = light.lamp, textAlign = TextAlign.Center), singleLine = true, cursorBrush = SolidColor(light.text),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { focus.clearFocus() },
            ) } }
            Box(Modifier.background(line))
            Text(below, Type.small, light.soft, align = TextAlign.Center)
            Step(minus = true, now, now > 1) { by ->
                focus.clearFocus()
                onChange((now - by).coerceAtLeast(1))
            }
            Step(minus = false, now, now < most) { by ->
                focus.clearFocus()
                onChange((now + by).coerceAtMost(most))
            }
        },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp),
    ) { (digits, under, words, minus, plus), limits ->
        val loose = limits.copy(minWidth = 0, minHeight = 0)
        val number = digits.measure(loose.copy(maxHeight = Constraints.Infinity))
        // Everything goes by where the digits stand. A field makes room for letters of every script, and digits need less of it.
        val size = style.fontSize.toPx()
        val stands = (size * 0.7f).roundToInt()
        val rule = under.measure(Constraints.fixed(number.width, 2.dp.roundToPx()))
        val small = words.measure(loose.copy(minWidth = limits.maxWidth))
        val steps = listOf(minus, plus).map { it.measure(loose) }
        val ruleAt = stands + 8.dp.roundToPx()
        val smallAt = ruleAt + rule.height + 8.dp.roundToPx()
        layout(limits.maxWidth, smallAt + small.height) {
            val left = (limits.maxWidth - number.width) / 2
            number.place(left, stands - number[FirstBaseline].let { if (it == AlignmentLine.Unspecified) number.height * 3 / 4 else it })
            rule.place(left, ruleAt)
            small.place(0, smallAt)
            // Level with the middle of the digits.
            val middle = stands - size * 0.344f
            for ((i, step) in steps.withIndex()) step.placeRelative(if (i == 0) 0 else limits.maxWidth - step.width, (middle - step.height / 2f).roundToInt())
        }
    }
}

/** A tap is one step. Who holds it gets there faster and faster. */
@Composable
private fun Step(minus: Boolean, now: Int, can: Boolean, onStep: (Int) -> Unit) {
    val step by rememberUpdatedState(onStep)
    val on by rememberUpdatedState(can)
    val scope = rememberCoroutineScope()
    val touch = rememberTouch()
    val presses = remember { MutableInteractionSource() }
    val word = if (minus) "fewer" else "more"
    Box(
        Modifier.size(56.dp).clip(Shapes.round).background(light.button).indication(presses, press(On.DARK))
            .semantics {
                role = Role.Button
                contentDescription = "One $word"
                // Said again after every step.
                stateDescription = countWords(now, "chapter")
                if (!can) disabled()
                else customActions = listOf(10, 50).map { by ->
                    CustomAccessibilityAction("$by $word") {
                        step(by)
                        true
                    }
                }
                onClick {
                    if (on) step(1)
                    on
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val press = PressInteraction.Press(awaitFirstDown().position)
                    if (on) presses.tryEmit(press)
                    var steps = 0
                    val held = scope.launch {
                        delay(400)
                        while (on) {
                            step(if (steps < 8) 1 else if (steps < 20) 5 else 10)
                            steps++
                            touch.steps()
                            delay(110)
                        }
                    }
                    // Null if the finger went on to scroll the sheet.
                    val up = waitForUpOrCancellation()
                    held.cancel()
                    presses.tryEmit(if (up != null) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    if (up != null && steps == 0 && on) {
                        up.consume()
                        step(1)
                        touch.step()
                    }
                }
            },
        Alignment.Center,
    ) { Icon(if (minus) Icons.minus else Icons.add, color = if (can) light.text else light.text.copy(alpha = 0.4f)) }
}

@Composable
private fun Amounts(amounts: List<Int>, now: Int, most: Int, all: String, onChoose: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    val touch = rememberTouch()
    val one = @Composable { count: Int, label: String, modifier: Modifier ->
        val on = count == now
        Box(
            modifier.heightIn(min = 48.dp).clip(Shapes.round).chosen(on).selectable(on, null, press(if (on) On.WHITE else On.DARK), role = Role.RadioButton) {
                focus.clearFocus()
                if (!on) touch.step()
                onChoose(count)
            }.semantics { contentDescription = if (label == "$count") countWords(count, "chapter") else if (label.startsWith("All")) "All $count chapters" else "${countWords(count, "chapter")}, as many as fit" }.padding(horizontal = 4.dp),
            Alignment.Center,
        ) { Text(label, Type.strong, onChosen(on), lines = 1) }
    }
    val rows = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp).selectableGroup()
    // Only with the largest text, or on a narrow phone with large text, "All 186" needs a row of its own.
    if (LocalDensity.current.fontScale < 1.5f || textRoom != TextRoom.HUGE && LocalWindowInfo.current.containerDpSize.width >= 340.dp) Row(rows, Arrangement.spacedBy(6.dp)) {
        for (count in amounts) one(count, "$count", Modifier.weight(1f))
        one(most, all, Modifier.weight(if (amounts.isEmpty()) 1f else 1.7f))
    } else Column(rows, Arrangement.spacedBy(6.dp)) {
        if (amounts.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) { for (count in amounts) one(count, "$count", Modifier.weight(1f)) }
        one(most, all, Modifier.fillMaxWidth())
    }
}

/** Which ones that are, and the way to choose others. */
@Composable
private fun Span(words: String, onPick: () -> Unit) {
    val pick = @Composable { start: Dp ->
        Row(Modifier.clip(Shapes.round).clickable(role = Role.Button, onClick = onPick).heightIn(min = 48.dp).padding(start = start), Arrangement.spacedBy((-6).dp), Alignment.CenterVertically) {
            // Its ink ends at the margin and begins 11 after the words, and there is much empty room beside it.
            Text("Pick exact ones", Type.nameSmall)
            Icon(Icons.right, modifier = Modifier.ink(end = 7.5.dp))
        }
    }
    if (LocalDensity.current.fontScale < 1.3f) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(words, Type.name, modifier = Modifier.weight(1f), lines = 2)
        pick(8.dp)
    } else Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Text(words, Type.name)
        pick(0.dp)
    }
}

/** One of a few ways, with a frame around the one that was chosen. If it [isShort], what there is [more] to say is only read aloud. */
@Composable
internal fun Option(label: String, more: String?, icon: ImageVector? = null, chosen: Boolean, modifier: Modifier = Modifier, value: String? = null, isShort: Boolean = false, onClick: () -> Unit) {
    val shape = Shapes.card
    Row(
        modifier.fillMaxWidth().clip(shape).background(if (chosen) light.button else Color.Transparent).border(if (chosen) 2.dp else light.outline, if (chosen) light.text else light.line, shape)
            .selectable(chosen, null, press(On.LINE, shape), role = Role.RadioButton, onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon)
        Column(Modifier.weight(1f), Arrangement.spacedBy(if (isShort) 0.dp else 2.dp)) {
            Text(label, Type.name)
            if (more != null && isShort) Spoken(more) else if (more != null) Text(more, Type.small, light.soft)
        }
        if (value != null) Text(value, Type.chip, light.soft)
    }
}

/** How many of the next chapters stay ready. [start] is where the words above it begin, unless those stand [inMiddle]. */
@Composable
fun Counts(counts: List<Int>, chosen: Int?, modifier: Modifier = Modifier, start: Dp, inMiddle: Boolean = false, onChoose: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = start, end = if (inMiddle) start else 12.dp).selectableGroup(), Arrangement.spacedBy(8.dp, if (inMiddle) Alignment.CenterHorizontally else Alignment.Start)) {
        for (count in counts) Chip("$count", count == chosen, Modifier.semantics { contentDescription = "The next $count" }) { onChoose(count) }
    }
}
