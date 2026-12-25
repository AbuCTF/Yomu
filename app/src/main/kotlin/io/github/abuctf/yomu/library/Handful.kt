package io.github.abuctf.yomu.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.light
import yomu.comic.NumberOrder

/** With this one, or without it if it was there. */
internal fun Set<Long>.turned(row: ChapterRow) = if (row.chapter.id in this) this - row.chapter.id else this + row.chapter.id

/** The chapters that somebody has picked out of the list, and what can be done with all of them at once. */
class Handful(all: List<ChapterRow>, picked: Set<Long>, usual: Usual = Usual.NONE, isComing: (ChapterRow) -> Boolean) {
    val rows = all.filter { it.chapter.id in picked }
    private val downloads = rows.filter { it.chapter.kind == Kind.DOWNLOAD }
    val coming = downloads.filter(isComing)
    val away = downloads.filter { it.chapter.state == State.AWAY && !isComing(it) }
    val here = downloads.filter { it.chapter.state != State.AWAY }
    val isRead = rows.isNotEmpty() && rows.all { it.isRead }

    /** How much the first button would fetch or make room for: "36 MB", or "about 36 MB" if a part of that is a guess. Null if nobody knows. */
    val size: String? = away.ifEmpty { here }.map { it.chapter }.let { some ->
        val sum = some.sumOf { if (it.bytes > 0) it.bytes else usual.of(it) }
        if (sum == 0L) null else if (some.all { it.bytes > 0 }) sizeWords(sum) else "about ${sizeWords(sum)}"
    }

    /** What is left out between the first and the last one. With nothing between them, the unread ones before them: so everything up to a chapter is two taps away. */
    val gap: List<ChapterRow>
    val gapWords: String

    init {
        val first = all.indexOfFirst { it.chapter.id in picked }
        val between = if (first < 0) emptyList() else (first..all.indexOfLast { it.chapter.id in picked }).filter { all[it].chapter.id !in picked }
        val left = between.ifEmpty { (0 until first).filter { !all[it].isRead } }
        gap = left.map(all::get)
        val run = gap.map { it.chapter }
        val isOneRun = run.isNotEmpty() && left.last() - left.first() == left.size - 1
        val goesUp = run.zipWithNext().all { (a, b) -> a.number != null && b.number != null && NumberOrder.compare(a.number, b.number) < 0 }
        gapWords = "Also pick " + when {
            isOneRun && run.size == 1 -> run.single().lowLabel()
            isOneRun && goesUp -> "${run.first().number} to ${run.last().number}"
            isOneRun && run.all { it.number == null && it.volume != null } -> "volume ${run.first().volume} to ${run.last().volume}"
            else -> "the ${left.size} ${if (between.isEmpty()) "before" else "between"}"
        }
    }
}

/** In place of the bar at the top. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PickedBar(some: Handful, onFill: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp), Arrangement.SpaceBetween, Arrangement.Center) {
        Row(Modifier.heightIn(min = 56.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            IconButton(Icons.close, "Stop choosing", onClick = onClose)
            val words = if (some.rows.isEmpty()) "Tap the chapters you want" else listOfNotNull("${some.rows.size} chosen", some.size).joinToString(", ")
            Text(words, Type.strong, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (some.gap.isNotEmpty()) Box(Modifier.heightIn(min = 56.dp).padding(start = 12.dp), Alignment.Center) { Button(some.gapWords, kind = ButtonKind.QUIET, height = 48.dp, side = 16.dp, onClick = onFill) }
    }
}

/** At the bottom: get what isn't here, or take away what is, or so many whose files are [gone] for good. Nothing can be marked in a comic that isn't in the library yet. */
@Composable
fun PickedButtons(some: Handful, bottom: Dp, onGet: () -> Unit, onRemove: () -> Unit = {}, onRead: ((Boolean) -> Unit)? = null, onMore: (() -> Unit)? = null, gone: Int = 0, onTakeOut: () -> Unit = {}, modifier: Modifier = Modifier) {
    val edge = LocalLowerEdge.current
    val density = LocalDensity.current
    DisposableEffect(edge) { onDispose { edge.height = 0.dp } }
    Box(modifier.fillMaxWidth().onSizeChanged { edge.height = with(density) { it.height.toDp() } - bottom }) {
        val room = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp + bottom)
        val buttons = @Composable { one: Modifier ->
            val going = some.here.size + some.coming.size
            // Beside the third button there is no room for it.
            fun sign(icon: ImageVector) = icon.takeIf { some.rows.size > 1 }
            if (some.away.isNotEmpty()) Button("Download ${some.away.size}", one, sign(Icons.download), side = 12.dp, onClick = onGet)
            else if (some.here.isNotEmpty()) Button("Remove $going", one, sign(Icons.bin), ButtonKind.WHITE, side = 12.dp, onClick = onRemove)
            else if (some.coming.isNotEmpty()) Button("Don’t download $going", one, sign(Icons.close), ButtonKind.WHITE, side = 12.dp, onClick = onRemove)
            else if (gone > 0) Button("Take out $gone", one, sign(Icons.takeOut), ButtonKind.WHITE, side = 12.dp, onClick = onTakeOut)
            if (onRead != null) Button(if (some.isRead) "Mark as not read" else "Mark as read", one, kind = ButtonKind.QUIET, side = 12.dp) { onRead(!some.isRead) }
            if (some.rows.size == 1 && onMore != null) RoundButton(Icons.more, "More about this chapter", size = 56.dp, onClick = onMore)
        }
        if (LocalDensity.current.fontScale > 1.3f) Column(room, Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
        else Row(room, Arrangement.spacedBy(8.dp)) { buttons(Modifier.weight(1f)) }
    }
}

/** An empty ring, or a full one in the color of the lamp with a check in it. The row around it says which. */
@Composable
fun PickMark(on: Boolean, modifier: Modifier = Modifier) {
    val full = light.lamp
    val check = light.onLamp
    val ring = light.line
    Canvas(modifier.size(28.dp)) {
        val u = size.width / 24
        if (!on) return@Canvas drawCircle(ring, 10 * u, style = Stroke(1.5.dp.toPx()))
        drawCircle(full, 11 * u)
        drawLine(check, Offset(7.6f * u, 12.3f * u), Offset(10.6f * u, 15.3f * u), 2f * u, StrokeCap.Round)
        drawLine(check, Offset(10.6f * u, 15.3f * u), Offset(16.4f * u, 9f * u), 2f * u, StrokeCap.Round)
    }
}
