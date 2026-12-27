package io.github.abuctf.yomu.look

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Around every card about a comic, and drawn over its picture. Two pages can have nearly the same color. */
@Composable
fun Modifier.edge(shape: Shape = Shapes.card) = border(1.dp, Color.White.copy(alpha = edgeOf(LocalStrong.current)), shape)

/** How much of the white is in that edge, and in the one of a card that grows. */
internal fun edgeOf(isStrong: Boolean) = if (isStrong) 0.5f else 0.28f

/** The picture of a comic, or null while it comes. [focus] is what stays in sight when it is cut. One that may not be changed is shown [whole]. [arriving] is how it comes in. */
class Pictured(val picture: ImageBitmap?, val focus: LookAt = LookAt(), val whole: Boolean = false, val arriving: Modifier = Modifier)

/** [x] and [y] go from 0 to 1, from the left and from the top. */
fun focus(x: Float, y: Float): LookAt = LookAt(x, y)

/** The name on a card of another size than the usual one. */
fun cardName(size: Int): TextStyle = Type.card.copy(fontSize = size.sp, lineHeight = 0.93.em)

/**
 * A card about a comic, in the light of that comic: its picture above, that melts into its page, and its [name] and one [line] below.
 * If there is no picture that can be cut ([art] is null), the name takes its place. The name has at most so many [lines], and gets smaller if it needs more.
 */
@Composable
fun ArtCard(name: String, line: String, comic: ComicLight, art: Pictured?, modifier: Modifier = Modifier, size: TextStyle = Type.card, lines: Int = 3, spoken: String? = null, onClick: () -> Unit) = Lit(comic) {
    var words by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val below = with(density) { words.toDp() } + 24.dp
    val fade = remember(density) { { words * 1.35f + with(density) { 64.dp.toPx() } } }
    Box(modifier.clip(Shapes.card).page().edge().clickable(null, press(On.PICTURE, Shapes.card), role = Role.Button, onClick = onClick).grows(name)) {
        val picture = art?.picture
        // It stands on the name like a book on a shelf.
        if (picture != null && art.whole) Image(picture, null, Modifier.matchParentSize().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = below + 4.dp).growsAlong().then(art.arriving).whole(picture, Alignment.BottomCenter), alignment = Alignment.BottomCenter)
        else if (picture != null) {
            val part = remember(art.focus, picture, fade) { art.focus.over { space -> (if (picture.isWide) space + fade() * 0.14f else space).let { high -> minOf(0.4f * high, high - 1.01f * fade()) } } }
            Image(
                picture, null, Modifier.matchParentSize().growsAlong().then(art.arriving).melts(0f, 0.dp) { fade() * 0.14f to fade() }.shorter { if (picture.isWide) fade() * 0.14f else 0f }.whole(picture, part, ContentScale.Crop),
                alignment = part, contentScale = ContentScale.Crop,
            )
        }
        if (art == null) LoneName(name, Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = below))
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 14.dp, vertical = 12.dp).onSizeChanged { words = it.height }) {
            if (art != null) CardName(name, size, lines = lines)
            // The card doesn't grow with the text, and "1008 chapters" has to fit.
            Text(line, Type.small.upTo(1.4f), light.soft, Modifier.padding(top = if (art != null) 2.dp else 0.dp), lines = 2)
            Spoken(spoken)
        }
    }
}

/** For what was found: the picture stands beside the words and melts toward them. [lines] say who made it and how much there is, and [corner] is for a button. What a tap [does] is only read aloud. */
@Composable
fun SideCard(name: String, lines: List<String>, comic: ComicLight, art: Pictured?, modifier: Modifier = Modifier, corner: (@Composable () -> Unit)? = null, spoken: String? = null, does: String? = null, onClick: () -> Unit) = Lit(comic) {
    // With large text the words need more of the room.
    val wide = if (textRoom == TextRoom.USUAL) 124.dp else 92.dp
    Box(modifier.fillMaxWidth().heightIn(min = 168.dp).clip(Shapes.card).page().edge().clickable(null, press(On.PICTURE, Shapes.card), role = Role.Button, onClickLabel = does, onClick = onClick).grows(name)) {
        val picture = art?.picture
        if (picture != null) Box(Modifier.matchParentSize()) {
            if (art.whole) Image(picture, null, Modifier.width(wide).fillMaxHeight().padding(start = 14.dp, top = 14.dp, bottom = 14.dp).growsAlong().then(art.arriving).whole(picture, Alignment.CenterStart), alignment = Alignment.CenterStart)
            else Image(picture, null, Modifier.width(wide).fillMaxHeight().growsAlong().then(art.arriving).meltsToEnd().whole(picture, art.focus, ContentScale.Crop), alignment = art.focus, contentScale = ContentScale.Crop)
        }
        // Only a button in the corner needs the room below them.
        Column(Modifier.align(if (corner == null) Alignment.CenterStart else Alignment.TopStart).padding(start = if (art == null) 14.dp else wide + 10.dp, end = 14.dp, top = if (art == null || corner == null) 12.dp else 20.dp, bottom = 12.dp)) {
            if (art == null) LoneName(name, Modifier.fillMaxWidth().height(88.dp))
            else CardName(name, cardName(30), Modifier.padding(bottom = 6.dp))
            // Not below the button.
            for (line in lines) Text(line, Type.small, light.soft, Modifier.padding(end = if (corner != null) 56.dp else 0.dp), lines = 4)
            Spoken(spoken)
        }
        if (corner != null) Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) { corner() }
    }
}

/** A name in the place of a picture that isn't there, or that nothing may be cut out of. */
@Composable
fun LoneName(name: String, modifier: Modifier = Modifier) = FittedText(name, modifier, NAMES_ALONE, color = light.lamp, small = light.text)

/** What everybody else can see, for those who have the card read aloud. Something without a size is left out of that. */
@Composable
internal fun Spoken(words: String?) {
    if (words != null) Spacer(Modifier.size(1.dp).semantics { text = AnnotatedString(words) })
}

/** For a popular title, whose cover nobody may show: only its name, on the color of its poster, and where to read it. */
@Composable
fun Poster(name: String, line: String?, modifier: Modifier = Modifier, side: Dp = 14.dp, onClick: () -> Unit) {
    val (ground, front) = ComicLight.tileOf(name)
    var words by remember { mutableIntStateOf(0) }
    Box(modifier.clip(Shapes.card).background(Color(ground)).edge().clickable(null, press(On.PICTURE, Shapes.card), role = Role.Button, onClick = onClick).grows(name, ground = Color(ground))) {
        FittedText(name, Modifier.fillMaxSize().padding(start = side, end = side, top = 10.dp, bottom = if (line == null) 10.dp else with(LocalDensity.current) { words.toDp() }), NAMES, color = Color(front))
        // Half of a site's name says nothing. So on a narrow tile it gets smaller until all of it is there.
        if (line != null) BasicText(
            line, Modifier.align(Alignment.BottomStart).onSizeChanged { words = it.height }.padding(start = side, end = side, top = 5.dp, bottom = 11.dp).clearAndSetSemantics {}, Type.chip.now().copy(color = Color(front)),
            overflow = TextOverflow.Ellipsis, maxLines = 1, autoSize = with(LocalDensity.current) { TextAutoSize.StepBased(minOf(9.dp.toSp().value, Type.chip.fontSize.value).sp, Type.chip.fontSize, 0.5.sp) },
        )
        Spoken(listOfNotNull(line?.let { "on $it" }, "A tap shows where to read it").joinToString(". "))
    }
}

private val NAMES = listOf(96, 84, 72, 64, 56, 50, 44, 40, 36, 32, 28, 25, 22)
internal val NAMES_ALONE = NAMES.drop(1)
