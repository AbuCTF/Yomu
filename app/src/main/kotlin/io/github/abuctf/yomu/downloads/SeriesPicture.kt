package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.look.InkColors
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.upTo

/** What a chapter is in the picture of its series. */
enum class Mark(val words: String) { READ("Read"), HERE("On this phone"), COMING("On its way"), CHOSEN("Chosen"), GOES("Goes"), STAYS("Stays"), AWAY("Not here") }

/**
 * Every chapter of a series at one glance: a tile for each of up to 60, a bar for each of up to 400, and then a bar for ten.
 * [numbers] are only written on the tiles.
 */
@Composable
fun SeriesPicture(marks: List<Mark>, numbers: List<String?>, modifier: Modifier = Modifier) {
    val each = if (marks.size > 400) 10 else 1
    val hasTiles = marks.size <= 60
    val shown = if (each == 1) marks else marks.chunked(each, ::most)
    val colors = ink
    val measurer = rememberTextMeasurer(64)
    val style = Type.chip.upTo(1.3f)
    val said = Mark.entries.mapNotNull { mark -> marks.count { it == mark }.takeIf { it > 0 }?.let { "$it ${mark.words.lowercase()}" } }.joinToString(", ")
    Column(modifier.clearAndSetSemantics { contentDescription = said }, Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = if (hasTiles) 4.dp else 2.dp
            val across = if (hasTiles) 10 * (if (maxWidth >= 560.dp) 2 else 1) else ((maxWidth + gap) / 10.9.dp).toInt().coerceAtLeast(1)
            val high = if (hasTiles) 34.dp else 14.dp
            val rows = (shown.size + across - 1) / across
            Canvas(Modifier.fillMaxWidth().height((high + gap) * rows - gap)) {
                val space = gap.toPx()
                val wide = (size.width + space) / across - space
                shown.forEachIndexed { i, mark ->
                    val at = Offset((i % across) * (wide + space), (i / across) * (high.toPx() + space))
                    draw(mark, at, Size(wide, high.toPx()), colors)
                    val number = numbers.getOrNull(i)?.takeIf { hasTiles } ?: return@forEachIndexed
                    val words = measurer.measure(number, style.copy(color = colors.on(mark)), maxLines = 1)
                    if (words.size.width <= wide) drawText(words, topLeft = at + Offset((wide - words.size.width) / 2, (high.toPx() - words.size.height) / 2))
                }
            }
        }
        // The numbers say it well enough on their own, as long as there are only a few.
        if (!hasTiles || Mark.GOES in marks) FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (mark in Mark.entries) if (mark != Mark.AWAY && mark in marks) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(12.dp)) { draw(mark, Offset.Zero, size, colors) }
                Text(mark.words, Type.small, ink.second)
            }
        }
    }
}

/** What stands for ten chapters: whatever was chosen shows, and otherwise what most of them are. */
private fun most(marks: List<Mark>): Mark = Mark.CHOSEN.takeIf { it in marks } ?: Mark.GOES.takeIf { it in marks } ?: marks.groupingBy { it }.eachCount().maxBy { it.value }.key

private fun InkColors.on(mark: Mark) = when (mark) {
    Mark.CHOSEN -> onInk
    Mark.HERE, Mark.STAYS -> ground
    Mark.READ -> third
    Mark.GOES -> needsYou
    Mark.AWAY, Mark.COMING -> second
}

internal fun DrawScope.draw(mark: Mark, at: Offset, size: Size, colors: InkColors) {
    val line = 1.dp.toPx()
    fun frame(color: androidx.compose.ui.graphics.Color) = drawRect(color, at + Offset(line / 2, line / 2), Size(size.width - line, size.height - line), style = Stroke(line))
    when (mark) {
        Mark.CHOSEN -> drawRect(colors.ink, at, size)
        Mark.HERE, Mark.STAYS -> drawRect(colors.third, at, size)
        Mark.READ -> drawRect(colors.pressed, at, size)
        Mark.AWAY -> frame(colors.read)
        Mark.COMING -> {
            drawRect(colors.read, at + Offset(0f, size.height * 0.7f), Size(size.width, size.height * 0.3f))
            frame(colors.read)
        }
        Mark.GOES -> {
            frame(colors.needsYou)
            drawLine(colors.needsYou, at + Offset(line, line), at + Offset(size.width - line, size.height - line), line)
        }
    }
}
