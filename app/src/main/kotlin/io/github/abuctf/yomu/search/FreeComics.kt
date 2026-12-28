package io.github.abuctf.yomu.search

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.look.ArtCard
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LoneName
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.Pictured
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.dims
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.even
import io.github.abuctf.yomu.look.gap
import io.github.abuctf.yomu.look.grows
import io.github.abuctf.yomu.look.growsAlong
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.now
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.whole
import io.github.abuctf.yomu.look.withUnits
import yomu.source.Layout
import yomu.source.Permission
import yomu.source.SeriesKey
import yomu.sources.shelf.Picture
import yomu.sources.shelf.ShelfItem

/** The comics that Yomu knows from the start. Null for the moment that it takes to read the list. */
@Composable
fun freeComics(graph: Graph): List<ShelfItem>? = graph.known.free.collectAsStateWithLifecycle().value

/** The comics that are in the library, as their sources know them, and whether something of each is ready to read. */
@Composable
internal fun comicsOnPhone(graph: Graph): Map<SeriesKey, Boolean> {
    val origins = graph.known.origins.collectAsStateWithLifecycle().value.orEmpty()
    val shelf = graph.known.comics.collectAsStateWithLifecycle().value.orEmpty()
    return remember(origins, shelf) {
        val ready = shelf.filter { it.ready > 0 }.mapTo(HashSet()) { it.series.id }
        origins.associate { SeriesKey(it.source, it.series) to (it.seriesId in ready) }
    }
}

internal val ShelfItem.title get() = series.card.title
internal val ShelfItem.isStrip get() = series.layout == Layout.VERTICAL

/** Something large to show it with, that may be cut to any shape. */
internal val ShelfItem.hasScene get() = scene != null && mayCrop

/** How much there is of it. Nothing if nobody knows that. */
internal fun ShelfItem.amount(): String = when (val count = series.card.chapterCount) {
    null -> ""
    1 -> if (series.finished == true && !isStrip) "The whole book" else "1 chapter"
    else -> countWords(count, "chapter")
}

/** Its colors, and those of its name for as long as they aren't known. */
@Composable
internal fun colorsOf(graph: Graph, item: ShelfItem): ComicLight = shelfLight(graph, item) ?: ComicLight.of(item.title)

/** What a card shows of a comic. Null if its name has to take that place, because there is no picture, or none that may be cut, or it hasn't come. */
@Composable
internal fun SourcePictures.pictured(picture: Picture?, wide: Boolean = false, whole: Boolean = false): Pictured? {
    val sight = sight(picture?.page, wide)
    val arriving = arriving(picture?.page, isHere = sight.picture != null)
    return if (picture == null || sight.isMissing) null else Pictured(sight.picture, LookAt(picture.focusX, picture.focusY), whole, arriving)
}

/** For those who have it read aloud. [isReady] is null for a comic that isn't in the library. */
private fun spoken(isReady: Boolean?) = if (isReady == true) "ready to read" else "not on this phone"

/** A comic as a card in its own colors. A [tall] one has room for a cover that may not be changed. */
@Composable
internal fun ComicCard(graph: Graph, item: ShelfItem, isReady: Boolean?, modifier: Modifier = Modifier, size: TextStyle = Type.card, wide: Boolean = false, tall: Boolean = false, onOpen: (SeriesKey) -> Unit) {
    val isWhole = tall && !item.mayCrop
    ArtCard(
        item.title, if (isReady != null) "In your library" else item.amount(), colorsOf(graph, item),
        graph.shelfPictures.pictured(if (isWhole) item.cover else if (item.hasScene) item.scene else null, wide, isWhole), modifier, size, if (tall) 4 else 3, spoken(isReady),
    ) { onOpen(item.key) }
}

/** Its cover, or its name on the color of its own page as long as there is none. Some licenses allow no changes. Such a cover isn't cut, not even at its corners, and stands on the same line as the others. */
@Composable
internal fun ShelfCover(graph: Graph, item: ShelfItem, modifier: Modifier, touches: MutableInteractionSource = remember { MutableInteractionSource() }) = Lit(colorsOf(graph, item)) {
    val art = graph.shelfPictures.pictured(item.cover)
    val picture = art?.picture
    Box(modifier.aspectRatio(2 / 3f).grows(item.title, if (item.mayCrop || picture == null) 12.dp else 0.dp, cover = true)) {
        if (picture == null) Box(Modifier.matchParentSize().clip(Shapes.cover).page().edge(Shapes.cover).indication(touches, press(On.PICTURE, Shapes.cover)))
        else if (item.mayCrop) Image(picture, null, Modifier.matchParentSize().indication(touches, press(On.PICTURE, Shapes.cover)).growsAlong().then(art.arriving).clip(Shapes.cover).dims().whole(picture, art.focus, ContentScale.Crop), alignment = art.focus, contentScale = ContentScale.Crop)
        else (picture.width / picture.height.toFloat()).let { shape -> Image(picture, null, Modifier.align(Alignment.BottomStart).aspectRatio(shape, matchHeightConstraintsFirst = shape < 2 / 3f).indication(touches, press(On.WHOLE, RectangleShape)).growsAlong().then(art.arriving).whole(picture)) }
        // Its name is below it too.
        if (art == null) LoneName(item.title, Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp).clearAndSetSemantics {})
    }
}

/**
 * A cover with its name below it, and a [line] about it. With [rows] there is always room for a name of two lines, so that nothing jumps when others come into sight.
 */
@Composable
internal fun NamedCover(graph: Graph, item: ShelfItem, isReady: Boolean?, modifier: Modifier, name: TextStyle = Type.name, rows: Boolean = false, line: String = if (isReady != null) "In your library" else item.amount(), onOpen: (SeriesKey) -> Unit) =
    NamedCover(item.title, line, isReady, modifier, name, rows, onOpen = { onOpen(item.key) }) { ShelfCover(graph, item, Modifier.fillMaxWidth(), it) }

/** The same for any [cover], which shows where it is touched. If nobody knows whether it is on this phone, it [saysWhere] with nothing. */
@Composable
internal fun NamedCover(title: String, line: String, isReady: Boolean?, modifier: Modifier, name: TextStyle = Type.name, rows: Boolean = false, saysWhere: Boolean = true, onOpen: () -> Unit, cover: @Composable (MutableInteractionSource) -> Unit) {
    val touches = remember { MutableInteractionSource() }
    Column(modifier.clickable(touches, null, role = Role.Button, onClick = onOpen)) {
        cover(touches)
        Box(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
            if (rows) Column(Modifier.clearAndSetSemantics {}) {
                Text("", name, lines = 2, least = 2)
                Text("", Type.small)
            }
            Column {
                Text(title, name, lines = if (rows) 2 else 3, isName = true)
                AboutLine(line, if (rows) 1 else 2)
                if (saysWhere) Spacer(Modifier.semantics { text = AnnotatedString(spoken(isReady)) })
            }
        }
    }
}

/** A number and its word aren't parted. Where they are too long for a narrow column on their own, they get a little smaller. */
@Composable
private fun AboutLine(line: String, lines: Int) {
    val shown = remember(line) { line.withUnits() }
    if (shown == line || ' ' in shown) Text(line, Type.small, light.soft, lines = lines)
    else BasicText(
        shown, Modifier.clearAndSetSemantics { text = AnnotatedString(line) }, Type.small.now().copy(color = light.soft),
        overflow = TextOverflow.Ellipsis, maxLines = 1, autoSize = TextAutoSize.StepBased(11.sp, Type.small.fontSize, 0.5.sp),
    )
}

/** One of some chips beside each other, for which somebody came and which can be beside the screen. */
internal class CameFor(private val beside: Float) {
    private val view = BringIntoViewRequester()
    private var size = IntSize.Zero
    val place = Modifier.bringIntoViewRequester(view).onSizeChanged { size = it }

    /** Some of what is [beside] it comes along, or it would look cut off. */
    suspend fun show() {
        // It has its place one frame after it came.
        withFrameNanos {}
        view.bringIntoView(Rect(-beside, 0f, size.width + beside, size.height.toFloat()))
    }
}

@Composable
internal fun rememberCameFor(): CameFor = with(LocalDensity.current) { 16.dp.toPx() }.let { beside -> remember(beside) { CameFor(beside) } }

/** How much is left on both sides of a column in the middle that is at [most] so wide. Then the whole screen scrolls it, and not only the column. */
@Composable
internal fun sides(most: Dp, least: Dp = 0.dp): Dp {
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    return ((LocalWindowInfo.current.containerDpSize.width - safe.calculateStartPadding(side) - safe.calculateEndPadding(side) - most) / 2).coerceAtLeast(least)
}

/** From here on, a screen is as wide as a tablet. */
@Composable
internal fun isWide(): Boolean = LocalWindowInfo.current.containerDpSize.width >= 600.dp

/** A page of many things, with its [title] and what it is about in the middle, and room for more [below] the chips. The way back and the search stay while it is scrolled, and so does what is [beside] the search. What is [over] the list comes at its top. If [about] is null there is no line for it, and an empty one keeps its room. */
@Composable
internal fun WallScreen(title: String, about: String?, list: LazyListState, onBack: () -> Unit, onSearch: () -> Unit, chips: @Composable () -> Unit, below: @Composable () -> Unit = {}, beside: @Composable () -> Unit = {}, over: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().page().semantics { paneTitle = title }.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        // A phone on its side has room for it there, and otherwise none for the first covers.
        val isLying = isLying()
        Row(Modifier.fillMaxWidth().padding(start = edge(), end = edge(), top = 8.dp, bottom = 8.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            RoundButton(Icons.back, "Back", onClick = onBack)
            if (isLying) BigText(title, Modifier.weight(1f).padding(horizontal = 16.dp), listOf(40, 36, 30), line = 0.9f, lines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                beside()
                RoundButton(Icons.search, "Search", onClick = onSearch)
            }
        }
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            LazyColumn(Modifier.fillMaxSize().edges(list, top = true), list, PaddingValues(bottom = 24.dp + listEnd()), verticalArrangement = Arrangement.spacedBy(gap())) {
                item(key = "head") {
                    Column(Modifier.fillMaxWidth().padding(top = if (isLying) 0.dp else 4.dp, bottom = 16.dp - gap()), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (!isLying) BigText(title, Modifier.padding(horizontal = 16.dp), listOf(60, 52) + HEADLINE.drop(1), line = 0.9f, lines = 1)
                        if (about != null) Text(about, color = light.soft, modifier = Modifier.padding(horizontal = 24.dp).padding(top = if (isLying) 0.dp else 4.dp).widthIn(max = if (isWide()) 560.dp else 300.dp), align = TextAlign.Center)
                        Row(Modifier.padding(top = if (isLying) 12.dp else 16.dp).horizontalScroll(rememberScrollState()).padding(horizontal = edge()).selectableGroup(), Arrangement.spacedBy(8.dp)) { chips() }
                        below()
                    }
                }
                content()
            }
            over()
        }
    }
}

/** Over a list, for what waits further up in it. It is 40 high, and takes the taps right above and below it as well, or a near miss would open the comic there. */
@Composable
internal fun WaitingPill(words: String, modifier: Modifier, onClick: () -> Unit) {
    val go by rememberUpdatedState(onClick)
    Box(modifier.pointerInput(Unit) { detectTapGestures { go() } }.padding(vertical = 4.dp)) { Button(words, icon = Icons.up, kind = ButtonKind.WHITE, height = 40.dp, side = 18.dp, onClick = onClick) }
}

/** One sentence at the top of a screen without a picture. */
internal val HEADLINE = listOf(60, 46, 40, 36, 30)

/** On a phone on its side it leaves room for what stands below it. */
@Composable
internal fun headline() = if (isLying()) HEADLINE.drop(1) else HEADLINE

/** All comics that Yomu knows from the start, or those that fit a mood or a genre. [first] is the one that somebody came for. */
@Composable
fun ComicsScreen(graph: Graph, first: String?, onOpen: (SeriesKey) -> Unit, onSearch: () -> Unit, onBack: () -> Unit, freeOnly: Boolean = false, all: Boolean = false) {
    val every = freeComics(graph) ?: return Box(Modifier.fillMaxSize().page())
    val partners = every.filter { it.series.rights.permission == Permission.CREATOR_SAYS_YES }
    val selected = when {
        freeOnly -> every.filter { it.series.rights.permission != Permission.CREATOR_SAYS_YES }
        all || partners.isEmpty() -> every
        else -> partners
    }
    // What isn't for children is there, and isn't the first thing to see.
    val items = selected.sortedBy { it.mature }
    val onPhone = comicsOnPhone(graph)
    var chosen by rememberSaveable { mutableStateOf(first) }
    val moods = remember(items) { moodsOf(items) }
    val genres = remember(items) { items.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key } - moods.toSet() }
    val width = LocalWindowInfo.current.containerDpSize.width
    val across = if (width >= 840.dp) 6 else if (width >= 600.dp) 5 else if (LocalDensity.current.fontScale >= 1.3f) 2 else 3
    val list = rememberLazyListState()
    // The mood that somebody came for may be beside the screen.
    val cameFor = rememberCameFor()
    LaunchedEffect(Unit) { if (first != null) cameFor.show() }
    val title = if (freeOnly) "All ${items.size} free comics" else if (partners.isNotEmpty() && !all) "Our ${items.size} picks" else "All ${items.size} comics"
    val about = when {
        freeOnly || partners.isEmpty() -> "Their makers let everybody download and share them."
        !all -> "From our partner sites, with permission."
        else -> "Comics Yomu knows, from its partners and its free list."
    }
    WallScreen(chosen ?: title, about, list, onBack, onSearch, chips = {
        for (one in listOf(null) + moods + genres) Chip(one ?: "All", one == chosen, if (one == first) cameFor.place else Modifier) {
            chosen = one
            list.requestScrollToItem(0)
        }
    }) {
        items(items.filter { chosen == null || chosen in it.moods || chosen in it.genres }.chunked(across), key = { row -> row.first().let { "${it.key.source} ${it.key.series}" } }) { row ->
            Row(Modifier.fillMaxWidth().padding(start = edge(), end = edge(), bottom = 8.dp), Arrangement.spacedBy(gap())) {
                for (item in row) NamedCover(graph, item, onPhone[item.key], Modifier.weight(1f), if (across == 3) Type.nameSmall else Type.name, onOpen = onOpen)
                repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Said before somebody downloads it. */
@Composable
fun MatureNote(modifier: Modifier = Modifier, align: TextAlign = TextAlign.Unspecified) = Text("Not for children.\nIt shows violence, war or other hard subjects.", if (align == TextAlign.Center) Type.small.even else Type.small, light.soft, modifier, align = align)

/** The publisher's own app if it is on this phone, or else the page on top of Yomu, with its bar in the [color] of the title. The way back leads to where somebody was. */
internal fun Context.openOfficial(page: String, color: Color) {
    val look = Intent(Intent.ACTION_VIEW, page.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    fun start(intent: Intent) = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
    if (Build.VERSION.SDK_INT >= 30 && start(Intent(look).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER))) return
    // Without a session, even an empty one, it would open as an ordinary browser.
    start(Intent(look).putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) }).putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", color.toArgb()))
}

/** In the browser, if this phone has one. */
fun UriHandler.show(page: String) {
    try {
        openUri(page)
    } catch (_: IllegalArgumentException) {
    } catch (_: ActivityNotFoundException) {
    }
}
