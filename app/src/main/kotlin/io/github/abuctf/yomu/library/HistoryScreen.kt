package io.github.abuctf.yomu.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.DayTime
import io.github.abuctf.yomu.data.ReadComic
import io.github.abuctf.yomu.data.ReadDay
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.dayOf
import io.github.abuctf.yomu.downloads.Says
import io.github.abuctf.yomu.downloads.closer
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.timeWords
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.counting
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.upTo
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.launch
import yomu.source.SeriesKey

/** So many days are there at first, and so many more come each time somebody gets near the last of them. */
private const val DAYS = 30

private const val WEEK = 7

/** What somebody has read, day by day, and for how long. Nobody else ever hears of it. */
@Composable
fun HistoryScreen(graph: Graph, onSeries: (Long) -> Unit, onComic: (SeriesKey) -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val library = graph.library
    var most by rememberSaveable { mutableIntStateOf(DAYS) }
    val days by remember(most) { library.history(most) }.collectAsStateWithLifecycle(null)
    val times by remember { library.dayTimes }.collectAsStateWithLifecycle(null)
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    var held by remember { mutableStateOf<ReadComic?>(null) }
    var asksMore by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val today = remember(days) { dayOf(System.currentTimeMillis()) }
    LitBy(days?.firstOrNull()?.comics?.firstNotNullOfOrNull { it.series }?.light)

    val safe = safeArea()
    val direction = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().page().padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction), top = safe.calculateTopPadding())) {
        TopBar("History", onBack) { RoundButton(Icons.more, "More") { asksMore = true } }
        // Both at once, or the days would jump when the sum comes.
        val (all, measured) = (days ?: return@Column) to (times ?: return@Column)
        if (all.isEmpty()) return@Column Column(Modifier.fillMaxWidth().padding(horizontal = EDGE), horizontalAlignment = Alignment.CenterHorizontally) {
            Says("Nothing read yet", if (prefs.history) "What you read shows up here, day by day. It stays on this phone." else "Yomu doesn’t write it down. You can turn that on under More.")
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = maxOf(EDGE, (maxWidth - 640.dp) / 2)
            val list = rememberLazyListState()
            val hasSum = measured.isNotEmpty()
            LaunchedEffect(all.size) { if (all.size == most) snapshotFlow { list.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) > totalItemsCount - 10 } }.collect { if (it) most = all.size + DAYS } }
            LazyColumn(Modifier.fillMaxSize().edges(list, top = true), list, PaddingValues(start = side, end = side, bottom = listEnd())) {
                if (hasSum) item(key = "sum") {
                    Week(measured, all.mapTo(HashSet()) { it.day }, today, Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp)) { day ->
                        // The first row of that day, behind the sum and all days that came after it.
                        val at = all.takeWhile { it.day > day }.sumOf { it.comics.size + 1 } + 1
                        if (all.any { it.day == day }) scope.launch { list.animateScrollToItem(at) }
                    }
                }
                for (day in all) {
                    item(key = "day ${day.day}", contentType = "day") { DayHead(day, today, Modifier.animateItem()) }
                    items(day.comics, key = { "${it.day} ${it.key}" }, contentType = { "comic" }) { comic ->
                        val hold = { held = comic }
                        val series = comic.series
                        val time = comic.time.takeIf { it > 0 }?.let(::timeWords)
                        val modifier = Modifier.animateItem().padding(bottom = 8.dp)
                        if (series == null) LostRow(comic, time, modifier, hold)
                        else ComicRow(graph, series, comic.origin?.mayCrop != false, comic.chapters.chapterWords(), modifier, time, onHold = hold, holds = "What you read of it") {
                            // One that has left the library is still where it came from.
                            if (!series.hidden) onSeries(series.id) else comic.origin?.let { onComic(SeriesKey(it.source, it.series)) } ?: hold()
                        }
                    }
                }
                item(key = "foot") { Text("Only on this phone, and in your backup file.", Type.small, light.soft, Modifier.fillMaxWidth().padding(top = 16.dp), align = TextAlign.Center) }
            }
        }
    }

    Sheet(held, onGone = { held = null }) { comic ->
        ListPage(comic.title) {
            Text(dayTitle(comic.day, today), Type.small, light.soft, Modifier.fillMaxWidth().padding(horizontal = 24.dp), align = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            for (chapter in comic.chapters) Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text(chapter.chapter, Type.name, modifier = Modifier.weight(1f))
                if (chapter.time > 0) Text(timeWords(chapter.time), Type.small, light.soft)
            }
            Spacer(Modifier.height(16.dp))
            DoRow(Icons.bin, "Take it out of the history", "Your place in the comic stays") {
                held = null
                graph.scope.launch {
                    val gone = library.forget(comic)
                    if (gone.isNotEmpty()) onNotice(Notice("${comic.title} is out of the history", "Undo") { graph.scope.launch { library.remember(gone) } })
                }
            }
        }
    }
    Sheet(Unit.takeIf { asksMore }, onGone = { asksMore = false }) {
        ListPage("History") {
            SwitchRow("Keep a history", prefs.history, more = "Which chapters you read on which day, and for how long. Nobody else can see it.", sign = Icons.history) { on -> graph.settings.change { it.copy(history = on) } }
            if (days?.isNotEmpty() == true) DoRow(Icons.bin, "Delete the history", "Your place in every comic stays") {
                asksMore = false
                graph.scope.launch {
                    val gone = library.forgetHistory()
                    if (gone.isNotEmpty()) onNotice(Notice("The history is deleted", "Undo") { graph.scope.launch { library.remember(gone) } })
                }
            }
        }
    }
}

/** How long somebody has read in the last seven days, as the one large thing on the screen, with a bar for each of them. A tap on one leads to that day. */
@Composable
private fun Week(measured: List<DayTime>, read: Set<Long>, today: Long, modifier: Modifier, onDay: (Long) -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val week = remember(measured, today) { measured.associate { it.day to it.time }.let { all -> List(WEEK) { i -> (today - WEEK + 1 + i).let { DayTime(it, all[it] ?: 0) } } } }
    val sum = week.sumOf { it.time }
    val since = measured.first().day
    val whole = measured.sumOf { it.time }
    val isAll = since > today - WEEK
    if (sum > 0) Figure(sum)
    Text(
        when {
            // For some days nobody knows how long it was, such as for those from another app.
            sum == 0L -> "${if (week.any { it.day in read }) "No time known for" else "Nothing read in"} the last 7 days. ${timeWords(whole)} since ${dateWords(since, today)}."
            isAll -> "read in the last 7 days."
            else -> "read in the last 7 days. ${timeWords(whole)} since ${dateWords(since, today)}."
        },
        color = light.soft, modifier = Modifier.padding(top = 8.dp), align = TextAlign.Center,
    )
    if (sum > 0) Row(Modifier.widthIn(max = 320.dp).fillMaxWidth().padding(top = 20.dp)) {
        val longest = week.maxOf { it.time }
        for (one in week) {
            val name = weekday(one.day)
            val words = "$name, ${if (one.time > 0) timeWords(one.time) else if (one.day in read) "read, no time known" else "nothing read"}"
            val isToday = one.day == today
            Column(
                Modifier.weight(1f).clip(Shapes.cover).then(if (one.time > 0) Modifier.clickable(role = Role.Button) { onDay(one.day) } else Modifier).clearAndSetSemantics {
                    contentDescription = words
                    if (one.time > 0) {
                        role = Role.Button
                        onClick { onDay(one.day); true }
                    }
                }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.height(HIGHEST), Alignment.BottomCenter) {
                    // A day without any is a line on the ground, and even a minute can be seen on it.
                    val part = one.time / longest.toFloat()
                    if (one.time > 0) Box(Modifier.width(18.dp).height((HIGHEST * part).coerceAtLeast(6.dp)).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(light.lamp))
                    else Box(Modifier.width(18.dp).height(2.dp).background(light.line))
                }
                Text(name.take(1), Type.chip, if (isToday) light.text else light.soft, Modifier.padding(top = 6.dp), lines = 1)
                // Where in the week today is.
                Box(Modifier.padding(top = 3.dp).width(12.dp).height(2.dp).then(if (isToday) Modifier.background(light.text) else Modifier))
            }
        }
    }
}

private val HIGHEST = 72.dp

/** "2 h 14 min", with its numbers as large as on the page of the storage. */
@Composable
private fun Figure(time: Long) {
    val words = timeWords(time).takeIf { it[0].isDigit() } ?: "1 min"
    val large = if (words.count { it == ' ' } > 1) 88 else 112
    Row(Modifier.closer(17.dp).clearAndSetSemantics {
        contentDescription = words
        heading()
    }, Arrangement.spacedBy(8.dp)) {
        words.split(' ').forEachIndexed { i, word ->
            if (i % 2 == 0) Text(word, Type.big.copy(fontSize = large.sp, lineHeight = (96 / 112f).em).upTo(1.08f).counting(), light.lamp, Modifier.alignByBaseline(), lines = 1)
            else Text(word, Type.big.copy(fontSize = (large * 0.41f).sp, lineHeight = 1.em).upTo(1.08f), light.lamp, Modifier.alignByBaseline().padding(end = if (i == 1) 4.dp else 0.dp), lines = 1)
        }
    }
}

@Composable
private fun DayHead(day: ReadDay, today: Long, modifier: Modifier) = Row(modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
    Heading(dayTitle(day.day, today), modifier = Modifier.weight(1f).alignByBaseline())
    // With one comic it is said there.
    if (day.time > 0 && day.comics.size > 1) Text(timeWords(day.time), Type.small, light.soft, Modifier.alignByBaseline())
}

/** Nothing of it is in the library any more, not even its cover. */
@Composable
private fun LostRow(comic: ReadComic, time: String?, modifier: Modifier, onClick: () -> Unit) {
    val large = textRoom != TextRoom.USUAL
    Row(modifier.fillMaxWidth().heightIn(min = 76.dp).clip(Shapes.card).background(light.card).combinedClickable(role = Role.Button, onLongClick = onClick, onClick = onClick).padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Text(comic.title, Type.name, lines = 2, isName = true)
            Text(comic.chapters.chapterWords(), Type.small, light.soft, Modifier.padding(top = 1.dp))
            if (large && time != null) Text(time, Type.chip, modifier = Modifier.padding(top = 2.dp))
        }
        if (!large && time != null) Text(time, Type.chip)
    }
}

/** "Chapter 12", "Chapters 12 to 15", or only how many if they don't follow each other. */
internal fun List<Sitting>.chapterWords(): String {
    if (size == 1) return single().chapter
    val numbers = map { it.chapter.removePrefix("Chapter ").toIntOrNull() ?: return countWords(size, "chapter") }.sorted()
    // Each volume can begin with a chapter 1, and two of those say nothing.
    if (numbers.distinct().size < size) return countWords(size, "chapter")
    return when {
        size == 2 -> "Chapters ${numbers[0]} and ${numbers[1]}"
        numbers.last() - numbers.first() == size - 1 -> "Chapters ${numbers.first()} to ${numbers.last()}"
        else -> countWords(size, "chapter")
    }
}

private fun weekday(day: Long): String = LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

/** "3 December", and with its year if that is another one. */
internal fun dateWords(day: Long, today: Long): String =
    LocalDate.ofEpochDay(day).let { DateTimeFormatter.ofPattern(if (it.year == LocalDate.ofEpochDay(today).year) "d MMMM" else "d MMMM yyyy", Locale.ENGLISH).format(it) }

/** "Today", "Yesterday", "Tuesday", and after a week its date. */
internal fun dayTitle(day: Long, today: Long): String = when (today - day) {
    0L -> "Today"
    1L -> "Yesterday"
    in 2L until WEEK -> weekday(day)
    else -> dateWords(day, today)
}
