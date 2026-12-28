package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Shot
import io.github.abuctf.yomu.data.smallPictures
import io.github.abuctf.yomu.look.DIMS
import io.github.abuctf.yomu.look.Light
import io.github.abuctf.yomu.look.LocalDim
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.upTo

/** What a chapter is in the picture of its series. */
enum class Mark(val words: String) { READ("Read"), HERE("On this phone"), COMING("On its way"), CHOSEN("Chosen"), GOES("Goes"), STAYS("Stays"), AWAY("Not here") }

/**
 * Every chapter of a series at one glance: a tile for each of up to 60, a bar for each of up to 400, and then a square for ten.
 * [numbers] are only written on the tiles, and only there one that is here shows its picture. A [tile] can be lower where there is little room, see [tileFor].
 */
@Composable
fun SeriesPicture(marks: List<Mark>, numbers: List<String?>, modifier: Modifier = Modifier, shots: List<Shot?> = emptyList(), tile: Dp = TILES.first()) {
    val each = if (marks.size > 400) 10 else 1
    val hasTiles = marks.size <= 60
    val shown = if (each == 1) marks else marks.chunked(each, ::most)
    val pictures = smallPictures(if (hasTiles) shots else emptyList())
    val light = light
    val dark = if (LocalDim.current) DIMS else 0f
    val measurer = rememberTextMeasurer(64)
    val style = Type.tile.upTo(1.3f)
    val said = remember(marks, numbers) { saidRanges(marks, numbers) }
    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = said }, Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val gap = if (hasTiles) 4.dp else 2.dp
            val across = across(marks.size, maxWidth)
            val high = if (hasTiles) tile else 14.dp
            val rows = (shown.size + across - 1) / across
            Canvas(Modifier.fillMaxWidth().height((high + gap) * rows - gap)) {
                val space = gap.toPx()
                val wide = (size.width + space) / across - space
                val corner = (if (hasTiles) 8.dp else 3.dp).toPx()
                shown.forEachIndexed { i, mark ->
                    val at = Offset((i % across) * (wide + space), (i / across) * (high.toPx() + space))
                    val tile = Size(wide, high.toPx())
                    val picture = shots.getOrNull(i)?.takeIf { mark == Mark.HERE || mark == Mark.STAYS }?.let(pictures::get)
                    if (picture != null) return@forEachIndexed draw(picture, at, tile, corner, dark)
                    draw(mark, at, tile, corner, light)
                    if (!hasTiles && mark == Mark.CHOSEN) dot(at, tile, light)
                    val number = numbers.getOrNull(i)?.takeIf { hasTiles } ?: return@forEachIndexed
                    val words = measurer.measure(number, style.copy(color = light.on(mark)), maxLines = 1)
                    if (words.size.width <= wide) drawText(words, topLeft = at + Offset((wide - words.size.width) / 2, (high.toPx() - words.size.height) / 2))
                }
            }
        }
        // The numbers say it well enough on their own as long as there are only a few, and so do the pictures of those that stay.
        if (!hasTiles || Mark.GOES in marks && shots.none { it != null }) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                for (mark in Mark.entries) if (mark != Mark.AWAY && mark in shown) Legend(mark, light, hasDot = !hasTiles)
            }
            if (each > 1) Text("Each square is $each chapters", Type.small, light.soft, align = TextAlign.Center)
        }
    }
}

/** From the usual height of a tile down to where its number still has air around it. */
private val TILES = listOf(32.dp, 28.dp, 24.dp)

/** How many tiles, bars or squares stand beside each other if the picture of so many chapters is this [wide]. */
private fun across(count: Int, wide: Dp): Int =
    if (count <= 60) 10 * (if (wide >= 560.dp) 2 else 1) else (if (count > 400) 22 else 31).let { maxOf(it, (it * (wide / 340.dp)).toInt()) }

/** How high a tile can be if the picture of so many chapters has this [room] and is this [wide], or null if it doesn't fit at all. */
internal fun tileFor(count: Int, room: Dp, wide: Dp): Dp? {
    val each = if (count > 400) 10 else 1
    val across = across(count, wide)
    val rows = ((count + each - 1) / each + across - 1) / across
    // Below bars and squares it says what their colors mean.
    return if (count <= 60) TILES.firstOrNull { (it + 4.dp) * rows - 4.dp <= room } else TILES.first().takeIf { 16.dp * rows + (if (each > 1) 48.dp else 28.dp) <= room }
}

/** The same for somebody who doesn't see it: "186 chapters. Read, 1 to 31. On this phone, 32 to 56. Not here, 57 to 186." What lies in many pieces is only counted. */
internal fun saidRanges(marks: List<Mark>, numbers: List<String?>): String {
    fun name(i: Int) = numbers.getOrNull(i) ?: "${i + 1}"
    return (listOf(countWords(marks.size, "chapter")) + Mark.entries.mapNotNull { mark ->
        val runs = ArrayList<IntRange>()
        marks.forEachIndexed { i, now -> if (now == mark) if (runs.lastOrNull()?.last == i - 1) runs[runs.lastIndex] = runs.last().first..i else runs += i..i }
        val parts = runs.map { if (it.first == it.last) name(it.first) else "${name(it.first)} to ${name(it.last)}" }
        when (parts.size) {
            0 -> null
            1 -> "${mark.words}, ${parts.single()}"
            in 2..3 -> "${mark.words}, ${parts.dropLast(1).joinToString(", ")} and ${parts.last()}"
            else -> "${mark.words}, ${countWords(runs.sumOf { it.count() }, "chapter")} between ${name(runs.first().first)} and ${name(runs.last().last)}"
        }
    }).joinToString(". ", postfix = ".")
}

@Composable
private fun Legend(mark: Mark, light: Light, hasDot: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(12.dp)) {
        draw(mark, Offset.Zero, size, 3.dp.toPx(), light)
        if (hasDot && mark == Mark.CHOSEN) dot(Offset.Zero, size, light)
    }
    Text(mark.words, Type.small, light.soft)
}

/** What stands for ten chapters: the first of these that one of them is. */
private fun most(marks: List<Mark>): Mark = listOf(Mark.CHOSEN, Mark.GOES, Mark.HERE, Mark.STAYS, Mark.COMING, Mark.READ).firstOrNull { it in marks } ?: Mark.AWAY

/** In a black and white comic the lamp is nearly white, and so is a chapter that is here. */
private fun DrawScope.dot(at: Offset, size: Size, light: Light) = drawCircle(light.onLamp, 2.dp.toPx(), at + Offset(size.width / 2, size.height / 2))

private fun Light.on(mark: Mark) = when (mark) {
    Mark.CHOSEN -> onLamp
    Mark.HERE, Mark.STAYS -> onWhite
    // The line through one that goes is white.
    Mark.READ, Mark.GOES -> soft
    Mark.AWAY, Mark.COMING -> text
}

private fun DrawScope.draw(mark: Mark, at: Offset, size: Size, corner: Float, light: Light) {
    fun fill(color: Color) = drawRoundRect(color, at, size, CornerRadius(corner))
    fun frame(color: Color, line: Float) =
        drawRoundRect(color, at + Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(corner - line / 2), style = Stroke(line))
    val thin = 1.2.dp.toPx()
    when (mark) {
        Mark.CHOSEN -> fill(light.lamp)
        Mark.HERE, Mark.STAYS -> {
            fill(light.text.copy(alpha = 0.5f))
            frame(light.line, thin)
        }
        Mark.READ -> {
            fill(light.button)
            frame(light.line, thin)
        }
        Mark.AWAY -> frame(light.line, thin)
        Mark.COMING -> {
            clipPath(rounded(at, size, corner)) { drawRect(light.line, at + Offset(0f, size.height * 0.7f), Size(size.width, size.height * 0.3f)) }
            frame(light.line, thin)
        }
        Mark.GOES -> clipPath(rounded(at, size, corner)) {
            drawLine(light.text, at, at + Offset(size.width, size.height), thin)
            frame(light.text, 1.5.dp.toPx())
        }
    }
}

/** The middle of the picture, as much of it as fits, and so much [dark] over it. */
private fun DrawScope.draw(picture: ImageBitmap, at: Offset, size: Size, corner: Float, dark: Float) {
    val part = minOf(picture.width / size.width, picture.height / size.height)
    val (wide, high) = (size.width * part).toInt() to (size.height * part).toInt()
    clipPath(rounded(at, size, corner)) {
        drawImage(
            picture, IntOffset((picture.width - wide) / 2, (picture.height - high) / 2), IntSize(wide, high),
            IntOffset(at.x.toInt(), at.y.toInt()), IntSize(size.width.toInt() + 1, size.height.toInt() + 1),
        )
        if (dark > 0f) drawRect(Color.Black, at, size, alpha = dark)
    }
}

private fun rounded(at: Offset, size: Size, corner: Float) = Path().apply { addRoundRect(RoundRect(at.x, at.y, at.x + size.width, at.y + size.height, CornerRadius(corner))) }
