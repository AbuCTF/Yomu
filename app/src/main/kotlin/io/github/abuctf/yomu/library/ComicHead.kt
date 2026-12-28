package io.github.abuctf.yomu.library

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Melting
import io.github.abuctf.yomu.look.Middle
import io.github.abuctf.yomu.look.NAME_SIZES
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.dims
import io.github.abuctf.yomu.look.growsAlong
import io.github.abuctf.yomu.look.higherBy
import io.github.abuctf.yomu.look.isLow
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.pictureHeight
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.together
import io.github.abuctf.yomu.look.whole
import io.github.abuctf.yomu.search.MatureNote
import io.github.abuctf.yomu.search.show
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** What a comic has for the top of its page. [picture] is null while it loads. [shape] is its width by its height, if that is known before. [focus] is what stays in sight of a scene. */
@Immutable
data class Art(val kind: Kind, val picture: ImageBitmap? = null, val shape: Float? = null, val focus: LookAt = LookAt()) {
    enum class Kind {
        /** Something large, that can stand behind the name. */
        SCENE,

        /** A cover and nothing else. */
        COVER,

        /** A cover that may not be changed. It stands alone, and nothing is on it. */
        WHOLE,

        /** Its name takes the place. */
        NONE,
    }
}

/** What is known about a comic, for the lines below its name. */
@Immutable
data class About(
    val title: String,
    val authors: String,
    /** How many chapters there are, and which of them are here. */
    val facts: String,
    val licenseUrl: String? = null,
    /** Two sentences, for somebody who hasn't begun with it. */
    val words: String? = null,
    val isMature: Boolean = false,
    val artist: String? = null,
    val publisher: String? = null,
    val status: String? = null,
    val genres: List<String> = emptyList(),
    val otherTitles: List<String> = emptyList(),
    /** Those of the [genres] that lead to more comics. */
    val open: Set<String> = emptySet(),
    /** When its newest chapter came, and what that may mean. */
    val newest: List<String> = emptyList(),
)

/** Where the page of a comic leads to: the comics of a genre, and those that are like it, if there are any. */
@Immutable
class Leads(val onGenre: ((String) -> Unit)? = null, val onSimilar: (() -> Unit)? = null)

/** The sizes for a name that has no picture beside it. */
private val ALONE = listOf(136, 112, 96, 84, 72, 64, 56, 50, 44, 40, 36, 32)

/**
 * The top of a comic's page: its art, that melts into the page, its name, who made it, and what to do next. [top] is what the phone
 * itself needs there. [room] is how high it may be on a tablet, where it has a side of its own, and then it is as high as that.
 */
@Composable
fun ComicHead(art: Art, about: About, isStarted: Boolean, top: Dp, modifier: Modifier = Modifier, room: Dp? = null, onName: (IntRange) -> Unit = {}, leads: Leads = Leads(), buttons: @Composable () -> Unit) {
    // Where the name begins and ends, for what stays at the top when it is gone.
    var self by remember { mutableStateOf<LayoutCoordinates?>(null) }
    @Suppress("NAME_SHADOWING") val modifier = modifier.onPlaced { self = it }
    val watched = Modifier.onPlaced { inner -> self?.takeIf { it.isAttached }?.localPositionOf(inner)?.y?.roundToInt()?.let { onName(it..it + inner.size.height) } }
    val words = @Composable {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Facts(about, Modifier.higher(2.dp))
            // What follows the buttons is there to be read, so all of it begins on one line at the left. On a phone the chapters begin there too.
            // Beside the chapters it is as wide as the two buttons above are apart.
            Column(Modifier.widthIn(max = if (room == null) 400.dp else 480.dp).fillMaxWidth()) {
                Box(Modifier.padding(top = 12.dp)) { buttons() }
                if (about.words != null && !isStarted) Text(about.words, modifier = Modifier.padding(top = 16.dp))
                if (about.isMature) MatureNote(Modifier.padding(top = 12.dp))
                // What looks like a button leads somewhere, and a genre that is only a fact stands with the others.
                val (open, others) = about.genres.partition { leads.onGenre != null && it in about.open }
                if (leads.onSimilar != null || open.isNotEmpty()) Pills(open, leads, Modifier.padding(top = 16.dp))
                Details(about, others, Modifier.padding(top = 12.dp))
            }
        }
    }
    val wide = LocalWindowInfo.current.containerDpSize.width
    // On one line it doesn't have to be the largest.
    val name = @Composable { BigText(about.title, watched.padding(horizontal = 16.dp), if (wide < 340.dp || isLying()) NAME_SIZES.drop(2) else NAME_SIZES, oneLine = if (wide in 340.dp..599.dp) 56 else null) }
    if (room == null && isLying()) return if (art.kind != Art.Kind.NONE) Beside(art, top, modifier, name, words) else Column(modifier.fillMaxWidth()) {
        Spacer(Modifier.height(top + 8.dp))
        // Between the two buttons, and never so high that nothing else is in sight.
        BigText(about.title, watched.padding(start = 72.dp, end = 72.dp, bottom = 6.dp), ALONE.filter { it <= 96 }, color = light.lamp)
        words()
    }
    when (art.kind) {
        Art.Kind.SCENE -> {
            val high = pictureHeight(if (isStarted) 380.dp else 400.dp, low = 250.dp)
            // Beside the chapters the page scrolls if there is much to say, and a face stays in sight.
            OnArt(high, least = maxOf(top + 64.dp, (room ?: 0.dp) * 0.4f), modifier, { Melting(art.picture, high, solid = SOLID, fade = if (room != null) 270.dp else 190.dp, sides = if (room != null) 80.dp else 0.dp, focus = art.focus, words = it) }, name, words, room, fade = if (room != null) 270.dp else 190.dp)
        }
        Art.Kind.COVER -> {
            // On a tablet a part that is twice as large again would be nothing but a few letters.
            val closer = if (room != null) 2.2f else (2.2f * (360.dp / wide)).coerceIn(1f, 2.2f)
            // Beside the chapters it stands between the two round buttons, and where that side is narrow it would touch them.
            val most = if (wide >= 1168.dp) 240.dp else 208.dp
            // On a low tablet it leaves room for the button below, and large text needs more of that.
            val isTight = textRoom != TextRoom.USUAL && isLow()
            val wide = if (room != null) (room * (if (isTight) 0.2f else 0.3f)).coerceIn(if (isTight) 112.dp else 152.dp, most) else 152.dp
            val below = top + 40.dp + wide * 1.5f
            val behind = @Composable { words: () -> Int ->
                Box(contentAlignment = Alignment.TopCenter) {
                    Melting(art.picture, below + 112.dp, Modifier.matchParentSize(), solid = 62.dp, veil = 0.35f, closer = closer, sides = if (room != null) 80.dp else 0.dp, words = words)
                    // One of another shape has its own corners and its own shadow, and stands on the name.
                    val shape = art.picture?.let { it.width / it.height.toFloat() } ?: (2 / 3f)
                    Box(Modifier.padding(top = top + 40.dp).size(wide, wide * 1.5f), Alignment.BottomCenter) {
                        CoverPicture(art.picture, Modifier.aspectRatio(shape, matchHeightConstraintsFirst = shape < 2 / 3f).shadow(24.dp, Shapes.cover).growsAlong(above = true).clip(Shapes.cover), dim = true)
                    }
                }
            }
            // Below the cover, however many lines the name has.
            OnArt(0.dp, least = below + 8.dp, modifier, behind, name, words, under = 48.dp)
        }
        Art.Kind.WHOLE -> {
            val shape = art.shape ?: art.picture?.let { it.width / it.height.toFloat() } ?: (2 / 3f)
            // Beside a high one is room for the two buttons, and a wide one is below them. They never stand on it.
            val isHigh = shape < 0.8f
            val wide = if (room != null) 280.dp else pictureHeight(216.dp, low = 150.dp).coerceAtMost(280.dp)
            Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Layout({ CoverPicture(art.picture, Modifier.growsAlong(above = true)) }, Modifier.padding(horizontal = if (isHigh) 72.dp else 16.dp).padding(top = top + if (isHigh) 8.dp else 68.dp, bottom = 8.dp)) { (picture), limits ->
                    val width = (if (isHigh) wide else wide * 1.5f * minOf(shape, 1.4f)).roundToPx().coerceAtMost(limits.maxWidth)
                    // A page of a strip can be many times as high as it is wide.
                    val high = minOf(width / shape, wide.toPx() * 1.6f)
                    val placed = picture.measure(Constraints.fixed((high * shape).roundToInt(), high.roundToInt()))
                    layout(placed.width, placed.height) { placed.place(0, 0) }
                }
                name()
                words()
            }
        }
        Art.Kind.NONE -> Column(modifier.fillMaxWidth()) {
            Spacer(Modifier.height(top + if (room != null) 160.dp else 88.dp))
            BigText(about.title, watched.padding(start = 16.dp, end = 16.dp, bottom = 6.dp), ALONE, color = light.lamp)
            words()
        }
    }
}

/**
 * For a phone on its side: the art at the left, where it melts into the page on all sides, and beside it the name and what to do next.
 * So all of that is in sight at once, and nothing stands on a face.
 */
@Composable
private fun Beside(art: Art, top: Dp, modifier: Modifier, name: @Composable () -> Unit, words: @Composable () -> Unit, screen: Dp = LocalWindowInfo.current.containerDpSize.height) = Layout({
    Box(propagateMinConstraints = true) {
        val isScene = art.kind == Art.Kind.SCENE
        if (art.kind != Art.Kind.WHOLE) Melting(art.picture, 232.dp, solid = 12.dp, fade = 96.dp, veil = if (isScene) 0f else 0.35f, closer = if (isScene) 1f else 1.6f, sides = 72.dp, focus = if (isScene) art.focus else LookAt())
        // Beside the way back, and never below it.
        if (!isScene) Box(Modifier.padding(start = 72.dp, end = 12.dp, top = top + 12.dp, bottom = 12.dp), Alignment.Center) {
            val shape = art.shape ?: art.picture?.let { it.width / it.height.toFloat() } ?: (2 / 3f)
            val cover = Modifier.heightIn(max = 240.dp).aspectRatio(shape, matchHeightConstraintsFirst = shape < 1f)
            if (art.kind == Art.Kind.COVER) CoverPicture(art.picture, cover.shadow(24.dp, Shapes.cover).growsAlong(above = true).clip(Shapes.cover), dim = true)
            else CoverPicture(art.picture, cover.growsAlong(above = true))
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        name()
        words()
    }
}, modifier.fillMaxWidth()) { (picture, beside), limits ->
    val wide = minOf(limits.maxWidth * 2 / 5, 300.dp.roundToPx())
    // The other button stands at the end.
    val text = beside.measure(limits.copy(minHeight = 0, minWidth = 0, maxWidth = limits.maxWidth - wide - 56.dp.roundToPx()))
    val from = (top + 8.dp).roundToPx()
    val high = maxOf(232.dp.roundToPx(), from + text.height + 8.dp.roundToPx())
    // Beside many words it isn't higher than the screen, or only a part of a face would be left of it.
    val behind = picture.measure(Constraints.fixed(wide, minOf(high, maxOf(screen.roundToPx(), 232.dp.roundToPx()))))
    layout(limits.maxWidth, high) {
        behind.placeRelative(0, 0)
        text.placeRelative(wide, from + (high - from - text.height) / 2)
    }
}

/**
 * The name ends where the small text begins, and that is where only the page is left of the art. A long name goes up into it, but not above [least].
 * With [room] all of it stands at the lower end of that. The art ends [under] the name, and is told how high that is. Usually it needs [fade] to go over into the page, and with a high name it is higher.
 */
@Composable
private fun OnArt(high: Dp, least: Dp, modifier: Modifier, art: @Composable (() -> Int) -> Unit, name: @Composable () -> Unit, words: @Composable () -> Unit, room: Dp? = null, under: Dp = SOLID, fade: Dp? = null) {
    var nameHeight by remember { mutableIntStateOf(0) }
    Layout({ Box(propagateMinConstraints = true) { art { nameHeight } }; Box { name() }; Box { words() } }, modifier.fillMaxWidth()) { (behind, title, rest), limits ->
        val loose = limits.copy(minHeight = 0)
        val name = title.measure(loose)
        nameHeight = name.height
        val below = rest.measure(loose)
        val end = room?.let { it.roundToPx() - 24.dp.roundToPx() - below.height } ?: (high.roundToPx() - under.roundToPx() + (fade?.let { higherBy(it, name.height) } ?: 0f).roundToInt())
        val at = maxOf(end - name.height, least.roundToPx())
        val picture = behind.measure((at + name.height + under.roundToPx()).let { loose.copy(minHeight = it, maxHeight = it) })
        layout(limits.maxWidth, at + name.height + below.height) {
            picture.place(0, 0)
            name.place(0, at)
            below.place(0, at + name.height)
        }
    }
}

/** Closer to what is above it. In a place that is only as high as it asks for, it has that room as well. */
internal fun Modifier.higher(by: Dp) = layout { inner, limits ->
    val placed = inner.measure(if (limits.hasBoundedHeight) limits.copy(maxHeight = limits.maxHeight + by.roundToPx()) else limits)
    layout(placed.width, placed.height - by.roundToPx()) { placed.place(0, -by.roundToPx()) }
}

/** How much of a picture is only the page, at its lower end. */
private val SOLID = 42.dp

/** With [dim] it is as dark in the dimmed look as the card that it comes from. One that may not be changed never is. */
@Composable
private fun CoverPicture(picture: ImageBitmap?, modifier: Modifier, dim: Boolean = false) =
    if (picture != null) Image(picture, null, (if (dim) modifier.dims() else modifier).whole(picture), contentScale = ContentScale.Fit) else Box(modifier)

/** Whether the line with the makers says where it is from instead, because nobody else is known to have made it. */
private val About.isFromThere get() = !publisher.isNullOrBlank() && (authors.isEmpty() && licenseUrl != null || authors.equals(publisher, ignoreCase = true))

/** "By David Revoy, CC BY 4.0", with the way to the license, because it asks for that, and below it how much there is to read. */
@Composable
private fun Facts(about: About, modifier: Modifier) {
    val browser = LocalUriHandler.current
    val url = about.licenseUrl
    fun words(authors: String, artist: String?, license: String, from: String?) = buildAnnotatedString {
        if (about.isFromThere) append("From $from")
        else if (authors.isNotEmpty()) append("By ${peopleWords(authors)}")
        if (!artist.isNullOrBlank() && about.artist != about.authors) {
            if (length > 0) append(", ")
            append("art by $artist")
        }
        if (license.isNotEmpty()) {
            val isFirst = length == 0
            if (!isFirst) append(", ")
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(if (isFirst) license.replaceFirstChar { it.uppercase() } else license) }
        }
    }
    // One without a name would read like somebody else who has made it.
    val license = url?.let(::licenseName)?.let { if (it == "License") "see its license" else it }.orEmpty()
    // Whoever has it read aloud gets the words without what holds them together.
    val said = words(about.authors, about.artist, license, about.publisher)
    Column(modifier.padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // It is lower than a finger needs. Compose takes a tap close to it for one on it, and nothing else is there to be tapped.
        val press = if (url == null) Modifier else Modifier.clip(Shapes.cover).clickable(role = Role.Button, onClickLabel = "Read the license") { browser.show(url) }
        if (said.isNotEmpty()) Box(press.padding(horizontal = 8.dp, vertical = 2.dp), Alignment.Center) {
            Middle(words(about.authors.split(", ").joinToString(", ") { it.asOneName() }, about.artist?.asOneName(), license.inOnePiece(), about.publisher?.asOneName()), Type.small, light.soft, spoken = said)
        }
        // With large text one of them can take more than a line. Then the end of one and the beginning of the next would read as one thing.
        if (about.facts.isNotEmpty()) Middle(AnnotatedString(about.facts.together()), Type.small, light.text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), AnnotatedString(about.facts), apart = textRoom != TextRoom.USUAL)
    }
}

/** What else is known about it, each on a line of its own with its name before it, so that somebody finds it at a glance. With large text the name stands above it. Its [genres] are those that lead nowhere. */
@Composable
private fun Details(about: About, genres: List<String>, modifier: Modifier) {
    // "24 chapters, from Open Shelf" has said it already.
    val from = about.publisher?.takeIf { it.isNotBlank() && !about.isFromThere && "from $it" !in about.facts }
    val all = listOfNotNull(
        // Where it says already what it is from, that is the source.
        from?.let { (if (", from " in about.facts) "Publisher" else "From") to listOf(it) },
        about.status?.takeIf { it.isNotBlank() }?.let { "Status" to listOf(it) },
        about.newest.takeIf { it.isNotEmpty() }?.let { "Newest" to it },
        genres.takeIf { it.isNotEmpty() }?.let { "Genres" to listOf(it.take(6).joinToString(", ")) },
        about.otherTitles.takeIf { it.isNotEmpty() }?.let { "Also known as" to it.take(2) },
    )
    if (all.isEmpty()) return
    val isLarge = textRoom != TextRoom.USUAL
    val wide = (if (about.otherTitles.isEmpty()) 76.dp else 104.dp) * LocalDensity.current.fontScale
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(if (isLarge) 8.dp else 4.dp)) {
        for ((name, values) in all) {
            val what = @Composable { place: Modifier -> Column(place) { for (one in values) Text(one, Type.small, isName = true) } }
            val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            if (isLarge) Column(row) {
                Text(name, Type.small, light.soft)
                what(Modifier)
            } else Row(row) {
                Text(name, Type.small, light.soft, Modifier.width(wide), lines = 1)
                what(Modifier.weight(1f))
            }
        }
    }
}

/** Those of its [genres] that have more comics. Two lines at most, because the chapters are what most people come for. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Pills(genres: List<String>, leads: Leads, modifier: Modifier) = FlowRow(modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(8.dp), maxLines = 2) {
    val shape = Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp, vertical = 6.dp)
    leads.onSimilar?.let { Box(Modifier.clip(Shapes.round).border(light.outline, light.line, Shapes.round).clickable(null, press(On.LINE), role = Role.Button, onClick = it).then(shape), Alignment.Center) { Text("More like this", Type.chip, lines = 1) } }
    for (genre in genres) Box(Modifier.clip(Shapes.round).background(light.button).clickable(null, press(On.DARK), onClickLabel = "Show more of it", role = Role.Button) { leads.onGenre?.invoke(genre) }.then(shape), Alignment.Center) { Text(genre, Type.chip, lines = 1) }
}

/** The one thing to do next, and beside it the way to choose what to download. With large text the first says only what it does. It never becomes another one under a finger, unless that finger has done it: then [atOnce]. */
@Composable
internal fun ComicButtons(next: NextStep, onDo: (Does) -> Unit, onDownload: (() -> Unit)?, atOnce: Boolean = false) {
    var touchedAt by remember { mutableLongStateOf(0L) }
    var shown by remember { mutableStateOf(next) }
    LaunchedEffect(next.words) {
        delay(touchedAt + 1000 - SystemClock.elapsedRealtime())
        shown = next
    }
    // What is done with it is the answer to a tap, and that comes at once.
    val step = if (atOnce || shown.does == Does.GET && next.does == Does.WAIT) next else shown
    val watched = Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).changes.isNotEmpty()) touchedAt = SystemClock.elapsedRealtime() } }
    Row(watched.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Button(if (textRoom == TextRoom.USUAL) step.words else step.short, Modifier.weight(1f), Icons.play.takeIf { step.does == Does.READ }, if (step.does == Does.WAIT) ButtonKind.QUIET else ButtonKind.MAIN, side = 16.dp) { onDo(step.does) }
        if (onDownload != null) RoundButton(Icons.download, "Choose how many chapters to download", size = 56.dp, onClick = onDownload)
    }
}
