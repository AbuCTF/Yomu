package io.github.abuctf.yomu.library

import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Covers
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.look.ArtCard
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Pictured
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.focus
import io.github.abuctf.yomu.look.grows
import io.github.abuctf.yomu.look.growsAlong
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.meltsToEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.whole
import io.github.abuctf.yomu.search.picture
import io.github.abuctf.yomu.search.shelfLight
import yomu.sources.shelf.ShelfItem

/** How far a screen keeps away from its edges. */
internal val EDGE = 16.dp

/** For the name of a comic that takes the place of its picture. */
internal val NAMES = listOf(84, 72, 64, 56, 50, 44, 40, 36, 32, 28, 25, 22, 19, 16)

/** For a button: as wide as a phone, and not wider than a hand on a tablet. */
internal fun Modifier.wide() = widthIn(max = 400.dp).fillMaxWidth()

/** What there is where a picture may stand. Null in it means that there is none, and then the name takes its place. */
internal class Found(val picture: ImageBitmap?)

/** The page where somebody stopped if [isPlace], or else the large picture or the cover. Null for as long as nobody knows. One of many says how large its [box] is. */
@Composable
internal fun Covers.found(series: Series, mayCrop: Boolean, isPlace: Boolean = true, box: DpSize? = null): Found? {
    if (!mayCrop) return Found(null)
    val saved by places.collectAsStateWithLifecycle()
    val pixels = with(LocalDensity.current) { box?.toSize()?.roundToIntSize() }
    val all = listOfNotNull((place(series.id) to (saved[series.id] ?: 0)).takeIf { isPlace }, (scene(series.id) to series.scene).takeIf { series.scene > 0 }, (cover(series.id) to series.cover).takeIf { series.cover > 0 })
    val found by produceState(all.firstNotNullOfOrNull { (file, version) -> inMemory(file, version, pixels) }?.let(::Found), all, pixels) { value = Found(all.firstNotNullOfOrNull { (file, version) -> load(file, version, pixels) }) }
    return found
}

/** As high as what stands beside it. A picture never makes a row higher, however large it is. */
private object NoHeight : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult = measurable.measure(constraints).let { layout(it.width, it.height) { it.place(0, 0) } }
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
}

internal fun Modifier.besideWords(wide: Dp): Modifier = then(NoHeight).width(wide).fillMaxHeight()

/**
 * A comic in a list, in its own light: its picture melts toward the words. With large text and on a narrow phone its [size] stands below them, and what
 * is at its [end] does so on every phone. A [part] is how far something has come, as a line below. A [small] one lies beside others. [holds] says aloud what
 * [onHold] is for.
 */
@Composable
internal fun ComicRow(
    graph: Graph, series: Series, mayCrop: Boolean, line: String, modifier: Modifier = Modifier, size: String? = null, end: (@Composable () -> Unit)? = null, part: Float? = null, small: Boolean = false,
    spoken: String? = null, onHold: (() -> Unit)? = null, holds: String? = null, onClick: () -> Unit,
) = Lit(series.light) {
    val covers = graph.library.covers
    val large = textRoom != TextRoom.USUAL
    val below = large || LocalWindowInfo.current.containerDpSize.width < 340.dp
    val under = large || LocalWindowInfo.current.containerDpSize.width < 600.dp
    val high = if (small) (if (large) 104.dp else 76.dp) else if (large) 116.dp else 76.dp
    Row(
        modifier.then(if (small) Modifier.width(if (large) 308.dp else 242.dp) else Modifier.fillMaxWidth()).heightIn(min = high).height(IntrinsicSize.Min)
            .clip(Shapes.card).page().edge().combinedClickable(role = Role.Button, onLongClick = onHold, onLongClickLabel = holds, onClick = onClick).grows(series.title).then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val wide = if (small) 80.dp else if (large) 88.dp else 104.dp
        val place = Modifier.besideWords(wide)
        val isAlone = series.cover <= 0 && (!mayCrop || series.scene <= 0)
        if (isAlone) Unit else if (mayCrop) {
            // A row grows with its words.
            val found = covers.found(series, true, isPlace = false, box = DpSize(wide, high * (if (end != null) 2f else 1.5f)))
            Box(place) { found?.picture?.let { Image(it, null, Modifier.fillMaxSize().growsAlong().meltsToEnd(37 / 80f).whole(it, LookAt(), ContentScale.Crop), alignment = LookAt(), contentScale = ContentScale.Crop) } }
        } else {
            // One that may not be changed stands whole and alone.
            covers.picture(covers.cover(series.id), series.cover).let { cover -> Box(place.padding(horizontal = 8.dp, vertical = 6.dp), Alignment.Center) { if (cover != null) Image(cover, null, Modifier.fillMaxSize().growsAlong().whole(cover), contentScale = ContentScale.Fit) } }
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(start = if (isAlone) 16.dp else if (small) 12.dp else 14.dp, end = 14.dp)) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = if (small) 2.dp else 8.dp)) {
                    Text(series.title, Type.name, lines = if (small) 1 else if (large) 3 else 2, isName = true)
                    Text(line, Type.small, light.soft, Modifier.padding(top = 1.dp), lines = if (small) 1 else if (large || end != null) Int.MAX_VALUE else 3)
                    if (below && size != null) Text(size, Type.chip, modifier = Modifier.padding(top = 2.dp))
                    if (under && end != null) Box(Modifier.padding(top = 8.dp, bottom = 4.dp)) { end() }
                }
                if (!below && size != null) Text(size, Type.chip, modifier = Modifier.padding(start = 12.dp, end = 2.dp))
                if (!under && end != null) Box(Modifier.padding(start = 12.dp)) { end() }
            }
            if (part != null) PlaceLine({ part }, Modifier.padding(bottom = 6.dp))
        }
    }
}

/** A comic that is free to copy, in its own light. */
@Composable
internal fun FreeCard(graph: Graph, item: ShelfItem, onClick: () -> Unit) {
    val card = item.series.card
    val scene = item.scene?.takeIf { item.mayCrop }
    val art = if (scene == null) null else Pictured(graph.shelfPictures.picture(scene.page, wide = true), focus(scene.focusX, scene.focusY))
    val light = shelfLight(graph, item) ?: return Box(Modifier.size(156.dp, 212.dp))
    ArtCard(card.title, card.chapterCount.let { if (it == null || it == 1) "The whole book" else countWords(it, "chapter") }, light, art, Modifier.size(156.dp, 212.dp), onClick = onClick)
}

/** The next chapter of a comic that can be read without internet. Without a title it has the name of its comic. */
@Composable
internal fun HereCard(graph: Graph, row: SeriesRow, modifier: Modifier = Modifier, onRead: (Long, Long) -> Unit) {
    val series = row.series
    val known by graph.known.library.collectAsStateWithLifecycle()
    val here = known?.second?.get(series.id)?.chapter?.takeIf { it.state != State.AWAY }
    // Only if the one to go on with isn't here, somebody has to look for another one.
    val other by produceState<Chapter?>(null, series.id, here == null) { if (here == null) graph.library.firstReady(series.id).collect { value = it } }
    val next = here ?: other
    val found = graph.library.covers.found(series, row.mayCrop, box = DpSize(156.dp, 212.dp))
    val name = (if (found != null && found.picture == null) null else next?.title) ?: series.title
    val spoken = listOfNotNull(series.title, next?.title, next?.lowLabel()).distinct().joinToString(", ")
    ArtCard(name, next?.label().orEmpty(), series.light, if (found != null && found.picture == null) null else Pictured(found?.picture), modifier.size(156.dp, 212.dp).semantics { contentDescription = spoken }) { if (next != null) onRead(series.id, next.id) }
}
