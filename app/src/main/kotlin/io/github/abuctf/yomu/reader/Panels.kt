package io.github.abuctf.yomu.reader

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.fullTitle
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.downloads.Arrival
import io.github.abuctf.yomu.downloads.PushOn
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.WaitingMark
import io.github.abuctf.yomu.look.ink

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

/** In the place of a page that can't be shown. The story goes on right below it. */
@Composable
fun BrokenPage(graph: Graph, page: Page, sourceName: String, onTryAgain: () -> Unit) {
    val trouble = page.note.trouble ?: return
    val isLost = trouble == PageTrouble.MISSING && page.chapter.chapter.kind == Kind.DOWNLOAD
    val isOnlyOne = !page.chapter.isArriving && page.chapter.pages.all { it === page || it.note.trouble == null }
    val (title, more) = if (isLost) "Page ${page.number} is missing" to "$sourceName doesn’t have it any more.${if (isOnlyOne) " Every other page of this chapter is here." else ""}" else words(trouble, page.number)
    // Asking for it again takes a while, and the source can still say no.
    val asked = if (!isLost) null else remember(page.chapter) { graph.downloads.progress(page.chapter.chapter) }.collectAsStateWithLifecycle(null).value?.takeIf { it.toFix > 0 }
    Column(Modifier.fillMaxWidth().background(ink.ground)) {
        Divider()
        Column(
            Modifier.fillMaxWidth().heightIn(min = 318.dp).padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                NeedsYouMark(description = null)
                Heading(title, lines = 4)
            }
            val why = asked?.takeIf { !it.active }?.let { it.why?.words(sourceName, it.until) }
            Text(if (asked == null) more else if (why != null) "$why." else "Yomu is asking for it again.", color = ink.second)
            if (asked != null) PushOn(graph, asked, graph.downloads.engine.paused.collectAsStateWithLifecycle().value)
            else if (trouble.canTryAgain || isLost && !page.chapter.isArriving) {
                Spacer(Modifier.height(4.dp))
                Button("Try again", icon = Icons.again, kind = ButtonKind.QUIET, onClick = onTryAgain)
            }
        }
        Divider()
    }
}

/** In the place of a page that others have passed on their way. */
@Composable
fun LatePage(graph: Graph, page: Page, sourceName: String) {
    val status by remember(page.chapter) { graph.downloads.progress(page.chapter.chapter) }.collectAsStateWithLifecycle(null)
    val paused by graph.downloads.engine.paused.collectAsStateWithLifecycle()
    val why = status?.takeIf { !it.active && !paused }?.let { it.why?.words(sourceName, it.until) }
    Column(Modifier.fillMaxWidth().background(ink.ground)) {
        Divider()
        Column(Modifier.fillMaxWidth().heightIn(min = 318.dp).padding(horizontal = 32.dp, vertical = 24.dp), Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.clock)
                Heading("Page ${page.number} is late", lines = 4)
            }
            Text(listOfNotNull(why?.let { "$it." }, "It will be here as soon as it comes, and you can read on.").joinToString(" "), color = ink.second)
            status?.let {
                Spacer(Modifier.height(4.dp))
                PushOn(graph, it, paused)
            }
        }
        Divider()
    }
}

/** On top of the lower end of a page of which only a part is there. */
@Composable
fun BrokenPageNote(page: Page) {
    val (title, more) = words(page.note.trouble ?: return, page.number)
    Row(
        Modifier.fillMaxWidth().background(ink.ground.copy(alpha = 0.92f)).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NeedsYouMark(description = null)
        Column {
            Text(if (page.note.trouble == PageTrouble.DAMAGED) "Page ${page.number} may not be whole" else title, Type.strong)
            Text(more, Type.small, ink.second)
        }
    }
}

/** Between two chapters that flow into each other. */
@Composable
fun ChapterDivider(next: Chapter, readyAfter: Int) {
    Row(Modifier.fillMaxWidth().background(ink.ground).heightIn(min = 88.dp).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val words = when (next.state) {
            State.READY -> {
                ReadyMark(description = null)
                if (readyAfter == 0) "Ready" else "Ready, and $readyAfter more after it"
            }
            State.NEW -> {
                WaitingMark(description = null)
                "Its pages are still being checked"
            }
            else -> {
                NeedsYouMark(description = null)
                "Some of its pages are missing or damaged"
            }
        }
        Column(Modifier.weight(1f)) {
            Heading(next.fullTitle(), Type.strong, lines = 2)
            Text(words, Type.small, ink.second)
        }
        Icon(Icons.down, color = ink.third)
    }
}

/** Where the pages end that are here so far. The next one takes its place. */
@Composable
fun ArrivingPanel(graph: Graph, chapter: LoadedChapter, sourceName: String) {
    // The ones at the end can all be here while one before them is late.
    val missing = chapter.pages.firstOrNull { it.isLate }?.number?.takeIf { chapter.pages.size >= chapter.count } ?: (chapter.pages.size + 1)
    Column(Modifier.fillMaxWidth().background(ink.ground).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 32.dp)) {
        Heading(
            if (chapter.pages.isEmpty()) "${chapter.chapter.label()} is on its way" else "Page $missing is on its way",
            Type.screen, modifier = Modifier.padding(bottom = 20.dp), lines = 4,
        )
        Arrival(graph, chapter.chapter, sourceName)
    }
}

/** After the last page of a chapter. */
@Composable
fun EndPanel(
    series: String,
    finished: LoadedChapter,
    next: ChapterRow?,
    readyAfter: Int,
    pulledFar: Boolean,
    canPull: Boolean,
    modifier: Modifier = Modifier,
    onNext: () -> Unit,
    onBack: () -> Unit,
) {
    Column(modifier.fillMaxWidth().background(ink.ground).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 32.dp, bottom = 32.dp)) {
        if (next == null) {
            Text(series, Type.small, ink.second)
            Heading("That was the last chapter you have", Type.screen, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp), lines = 4)
            Text("New ones show up by themselves once they are in the folder you picked.", color = ink.second, modifier = Modifier.padding(bottom = 24.dp))
            Button("Back to the chapters", Modifier.fillMaxWidth(), height = 56.dp, onClick = onBack)
            return@Column
        }
        Text("Next", Type.small, ink.second)
        Heading(next.chapter.fullTitle(), Type.screen, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp), lines = 4)
        Row(Modifier.padding(bottom = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            when (next.chapter.state) {
                State.READY -> {
                    ReadyMark(description = null)
                    Text(if (readyAfter == 0) "Ready" else "Ready, and $readyAfter more after it", color = ink.second)
                }
                State.NEW -> Text("Its pages are still being checked", color = ink.second)
                State.AWAY -> Text("Not on this phone", color = ink.second)
                State.FLAWED -> {
                    NeedsYouMark(description = null)
                    Text("Some of its pages are missing or damaged", color = ink.second)
                }
                State.BROKEN, State.GONE -> {
                    NeedsYouMark(description = null)
                    Text(if (next.chapter.state == State.GONE) "Its file isn’t there any more" else "Its file can’t be read", color = ink.second)
                }
            }
        }
        Button("Read ${next.chapter.lowLabel()}", Modifier.fillMaxWidth(), Icons.play, height = 56.dp, onClick = onNext)
        if (canPull) {
            Column(Modifier.fillMaxWidth().padding(top = 32.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Icon(Icons.up, color = if (pulledFar) ink.ready else ink.third, modifier = Modifier.rotate(if (pulledFar) 180f else 0f))
                Text(if (pulledFar) "Let go to read on" else "Or keep pulling up", Type.small, if (pulledFar) ink.ink else ink.third)
            }
        }
    }
}
