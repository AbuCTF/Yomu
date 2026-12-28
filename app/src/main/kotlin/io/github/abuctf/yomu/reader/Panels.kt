package io.github.abuctf.yomu.reader

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.OpenTrouble
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.PushOn
import io.github.abuctf.yomu.downloads.ReadyElsewhere
import io.github.abuctf.yomu.downloads.Trouble
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.bytesLeft
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.rememberAskForNotes
import io.github.abuctf.yomu.downloads.rememberCanTellNews
import io.github.abuctf.yomu.downloads.rememberMayAskForNotes
import io.github.abuctf.yomu.downloads.routeTo
import io.github.abuctf.yomu.downloads.timeWords
import io.github.abuctf.yomu.downloads.trouble
import io.github.abuctf.yomu.library.comesWords
import io.github.abuctf.yomu.library.followNew
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.tellNew
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Melting
import io.github.abuctf.yomu.look.NAME_SIZES
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.below
import io.github.abuctf.yomu.look.counting
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.lineHeight
import io.github.abuctf.yomu.look.melts
import io.github.abuctf.yomu.look.night
import io.github.abuctf.yomu.look.notHere
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.pictureHeight
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.rememberProgress
import io.github.abuctf.yomu.look.waitWords
import io.github.abuctf.yomu.search.begin
import io.github.abuctf.yomu.search.roomNow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import yomu.engine.Status
import yomu.engine.Why
import yomu.source.ChapterKey

/** What is wrong with a page, in one line, and what that means, in another. */
internal fun words(trouble: PageTrouble, number: Int): Pair<String, String> = when (trouble) {
    PageTrouble.MISSING -> "Page $number is missing" to "The file was made without it: the page numbers jump over it."
    PageTrouble.CUT -> "Page $number ends here" to "The rest of it is missing in the file."
    PageTrouble.DAMAGED -> "Page $number is damaged" to "Getting the chapter again may bring it back."
    PageTrouble.NOT_A_PICTURE -> "Page $number isn’t a picture" to "Something else was saved in its place, most likely because a download failed."
    PageTrouble.NOT_SHOWN_HERE ->
        "This phone can’t show page $number" to if (Build.VERSION.SDK_INT < 31) "It’s an AVIF picture, and Android shows those from version 12 on." else "It’s a kind of picture that Yomu doesn’t know."
    PageTrouble.TOO_LARGE -> "Page $number is too large" to "It takes more memory than this phone gives an app."
    PageTrouble.LOCKED -> "Page $number needs a password" to "Yomu can’t open locked files. Save the chapter without a password first."
    PageTrouble.FILE_ENDS -> "The file ends here" to "It was cut off after page ${number - 1}. Getting the chapter again may bring the rest."
}

/** Whether reading the file once more can change anything. */
private val PageTrouble.canTryAgain get() = this == PageTrouble.DAMAGED || this == PageTrouble.NOT_A_PICTURE || this == PageTrouble.TOO_LARGE

/** In the place of a page: one sentence in large letters, what that means, and what can be done about it. The story goes on right below. */
@Composable
internal fun Told(title: String, more: String, modifier: Modifier = Modifier, high: Dp = 400.dp, helps: @Composable ColumnScope.() -> Unit = {}) {
    Column(modifier.fillMaxWidth().page().heightIn(min = high).padding(horizontal = 16.dp, vertical = 32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        BigText(title, Modifier.widthIn(max = 520.dp), listOf(60, 46, 36, 30), line = 0.9f)
        Text(more, color = light.soft, modifier = Modifier.widthIn(max = 440.dp).padding(top = 12.dp), align = TextAlign.Center)
        // As wide as their words. Nobody came here for one of these.
        Column(Modifier.below(20.dp).width(IntrinsicSize.Max), Arrangement.spacedBy(8.dp), content = helps)
    }
}

@Composable
internal fun TryAgain(isTrying: Boolean = false, onClick: () -> Unit) = Button(if (isTrying) "Trying again" else "Try again", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, side = 32.dp, onClick = onClick)

/** What stands in the place of a page, or on it, if something is wrong with it. At night it is as dark as the pages. [isAlone] in a book, where every page has a place of its own. */
@Composable
internal fun PagePanel(around: Around, stage: Stage, page: Page, pictures: Pictures, isAlone: Boolean = false) {
    val night = Modifier.night(stage.night)
    when {
        // In a book a page is there as a whole or not at all.
        page.isLate || page.isPart -> LatePage(around, page, if (isAlone) page else page.lateOnes().last(), night)
        page.note.size == null -> BrokenPage(around, page, night) { around.reader.tryAgain(page, pictures) }
        else -> BrokenPageNote(page, night)
    }
}

/** What is shown of a chapter that is on its way. [left] is how many milliseconds the rest of it takes, if anybody can say. */
private data class Coming(val now: Status?, val left: Long?)

/** As calm as everywhere else: on a bad line the downloader changes its mind every few seconds, and nobody can read that. */
@Composable
private fun coming(graph: Graph, chapter: Chapter): Coming {
    val key = chapter.download
    return remember(key) {
        graph.downloads.calmStatus.map { calm -> Coming(calm?.all?.get(key), calm?.left?.takeIf { calm.now?.label?.key == key }) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(Coming(null, null)).value
}

/** What stops a chapter that is on its way, in the words that every other screen has for it. Null if nothing does. */
@Composable
private fun Graph.stopping(now: Status?, sourceName: String): Trouble? {
    val reach by downloads.reach.collectAsStateWithLifecycle()
    return now?.takeIf { it.why != Why.PAUSED }?.let { trouble(it, sourceName, reach = reach) }
}

/** Why nothing comes of the one chapter that somebody waits for, and what helps. Null if nothing holds it up. */
private fun Graph.stopWords(now: Status?, stop: Trouble?): String? = when {
    now == null || stop == null -> null
    now.why == Why.NEEDS_WIFI -> "This chapter waits for ${if (routeTo(now.label.source, "").isHome) "your home Wi-Fi" else "Wi-Fi"}."
    else -> "${stop.title}.${stop.words?.let { " $it" }.orEmpty()}"
}

/** The reader speaks of one chapter, so a yes to mobile data is for that one. The others go on waiting. */
private fun Graph.mobileFor(chapter: Chapter): () -> Unit = { scope.launch { downloads.useMobile(chapter.seriesId, listOf(chapter)) } }

/** In the place of a page that can't be shown. */
@Composable
private fun BrokenPage(around: Around, page: Page, modifier: Modifier, onTryAgain: () -> Unit) {
    val trouble = page.note.trouble ?: return
    val graph = around.graph
    val sourceName = around.sourceName
    val isLost = trouble == PageTrouble.MISSING && page.chapter.chapter.kind == Kind.DOWNLOAD
    // Those that are missing in a row share one card, or somebody would have to scroll past the same words again and again.
    val gap = page.gap()
    val isOne = gap.size < 2
    val isAllElse = !page.chapter.isArriving && page.chapter.pages.all { it === page || it in gap || it.note.trouble == null }
    val it = if (isOne) "it" else "them"
    val (title, more) = when {
        !isLost && isOne -> words(trouble, page.number)
        else -> (if (isOne) "Page ${page.number} is missing" else "${pagesWords(page.number, gap.last().number)} are missing") to
            if (isLost) "$sourceName doesn’t have $it anymore.${if (isAllElse) " The rest of this chapter is on this phone." else ""}" else "The file was made without them: the page numbers jump over them."
    }
    // Asking for it again takes a while, and the source can still say no.
    val asked = if (!isLost) null else coming(graph, page.chapter.chapter).now?.takeIf { it.toFix > 0 }
    val stop = graph.stopping(asked, sourceName)
    Told(title, if (asked == null) more else if (stop != null) "${stop.line}." else "Yomu is asking for $it again.", modifier, if (isOne) 400.dp else 320.dp) {
        if (asked != null) PushOn(graph, asked)
        else if (trouble.canTryAgain || isLost && !page.chapter.isArriving) TryAgain(onClick = onTryAgain)
    }
}

/** In the place of a page that others have passed on their way, or of all up to the [last] one. */
@Composable
private fun LatePage(around: Around, page: Page, last: Page, modifier: Modifier) {
    val graph = around.graph
    val status = coming(graph, page.chapter.chapter).now
    val stop = graph.stopping(status, around.sourceName)
    val (title, more) = if (last === page) "Page ${page.number} is coming" to "You can read on. It takes its place here when it comes."
        else "${pagesWords(page.number, last.number)} are coming" to "You can read on. They take their place here when they come."
    Told(title, listOfNotNull(stop?.let { "${it.line}." }, more).joinToString(" "), modifier) {
        status?.let { PushOn(graph, it, onMobile = graph.mobileFor(page.chapter.chapter)) }
    }
}

/** Below the upper part of a page, in the place of all that is still on its way. It gets lower and lower. */
@Composable
internal fun RestOfPage(around: Around, page: Page, night: Night, high: Dp) {
    val graph = around.graph
    val status = coming(graph, page.chapter.chapter).now
    val stop = graph.stopping(status, around.sourceName)
    Column(Modifier.night(night, SOME).fillMaxWidth().height(high).clipToBounds().page().padding(horizontal = 16.dp, vertical = 32.dp), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        if (high < 120.dp) return@Column
        Text(if (status?.why == Why.PAUSED) "Downloads are paused." else stop?.let { "${it.line}." } ?: "The rest of page ${page.number} is coming", color = light.soft, align = TextAlign.Center)
        if (high > 240.dp && status != null) Column(Modifier.width(IntrinsicSize.Max)) { PushOn(graph, status, onMobile = graph.mobileFor(page.chapter.chapter)) }
    }
}

/** On top of the lower end of a page of which only a part is there. */
@Composable
private fun BrokenPageNote(page: Page, modifier: Modifier) {
    val (title, more) = words(page.note.trouble ?: return, page.number)
    val light = light
    Column(modifier.fillMaxWidth().drawBehind { drawRect(light.page, alpha = 0.92f) }.padding(horizontal = 16.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (page.note.trouble == PageTrouble.DAMAGED) "Page ${page.number} may not be whole" else title, Type.strong, align = TextAlign.Center)
        Text(more, Type.small, light.soft, align = TextAlign.Center)
    }
}

/** So much darker the cards between chapters get at night, and the controls. Whoever makes it brighter again has to see where. */
internal const val SOME = 0.5f

private fun Modifier.night(night: Night?) = if (night == null) this else night(night, SOME)

/** Between two chapters that flow into each other. It only says more if something about the next one isn't as it should be. */
@Composable
internal fun ChapterDivider(next: Chapter, night: Night) {
    Column(Modifier.night(night, SOME).fillMaxWidth().page().heightIn(min = 120.dp).padding(horizontal = 16.dp, vertical = 24.dp), Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (next.hasName) Text(next.label(), color = light.soft, align = TextAlign.Center)
        Heading(next.title ?: next.label(), lines = 3, align = TextAlign.Center)
        next.stateWords()?.let { Text(it, Type.small, light.soft, align = TextAlign.Center) }
    }
}

/** It has a number and a name. Then the number stands above the name. */
internal val Chapter.hasName get() = title != null && (number != null || volume != null)

private fun Chapter.stateWords(): String? = when (state) {
    State.NEW -> "Its pages are still being checked"
    State.FLAWED -> "Some of its pages are missing or damaged"
    State.BROKEN -> "Its file can’t be read"
    State.GONE -> "Its file isn’t there anymore"
    State.READY, State.AWAY -> null
}

/** How long the rest of a chapter takes that is on its way, or that nothing comes for now. Null if nobody knows. */
private fun restWords(now: Status, ms: Long?): String? {
    val left = ms?.let(::timeWords)
    return when {
        now.why == Why.PAUSED -> "Downloads are paused"
        left != null -> "The rest should take ${if (left.startsWith("less")) left else if (left == "1 min") "a minute" else "about $left"}"
        now.total == 0 -> "It’s about to start"
        else -> null
    }
}

/** Where the pages end that are here so far. The next one takes its place. [awaited] is the page that somebody comes back to, counted from 0, if it isn't here yet. [night] is null if what is around it has it. */
@Composable
internal fun ArrivingPanel(around: Around, chapter: LoadedChapter, night: Night?, awaited: Int?, high: Dp = 320.dp) {
    val graph = around.graph
    // The ones at the end can all be here while one before them is late.
    val missing = if (awaited != null) awaited + 1 else chapter.pages.firstOrNull { it.isLate || it.isPart }?.number?.takeIf { chapter.pages.size >= chapter.count } ?: (chapter.pages.size + 1)
    val now = coming(graph, chapter.chapter).now
    val here = now?.pageWords()?.let { "$it ${if (now.done == 1 && now.total == 1) "is" else "are"} here" }
    // How long it takes is said by the line. Only what stops it needs words.
    val stopped = graph.stopping(now, around.sourceName)?.line.let { if (now?.why == Why.PAUSED) "Downloads are paused" else it }
    // Somebody has taken it off the list, or removed it while it was open here.
    val isGivenUp = now == null && chapter.isStopped
    Column(Modifier.night(night).fillMaxWidth().page().heightIn(min = high).padding(horizontal = 16.dp, vertical = 32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        BigText(if (isGivenUp) "Page $missing isn’t here" else "Page $missing is coming", Modifier.widthIn(max = 280.dp), listOf(60, 46, 36, 30), line = 0.9f)
        Text(listOfNotNull(here, stopped).joinToString(". ").let { if (stopped != null) "$it." else it }.ifEmpty { if (isGivenUp) "The rest of this chapter isn’t on its way" else "It’s about to start" }, color = light.soft, modifier = Modifier.widthIn(max = 440.dp).padding(top = 12.dp), align = TextAlign.Center)
        if (now != null && now.total > 0) ArrivedLine(chapter, now.part)
        Column(Modifier.below(20.dp).width(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
            if (now != null) PushOn(graph, now, onMobile = graph.mobileFor(chapter.chapter))
            if (isGivenUp) Button("Download the rest", Modifier.fillMaxWidth(), Icons.download, side = 32.dp) { around.reader.ask(chapter) }
            if (awaited != null && chapter.pages.isNotEmpty()) Button("Start at page 1", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, side = 32.dp, onClick = around.reader::startOver)
        }
    }
}

/** How much of a chapter is here. */
@Composable
private fun ArrivedLine(chapter: LoadedChapter, part: Float) {
    val at = rememberProgress(chapter, part)
    PlaceLine({ at.value }, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).widthIn(max = 440.dp).height(6.dp))
}

/**
 * A chapter of which there is nothing to read yet. Its picture stands where it stood on the page of its comic, its name on that, and right
 * below it the [words] that say why. Everything that comes later is added below as [more], so that nothing moves.
 */
@Composable
internal fun NotYet(around: Around, chapter: Chapter, words: String?, modifier: Modifier = Modifier, more: @Composable ColumnScope.() -> Unit = {}) {
    val series = around.reader.series ?: return
    val high = pictureHeight(400.dp, 250.dp)
    val covers = around.graph.library.covers
    val own = chapterPicture(around, chapter)
    val scene = if (around.mayCrop && series.scene > 0) covers.picture(covers.scene(series.id), series.scene) else null
    val density = LocalDensity.current
    var name by remember { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize().page().verticalScroll(rememberScrollState()).padding(bottom = lowerEdge()), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth()) {
            if (scene != null || own != null) Melting(scene ?: own, high, focus = around.focus.takeIf { scene != null } ?: LookAt(), sides = if (LocalWindowInfo.current.containerDpSize.width > 600.dp) 60.dp else 0.dp, words = { name })
            else if (!around.mayCrop || chapter.picture <= 0 && series.scene <= 0) Box(Modifier.fillMaxWidth().heightIn(min = high).padding(start = 16.dp, end = 16.dp, top = 88.dp, bottom = with(density) { name.toDp() } + 72.dp), Alignment.Center) {
                BigText(series.title, color = light.lamp, isHeading = false)
            }
            BigText(
                chapter.title ?: chapter.label(), Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 48.dp).widthIn(max = 520.dp).onSizeChanged { name = it.height },
                listOf(46, 36, 30), line = 42 / 46f,
            )
        }
        // The first line stands on the last of the picture, where only the page is left of it.
        Column(Modifier.offset(y = (-40).dp).widthIn(max = 600.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.heightIn(min = Type.body.lineHeight())) { if (words != null) Text(words, color = light.soft, modifier = Modifier.padding(horizontal = 32.dp).widthIn(max = 440.dp), align = TextAlign.Center) }
            more()
        }
    }
}

/**
 * A chapter that was opened before its first page is here. Somebody has waited for it since [since]. [onRead] is there once pages have come
 * that didn't take the place of all this, because somebody was just touching something.
 */
@Composable
internal fun FirstPage(around: Around, chapter: LoadedChapter, since: Long, onTouch: () -> Unit, onRead: (() -> Unit)?) {
    val graph = around.graph
    val series = around.reader.series ?: return
    val now = coming(graph, chapter.chapter).now
    val waited by graph.background.waitedFor.collectAsStateWithLifecycle()
    val wait = waitWords(since)
    val why = now?.why.takeIf { now?.active == false }
    val stopped = graph.stopWords(now, graph.stopping(now, around.sourceName))
    val isStopped = why != null
    val words = when {
        why == Why.PAUSED -> "Downloads are paused."
        stopped != null -> stopped
        wait == Wait.QUIET -> null
        wait == Wait.ASKING || (now?.done ?: 0) > 0 -> if (chapter.wanted > 0) "Page ${chapter.wanted + 1} is coming" else "The first page is coming"
        else -> "Still waiting for ${if (chapter.wanted > 0) "page ${chapter.wanted + 1}" else "the first page"}. The connection is slow."
    }
    val touch by rememberUpdatedState(onTouch)
    val touches = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial)
                touch()
            }
        }
    }
    NotYet(around, chapter.chapter, words, touches) {
        if (now != null && now.total > 0) Box(Modifier.padding(horizontal = 16.dp)) { ArrivedLine(chapter, now.part) }
        Column(Modifier.below(24.dp).padding(horizontal = 16.dp).wide(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            val here = chapter.pages.count { !it.isLate }
            // Whoever goes on with a chapter may be further than what is here of it, or has only got the page where they are.
            val at = around.reader.order.place.page
            if (onRead != null) Button(if (at >= here) "Go to page ${at + 1}" else if (here == 1) "Read the page now" else "Read the $here pages now", Modifier.fillMaxWidth(), Icons.play, onClick = onRead)
            else if (now != null) {
                PushOn(graph, now, ButtonKind.MAIN, graph.mobileFor(chapter.chapter))
                if (why == Why.NEEDS_WIFI) sizeOf(around, chapter.chapter, now)?.let { Text("About ${sizeWords(it)}", Type.small, light.soft, Modifier.padding(bottom = 8.dp)) }
                if (isStopped || wait == Wait.LONG || chapter.chapter.id in waited) TellMe(graph, chapter.chapter.id in waited) { on -> graph.background.tellOf(chapter.chapter.id, on) }
            }
        }
        if (onRead == null && (isStopped || wait == Wait.LONG)) ReadyElsewhere(graph, series.id, around.onRead)
    }
}

/** What a chapter still costs, as far as anybody can tell. */
@Composable
private fun sizeOf(around: Around, chapter: Chapter, now: Status): Long? {
    val rows = around.reader.rows
    val origin = around.origin
    return now.bytesLeft() ?: remember(rows, origin) { origin?.let { Plan.of(it, rows, 1) { null } }?.let { plan -> plan.bytes(plan.chapters.filter { it.key?.chapter == chapter.download?.chapter }) } }
}

private val Status.part: Float get() = if (total > 0) done / total.toFloat() else 0f

@Composable
private fun chapterPicture(around: Around, chapter: Chapter): ImageBitmap? =
    if (around.mayCrop && chapter.picture > 0) around.graph.library.covers.run { picture(chapter(chapter.id), chapter.picture) } else null

/**
 * A picture that rises out of the color of the comic, and large words below it. If there is none, or none may be cut out of this
 * comic, [name] stands in its place. [part] is how much of the chapter is here, and so much of the picture has its colors.
 * On a wide screen it melts at its sides as well, where a page often has nothing but its white margin. [focus] is what matters in it.
 */
@Composable
private fun Rising(
    picture: ImageBitmap?, name: String?, part: Float = 1f, focus: LookAt = LookAt(), label: String?, title: String, sizes: List<Int> = listOf(68, 56, 46, 36), words: @Composable ColumnScope.() -> Unit,
) {
    val high = pictureHeight(300.dp, 240.dp)
    val sides = if (LocalWindowInfo.current.containerDpSize.width > 600.dp) 60.dp else 0.dp
    val isNarrow = LocalWindowInfo.current.containerDpSize.width < 340.dp
    Box(Modifier.fillMaxWidth().page().heightIn(min = high + 268.dp)) {
        if (name != null) Box(Modifier.fillMaxWidth().height(high - SOLID).padding(horizontal = 16.dp), Alignment.Center) { BigText(name, sizes = if (isLying()) NAME_SIZES.drop(2) else NAME_SIZES, color = light.lamp, isHeading = false) }
        // Where its sides melt it would have two corners at the top, so that edge is as long as they are. On a phone on its side it is too low for that.
        else if (picture != null) Box(Modifier.fillMaxWidth().height(high).clipToBounds().edges(top = { 1f }, high = if (sides > 0.dp && !isLying()) 60.dp else 36.dp).melts(GONE, 120.dp, sides = sides)) {
            val page = light.page
            val density = LocalDensity.current
            // It stays clear of what melts at both ends.
            val seen = remember(focus, density) { focus.over { space -> with(density) { minOf(0.46f * space, space - GONE.toPx() - 100.dp.toPx()) } } }
            if (part < 1f) Image(picture, null, Modifier.matchParentSize(), alignment = seen, contentScale = ContentScale.Crop, colorFilter = remember(page) { notHere(page) })
            if (part > 0f) Image(picture, null, Modifier.matchParentSize().drawWithContent { clipRect(right = size.width * part) { this@drawWithContent.drawContent() } }, alignment = seen, contentScale = ContentScale.Crop)
        }
        Column(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(start = 16.dp, end = 16.dp, top = high - SOLID, bottom = lowerEdge()), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!label.isNullOrEmpty()) Text(label, color = light.soft, align = TextAlign.Center)
            BigText(title, sizes = if (isNarrow) listOf(56, 46, 36, 30) else sizes, line = 60 / 68f)
            Column(Modifier.wide(), horizontalAlignment = Alignment.CenterHorizontally) { words() }
        }
    }
}

/** So much of a picture is left free for the words, which begin just below its last trace. */
private val SOLID = 75.dp

/** Nothing is left of the picture this much above its lower end. A page can end in the middle of it, and its edge would be seen. */
private val GONE = 83.dp

/** What is said of a chapter that somebody waits for. Null at first, because most files are open before anybody could read it, and if there is none. */
@Composable
internal fun openingWord(reader: Reader): String? = when (reader.nowOpening?.let { waitWords(it.since) }) {
    null, Wait.QUIET -> null
    Wait.ASKING -> "Opening"
    else -> "Still opening"
}

/**
 * After the last page of a chapter: the next one, how far that is if it is on its way, or that there is none. If somebody [mayPull] it up,
 * the last line says so. [night] is null if what is around it has it.
 */
@Composable
internal fun EndPanel(around: Around, stage: Stage, chapter: LoadedChapter, night: Night?, isPulledFar: Boolean, mayPull: Boolean, isAlone: Boolean, onNext: () -> Unit) {
    val reader = around.reader
    val series = reader.series ?: return
    Box(Modifier.night(night)) {
        val next = reader.next(chapter) ?: return@Box LastEnd(around, series, chapter)
        val pull = if (isAlone || !mayPull) null else isPulledFar
        // The next one can come in below this panel while somebody looks at it, and then nothing is pulled up any more. The room of the line stays, or the panel would get smaller under their eyes.
        var hadPull by remember { mutableStateOf(false) }
        if (pull != null) SideEffect { hadPull = true }
        if (next.chapter.state == State.AWAY) return@Box NextAway(around, series, chapter, next, pull, stage.goesOnIn.takeIf { !isAlone }, onNext)
        val name = next.chapter.lowLabel()
        Rising(
            chapterPicture(around, next.chapter), series.title.takeIf { !around.mayCrop || next.chapter.picture <= 0 },
            label = if (next.chapter.hasName) next.chapter.label() else "Next", title = next.chapter.title ?: next.chapter.label(),
        ) {
            next.chapter.stateWords()?.let { Text(it, Type.small, light.soft, Modifier.padding(top = 8.dp), align = TextAlign.Center) }
            val id = next.chapter.id
            val word = openingWord(reader).takeIf { reader.nowOpening?.chapter?.id == id }
            val sight = Modifier.onVisibilityChanged { if (it) stage.nextInSight = id else if (stage.nextInSight == id) stage.nextInSight = null }
            val count = stage.goesOnIn?.takeIf { it > 0 && !isAlone }
            Button(if (count != null) next.chapter.inWords(count) else "${word ?: "Read"} $name", Modifier.padding(top = 12.dp).then(sight).fillMaxWidth(), Icons.play.takeIf { word == null }, if (word == null) ButtonKind.MAIN else ButtonKind.QUIET, style = countStyle(count != null), onClick = onNext)
            if (!isAlone) EndlessOffer(around, stage, chapter, onNext)
            around.origin?.let { GetNext(around, it, chapter) }
            KeepThis(around, chapter)
            // The same goes for one that has been asked for.
            if (pull != null || hadPull) Box(Modifier.alpha(if (pull != null && word == null) 1f else 0f)) { PullLine("Pull up to read $name", "Let go to read $name", pull == true) }
        }
    }
}

/**
 * Whoever comes to the end of a chapter and has never had one endless strip gets it from here with one tap, and goes on reading in it. They see it at the end of a few chapters
 * and never again. A screen with little room is for the next chapter.
 */
@Composable
private fun EndlessOffer(around: Around, stage: Stage, chapter: LoadedChapter, onNext: () -> Unit) {
    val settings = around.graph.settings
    val prefs by settings.prefs.collectAsStateWithLifecycle()
    val id = chapter.chapter.id
    val hasRoom = LocalWindowInfo.current.containerDpSize.height >= 300.dp * LocalDensity.current.fontScale
    // What comes below it doesn't move while somebody looks at it, so this is said only once.
    val isOffered = remember { hasRoom && !prefs.flow && (settings.stripOffers < Settings.OFFERS || id in stage.offered) }
    if (!isOffered) return
    var high by remember { mutableIntStateOf(0) }
    if (prefs.flow) return Spacer(Modifier.height(with(LocalDensity.current) { high.toDp() }))
    val sight = Modifier.onVisibilityChanged { if (it && stage.offered.add(id)) settings.stripOffers++ }
    Button("Make it one endless strip", Modifier.onSizeChanged { high = it.height }.padding(top = 8.dp).then(sight).fillMaxWidth(), kind = ButtonKind.QUIET) {
        settings.change { it.copy(flow = true) }
        around.onNotice(Notice("One endless strip is on, for every comic", "Undo") { settings.change { it.copy(flow = false) } })
        onNext()
    }
}

/** Only for eyes. Whoever listens to the screen has the button above it. */
@Composable
private fun PullLine(before: String, after: String, isFar: Boolean) =
    Text(if (isFar) after else before, Type.small, if (isFar) light.text else light.soft, Modifier.padding(top = 12.dp).semantics { hideFromAccessibility() }, align = TextAlign.Center)

/** There is no chapter after this one. It says why, and leads on to something else to read. */
@Composable
private fun LastEnd(around: Around, series: Series, chapter: LoadedChapter) {
    val graph = around.graph
    val origin = around.origin
    val rows = around.reader.rows
    val covers = graph.library.covers
    val hasArt = series.scene > 0 && around.mayCrop
    val title = when {
        origin == null -> "That was the last file"
        origin.finished == true -> "That’s the end"
        origin.finished == false -> "You’re up to date"
        else -> "That was the last chapter for now"
    }
    val folder by remember(chapter) { graph.library.roots.map { all -> all.firstOrNull { chapter.chapter.place.startsWith(it.uri) }?.name } }.collectAsStateWithLifecycle(null)
    val newest = "${chapter.chapter.label()} is the newest one."
    val aim by remember(series.id) { graph.library.aim(series.id) }.collectAsStateWithLifecycle(Aim.READING)
    val canTell = rememberCanTellNews(graph)
    val more = when {
        origin == null -> folder.let { if (it == null) "Pick the folder it’s from, and new ones show up here." else "Put new ones into the folder $it and they show up here." }
        origin.finished == true -> if (rows.all { it.isRead || it.chapter.id == chapter.chapter.id }) "You’ve read ${if (rows.size == 1) "all" else "all ${rows.size} chapters"} of ${series.title}." else "${chapter.chapter.label()} is the last one of ${series.title}."
        else -> listOfNotNull(newest, origin.comesWords(aim, canTell)?.let { "$it." }).joinToString(" ")
    }
    val mayAskForNotes = rememberMayAskForNotes(graph)
    val hear = rememberAskForNotes(graph, { graph.background.notes.canTellNews }) { tellNew(graph, series, origin?.tellNew == true, around.onNotice) }
    // The comic that was read before this one, if there is still something to read in it.
    val other by remember(series.id) {
        combine(graph.library.shelf, graph.library.nexts) { shelf, nexts ->
            shelf.filter { it.series.id != series.id && it.series.openedAt > 0 && !it.aim.isStill }.sortedByDescending { it.series.openedAt }
                .firstNotNullOfOrNull { row -> nexts[row.series.id]?.takeIf { it.chapter.state != State.GONE && it.chapter.state != State.BROKEN }?.let { row.series to it.chapter } } to true
        }
    }.collectAsStateWithLifecycle(null to false)
    Rising(if (hasArt) covers.picture(covers.scene(series.id), series.scene) else null, series.title.takeIf { !hasArt }, focus = around.focus ?: LookAt(), label = null, title = title, sizes = listOf(68, 56, 50, 46, 36)) {
        Text(more, color = light.soft, modifier = Modifier.widthIn(max = 440.dp), align = TextAlign.Center)
        Column(Modifier.padding(top = 20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            val (found, isKnown) = other
            if (found != null) Button("Go on with ${found.first.title}", Modifier.fillMaxWidth(), Icons.play) { around.onRead(found.first.id, found.second.id) }
            else if (isKnown) Button("Find something to read", Modifier.fillMaxWidth(), onClick = around.onDiscover)
            if (origin != null && origin.finished != true && !origin.newToo) {
                Button("Get every new chapter", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET) {
                    followNew(graph, series, true, around.onNotice)
                    mayAskForNotes()
                }
                if (!origin.tellNew || !canTell || aim.isStill) Button("Tell me when one is out", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = hear)
            }
            KeepThis(around, chapter, Modifier.fillMaxWidth())
            Button("Go back to the chapters", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = around.onBack)
            around.moreBy?.let { (name, key) ->
                Box(Modifier.clip(Shapes.round).clickable(null, press(On.ROW, Shapes.round), role = Role.Button) { around.onComic(key) }.heightIn(min = 48.dp).padding(horizontal = 16.dp), Alignment.Center) { Text("More by $name", Type.chip) }
            }
        }
    }
}

/** "Chapter 2 in 5 seconds", on the button that leads there at once. */
private fun Chapter.inWords(seconds: Int) = "${if (number != null || volume != null) label() else "The next one"} in ${countWords(seconds, "second")}"

private fun countStyle(isCounting: Boolean) = if (isCounting) Type.strong.counting() else Type.strong

/**
 * The next chapter isn't here. It says how far it is, and if that takes long, what else there is to read. [pull] says whether it is pulled far enough, or null if it can't be, and
 * [goesOnIn] when a strip that moves by itself goes on, see [Stage.goesOnIn].
 */
@Composable
private fun NextAway(around: Around, series: Series, read: LoadedChapter, next: ChapterRow, pull: Boolean?, goesOnIn: Int?, onNext: () -> Unit) {
    val graph = around.graph
    val chapter = next.chapter
    val (status, left) = coming(graph, chapter)
    val waited by graph.background.waitedFor.collectAsStateWithLifecycle()
    val now = status?.takeIf { it.state == yomu.engine.State.WANTED || it.state == yomu.engine.State.READY }
    val passing by graph.downloads.passing.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val aim by remember(series.id) { graph.library.aim(series.id) }.collectAsStateWithLifecycle(Aim.READING)
    val passes = (read.chapter.id in passing || !prefs.keepsOpened) && around.origin?.comesByItself(aim) == false
    val isThere = now?.state == yomu.engine.State.READY
    // It is rounded up to whole minutes.
    val isSoon = isThere || now?.active == true && left != null && left <= 60_000
    val stop = graph.stopWords(now, graph.stopping(now, around.sourceName))
    Column(Modifier.fillMaxWidth().page()) {
        Rising(
            chapterPicture(around, chapter), series.title.takeIf { !around.mayCrop || chapter.picture <= 0 }, part = if (isThere) 1f else now?.part ?: 0f,
            label = listOfNotNull(if (chapter.hasName) chapter.label() else "Next", now?.pageWords()?.takeIf { !isThere }?.let { "$it here" }).joinToString(", "), title = chapter.title ?: chapter.label(),
        ) {
            val first = Modifier.padding(top = 12.dp).fillMaxWidth()
            val pages = now?.done?.takeIf { !now.inMegabytes } ?: 0
            // The count ends as a finger comes down. So it is one button with other words, or the finger would lift from one that it never touched.
            val (words, sign) = when {
                goesOnIn != null && goesOnIn > 0 -> chapter.inWords(goesOnIn) to Icons.play
                now == null && passes -> "Read ${chapter.lowLabel()}" to Icons.play
                now == null -> "Download and read it" to Icons.download
                isThere -> "Read ${chapter.lowLabel()}" to Icons.play
                pages > 0 -> "Read the ${countWords(pages, "page").removePrefix("1 ")} now" to Icons.play
                else -> "Go to ${chapter.lowLabel()}" to null
            }
            if (stop != null) Text(stop, color = light.soft, modifier = Modifier.padding(bottom = 8.dp), align = TextAlign.Center)
            Button(words, first, sign, style = countStyle(goesOnIn != null && goesOnIn > 0), onClick = onNext)
            if (now == null) around.origin?.let { GetNext(around, it, read) } else if (!isThere) {
                Box(Modifier.below(8.dp)) { PushOn(graph, now, onMobile = graph.mobileFor(chapter)) }
                if (!isSoon || chapter.id in waited) Box(Modifier.padding(top = 8.dp)) { TellMe(graph, chapter.id in waited) { on -> graph.background.tellOf(chapter.id, on) } }
            }
            KeepThis(around, read)
            val rest = if (now == null) "It isn’t on this phone yet" else if (isThere || stop != null) null else restWords(now, left)
            val line = if (goesOnIn == 0) listOfNotNull(rest, "It goes on by itself once a page is here").joinToString(". ") else rest
            if (pull == true) PullLine("", "Let go to open ${chapter.lowLabel()}", true) else if (line != null) Text(line, Type.small, light.soft, Modifier.padding(top = 12.dp), align = TextAlign.Center)
        }
        if (!isSoon) ReadyElsewhere(graph, series.id, around.onRead)
    }
}

@Composable
private fun TellMe(graph: Graph, on: Boolean, onChange: (Boolean) -> Unit) {
    val ask = rememberAskForNotes(graph) { onChange(true) }
    Button(if (on) "Yomu will tell you" else "Tell me when it’s ready", Modifier.fillMaxWidth(), if (on) Icons.check else Icons.bell, ButtonKind.QUIET) { if (on) onChange(false) else ask() }
}

/** Whoever has liked a chapter that would go again can still keep it. */
@Composable
private fun KeepThis(around: Around, chapter: LoadedChapter, modifier: Modifier = Modifier.padding(top = 8.dp).fillMaxWidth()) {
    val graph = around.graph
    if (chapter.chapter.kind != Kind.DOWNLOAD) return
    val passing by graph.downloads.passing.collectAsStateWithLifecycle()
    val name = chapter.chapter.lowLabel()
    if (chapter.chapter.id in passing) Button("Keep $name on this phone", modifier, Icons.download, ButtonKind.QUIET) {
        graph.scope.launch {
            graph.downloads.keep(listOf(chapter.chapter.id))
            around.onNotice(Notice("${chapter.chapter.label()} stays on this phone"))
        }
    }
}

/** So many more chapters are one tap away at the end of each. */
private const val MORE = 10

/** The next chapters after this one [read] that are neither here nor on their way. Once asked for, it says so for as long as they come, and doesn't offer the ten after them. */
@Composable
private fun GetNext(around: Around, origin: Origin, read: LoadedChapter) {
    val graph = around.graph
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val coming by remember { graph.downloads.status.map { all -> all.filterValues { it.state == yomu.engine.State.WANTED }.keys }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val isLocal = graph.downloads.sources[origin.source]?.limits?.local == true
    val rows = around.reader.rows
    val status = coming ?: return
    val plan = remember(rows, origin, status) { Plan.of(origin, rows, prefs.stayAhead, isLocal) { row -> graph.downloads.status.value[row.chapter.download]?.takeIf { it.label.key in status } } }
    var asked by remember { mutableStateOf<Set<ChapterKey>>(emptySet()) }
    val below = Modifier.padding(top = 8.dp).fillMaxWidth()
    val stillComing = asked.count { it in status }
    if (stillComing > 0) return Box(below.heightIn(min = 56.dp), Alignment.Center) { Text("${countWords(stillComing, "chapter")} on the way", color = light.soft, align = TextAlign.Center) }
    val some = plan.left.take(minOf(MORE, plan.fits(roomNow(graph).left)))
    if (some.isEmpty()) return
    // Some of it can be a guess, so it has nothing after the point. That also leaves it on one line.
    val size = plan.bytes(some)?.let { ", about ${sizeWords(if (it < 1_000_000) it else (it + 500_000) / 1_000_000 * 1_000_000)}" }.orEmpty()
    Button(if (some.size == 1) "Get the next chapter$size" else "Get the next ${some.size} chapters$size", below, kind = ButtonKind.QUIET) {
        val keys = some.mapNotNullTo(HashSet()) { it.key }
        asked = keys
        // The next one may be here only to be read. Whoever wants ten more wants that one too, but nothing is said about the one they have just read.
        val here = plan.hereAmong(some.size) - setOfNotNull(read.chapter.download)
        begin(graph, Wish(keys, null, onMobile = false, here), isLocal, around.onNotice) { graph.downloads.begin(origin.seriesId, it.all, it.choice, it.onMobile) }
    }
}

/** Instead of the whole chapter. [isTrying] while it is being opened once more. */
@Composable
fun CantOpen(chapter: Chapter, trouble: OpenTrouble, isTrying: Boolean, onAgain: () -> Unit, onBack: () -> Unit) {
    val (title, more) = when (trouble) {
        OpenTrouble.GONE -> "${chapter.label()} isn’t there anymore" to "Its file was moved or deleted, or its memory card is out. What you read of it is kept."
        OpenTrouble.NOT_A_COMIC -> "${chapter.label()} can’t be opened" to "Its file isn’t a ZIP or CBZ, whatever its name says."
        OpenTrouble.LOCKED -> "${chapter.label()} needs a password" to "Yomu can’t open locked files. Save the chapter without a password first."
        OpenTrouble.EMPTY -> "There are no pages in ${chapter.lowLabel()}" to "Yomu looked for JPG, PNG, WebP, GIF and AVIF pictures, and found none."
        OpenTrouble.NOT_NOW -> "${chapter.label()} can’t be read right now" to "Its memory card or storage app didn’t answer, or this phone is full. The file may be fine."
        OpenTrouble.UNREADABLE -> "${chapter.label()} can’t be read" to "The file is damaged. Getting it again may help."
    }
    Told(title, more, high = 0.dp) {
        TryAgain(isTrying, onAgain)
        Button("Go back to the chapters", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = onBack)
    }
}
