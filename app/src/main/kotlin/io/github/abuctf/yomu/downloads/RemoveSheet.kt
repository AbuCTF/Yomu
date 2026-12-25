package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Sheet

enum class Going { READ, LATER, EVERYTHING }

/** One way to make room, and the chapters that go with it. */
class Removal(val going: Going, val rows: List<ChapterRow>) {
    val bytes: Long get() = rows.sumOf { it.chapter.bytes }

    companion object {
        /** So many of the next ones stay with [Going.LATER]. */
        const val STAY = 10

        /** Every way that takes something else than the others. Only what Yomu has downloaded can go. */
        fun of(rows: List<ChapterRow>): List<Removal> {
            val here = rows.filter { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state != State.AWAY }
            val next = rows.drop(rows.indexOfLast { it.isRead } + 1).take(STAY).mapTo(HashSet()) { it.chapter.id }
            // The one that somebody is in the middle of can be somewhere else.
            rows.next()?.let { next += it.chapter.id }
            val read = here.filter { it.isRead }
            val later = here.filter { it.chapter.id !in next }
            return buildList {
                if (read.isNotEmpty()) add(Removal(Going.READ, read))
                if (later.size > read.size && later.size < here.size) add(Removal(Going.LATER, later))
                if (here.size > read.size) add(Removal(Going.EVERYTHING, here))
            }
        }
    }
}

/** "Remove from this phone": what goes, how much room that makes, and what stays. */
@Composable
fun RemoveSheet(rows: List<ChapterRow>, at: Going?, onChoose: (Going) -> Unit, onRemove: (Removal) -> Unit, onClose: () -> Unit) {
    val ways = remember(rows) { Removal.of(rows) }
    // The last one can go somewhere else while this is open.
    val way = ways.firstOrNull { it.going == at } ?: ways.firstOrNull() ?: return onClose()
    val items = remember(rows) { rows.map { it.item() } }
    val goes = remember(way) { way.rows.mapTo(HashSet()) { it.chapter.id } }
    val scroll = rememberScrollState()
    Sheet(onClose) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                Heading("Remove from this phone", Type.section)
                Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
                    for (one in ways) {
                        val ids = one.rows.mapTo(HashSet()) { it.chapter.id }
                        val span = if (one.going == Going.EVERYTHING) "${countWords(one.rows.size, "chapter")}. The comic stays in your library"
                        // What isn't here doesn't go, and doesn't interrupt anything.
                        else spanWords(items, rows.indices.filter { rows[it].chapter.id in ids }) { !it.here }
                        Option(
                            when (one.going) {
                                Going.READ -> "What I’ve read"
                                Going.LATER -> "All but the next ${Removal.STAY}"
                                Going.EVERYTHING -> "Everything"
                            },
                            span, chosen = one.going == way.going, value = sizeWords(one.bytes),
                        ) { onChoose(one.going) }
                    }
                }
                if (LocalWindowInfo.current.containerDpSize.height >= 700.dp) SeriesPicture(
                    rows.map { if (it.chapter.id in goes) Mark.GOES else if (it.chapter.state != State.AWAY) Mark.STAYS else Mark.AWAY }, rows.map { it.chapter.number },
                )
            }
            if (scroll.canScrollForward) Divider()
            Text("You can undo this for 10 seconds. Your place is kept.", Type.small, ink.second, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), align = TextAlign.Center)
            Button("Remove ${countWords(way.rows.size, "chapter")}", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp), kind = ButtonKind.QUIET, height = 56.dp) { onRemove(way) }
        }
    }
}
