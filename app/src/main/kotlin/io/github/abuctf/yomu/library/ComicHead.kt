package io.github.abuctf.yomu.library

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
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
import io.github.abuctf.yomu.look.NAME_SIZES
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.even
import io.github.abuctf.yomu.look.higherBy
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.pictureHeight
import io.github.abuctf.yomu.look.textRoom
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
)

/** The sizes for a name that has no picture beside it. */
private val ALONE = listOf(136, 112, 96, 84, 72, 64, 56, 50, 44, 40, 36, 32)

/**
 * The top of a comic's page: its art, that melts into the page, its name, who made it, and what to do next. [top] is what the phone
 * itself needs there. [room] is how high it may be on a tablet, where it has a side of its own, and then it is as high as that.
 */
@Composable
fun ComicHead(art: Art, about: About, isStarted: Boolean, top: Dp, modifier: Modifier = Modifier, room: Dp? = null, onName: (IntRange) -> Unit = {}, buttons: @Composable () -> Unit) {
    // Where the name begins and ends, for what stays at the top when it is gone.
    var self by remember { mutableStateOf<LayoutCoordinates?>(null) }
    @Suppress("NAME_SHADOWING") val modifier = modifier.onPlaced { self = it }
    val watched = Modifier.onPlaced { inner -> self?.takeIf { it.isAttached }?.localPositionOf(inner)?.y?.roundToInt()?.let { onName(it..it + inner.size.height) } }
    val words = @Composable {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Facts(about, Modifier.higher(2.dp))
            Box(Modifier.padding(top = 12.dp).widthIn(max = 440.dp)) { buttons() }
            if (about.words != null && !isStarted) Text(about.words, Type.body.even, modifier = Modifier.widthIn(max = 480.dp).padding(start = 12.dp, end = 12.dp, top = 16.dp), align = TextAlign.Center)
            if (about.isMature) MatureNote(Modifier.padding(top = 12.dp, bottom = 4.dp).widthIn(max = 300.dp), TextAlign.Center)
        }
    }
    val wide = LocalWindowInfo.current.containerDpSize.width
    // On one line it doesn't have to be the largest.
    val name = @Composable { BigText(about.title, watched.padding(horizontal = 16.dp), if (wide < 340.dp || isLying()) NAME_SIZES.drop(2) else NAME_SIZES, oneLine = if (wide in 340.dp..599.dp) 56 else null) }
    when (art.kind) {
        Art.Kind.SCENE -> {
            val high = pictureHeight(if (isStarted) 380.dp else 400.dp, low = 250.dp)
            OnArt(high, least = top + 64.dp, modifier, { Melting(art.picture, high, solid = SOLID, fade = if (room != null) 270.dp else 190.dp, sides = if (room != null) 80.dp else 0.dp, focus = art.focus, words = it) }, name, words, room, fade = if (room != null) 270.dp else 190.dp)
        }
        Art.Kind.COVER -> {
            // On a tablet a part that is twice as large again would be nothing but a few letters.
            val closer = if (room != null) 2.2f else (2.2f * (360.dp / wide)).coerceIn(1f, 2.2f)
            val wide = if (room != null) 240.dp else 152.dp
            val below = top + 40.dp + wide * 1.5f
            val behind = @Composable { words: () -> Int ->
                Box(contentAlignment = Alignment.TopCenter) {
                    Melting(art.picture, below + 112.dp, Modifier.matchParentSize(), solid = 62.dp, veil = 0.35f, closer = closer, sides = if (room != null) 80.dp else 0.dp, words = words)
                    CoverPicture(art.picture, Modifier.padding(top = top + 40.dp).size(wide, wide * 1.5f).shadow(24.dp, Shapes.cover).clip(Shapes.cover))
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
                Layout({ CoverPicture(art.picture, Modifier) }, Modifier.padding(horizontal = if (isHigh) 72.dp else 16.dp).padding(top = top + if (isHigh) 8.dp else 68.dp, bottom = 8.dp)) { (picture), limits ->
                    val width = (if (isHigh) wide else wide * 1.5f * minOf(shape, 1.4f)).roundToPx().coerceAtMost(limits.maxWidth)
                    val placed = picture.measure(Constraints.fixed(width, (width / shape).roundToInt()))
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

/** Closer to what is above it. */
private fun Modifier.higher(by: Dp) = layout { inner, limits ->
    val placed = inner.measure(limits)
    layout(placed.width, placed.height - by.roundToPx()) { placed.place(0, -by.roundToPx()) }
}

/** How much of a picture is only the page, at its lower end. */
private val SOLID = 42.dp

@Composable
private fun CoverPicture(picture: ImageBitmap?, modifier: Modifier) = if (picture != null) Image(picture, null, modifier, contentScale = ContentScale.Fit) else Box(modifier)

/** "By David Revoy, CC BY 4.0", with the way to the license, because it asks for that, and the facts on a line of their own. */
@Composable
private fun Facts(about: About, modifier: Modifier) {
    val browser = LocalUriHandler.current
    val url = about.licenseUrl
    fun words(license: String, facts: String) = buildAnnotatedString {
        if (about.authors.isNotEmpty()) append("By ${peopleWords(about.authors)}")
        if (license.isNotEmpty()) {
            if (about.authors.isNotEmpty()) append(", ")
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(license) }
        }
        if (facts.isNotEmpty()) append(if (length > 0) "\n$facts" else facts)
    }
    val license = url?.let(::licenseName).orEmpty()
    // Its second sentence goes to the next line as a whole, as long as it fits there.
    val at = about.facts.lastIndexOf(". ") + 2
    val facts = if (at < 2 || LocalDensity.current.fontScale > 1.6f) about.facts else about.facts.take(at) + about.facts.drop(at).inOnePiece()
    val press = if (url == null) Modifier else Modifier.clip(Shapes.lowCard).clickable(role = Role.Button, onClickLabel = "Read the license") { browser.show(url) }.heightIn(min = 48.dp)
    Box(modifier.then(press).padding(horizontal = 8.dp, vertical = 4.dp), Alignment.Center) {
        // Whoever has it read aloud gets the words without what holds them together.
        BasicText(words(license.inOnePiece(), facts), Modifier.clearAndSetSemantics { text = words(license, about.facts) }, Type.small.even.copy(color = light.soft, textAlign = TextAlign.Center))
    }
}

/** The one thing to do next, and beside it the way to choose what to download. With large text the first says only what it does. It never becomes another one under a finger. */
@Composable
internal fun ComicButtons(next: NextStep, onDo: (Does) -> Unit, onDownload: (() -> Unit)?) {
    var touchedAt by remember { mutableLongStateOf(0L) }
    var shown by remember { mutableStateOf(next) }
    LaunchedEffect(next.words) {
        delay(touchedAt + 1000 - SystemClock.elapsedRealtime())
        shown = next
    }
    // What is done with it is the answer to a tap, and that comes at once.
    val step = if (shown.does == Does.GET && next.does == Does.WAIT) next else shown
    val watched = Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).changes.isNotEmpty()) touchedAt = SystemClock.elapsedRealtime() } }
    Row(watched.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Button(if (textRoom == TextRoom.USUAL) step.words else step.short, Modifier.weight(1f), Icons.play.takeIf { step.does == Does.READ }, if (step.does == Does.WAIT) ButtonKind.QUIET else ButtonKind.MAIN, side = 16.dp) { onDo(step.does) }
        if (onDownload != null) RoundButton(Icons.download, "Choose how many chapters to download", size = 56.dp, onClick = onDownload)
    }
}
