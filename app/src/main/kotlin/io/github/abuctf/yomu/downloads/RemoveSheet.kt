package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.shot
import io.github.abuctf.yomu.data.unread
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.light

enum class Going { READ, LATER, EVERYTHING }

/** One way to make room, and the chapters that go with it. Those in [coming] are still on their way, and leave the line. Those that are [aside] would have come later, and don't any more. */
class Removal(val going: Going, val rows: List<ChapterRow>, val coming: List<ChapterRow> = emptyList(), val aside: List<ChapterRow> = emptyList()) {
    val bytes: Long get() = rows.sumOf { it.chapter.bytes }

    companion object {
        /** So many of the next ones stay with [Going.LATER]. */
        const val STAY = 10

        /** Every way that takes something else than the others. Only what Yomu has downloaded can go. */
        fun of(rows: List<ChapterRow>, isComing: (ChapterRow) -> Boolean = { false }): List<Removal> {
            val here = rows.filter { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state != State.AWAY }
            val next = rows.unread().take(STAY).mapTo(HashSet()) { it.chapter.id }
            // The one that somebody is in the middle of can be somewhere else.
            rows.next()?.let { next += it.chapter.id }
            val read = here.filter { it.isRead }
            val later = here.filter { it.chapter.id !in next }
            val (coming, others) = rows.filter { it.chapter.state == State.AWAY }.partition(isComing)
            val aside = others.filter { it.isAside }
            return buildList {
                if (read.isNotEmpty()) add(Removal(Going.READ, read))
                if (later.size > read.size && later.size < here.size) add(Removal(Going.LATER, later, coming.filter { it.chapter.id !in next }, aside.filter { it.chapter.id !in next && it.chapter.aside != Chapter.NEW }))
                if (here.size > read.size || here.isNotEmpty() && (coming.isNotEmpty() || aside.isNotEmpty())) add(Removal(Going.EVERYTHING, here, coming, aside))
            }
        }
    }
}

/** "Remove from this phone": what goes, how much room that makes, and what stays. [staysAhead] says that chapters come by themselves, which ends with all of them. [name] is for where the screen behind it shows more than one comic. */
@Composable
fun RemovePage(rows: List<ChapterRow>, coming: Set<Long>, staysAhead: Boolean, at: Going?, onChoose: (Going) -> Unit, onRemove: (Removal) -> Unit, onClose: () -> Unit, name: String? = null) {
    @Suppress("NAME_SHADOWING") val rows = held(rows)
    @Suppress("NAME_SHADOWING") val coming = held(coming)
    @Suppress("NAME_SHADOWING") val staysAhead = held(staysAhead)
    val ways = remember(rows, coming) { Removal.of(rows) { it.chapter.id in coming } }
    // The last one can go somewhere else while this is open.
    val way = ways.firstOrNull { it.going == at } ?: ways.firstOrNull() ?: return SideEffect(onClose)
    val items = remember(rows) { rows.map { it.item() } }
    val goes = (way.rows + way.coming + way.aside).mapTo(HashSet()) { it.chapter.id }
    val scroll = rememberScrollState()
    run {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f, fill = false).edges(scroll).verticalScroll(scroll).padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
                Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                    Heading("Remove from this phone", modifier = Modifier.fillMaxWidth(), align = TextAlign.Center)
                    if (name != null) Text(name, Type.small, light.soft, Modifier.fillMaxWidth(), lines = 2, align = TextAlign.Center)
                }
                Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
                    for (one in ways) {
                        val ids = one.rows.mapTo(HashSet()) { it.chapter.id }
                        // What isn't here doesn't go, and doesn't interrupt anything.
                        val here = if (one.going == Going.EVERYTHING) countWords(one.rows.size, "chapter") else spanWords(items, rows.indices.filter { rows[it].chapter.id in ids }) { !it.here }
                        val more = listOfNotNull(
                            one.coming.size.let { if (it == 0) null else if (it == 1) "one that is on its way" else "$it that are on their way" },
                            one.aside.size.let { if (it == 0) null else if (it == 1) "one that waits" else "$it that wait" },
                        )
                        val all = if (more.isEmpty()) here else "$here, and ${more.joinToString(" and ")}"
                        val span = if (one.going == Going.EVERYTHING) "$all. The comic stays in your library${if (staysAhead) ", and nothing comes by itself" else ""}." else all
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
                    shots = remember(rows) { rows.map { it.chapter.shot() } },
                )
            }
            Text("You can undo this for 10 seconds. Your place is kept.", Type.small, light.soft, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), align = TextAlign.Center)
            Button("Remove ${countWords(way.rows.size, "chapter")}", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp).wrapContentWidth().wide(), kind = ButtonKind.WHITE) { onRemove(way) }
        }
    }
}
