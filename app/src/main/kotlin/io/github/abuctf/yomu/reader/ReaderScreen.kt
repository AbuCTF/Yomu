package io.github.abuctf.yomu.reader

import android.app.Activity
import android.app.ActivityManager
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.areStatusBarsVisible
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.Passing
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Backdrop
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.Slept
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.LocalNight
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.night
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.search.shelfLight
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import yomu.comic.Place
import yomu.comic.Shape
import yomu.source.SeriesKey

/** So long the screen stays on after the last touch. */
private const val AWAKE = 5 * 60_000L

@Composable
fun ReaderScreen(
    graph: Graph, seriesId: Long, chapterId: Long, keys: Keys, onRead: (Long, Long) -> Unit, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit,
    /** The chapter was open when Yomu left the screen. One that was just read to its end doesn't begin again. */
    comesBack: Boolean = false,
) {
    // The book says which way it is read, not the language of the phone.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { OpenReader(graph, seriesId, chapterId, comesBack, keys, onRead, onDiscover, onComic, onBack, onNotice) }
}

@Composable
private fun OpenReader(
    graph: Graph, seriesId: Long, chapterId: Long, comesBack: Boolean, keys: Keys, onRead: (Long, Long) -> Unit, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val reader = remember(seriesId) { Reader(graph.library, { graph.downloads }, seriesId, scope, graph.scope, hasHistory = { graph.settings.prefs.value.history }, keepsOpened = { graph.settings.prefs.value.keepsOpened }) }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val home = reader.series?.id ?: seriesId
    // A list of one or none, and null as long as nobody has looked.
    val from by remember(home) { graph.library.origin(home).map(::listOfNotNull) }.collectAsStateWithLifecycle(null)
    val origin = from?.firstOrNull()
    val free = freeComics(graph)
    val around = remember(reader, origin, free) { Around(graph, reader, origin, free.orEmpty(), onRead, onDiscover, onComic, onBack, onNotice) }
    LitBy(around.known?.let { shelfLight(graph, it) } ?: reader.series?.light)
    val context = LocalContext.current
    val pictures = remember { Pictures(scope, memoryFor(context.getSystemService()), graph.graphicsMemory) }
    LaunchedEffect(reader, pictures) { snapshotFlow { (reader.open + listOfNotNull(reader.ahead)).sumOf { it.soft?.bytes ?: 0 } }.collect { pictures.aside = it } }
    val stage = remember { Stage(Night(prefs.light, prefs.warmth)) }

    // Not always the one that was tapped. After Android closed the app, it goes on with the one that was being read.
    var here by rememberSaveable(chapterId) { mutableLongStateOf(0L) }
    var kept by rememberSaveable(chapterId, stateSaver = WayBackSaver) { mutableStateOf<WayBack?>(null) }
    LaunchedEffect(reader) {
        if (here == 0L) reader.read(chapterId, comesBack) else reader.read(here, comesBack = true)
        kept?.let(reader::had)
        launch { snapshotFlow { reader.wayBack }.collect {
            kept = it
            graph.scope.launch { graph.library.ranAlone(it?.unread.orEmpty()) }
        } }
        snapshotFlow { reader.readIn()?.chapter?.id }.collect { if (it != null) here = it }
    }
    LaunchedEffect(reader.isLost) { if (reader.isLost) onBack() }
    DisposableEffect(reader) { onDispose { reader.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { reader.comesBack() }
    // Up to Android 8 it is asked what to keep before it stops. How long somebody has only looked at a chapter counts up to here.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { reader.readIn()?.let { here = it.chapter.id } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        reader.leaves()
        // Leaving can be what makes a chapter count as read, and Android keeps this before anything else hears of it.
        kept = reader.wayBack
        val now = reader.readIn()?.chapter?.id
        if (now != null) here = now
        graph.settings.leftOpen = now?.let { it to System.currentTimeMillis() }
    }
    // The very first time, the controls stand there already, and leave as soon as somebody reads. So everybody has seen where they are.
    LaunchedEffect(stage) {
        if (graph.settings.hasRead) return@LaunchedEffect
        if (!graph.library.hasRead()) stage.bars = true
        graph.settings.hasRead = true
    }

    // Somebody who listens to the screen has to find the controls where they were.
    val accessibility = remember { context.getSystemService<AccessibilityManager>() }
    LaunchedEffect(stage.bars) { stage.isSpoken = accessibility?.isTouchExplorationEnabled == true }
    LaunchedEffect(stage.bars) { keys.hasControls = stage.bars }

    val me = remember { Any() }
    DisposableEffect(me) {
        keys.owner = me
        onDispose { if (keys.owner === me) keys.owner = null }
    }
    SystemBars(stage, isStrip = reader.shape == Shape.STRIP) { keys.owner == null || keys.owner === me }
    StayAwake(stage, prefs.keepScreenOn) { keys.owner == null || keys.owner === me }
    StayUpright(prefs.stayUpright && !(prefs.twoPages && reader.shape == Shape.PAGES)) { keys.owner == null || keys.owner === me }
    val controls = remember { stage::toggle }
    val touched = remember { stage::touched }
    DisposableEffect(controls) {
        keys.onControls = controls
        keys.onKey = touched
        // The reader before this one may have left it on.
        keys.isOnButton = false
        onDispose {
            if (keys.onControls === controls) {
                keys.onControls = null
                keys.onKey = null
                keys.isOnButton = false
                keys.hasControls = false
            }
        }
    }

    CompositionLocalProvider(LocalNight provides remember(stage) { Modifier.night(stage.night, SOME) { stage.others } }) {
        Box(
            Modifier
                .fillMaxSize()
                .onFocusChanged { if (keys.onControls === controls) keys.isOnButton = it.hasFocus }
                .pointerInput(stage) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial)
                            stage.touched()
                        }
                    }
                }
                .background(if (prefs.backdrop == Backdrop.BLACK) Black else Color(0xFF121416)),
        ) {
            val chapter = reader.current
            val trouble = reader.trouble
            val opening = reader.nowOpening?.chapter
            if (chapter != null && reader.series != null && trouble == null && from != null) {
                // Whoever is just touching something on the page that waits doesn't lose it under the finger.
                var isWaiting by remember(chapter) { mutableStateOf(chapter.isArriving && chapter.pages.isEmpty()) }
                var isHeld by remember(chapter) { mutableStateOf(false) }
                var touchedAt by remember(chapter) { mutableLongStateOf(-1L) }
                if (isWaiting) {
                    SideEffect { stage.below = null }
                    LaunchedEffect(chapter) {
                        snapshotFlow { chapter.pages.isNotEmpty() }.first { it }
                        if (touchedAt >= 0 && SystemClock.elapsedRealtime() - touchedAt < 2000) isHeld = true else isWaiting = false
                    }
                    FirstPage(around, chapter, reader.askedAt, onTouch = { touchedAt = SystemClock.elapsedRealtime() }, onRead = if (isHeld) { { isWaiting = false } } else null)
                } else if (reader.shape == Shape.STRIP) StripReader(around, stage, keys, prefs, pictures)
                else BookReader(around, stage, keys, prefs, pictures, chapter)
                if (isWaiting) RoundButton(Icons.back, "Back to the comic", Modifier.padding(start = 16.dp, top = upperEdge() + 4.dp), onPicture = true, onClick = onBack)
            }
            if (trouble != null) Box(Modifier.fillMaxSize().night(stage.night, SOME).page().verticalScroll(rememberScrollState()).padding(top = 88.dp, bottom = 32.dp), Alignment.Center) {
                CantOpen(trouble.first, trouble.second, isTrying = opening?.id == trouble.first.id, onAgain = { reader.read(trouble.first.id) }, onBack = onBack)
            }
            OpeningPage(around, opening.takeIf { chapter == null && trouble == null && reader.series != null && from != null }, stage.night, onBack)
            Controls(around, stage, prefs, chapter, trouble?.first, onBack)
        }
    }
}

/** In place of the pages, until the file of this [chapter] can be read. It comes with the first word about that, and makes room for the pages as soon as they are there. */
@Composable
private fun OpeningPage(around: Around, chapter: Chapter?, night: Night, onBack: () -> Unit) {
    val word = openingWord(around.reader)
    val isSlow = chapter != null && word != null
    var last by remember { mutableStateOf<Pair<Chapter, String>?>(null) }
    if (chapter != null && word != null && last != chapter to word) last = chapter to word
    AnimatedVisibility(isSlow, enter = fadeIn(COMES), exit = fadeOut(GOES)) {
        val (what, words) = last ?: return@AnimatedVisibility
        Box(Modifier.fillMaxSize().night(night, SOME)) {
            NotYet(around, what, words)
            RoundButton(Icons.back, "Back to the comic", Modifier.padding(start = 16.dp, top = upperEdge() + 4.dp), onPicture = true, onClick = onBack)
        }
    }
}

/** Everything that lies over the pages while somebody has asked for it. */
@Composable
private fun BoxScope.Controls(around: Around, stage: Stage, prefs: Prefs, chapter: LoadedChapter?, broken: Chapter?, onBack: () -> Unit) {
    val (graph, reader) = around.graph to around.reader
    val night = stage.night
    val hasPages = stage.below != null
    // Before the first page is here, there is nothing to control.
    val bars = stage.bars && hasPages
    val shape = reader.shape
    // Whoever tries out the brightness or the warmth sees only the page and that one slider, until a moment after the finger is gone.
    LaunchedEffect(stage, stage.isJudging) {
        val isJudging = stage.isJudging
        if (!isJudging) delay(300)
        animate(stage.others, if (isJudging) 0f else 1f, animationSpec = tween(if (isJudging) 120 else 150)) { value, _ -> stage.others = value }
    }
    val leaves = Modifier.graphicsLayer { alpha = stage.others }
    AnimatedVisibility(bars && broken == null, leaves, enter = fadeIn(COMES), exit = fadeOut(GOES)) { EdgeShade() }
    AnimatedVisibility(bars || broken != null, leaves.align(Alignment.TopCenter).semantics { paneTitle = "Reader controls" }, enter = fadeIn(COMES) + slideInVertically(tween(180, easing = LinearOutSlowInEasing)) { -it / 5 }, exit = fadeOut(GOES) + slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { -it / 10 }) {
        val series = reader.series
        val now = broken ?: chapter?.chapter
        val isChapter = now == null || now.hasName || now.title == null
        // What changes comes first. The upper bar has no room for much, and cuts off the end. On a small phone and with large text it goes without the word "page", or nobody could read which chapter it is.
        val isRoomy = textRoom == TextRoom.USUAL && LocalWindowInfo.current.containerDpSize.width >= 340.dp
        fun more(where: String?) = if (where == null) (if (isChapter) now?.label() else series?.title).orEmpty() else listOfNotNull((if (isRoomy) where else where.removePrefix("pages ").removePrefix("page ")).replaceFirstChar { it.uppercase() }, if (isChapter) now?.lowLabel() else series?.title).joinToString(", ")
        ReaderTopBar(
            now?.title ?: series?.title.orEmpty(), more = { more(stage.below?.let { below -> stage.seeking?.let(below::words) ?: below.where.words }.takeIf { broken == null }) }, night,
            onBack = onBack, onChapters = { stage.open = Open.CHAPTERS }, onReading = { stage.open = Open.READING }.takeIf { broken == null },
        )
    }
    val backwards = shape == Shape.PAGES && reader.series?.rightToLeft == true
    val hasBar = bars && chapter != null && broken == null
    AnimatedVisibility(hasBar, leaves.align(Alignment.BottomCenter), enter = fadeIn(COMES) + slideInVertically(tween(180, easing = LinearOutSlowInEasing)) { it / 5 }, exit = fadeOut(GOES) + slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { it / 10 }) {
        ReaderBottomBar(
            { stage.below }, backwards, mark = { mark(reader, stage) }, night,
            onSeek = { stage.seeking = it },
            onStep = { to -> if (to != stage.below?.where?.part) stage.below?.step(to) },
            onDone = { to ->
                val now = stage.below?.where?.part
                if (reader.wayBack?.let { it.chapter == reader.current?.chapter?.id && it.part == to } == true) reader.goBack() else if (to != now) stage.below?.seek(to)
            },
            onPrevious = reader.previous()?.let { row -> { reader.read(row.chapter.id) } },
            onNext = reader.next()?.let { row -> { reader.read(row.chapter.id) } },
        )
    }
    // The place where a finger rests gets sharp. While it moves, nobody could see it.
    LaunchedEffect(stage) {
        snapshotFlow { stage.seeking }.collectLatest {
            if (it != null) delay(80)
            stage.below?.look(it)
        }
    }
    var landing by remember { mutableFloatStateOf(0f) }
    stage.seeking?.let { landing = it }
    val isSeeking = stage.seeking != null && hasBar
    AnimatedVisibility(isSeeking, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(100)), exit = fadeOut(tween(80))) {
        val below = stage.below ?: return@AnimatedVisibility
        Landing({ landing }, backwards, below.isWide(landing), below.missing(landing), night) { with(below) { small(landing) } }
    }
    val back = reader.wayBack
    var words by remember { mutableStateOf("") }
    // From another chapter it also says in which one that is. After a strip has moved by itself, the words do that already.
    val other = reader.rows.firstOrNull { it.chapter.id == back?.chapter && it.chapter.id != reader.current?.chapter?.id }?.chapter?.lowLabel()
    if (back != null) words = if (other == null || back.words.startsWith(other)) back.words else "$other, ${back.words}"
    // One of the two at a time stands above the bar.
    val hasBack = hasBar && !isSeeking && back != null
    // Its words can need two lines, and what comes above it makes room for that.
    var backHigh by remember { mutableStateOf(48.dp) }
    val mayRoll = hasBar && !isSeeking && stage.below?.roll != null
    var isBeside by remember { mutableStateOf(false) }
    if (hasBack) isBeside = mayRoll
    AnimatedVisibility(hasBack, leaves.align(Alignment.BottomCenter), enter = fadeIn(COMES), exit = fadeOut(GOES)) { BackButton(words, night, isBeside, onHigh = { backHigh = it }, onClick = reader::goBack) }
    val hasRoll = mayRoll && back == null && stage.hasRolled
    AnimatedVisibility(hasRoll, leaves.align(Alignment.BottomCenter), enter = fadeIn(COMES), exit = fadeOut(GOES)) {
        RollBar(prefs.rollSpeed, night, onSpeed = { to ->
            graph.settings.change { it.copy(rollSpeed = to) }
            stage.below?.tryRoll()
        }) { stage.below?.roll?.invoke() }
    }
    val hasStart = mayRoll && !hasRoll
    var isSmall by remember { mutableStateOf(false) }
    if (hasStart) isSmall = hasBack
    AnimatedVisibility(hasStart, leaves.align(Alignment.BottomCenter), enter = fadeIn(COMES), exit = fadeOut(GOES)) { RollButton(isSmall, night) { stage.below?.roll?.invoke() } }
    val opening = reader.nowOpening?.chapter?.takeIf { (chapter != null || broken != null) && it.id != broken?.id && (hasBar || it.id != stage.nextInSight) }
    val word = openingWord(reader)
    var openingWords by remember { mutableStateOf("") }
    if (opening != null && word != null) openingWords = "$word ${opening.lowLabel()}"
    val hasOpening = opening != null && word != null && !isSeeking
    // Where it was, it also fades away.
    var over by remember { mutableStateOf(0.dp) }
    val inBetween = if (hasBack) backHigh + 16.dp else if (hasRoll) 68.dp else if (hasStart) 64.dp else 0.dp
    if (hasOpening) over = (if (hasBar) BAR_ROOM else 0.dp) + inBetween
    AnimatedVisibility(hasOpening, leaves.align(Alignment.BottomCenter), enter = fadeIn(COMES), exit = fadeOut(GOES)) { OpeningBar(openingWords, night, over) }
    // A message comes above the bar, and not over it.
    val edge = LocalLowerEdge.current
    val taken = (if (hasBar) lowerBarRoom() else if (hasOpening) lowerEdge() else 0.dp) + inBetween + (if (hasOpening) 64.dp else 0.dp)
    DisposableEffect(edge, taken) {
        edge.height = taken
        onDispose { edge.height = 0.dp }
    }

    val close = stage::close
    Sheet(stage.open.takeIf { it == Open.CHAPTERS }, close) {
        ChapterPicker(reader.rows, held(chapter?.chapter?.id)) {
            stage.open = Open.NOTHING
            stage.bars = false
            reader.read(it.chapter.id)
        }
    }
    val out = rememberWaysOut(graph, around.onNotice)
    Sheet(stage.open.takeIf { it == Open.READING || it == Open.PAGE }, close, scrim = 0.5f * stage.others, page = { it }, ground = { stage.others }) { what ->
        if (what == Open.PAGE) held(stage.picked)?.let { picked ->
            PageChoices(around, picked) { toOthers, make ->
                stage.close()
                if (toOthers) out.share(make) else out.save(make)
            }
        } else {
            val opened = held(chapter?.takeIf { it.isOnlyOpened }?.chapter?.id)
            // Who only has files needs no downloader.
            val passing = if (opened == null) Passing() else graph.downloads.passing.collectAsStateWithLifecycle().value
            ReadingChoices(
                held(shape), reader.series?.rightToLeft == true, prefs, stage,
                onShape = {
                    reader.stayHere()
                    reader.choose(it)
                },
                onDirection = reader::choose,
                onPrefs = graph.settings::change,
                stays = opened?.let { it !in passing },
                onStay = { yes -> opened?.let { graph.scope.launch { if (yes) graph.downloads.keep(listOf(it)) else graph.downloads.letPass(it, isTheirs = true) } } },
                onRoll = held(stage.below?.roll)?.let { roll ->
                    {
                        stage.open = Open.NOTHING
                        roll()
                    }
                },
                onPage = held(stage.below?.picked())?.let { picked -> { stage.pick(picked) } },
            )
        }
    }
}

private val COMES = tween<Float>(180, easing = LinearOutSlowInEasing)
private val GOES = tween<Float>(120, easing = FastOutLinearInEasing)

/** The place that is kept on the slider: the one from before a jump, and while a finger moves the knob, the one where the page still is. */
private fun mark(reader: Reader, stage: Stage): Float? {
    val back = reader.wayBack
    return if (back != null) back.part.takeIf { back.chapter == reader.current?.chapter?.id } else if (stage.seeking != null) stage.below?.where?.part else null
}

/** Android can close the app while a way back is still offered. */
private val WayBackSaver = listSaver<WayBack?, Any>(
    save = { if (it == null) emptyList() else listOf(it.chapter, it.place.page, it.place.inPage, it.part, it.words, it.reads, it.ranAlone, it.unread.size) + it.unread + it.slept.flatMap { one -> listOf(one.day, one.chapter, one.time) } },
    restore = {
        if (it.isEmpty()) null else {
            val numbers = it.drop(8).map { one -> one as Long }
            val (unread, slept) = (it[7] as Int).let { count -> numbers.take(count) to numbers.drop(count) }
            WayBack(
                it[0] as Long, Place(it[1] as Int, it[2] as Double), it[3] as Float, it[4] as String,
                unread, slept.chunked(3).map { (day, chapter, time) -> Slept(day, chapter, time) }, it[5] as Boolean, it[6] as Boolean,
            )
        }
    },
)

/** Room for about ten screens of pages, and less on a phone with little memory. */
private fun memoryFor(manager: ActivityManager?): Long {
    val info = ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }
    return if (manager?.isLowRamDevice == true) 48L shl 20 else (info.totalMem / 24).coerceIn(80L shl 20, 256L shl 20)
}

/**
 * The bars of the phone come and go with the controls. In a strip the first swipe from the side leaves the reader, as everywhere else, and one from the
 * upper edge brings those bars and the controls together. Page by page a swipe from the side turns the page, so there the first one only shows them for a moment.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SystemBars(stage: Stage, isStrip: Boolean, mayUndo: () -> Boolean) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    DisposableEffect(controller) { onDispose { if (mayUndo()) controller.show(WindowInsetsCompat.Type.systemBars()) } }
    LaunchedEffect(controller, isStrip) {
        controller.systemBarsBehavior = if (isStrip) WindowInsetsControllerCompat.BEHAVIOR_DEFAULT else WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
    LaunchedEffect(controller, stage.bars) {
        if (stage.bars) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
    // While the reader comes to the front the bars are still on their way out, and nobody has asked for them.
    var since by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { since = SystemClock.elapsedRealtime() }
    val areThere = WindowInsets.areStatusBarsVisible
    var wereGone by remember { mutableStateOf(false) }
    val life = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(areThere) {
        if (areThere && wereGone && isStrip && !stage.bars) {
            // A sheet and the list of the apps that a page can go to bring them too.
            val isAsked = stage.open == Open.NOTHING && life.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (isAsked && SystemClock.elapsedRealtime() - since > 500) stage.bars = true else controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        wereGone = !areThere
    }
}

/** The screen stays on while somebody reads, and for a while after they were there the last time. Then the phone's own time begins. */
@Composable
private fun StayAwake(stage: Stage, isOn: Boolean, mayUndo: () -> Boolean) {
    val view = LocalView.current
    LaunchedEffect(stage, isOn) {
        snapshotFlow { stage.touchedAt to stage.isRolling }.collectLatest { (at, isRolling) ->
            view.keepScreenOn = isOn || isRolling
            // Nobody touches the screen while it moves by itself.
            if (isRolling || !isOn) return@collectLatest
            delay(at + AWAKE - SystemClock.elapsedRealtime())
            view.keepScreenOn = false
        }
    }
    DisposableEffect(view) { onDispose { if (mayUndo()) view.keepScreenOn = false } }
}

@Composable
private fun StayUpright(upright: Boolean, mayUndo: () -> Boolean) {
    val activity = LocalView.current.context as? Activity ?: return
    DisposableEffect(upright) {
        // A tablet lies or stands as it likes, there is room for the strip either way.
        val small = activity.resources.configuration.smallestScreenWidthDp < 600
        if (upright && small) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { if (mayUndo()) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}
