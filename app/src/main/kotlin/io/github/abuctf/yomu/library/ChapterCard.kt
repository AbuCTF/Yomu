package io.github.abuctf.yomu.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.LocalCovers
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.Help
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.dims
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.notHere
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.rememberProgress
import io.github.abuctf.yomu.look.textRoom
import yomu.engine.Status
import yomu.engine.Why

/** How the chapters of a comic look in its list. Without any picture the number is enough. */
enum class Cards(val high: Dp, val wide: Dp, corner: Dp) {
    USUAL(76.dp, 104.dp, 20.dp),

    /** For more than a hundred. */
    MANY(64.dp, 88.dp, 17.dp),
    PLAIN(60.dp, 0.dp, 17.dp);

    val shape = RoundedCornerShape(corner)

    companion object {
        fun of(rows: List<ChapterRow>) = if (rows.none { it.chapter.picture > 0 }) PLAIN else if (rows.size > 100) MANY else USUAL
    }
}

/**
 * One chapter. What is on this phone is lit: a filled card, and its picture in full color. Anything else is only an outline.
 *
 * [waits] is how far its download has come, [waitsFor] what holds it up, and [usual] how large the chapters of this comic are, for one whose size nobody has said.
 * One that [isLost] only needs its folder, and one that [passes] goes again, see [lineWords]. The button at its end gets the chapter, or helps one that is stuck. A list can have its own [line] below the name, and its own [trailing] part.
 *
 * Read aloud the whole row is one stop. A tap [does] what that says, and the buttons and whatever else can be done with it are its [acts].
 */
@Composable
fun ChapterCard(
    row: ChapterRow, cards: Cards, modifier: Modifier = Modifier, waits: Status? = null, isNextUp: Boolean = false, sourceName: String = "", usual: Usual = Usual.NONE,
    picked: Boolean? = null, onGet: (() -> Unit)? = null, onHelp: ((Why) -> Unit)? = null, onHold: (() -> Unit)? = null, line: String? = null, trailing: (@Composable () -> Unit)? = null, does: String? = null,
    acts: (() -> List<Pair<String, () -> Unit>>)? = null, waitsFor: String? = null, isLost: Boolean = false, passes: Boolean = false, onClick: () -> Unit,
) {
    val chapter = row.chapter
    val light = light
    val isHere = chapter.state != State.AWAY && chapter.state != State.NEW && chapter.state != State.GONE && chapter.state != State.BROKEN
    val part = when {
        row.isStarted && waits == null && chapter.state != State.AWAY -> row.readPart()
        waits != null && waits.total > 0 && waits.done > 0 -> waits.done / waits.total.toFloat()
        else -> null
    }
    val isMoving = waits == null || waits.active || waits.why == null
    val large = textRoom != TextRoom.USUAL
    // Large words on a small phone have no room between a picture and the ring to choose it with, so its number takes the place of the picture.
    val isTight = cards != Cards.PLAIN && picked != null && textRoom == TextRoom.LARGE && LocalWindowInfo.current.containerDpSize.width < 360.dp
    // With the largest text the words need all of the row.
    val hasPicture = cards != Cards.PLAIN && textRoom != TextRoom.HUGE && !isTight
    val hasNumber = (cards == Cards.PLAIN || isTight) && textRoom != TextRoom.HUGE
    val words = line ?: lineWords(row, waits, sourceName, isNextUp, usual, isPlain = hasNumber, waitsFor, isLost, passes)
    val why = waits?.why?.takeIf { it.needsYou && !waits.active && picked == null && onHelp != null }
    val help = @Composable { place: Modifier ->
        if (why != null) Box(place.unsaid(acts != null).clip(Shapes.round).clickable(role = Role.Button) { onHelp?.invoke(why) }.heightIn(min = 48.dp).padding(horizontal = 4.dp), Alignment.Center) {
            Box(Modifier.clip(Shapes.round).background(light.button).heightIn(min = 40.dp).padding(horizontal = 14.dp), Alignment.Center) { Text((if (why == Why.SIGN_IN) Help.SIGN_IN else if (why == Why.SOURCE_MISSING) Help.CONNECT else Help.RETRY).words, Type.chip, lines = 1) }
        }
    }
    // Beside a picture or large words there would be no room left to say what is wrong.
    val isBelow = large || hasPicture && LocalWindowInfo.current.containerDpSize.width < 480.dp
    val touch = press(if (isHere) On.ROW else On.LINE, cards.shape)
    // What arrives glides on, and what was read stands where it is.
    val progress = rememberProgress(chapter.id, part ?: 0f, glides = waits != null)
    Row(
        modifier.fillMaxWidth().heightIn(min = if (large && hasPicture || isTight) 116.dp else if (textRoom == TextRoom.HUGE) 96.dp else cards.high).height(IntrinsicSize.Min).clip(cards.shape)
            .then(if (isHere) Modifier.background(light.card) else Modifier)
            .then(
                if (picked != null) Modifier.toggleable(picked, null, touch, role = Role.Checkbox) { onClick() }.semantics { stateDescription = if (picked) "Chosen" else "Not chosen" }
                else Modifier.combinedClickable(null, touch, role = Role.Button, onClickLabel = does, onLongClick = onHold, onLongClickLabel = "Choose this chapter".takeIf { onHold != null }, onClick = onClick)
                    .then(if (acts == null) Modifier else Modifier.semantics { customActions = acts().map { (label, act) -> CustomAccessibilityAction(label) { true.also { act() } } } }),
            )
            .then(if (line != null) Modifier else Modifier.semantics { contentDescription = spokenWords(row, words, waits) })
            .then(if (isHere) Modifier else Modifier.border(light.outline, light.line, cards.shape)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val number = chapter.number ?: chapter.volume
        if (hasNumber) {
            if (number != null) Text(number, Type.number, modifier = Modifier.padding(start = 18.dp).widthIn(min = 42.dp).clearAndSetSemantics { text = AnnotatedString(chapter.label()) }, lines = 1)
        } else if (hasPicture) Box(Modifier.width(if (large || picked != null || LocalWindowInfo.current.containerDpSize.width < 360.dp) 88.dp else cards.wide).fillMaxHeight(), Alignment.Center) {
            val covers = LocalCovers.current
            val picture = if (covers == null || chapter.picture <= 0) null else covers.picture(covers.chapter(chapter.id), chapter.picture)
            if (picture != null) ChapterPicture(picture, isLit = isHere || chapter.state == State.NEW, part.takeIf { waits != null }, Modifier.matchParentSize().alpha(if (row.isRead && isHere) 0.5f else 1f))
            else if (chapter.picture <= 0) {
                if (number != null) Text(number, Type.number, modifier = Modifier.clearAndSetSemantics {}, lines = 1) else Icon(Icons.book)
                if (!isHere) Box(Modifier.align(Alignment.CenterEnd).width(1.dp).fillMaxHeight().background(light.line))
            }
        }
        val from = if (hasNumber && number != null) 0.dp else if (!hasPicture) 18.dp else 14.dp
        Box(Modifier.weight(1f).fillMaxHeight()) { Column(Modifier.align(Alignment.CenterStart).padding(start = from, end = 8.dp, top = 8.dp, bottom = if (part != null) 14.dp else 8.dp), Arrangement.spacedBy(2.dp)) {
            // The number stands beside it already.
            val name = if (hasNumber && number != null) chapter.title else chapter.title ?: chapter.label()
            if (name != null) Text(name, Type.name, lines = if (large) 3 else 2)
            Text(words, Type.small, light.soft, lines = if (large) 4 else if (waits?.why != null) 3 else 2)
            if (isBelow) help(Modifier.offset(x = (-4).dp))
        }
            if (part != null) PlaceLine({ progress.value }, Modifier.align(Alignment.BottomStart).padding(start = from, end = 14.dp, bottom = 6.dp), waits = !isMoving)
        }
        val end = Modifier.fillMaxHeight()
        when {
            picked != null -> Box(end.width(56.dp), Alignment.Center) { PickMark(picked) }
            why != null -> if (!isBelow) help(end.padding(end = 8.dp))
            trailing != null -> trailing()
            chapter.state == State.AWAY && waits == null && onGet != null -> Box(end.width(56.dp).unsaid(acts != null).clickable(role = Role.Button, onClick = onGet), Alignment.Center) { Icon(Icons.download, "Download ${chapter.lowLabel()}") }
        }
    }
}

/** Not a stop of its own when the screen is read aloud, because the row says it already. */
private fun Modifier.unsaid(isSaid: Boolean) = if (isSaid) semantics { hideFromAccessibility() } else this

/** As far as the words beside it say, so that the line and they never say two things. */
private fun ChapterRow.readPart(): Float = readWords()?.let(PAGES::find)?.destructured?.let { (read, all) -> read.toFloat() / all.toFloat() } ?: (part ?: 0.0).toFloat()
private val PAGES = Regex("^(\\d+) of (\\d+) ")

/** "The Dragon’s Tooth. Chapter 14, on this phone". An outline and a line are nothing to hear, so it says in words what they show. */
internal fun spokenWords(row: ChapterRow, line: String, waits: Status? = null): String {
    val label = row.chapter.label()
    val rest = line.removePrefix("$label, ").takeIf { it != label }
    val state = if (waits?.active == true) "arriving" else "not on this phone".takeIf { waits == null && row.chapter.state == State.AWAY && !line.endsWith(it, ignoreCase = true) }
    val which = listOfNotNull(label, state).joinToString(", ")
    return listOfNotNull(row.chapter.title?.takeIf { it != label }, if (rest == null) which else if (rest == line) "$which. $rest" else "$which, $rest").joinToString(". ")
}

/** In full color, or only its light and dark in the color of the page. While it arrives, the color comes in from the left, as far as it is. */
@Composable
private fun ChapterPicture(picture: ImageBitmap, isLit: Boolean, part: Float?, modifier: Modifier) {
    val page = light.page
    if (isLit) return Image(picture, null, modifier.dims(), contentScale = ContentScale.Crop)
    Image(picture, null, modifier.dims(), contentScale = ContentScale.Crop, colorFilter = remember(page) { notHere(page) })
    // The cut is around the darker look, or that would lie on the other picture as well.
    if (part != null) Image(picture, null, modifier.drawWithContent { clipRect(right = size.width * part) { this@drawWithContent.drawContent() } }.dims(), contentScale = ContentScale.Crop)
}
