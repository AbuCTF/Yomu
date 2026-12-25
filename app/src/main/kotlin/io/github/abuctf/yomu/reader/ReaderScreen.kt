package io.github.abuctf.yomu.reader

import android.app.Activity
import android.app.ActivityManager
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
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
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Backdrop
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.LocalNight
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.night
import io.github.abuctf.yomu.look.page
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
) {
    // The book says which way it is read, not the language of the phone.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { OpenReader(graph, seriesId, chapterId, keys, onRead, onDiscover, onComic, onBack, onNotice) }
}

@Composable
private fun OpenReader(
    graph: Graph, seriesId: Long, chapterId: Long, keys: Keys, onRead: (Long, Long) -> Unit, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val reader = remember(seriesId) { Reader(graph.library, { graph.downloads }, seriesId, scope, graph.scope) }
    val since = remember(chapterId) { SystemClock.elapsedRealtime() }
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
    val stage = remember { Stage(Night(prefs.light, prefs.warmth)) }

    // Not always the one that was tapped. After Android closed the app, it goes on with the one that was being read.
    var here by rememberSaveable(chapterId) { mutableLongStateOf(0L) }
    var kept by rememberSaveable(chapterId, stateSaver = WayBackSaver) { mutableStateOf<WayBack?>(null) }
    LaunchedEffect(reader) {
        if (here == 0L) reader.read(chapterId) else reader.read(here, comesBack = true)
        if (kept != null) reader.wayBack = kept
        launch { snapshotFlow { reader.wayBack }.collect { kept = it } }
        snapshotFlow { reader.current?.chapter?.id }.collect { if (it != null) here = it }
    }
    LaunchedEffect(reader.isLost) { if (reader.isLost) onBack() }
    DisposableEffect(reader) { onDispose { reader.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reader.save(withScene = true) }

    // Somebody who listens to the screen has to find the controls where they were.
    val accessibility = remember { context.getSystemService<AccessibilityManager>() }
    LaunchedEffect(stage.bars) { stage.isSpoken = accessibility?.isTouchExplorationEnabled == true }
    LaunchedEffect(stage.bars) { keys.hasControls = stage.bars }

    val me = remember { Any() }
    DisposableEffect(me) {
        keys.owner = me
        onDispose { if (keys.owner === me) keys.owner = null }
    }
    HideSystemBars(hidden = !stage.bars) { keys.owner == null || keys.owner === me }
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

    CompositionLocalProvider(LocalNight provides Modifier.night(stage.night, SOME)) {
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
                    FirstPage(around, chapter, since, onTouch = { touchedAt = SystemClock.elapsedRealtime() }, onRead = if (isHeld) { { isWaiting = false } } else null)
                } else if (reader.shape == Shape.STRIP) StripReader(around, stage, keys, prefs, pictures)
                else BookReader(around, stage, keys, prefs, pictures, chapter)
                if (isWaiting) RoundButton(Icons.back, "Back to the series", Modifier.padding(start = 16.dp, top = upperEdge() + 4.dp), onPicture = true, onClick = onBack)
            }
            if (trouble != null) Box(Modifier.fillMaxSize().night(stage.night, SOME).page().verticalScroll(rememberScrollState()).padding(top = 88.dp, bottom = 32.dp), Alignment.Center) {
                CantOpen(trouble.first, trouble.second, onAgain = { reader.read(trouble.first.id) }, onBack = onBack)
            }
            Controls(graph, reader, stage, prefs, chapter, trouble?.first, onBack)
        }
    }
}

/** Everything that lies over the pages while somebody has asked for it. */
@Composable
private fun BoxScope.Controls(graph: Graph, reader: Reader, stage: Stage, prefs: Prefs, chapter: LoadedChapter?, broken: Chapter?, onBack: () -> Unit) {
    val night = stage.night
    val hasPages = stage.below != null
    // Before the first page is here, there is nothing to control.
    val bars = stage.bars && hasPages
    val shape = reader.shape
    AnimatedVisibility(bars && broken == null, enter = fadeIn(COMES), exit = fadeOut(GOES)) { EdgeShade() }
    AnimatedVisibility(bars || broken != null, Modifier.align(Alignment.TopCenter), enter = fadeIn(COMES) + slideInVertically(tween(180, easing = LinearOutSlowInEasing)) { -it / 5 }, exit = fadeOut(GOES) + slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { -it / 10 }) {
        val series = reader.series
        val now = broken ?: chapter?.chapter
        val name = if (now == null || now.hasName || now.title == null) now?.label() else series?.title
        ReaderTopBar(
            now?.title ?: series?.title.orEmpty(), more = { listOfNotNull(name, stage.below?.let { below -> stage.seeking?.let(below::words) ?: below.where.words }.takeIf { broken == null }).joinToString(", ") }, night,
            onBack = onBack, onChapters = { stage.open = Open.CHAPTERS }, onReading = { stage.open = Open.READING }.takeIf { broken == null },
        )
    }
    val backwards = shape == Shape.PAGES && reader.series?.rightToLeft == true
    val hasBar = bars && chapter != null && broken == null
    AnimatedVisibility(hasBar, Modifier.align(Alignment.BottomCenter), enter = fadeIn(COMES) + slideInVertically(tween(180, easing = LinearOutSlowInEasing)) { it / 5 }, exit = fadeOut(GOES) + slideOutVertically(tween(120, easing = FastOutLinearInEasing)) { it / 10 }) {
        ReaderBottomBar(
            { stage.below }, backwards, mark = { mark(reader, stage) }, night,
            onSeek = { stage.seeking = it },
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
    // One thing at a time stands above the bar.
    val back = reader.wayBack
    var words by remember { mutableStateOf("") }
    if (back != null) words = back.words
    val hasBack = hasBar && !isSeeking && back != null
    AnimatedVisibility(hasBack, Modifier.align(Alignment.BottomCenter), enter = fadeIn(COMES), exit = fadeOut(GOES)) { BackButton(words, night, onClick = reader::goBack) }
    val hasRoll = hasBar && !isSeeking && back == null && stage.hasRolled && stage.below?.roll != null
    AnimatedVisibility(hasRoll, Modifier.align(Alignment.BottomCenter), enter = fadeIn(COMES), exit = fadeOut(GOES)) {
        RollBar(prefs.rollSpeed, night, onSpeed = { to ->
            graph.settings.change { it.copy(rollSpeed = to) }
            stage.below?.tryRoll()
        }) { stage.below?.roll?.invoke() }
    }
    // A message comes above the bar, and not over it.
    val edge = LocalLowerEdge.current
    val taken = if (hasBar) lowerBarRoom() + (if (hasRoll || hasBack) 64.dp else 0.dp) else 0.dp
    DisposableEffect(edge, taken) {
        edge.height = taken
        onDispose { edge.height = 0.dp }
    }

    val close = { stage.open = Open.NOTHING }
    Sheet(stage.open.takeIf { it == Open.CHAPTERS }, close) {
        ChapterPicker(reader.rows, held(chapter?.chapter?.id)) {
            stage.open = Open.NOTHING
            stage.bars = false
            reader.read(it.chapter.id)
        }
    }
    // While somebody tries out the brightness or the warmth, the page can be seen as it is.
    var isJudging by remember { mutableStateOf(false) }
    val scrim by animateFloatAsState(if (isJudging) 0f else 0.5f, tween(120), label = "scrim")
    Sheet(stage.open.takeIf { it == Open.READING }, close, scrim) {
        ReadingChoices(
            held(shape), reader.series?.rightToLeft == true, prefs, night,
            onShape = {
                reader.stayHere()
                reader.choose(it)
            },
            onDirection = reader::choose,
            onPrefs = graph.settings::change,
            onRoll = held(stage.below?.roll)?.let { roll ->
                {
                    stage.open = Open.NOTHING
                    roll()
                }
            },
            onJudge = { isJudging = it },
        )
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
    save = { if (it == null) emptyList() else listOf(it.chapter, it.place.page, it.place.inPage, it.part, it.words) + it.unread },
    restore = { if (it.isEmpty()) null else WayBack(it[0] as Long, Place(it[1] as Int, it[2] as Double), it[3] as Float, it[4] as String, it.drop(5).map { id -> id as Long }) },
)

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
