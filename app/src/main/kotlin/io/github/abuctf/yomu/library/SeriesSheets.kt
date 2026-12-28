package io.github.abuctf.yomu.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.ReadingList
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.downloads.Counts
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.plainDigits
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.EDGE
import io.github.abuctf.yomu.look.Field
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.rememberTouch
import io.github.abuctf.yomu.look.waitWords
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import yomu.comic.NumberOrder
import yomu.comic.Shape

/** What a sheet shows, with its title in the middle. It scrolls if it has to. */
@Composable
internal fun ListPage(title: String, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Column(Modifier.edges(scroll).verticalScroll(scroll).padding(bottom = EDGE)) {
        Heading(title, modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp), align = TextAlign.Center)
        content()
    }
}

/** Something to do, with its sign before it and what it means below it. */
@Composable
internal fun DoRow(icon: ImageVector, label: String, more: String? = null, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = if (more == null) 56.dp else 64.dp).padding(horizontal = LocalSide.current, vertical = 11.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    Icon(icon)
    Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        Text(label, Type.name)
        if (more != null) Text(more, Type.small, light.soft)
    }
}

/** Somebody asked for new chapters at this time. [answer] is null until there is one. */
internal class Looking(val since: Long, val answer: String? = null)

/** "Asking Pepper&Carrot", and then what it said. */
@Composable
internal fun Looking.words(sourceName: String): String = answer ?: when (waitWords(since)) {
    Wait.QUIET, Wait.ASKING -> "Asking $sourceName"
    else -> "$sourceName is slow to answer"
}

/** Everything that is done with a comic as a whole. */
@Composable
internal fun MorePage(series: Series, aim: Aim, lists: List<ReadingList>, origin: Origin?, rows: List<ChapterRow>, coming: Int, looking: Looking?, onAsk: (More) -> Unit, onChoose: () -> Unit, onLook: () -> Unit, onStop: () -> Unit, onTakeOut: () -> Unit) {
    @Suppress("NAME_SHADOWING") val origin = held(origin)
    @Suppress("NAME_SHADOWING") val rows = held(rows)
    @Suppress("NAME_SHADOWING") val coming = held(coming)
    ListPage(series.title) {
        DoRow(Icons.choose, "Choose chapters", "Or hold one in the list", onChoose)
        DoRow(Icons.markRead, "Mark as read up to a chapter", "If you’ve read some of it somewhere else") { onAsk(More.UP_TO) }
        // The answer comes in its place, so the sheet stays.
        if (origin != null) DoRow(Icons.again, "Look for new chapters", looking?.words(origin.sourceName) ?: lookedWords(origin.lookedAt), onLook)
        Spacer(Modifier.height(16.dp))
        DoRow(Icons.mark, "Your status", aim.label) { onAsk(More.AIM) }
        DoRow(Icons.lists, "Lists", held(lists).wordsOf(series)) { onAsk(More.LISTS) }
        if (origin != null) DoRow(Icons.ahead, "Stay ahead", if (aim.isStill && origin.keep != Keep.PICKED) "Nothing comes by itself right now" else origin.keep.words(origin.ahead)) { onAsk(More.KEEP) }
        DoRow(Icons.sliders, "Reading settings", series.lookWords()) { onAsk(More.READING) }
        Spacer(Modifier.height(16.dp))
        if (coming > 0) DoRow(Icons.stop, "Stop its downloads", "Takes ${countWords(coming, "chapter")} out of the line", onStop)
        val here = rows.filter { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state != State.AWAY }
        if (here.isNotEmpty()) DoRow(Icons.bin, "Remove from this phone", "${countWords(here.size, "chapter")}, ${sizeWords(here.sumOf { it.chapter.bytes })}") { onAsk(More.REMOVE) }
        val stays = rows.any { it.chapter.kind != Kind.DOWNLOAD && it.chapter.state != State.GONE }
        val more = if (here.isEmpty()) "The files and your place in them stay${if (stays) ". You can put it back in Settings" else ""}" else "Its downloads go, ${sizeWords(here.sumOf { it.chapter.bytes })}. Your place stays"
        DoRow(Icons.takeOut, "Take out of the library", more, onTakeOut)
    }
}

/** The same button on the page of a comic that isn't in the library. [onLater] and [onList] are null until its chapters are known. */
@Composable
internal fun NewMorePage(title: String, isThere: Boolean, onChoose: () -> Unit, onLater: (() -> Unit)?, onList: (() -> Unit)?, onSite: (() -> Unit)?, onLicense: (() -> Unit)?) = ListPage(title) {
    DoRow(Icons.choose, "Choose chapters", "Or hold one in the list", onChoose)
    if (onLater != null) DoRow(Icons.mark, "Keep it for later", if (isThere) "Downloads nothing" else "Puts it in your library and downloads nothing", onLater)
    if (onList != null) DoRow(Icons.lists, "Put it on a list", if (isThere) "Downloads nothing" else "Also puts it in your library, for later", onList)
    if (onSite != null) DoRow(Icons.link, "Its own site", "Opens in your browser", onSite)
    if (onLicense != null) DoRow(Icons.file, "Its license", "What everybody may do with it", onLicense)
}

private fun Series.look() = chosenShape ?: shape

private fun Series.lookWords() = when (look()) {
    Shape.STRIP -> "Long strip"
    Shape.PAGES -> if (rightToLeft) "Page by page, right to left" else "Page by page, left to right"
    null -> "Yomu decides when it sees the first page"
}

/** "Last looked today, 9:12", or the day, and its year only if that is another one than [today]. */
internal fun lookedWords(at: Long, today: LocalDate = LocalDate.now()): String {
    if (at == 0L) return "Yomu hasn’t looked yet"
    val day = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    return if (day == today) "Last looked today, ${clockWords(at)}" else "Last looked on ${day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMMM" else "d MMMM yyyy", Locale.ENGLISH))}"
}

/** [ahead] is how many of the next ones it is. */
private fun Keep.words(ahead: Int) = when (this) {
    Keep.ALL -> "All chapters, in order"
    Keep.NEXT -> "${countWords(ahead, "chapter")}, the next one downloads when you finish one"
    Keep.PICKED -> "Off, only the chapters you choose"
}

private fun Keep.label(ahead: Int) = when (this) {
    Keep.ALL -> "All chapters"
    Keep.NEXT -> countWords(ahead, "chapter")
    Keep.PICKED -> "Off"
}

private val Keep.about get() = when (this) {
    Keep.ALL -> "In order, the unread ones first"
    Keep.NEXT -> "Finish one and the next one downloads"
    Keep.PICKED -> "Only the chapters you choose"
}

/** Which chapters come by themselves. */
@Composable
internal fun KeepPage(from: Origin, chapters: Int, onKeep: (Keep, ahead: Int?) -> Unit, onNewToo: (Boolean) -> Unit, onTellNew: (Boolean) -> Unit) = ListPage("Stay ahead") {
    // What was tapped shows as chosen at once, while the sheet goes down.
    var tapped by remember { mutableStateOf<Pair<Keep, Int?>?>(null) }
    val touch = rememberTouch()
    val now = tapped?.first ?: from.keep
    val ahead = tapped?.second ?: from.ahead
    fun tap(keep: Keep, count: Int?) {
        touch.step()
        tapped = keep to count
        onKeep(keep, count)
    }
    Column(Modifier.selectableGroup()) {
        for (keep in Keep.entries) {
            PickRow(keep.label(ahead), now == keep, more = keep.about) { tap(keep, null) }
            val counts = Downloads.COUNTS.filter { it < chapters || it == from.ahead }
            if (keep == Keep.NEXT && counts.size > 1) Counts(counts, ahead.takeIf { now == Keep.NEXT }, start = 56.dp) { tap(Keep.NEXT, it) }
        }
    }
    if (from.finished == true) return@ListPage
    SwitchRow("Get new chapters too", from.newToo, more = "When they come out", onChange = onNewToo)
    if (!from.newToo) SwitchRow("Tell me about new ones", from.tellNew, more = "As soon as they’re out, with their size", onChange = onTellNew)
}

/** How this one comic is shown in the reader. */
@Composable
internal fun ShapePage(series: Series, onShape: (Shape) -> Unit, onDirection: (Boolean) -> Unit) = ListPage("Reading settings") {
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        Choice(listOf(Triple(Shape.STRIP, "Long strip", Icons.strip), Triple(Shape.PAGES, "Page by page", Icons.book)), series.look(), even = true, onChoose = { if (it != null) onShape(it) })
        if (series.look() == Shape.PAGES) Choice(listOf(Triple(false, "Left to right", null), Triple(true, "Right to left", null)), series.rightToLeft, even = true, onChoose = onDirection)
        Text("Only for ${series.title}", Type.small, light.soft, Modifier.fillMaxWidth().padding(top = 8.dp), align = TextAlign.Center)
    }
}

/** The chapter with this number, or else the first one after it. Null for something that is no number, or after the last one. */
internal fun List<ChapterRow>.numbered(typed: String): ChapterRow? {
    val wanted = typed.plainDigits().trim().replace(',', '.').trimStart('0').ifEmpty { "0" }
    if (wanted.toDoubleOrNull() == null) return null
    val counted = filter { it.chapter.number != null }
    // A comic in volumes only, or with names only, is counted through.
    if (counted.isEmpty()) return wanted.toDoubleOrNull()?.toInt()?.let { getOrNull(it - 1) }
    return counted.firstOrNull { it.chapter.number == wanted } ?: counted.filter { NumberOrder.compare(it.chapter.number!!, wanted) > 0 }.minWithOrNull { a, b -> NumberOrder.compare(a.chapter.number!!, b.chapter.number!!) }
}

/** For somebody who has read a part of it somewhere else, and for who wants to begin again. */
@Composable
internal fun UpToPage(rows: List<ChapterRow>, onRead: (List<ChapterRow>) -> Unit, onForget: () -> Unit) = ListPage("Mark as read up to a chapter") {
    @Suppress("NAME_SHADOWING") val rows = held(rows)
    var typed by rememberSaveable { mutableStateOf("") }
    val found = rows.numbered(typed)
    val before = if (found == null) emptyList() else rows.take(rows.indexOf(found) + 1).filter { !it.isRead }
    val take = { if (before.isNotEmpty()) onRead(before) }
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        Field(typed, { typed = it }, "Chapter", hint = "The last one you’ve read", keys = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), onDone = take)
        val words = when {
            found == null -> "There is no such chapter"
            before.isEmpty() -> "All of them are read already"
            else -> "Mark ${countWords(before.size, "chapter")} as read"
        }
        if (typed.isNotEmpty()) Button(words, Modifier.fillMaxWidth(), Icons.check.takeIf { before.isNotEmpty() }, if (before.isEmpty()) ButtonKind.QUIET else ButtonKind.MAIN, onClick = take)
    }
    if (rows.any { !it.isRead }) DoRow(Icons.markRead, "Mark all of them as read", countWords(rows.count { !it.isRead }, "chapter")) { onRead(rows.filter { !it.isRead }) }
    if (rows.any { it.isRead || it.isStarted }) DoRow(Icons.again, "Begin again", "Yomu forgets how far you were", onForget)
}

/** What is rarely needed, for one chapter. With [onTakeOut] its file is gone for good. The last one can only go with its comic. */
@Composable
internal fun ChapterPage(
    row: ChapterRow, all: List<ChapterRow>, isComing: Boolean, passes: Boolean, sourceName: String?, elsewhere: Pair<String, () -> Unit>?, onFirst: () -> Unit, onOpen: (() -> Unit)?, onKeep: () -> Unit,
    onRepair: () -> Unit, onLook: () -> Unit, onUpTo: (List<ChapterRow>) -> Unit, onTakeOut: (() -> Unit)?,
) {
    @Suppress("NAME_SHADOWING") val row = held(row)
    @Suppress("NAME_SHADOWING") val all = held(all)
    @Suppress("NAME_SHADOWING") val isComing = held(isComing)
    @Suppress("NAME_SHADOWING") val passes = held(passes)
    val canGo = held(onTakeOut)
    val site = held(elsewhere)
    val chapter = row.chapter
    ListPage(chapter.label()) {
        val pages = chapter.pages.takeIf { it > 0 }?.let { countWords(it, "page") }
        val size = chapter.bytes.takeIf { it > 0 }?.let(::sizeWords)
        val facts = if (chapter.kind == Kind.DOWNLOAD) listOfNotNull(chapter.title, sourceName, pages, size) else listOfNotNull(chapter.fileName, pages, size)
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)) {
            Text(facts.joinToString(", "), Type.small, light.soft, Modifier.fillMaxWidth(), align = TextAlign.Center)
            for (trouble in chapter.troubles()) Text(trouble, Type.small, modifier = Modifier.fillMaxWidth().padding(top = 4.dp), align = TextAlign.Center)
        }
        val isHere = chapter.state != State.AWAY
        // Only for one that its source won't give away, and then nothing else helps.
        if (site != null) DoRow(Icons.link, site.first, onClick = site.second)
        if (isComing && !passes) DoRow(Icons.download, "Download it next", "Before all the others", onFirst)
        if (passes) DoRow(Icons.download, "Keep it on this phone", "Otherwise it’s removed a few minutes after you close it", onKeep)
        if (!isComing && !isHere && chapter.kind == Kind.DOWNLOAD && onOpen != null) DoRow(Icons.play, "Read it without keeping it", "It’s removed a few minutes after you close it", onOpen)
        if (chapter.kind == Kind.DOWNLOAD && isHere && chapter.state != State.READY && chapter.state != State.NEW) DoRow(Icons.download, "Get the missing pages again", onClick = onRepair)
        val before = all.take(all.indexOfFirst { it.chapter.id == chapter.id } + 1).filter { !it.isRead }
        if (before.size > 1) DoRow(Icons.markRead, "Mark everything up to here as read", countWords(before.size, "chapter")) { onUpTo(before) }
        if (isHere) DoRow(Icons.again, "Look at its pages again", "If something about it seems wrong", onLook)
        if (canGo != null) DoRow(Icons.takeOut, if (all.size == 1) "Take out of the library" else "Take it out of the list", "Your place in it stays", canGo)
    }
}
