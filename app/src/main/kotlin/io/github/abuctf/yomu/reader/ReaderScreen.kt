package io.github.abuctf.yomu.reader

import android.app.Activity
import android.app.ActivityManager
import android.content.pm.ActivityInfo
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Backdrop
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.OpenTrouble
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.downloads.NextArriving
import io.github.abuctf.yomu.downloads.ReadyElsewhere
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import yomu.comic.Place
import yomu.comic.Shape

/** How far a strip moves by itself in a second. */
private val ROLL_SPEED = 83.dp

/** Lighter than elsewhere: light and warmth are chosen by the page behind the sheet. */
private const val SCRIM = 0.35f

private enum class Open { NOTHING, CHAPTERS, READING }

/** Things that the screen does and a key can ask for. */
class Keys {
    /** The reader on the screen. For a moment there can be two, while one makes room for the next, and only this one counts. */
    var owner: Any? = null
    var onMove: ((down: Boolean) -> Boolean)? = null

    /** Shows or hides the controls. */
    var onControls: (() -> Unit)? = null

    /** Something on the screen is chosen, so Enter presses that. */
    var isOnButton = false

    /** True if the reader took the key. */
    fun press(event: KeyEvent, volumeKeys: Boolean): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_MENU) {
            val controls = onControls ?: return false
            if (isOnButton && event.keyCode != KeyEvent.KEYCODE_MENU) return false
            if (event.action == KeyEvent.ACTION_UP) controls()
            return true
        }
        val down = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> if (volumeKeys) true else return false
            KeyEvent.KEYCODE_VOLUME_UP -> if (volumeKeys) false else return false
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_DPAD_DOWN -> true
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> false
            else -> return false
        }
        val move = onMove ?: return false
        // The release belongs to the press, or the phone would change the volume after all.
        return if (event.action == KeyEvent.ACTION_DOWN) move(down) else true
    }
}

@Composable
fun ReaderScreen(graph: Graph, seriesId: Long, chapterId: Long, keys: Keys, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onBack: () -> Unit) {
    // The book says which way it is read, not the language of the phone.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { OpenReader(graph, seriesId, chapterId, keys, onSeries, onRead, onBack) }
}

@OptIn(FlowPreview::class)
@Composable
private fun OpenReader(graph: Graph, seriesId: Long, chapterId: Long, keys: Keys, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val reader = remember(seriesId) { Reader(graph.library, { graph.downloads }, seriesId, scope, graph.scope) }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val home = reader.series?.id ?: seriesId
    val origin by remember(home) { graph.library.origin(home) }.collectAsStateWithLifecycle(null)
    val sourceName = origin?.sourceName ?: "The source"
    val context = LocalContext.current
    val density = LocalDensity.current
    val pictures = remember { Pictures(scope, memoryFor(context.getSystemService()), graph.graphicsMemory) }

    // Not always the one that was tapped. After Android closed the app, it goes on with the one that was being read.
    var here by rememberSaveable(chapterId) { mutableLongStateOf(0L) }
    LaunchedEffect(reader) {
        if (here == 0L) reader.read(chapterId) else reader.read(here, comesBack = true)
        snapshotFlow { reader.current?.chapter?.id }.collect { if (it != null) here = it }
    }
    LaunchedEffect(reader.isLost) { if (reader.isLost) onBack() }
    DisposableEffect(reader) { onDispose { reader.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reader.save(withScene = true) }

    var bars by remember { mutableStateOf(false) }
    var light by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(Open.NOTHING) }
    val me = remember { Any() }
    DisposableEffect(me) {
        keys.owner = me
        onDispose { if (keys.owner === me) keys.owner = null }
    }
    HideSystemBars(hidden = !bars) { keys.owner == null || keys.owner === me }
    // Nobody touches the screen while it moves by itself.
    var rolling by remember { mutableStateOf(false) }
    StayAwakeAndUpright(prefs.keepScreenOn || rolling, prefs.stayUpright && !(prefs.twoPages && reader.shape == Shape.PAGES)) { keys.owner == null || keys.owner === me }
    val controls = remember {
        {
            bars = !bars
            light = false
        }
    }
    DisposableEffect(controls) {
        keys.onControls = controls
        // The reader before this one may have left it on.
        keys.isOnButton = false
        onDispose {
            if (keys.onControls === controls) {
                keys.onControls = null
                keys.isOnButton = false
            }
        }
    }
    BackHandler(enabled = light && bars && reader.trouble == null) { light = false }

    val dim = (1 - prefs.light) * 0.85f
    val warm = prefs.warmth
    ReaderTheme {
        Box(
            Modifier
                .fillMaxSize()
                .onFocusChanged { if (keys.onControls === controls) keys.isOnButton = it.hasFocus }
                .drawWithContent {
                    drawContent()
                    if (warm > 0f) drawRect(Color(1f, 1f - 0.34f * warm, 1f - 0.72f * warm), blendMode = BlendMode.Multiply)
                    if (dim > 0f) drawRect(Color.Black.copy(alpha = dim))
                }
                .background(if (prefs.backdrop == Backdrop.BLACK) Black else Night.ground),
        ) {
            val chapter = reader.current
            val trouble = reader.trouble
            val shape = reader.shape
            val tap = { at: Offset, size: IntSize, move: (Boolean) -> Unit ->
                val y = at.y / size.height
                val x = at.x / size.width
                val forward = if (shape == Shape.STRIP) y > 0.66f else x > 0.7f
                val back = if (shape == Shape.STRIP) y < 0.2f else x < 0.3f
                when {
                    bars || !prefs.tapToMove || (!forward && !back) -> controls()
                    else -> move(forward)
                }
            }

            var where by remember { mutableStateOf<() -> Where>({ Where(0f, null, "", "") }) }
            var seek by remember { mutableStateOf<(Float) -> Unit>({}) }
            var roll by remember { mutableStateOf({}) }

            if (chapter != null && reader.series != null && trouble == null) {
                if (chapter.pages.isEmpty() && chapter.isArriving) {
                    // Not a single page yet, so there is nothing to scroll.
                    val none = { _: Boolean -> }
                    Column(
                        Modifier.fillMaxSize().background(ink.ground).pointerInput(chapter) { detectTapGestures { tap(it, size, none) } }.verticalScroll(rememberScrollState()).padding(vertical = 64.dp),
                        Arrangement.Center, Alignment.CenterHorizontally,
                    ) {
                        Column(Modifier.widthIn(max = 600.dp)) {
                            ArrivingPanel(graph, chapter, sourceName)
                            ReadyElsewhere(graph, home, onSeries, onRead)
                        }
                    }
                } else if (shape == Shape.STRIP) {
                    val decay = splineBasedDecay<Float>(density)
                    val state = remember(reader) { StripState(scope, decay, with(density) { 320.dp.roundToPx() }, with(density) { 96.dp.toPx() }) }
                    val order = reader.order
                    LaunchedEffect(order) {
                        val at = order.chapter ?: return@LaunchedEffect
                        state.show(partsOf(reader.open))
                        state.goTo(at, order.place)
                    }
                    LaunchedEffect(reader.open, reader.open.map { it.pages }, reader.open.lastOrNull()?.isArriving) {
                        if (state.parts.isNotEmpty() && reader.open.firstOrNull() === (state.parts.first() as? Part.OfPage)?.page?.chapter) state.show(partsOf(reader.open))
                    }
                    val flow by rememberUpdatedState(prefs.flow)
                    LaunchedEffect(state) {
                        snapshotFlow { state.place()?.let { (at, place) -> Triple(at, place, state.progress(at)) } to state.chapterInView()?.let(state::hasSeenEnd) }.collect { (now, seen) ->
                            val (at, place, part) = now ?: return@collect
                            if (state.view.height > 0 && !state.isShortOfPlace) reader.isAt(at, place, part, finished = seen == true)
                            if (flow && at === reader.open.lastOrNull() && (part > 0.7 || at.pages.size - place.page < 4)) reader.flowOn()
                        }
                    }
                    LaunchedEffect(state) { snapshotFlow { state.place() to state.chapterInView()?.let(state::hasSeenEnd) }.debounce(700).collect { reader.save() } }
                    MoveWithKeys(keys, state) { down -> state.step(if (down) 0.8f else -0.8f) }
                    where = {
                        val part = state.chapterInView()?.let { state.progress(it) * it.here }?.toFloat() ?: 0f
                        val percent = "${Math.round(part * 100)}%"
                        Where(part, null, percent, percent)
                    }
                    seek = { to -> state.chapterInView()?.let { state.goTo(it, to / it.here) } }
                    // Enter and a screen reader can open the controls without a finger on the strip.
                    LaunchedEffect(state, bars) { if (bars) state.stop() }
                    roll = {
                        state.roll(with(density) { ROLL_SPEED.toPx() }) {
                            rolling = false
                            // So that a tap that stops it also shows how to start it again.
                            if (!state.isAtEnd) bars = true
                        }
                        rolling = true
                        bars = false
                        light = false
                    }
                    StripView(
                        state, pictures, Modifier.fillMaxSize(),
                        onTap = { at, size -> tap(at, size) { state.step(if (it) 0.8f else -0.8f) } },
                        onPulledFar = { reader.open.lastOrNull()?.takeIf { !it.isArriving }?.let(reader::next)?.let { reader.read(it.chapter.id) } },
                        onControls = controls,
                    ) { part ->
                        when (part) {
                            is Part.OfPage -> if (part.page.isLate) LatePage(graph, part.page, sourceName) else if (part.page.note.size == null) BrokenPage(graph, part.page, sourceName) { reader.tryAgain(part.page, pictures) } else BrokenPageNote(part.page)
                            is Part.Divider -> {
                                val row = reader.rows.firstOrNull { it.chapter.id == part.next.chapter.id }
                                ChapterDivider(row?.chapter ?: part.next.chapter, row?.let(reader::readyAfter) ?: 0)
                            }
                            is Part.End -> End(graph, origin, reader, part.chapter, state.isPulledFar, canPull = true, onSeries, onRead, onBack)
                            is Part.Arriving -> ArrivingPanel(graph, part.chapter, sourceName)
                        }
                    }
                } else {
                    // Two at a time once all are here, or the one that somebody is looking at would change its place with every page that comes.
                    val wantsTwo = prefs.twoPages && !chapter.isArriving
                    var two by remember(chapter) { mutableStateOf(wantsTwo) }
                    LaunchedEffect(wantsTwo) {
                        if (two != wantsTwo) {
                            reader.stayHere()
                            two = wantsTwo
                        }
                    }
                    // For each chapter its own pager, or the last page of this one could count for the next.
                    key(chapter, two) {
                        val order = reader.order
                        val spreads by remember { derivedStateOf { spreadsOf(chapter.pages, two) } }
                        fun placeOf(page: Int) = if (page >= chapter.pages.size) spreads.size else spreads.indexOfLast { it.first <= page }.coerceAtLeast(0)
                        val pager = rememberPagerState(initialPage = placeOf(order.place.page)) { spreads.size + 1 }
                        fun missing(page: Int) = page.takeIf { chapter.isArriving && it >= chapter.pages.size }
                        // The page somebody comes back to, as long as it isn't here. It ends when they turn a page themselves.
                        var awaited by remember { mutableStateOf(missing(order.place.page)) }
                        val turn = { forward: Boolean ->
                            awaited = null
                            scope.launch { pager.animateScrollToPage((pager.currentPage + if (forward) 1 else -1).coerceIn(0, spreads.size)) }
                            Unit
                        }
                        val rightToLeft = reader.series?.rightToLeft == true
                        LaunchedEffect(order) {
                            val page = order.place.page
                            awaited = missing(page)
                            pager.scrollToPage(placeOf(page))
                            snapshotFlow { chapter.pages.size to chapter.isArriving }.takeWhile { awaited != null }.collect {
                                pager.scrollToPage(placeOf(page))
                                awaited = awaited?.let(::missing)
                            }
                        }
                        LaunchedEffect(pager) { pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) awaited = null } }
                        LaunchedEffect(chapter) {
                            // A page can also change under the reader: the announcement turns into the page itself.
                            snapshotFlow { Triple(pager.settledPage, spreads, chapter.isArriving).takeIf { awaited == null } }.collect { now ->
                                val (at, all, isArriving) = now ?: return@collect
                                // The place after the last page that is here belongs to one that isn't.
                                if (isArriving && at >= all.size) return@collect
                                val spread = all.getOrNull(at.coerceAtMost(all.size - 1)) ?: return@collect
                                val last = all.last().last
                                reader.isAt(chapter, Place(spread.first, 0.0), if (last <= 0) 1.0 else spread.last.toDouble() / last, finished = at >= all.size - 1 && !isArriving)
                                reader.save()
                            }
                        }
                        MoveWithKeys(keys, chapter) { down -> turn(down) }
                        where = {
                            val count = chapter.count
                            val spread = spreads.getOrNull(pager.currentPage) ?: spreads.lastOrNull()?.takeIf { !chapter.isArriving }
                            val page = spread?.last ?: chapter.pages.size.coerceAtMost(count - 1)
                            val numbers = if (spread != null && spread.pages.size > 1) "${spread.first + 1}–${page + 1}" else "${page + 1}"
                            Where(if (count <= 1) 1f else page / (count - 1f), numbers, "$count", spread?.words() ?: "Page ${page + 1} of $count")
                        }
                        seek = { to ->
                            awaited = null
                            scope.launch { pager.scrollToPage(placeOf(Math.round(to * (chapter.count - 1)))) }
                        }
                        PagesView(
                            pager, chapter, spreads, pictures, rightToLeft, Modifier.fillMaxSize(),
                            onTap = { at, size -> tap(at, size) { right -> turn(right != rightToLeft) } },
                            onControls = controls,
                            panel = { page -> if (page.isLate) LatePage(graph, page, sourceName) else if (page.note.size == null) BrokenPage(graph, page, sourceName) { reader.tryAgain(page, pictures) } else BrokenPageNote(page) },
                            end = {
                                Column(Modifier.fillMaxSize().background(ink.ground).verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
                                    Box(Modifier.widthIn(max = 600.dp)) {
                                        if (chapter.isArriving) ArrivingPanel(graph, chapter, sourceName) else End(graph, origin, reader, chapter, pulledFar = false, canPull = false, onSeries, onRead, onBack)
                                    }
                                }
                            },
                        )
                    }
                }
            }
            if (trouble != null) CantOpen(trouble.first, trouble.second, Modifier.align(Alignment.Center), onAgain = { reader.read(trouble.first.id) }, onBack = onBack)

            AnimatedVisibility(bars || trouble != null, Modifier.align(Alignment.TopCenter), enter = fadeIn() + slideInVertically { -it / 3 }, exit = fadeOut() + slideOutVertically { -it / 3 }) {
                val series = reader.series
                val now = trouble?.first ?: chapter?.chapter
                val direction = if (shape == Shape.PAGES && series?.rightToLeft == true) ", read right to left" else ""
                ReaderTopBar(now?.title ?: series?.title.orEmpty(), if (now?.title == null) now?.label().orEmpty() + direction else "${series?.title}, ${now.label().replaceFirstChar { it.lowercase() }}$direction", onBack = onBack)
            }
            AnimatedVisibility(bars && chapter != null && trouble == null, Modifier.align(Alignment.BottomCenter), enter = fadeIn() + slideInVertically { it / 3 }, exit = fadeOut() + slideOutVertically { it / 3 }) {
                val now by remember { derivedStateOf { where() } }
                ReaderBottomBar(
                    now, backwards = shape == Shape.PAGES && reader.series?.rightToLeft == true,
                    hasPrevious = reader.previous() != null, hasNext = reader.next() != null, lightOpen = light, prefs = prefs,
                    onSeek = { seek(it) },
                    onPrevious = { reader.previous()?.let { reader.read(it.chapter.id) } },
                    onNext = { reader.next()?.let { reader.read(it.chapter.id) } },
                    onChapters = { open = Open.CHAPTERS },
                    onLight = { light = !light },
                    onReading = { open = Open.READING },
                    onPrefs = graph.settings::change,
                    onRoll = { roll() }.takeIf { shape == Shape.STRIP && chapter?.pages?.isEmpty() == false },
                    onTwoPages = { graph.settings.change { it.copy(twoPages = !it.twoPages) } }.takeIf { shape == Shape.PAGES },
                )
            }

            when (open) {
                Open.NOTHING -> {}
                Open.CHAPTERS -> Sheet({ open = Open.NOTHING }, SCRIM) {
                    ChapterPicker(reader.rows, chapter?.chapter?.id) {
                        open = Open.NOTHING
                        bars = false
                        light = false
                        reader.read(it.chapter.id)
                    }
                }
                Open.READING -> Sheet({ open = Open.NOTHING }, SCRIM) {
                    ReadingChoices(
                        shape, reader.series?.rightToLeft == true, prefs,
                        onShape = {
                            reader.stayHere()
                            reader.choose(it)
                        },
                        onDirection = reader::choose,
                        onPrefs = graph.settings::change,
                    )
                }
            }
        }
    }
}

@Composable
private fun MoveWithKeys(keys: Keys, of: Any, move: (down: Boolean) -> Unit) = DisposableEffect(of) {
    val mine = { down: Boolean ->
        move(down)
        true
    }
    keys.onMove = mine
    onDispose { if (keys.onMove === mine) keys.onMove = null }
}

private fun partsOf(open: List<LoadedChapter>): List<Part> = buildList {
    open.forEachIndexed { i, chapter ->
        if (i > 0) add(Part.Divider(chapter))
        chapter.pages.forEach { add(Part.OfPage(it)) }
    }
    open.lastOrNull()?.let { add(if (it.isArriving) Part.Arriving(it) else Part.End(it)) }
}

@Composable
private fun End(
    graph: Graph, origin: Origin?, reader: Reader, chapter: LoadedChapter, pulledFar: Boolean, canPull: Boolean,
    onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onBack: () -> Unit,
) {
    val next = reader.next(chapter)
    if (next != null && next.chapter.state == State.AWAY) {
        NextArriving(graph, origin, next, onNext = { reader.read(next.chapter.id) }, onSeries, onRead)
        return
    }
    EndPanel(
        reader.series?.title.orEmpty(), chapter, next, next?.let(reader::readyAfter) ?: 0, pulledFar, canPull,
        onNext = { next?.let { reader.read(it.chapter.id) } }, onBack = onBack,
    )
}

@Composable
private fun CantOpen(chapter: Chapter, trouble: OpenTrouble, modifier: Modifier, onAgain: () -> Unit, onBack: () -> Unit) {
    val (title, more) = when (trouble) {
        OpenTrouble.GONE -> "${chapter.label()} isn’t there any more" to "${chapter.fileName} was moved or deleted, or its memory card is out. What you read of it is kept."
        OpenTrouble.NOT_A_COMIC -> "${chapter.label()} can’t be opened" to "${chapter.fileName} isn’t a ZIP or CBZ, whatever its name says."
        OpenTrouble.LOCKED -> "${chapter.label()} needs a password" to "Yomu can’t open locked files. Save ${chapter.fileName} without a password first."
        OpenTrouble.EMPTY -> "There are no pages in ${chapter.label().replaceFirstChar { it.lowercase() }}" to "Yomu looked for JPG, PNG, WebP, GIF and AVIF pictures in ${chapter.fileName}."
        OpenTrouble.NOT_NOW -> "${chapter.label()} can’t be read right now" to "Its memory card or storage app didn’t answer, or this phone is full. ${chapter.fileName} may be fine."
        OpenTrouble.UNREADABLE -> "${chapter.label()} can’t be read" to "${chapter.fileName} is damaged. Getting it again may help."
    }
    Column(modifier.widthIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 96.dp), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            NeedsYouMark(description = null)
            Heading(title, lines = 4)
        }
        Text(more, Type.body, ink.second)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button("Try again", icon = Icons.again, kind = ButtonKind.QUIET, onClick = onAgain)
            Button("Back", kind = ButtonKind.QUIET, onClick = onBack)
        }
    }
}

/** Room for about ten screens of pages, and less on a phone with little memory. */
private fun memoryFor(manager: ActivityManager?): Long {
    val info = ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }
    return if (manager?.isLowRamDevice == true) 48L shl 20 else (info.totalMem / 24).coerceIn(80L shl 20, 256L shl 20)
}

@Composable
private fun HideSystemBars(hidden: Boolean, mayUndo: () -> Boolean) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose { if (mayUndo()) controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
    LaunchedEffect(window, hidden) {
        val controller = WindowCompat.getInsetsController(window, view)
        if (hidden) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
private fun StayAwakeAndUpright(awake: Boolean, upright: Boolean, mayUndo: () -> Boolean) {
    val view = LocalView.current
    DisposableEffect(awake) {
        view.keepScreenOn = awake
        onDispose { if (mayUndo()) view.keepScreenOn = false }
    }
    val activity = view.context as? Activity ?: return
    DisposableEffect(upright) {
        // A tablet lies or stands as it likes, there is room for the strip either way.
        val small = activity.resources.configuration.smallestScreenWidthDp < 600
        if (upright && small) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { if (mayUndo()) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}
