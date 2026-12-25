package io.github.abuctf.yomu

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import io.github.abuctf.yomu.background.KeepGoingScreen
import io.github.abuctf.yomu.background.NightScreen
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.downloads.DownloadsScreen
import io.github.abuctf.yomu.downloads.StorageScreen
import io.github.abuctf.yomu.library.LibraryScreen
import io.github.abuctf.yomu.library.OpenSheets
import io.github.abuctf.yomu.library.SeriesScreen
import io.github.abuctf.yomu.look.BAR
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.Tab
import io.github.abuctf.yomu.look.TabFrame
import io.github.abuctf.yomu.look.Toast
import io.github.abuctf.yomu.look.YomuTheme
import io.github.abuctf.yomu.look.hasRail
import io.github.abuctf.yomu.look.hasTwoSides
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Keys
import io.github.abuctf.yomu.reader.ReaderScreen
import io.github.abuctf.yomu.search.ComicScreen
import io.github.abuctf.yomu.search.ComicsScreen
import io.github.abuctf.yomu.search.DiscoverScreen
import io.github.abuctf.yomu.search.KnownScreen
import io.github.abuctf.yomu.search.SearchScreen
import io.github.abuctf.yomu.search.ServerScreen
import io.github.abuctf.yomu.search.SourceScreen
import io.github.abuctf.yomu.search.TitleScreen
import io.github.abuctf.yomu.settings.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import yomu.source.SeriesKey

@Serializable data object ToLibrary : NavKey
@Serializable data object ToDiscover : NavKey
@Serializable data object ToSearch : NavKey
@Serializable data object ToDownloads : NavKey
@Serializable data object ToSettings : NavKey
@Serializable data object ToStorage : NavKey

/** What to do about a phone that stops downloads. */
@Serializable data object ToKeepGoing : NavKey

/** A dark screen that stays on until everything is here. */
@Serializable data object ToNight : NavKey
@Serializable data class ToSeries(val id: Long) : NavKey

/** All the series of one source. */
@Serializable data class ToSource(val id: String) : NavKey
@Serializable data object ToKnown : NavKey
@Serializable data class ToTitle(val id: String) : NavKey
@Serializable data object ToComics : NavKey
@Serializable data class ToComic(val source: String, val series: String) : NavKey

/** A new server, or signing in to one again. */
@Serializable data class ToServer(val id: String? = null) : NavKey

/** [handedOver] is when another app handed the file over. So the same file once more is a new reader. */
@Serializable data class ToReader(val seriesId: Long, val chapterId: Long, val handedOver: Long = 0) : NavKey

class MainActivity : ComponentActivity() {
    private val keys = Keys()
    private val graph get() = (application as YomuApp).graph
    private var handedOver by mutableStateOf<Uri?>(null)
    private var sentTo by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        // Clear on every version. Android 8 and 9 would paint the lower bar white, with the white buttons of a dark screen on it.
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // From the recent apps Android sends the last file again, and nobody asked for that.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
        setContent { Yomu(graph, keys, handedOver, { handedOver = null }, sentTo) { sentTo = null } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let { handedOver = it }
        // From one of our own notes.
        if (intent.hasExtra(Notes.TO) || intent.hasExtra(Notes.SERIES)) sentTo = intent
    }

    // Before Compose sees them, or the arrow keys would move its focus instead of the page. Lint takes the method for androidx's own.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        keys.press(event, graph.settings.prefs.value.volumeKeys) || super.dispatchKeyEvent(event)
}

/** A line at the bottom of the screen for a few seconds. [onGone] comes when it has left without its action. [other] is a second thing that can be done. */
class Notice(val text: String, val action: String? = null, val onGone: () -> Unit = {}, val other: Pair<String, () -> Unit>? = null, val onAction: () -> Unit = {})

private val NavKey?.tab get() = when (this) {
    ToLibrary -> Tab.LIBRARY
    ToDiscover -> Tab.DISCOVER
    ToDownloads -> Tab.DOWNLOADS
    else -> null
}

private val Tab.key: NavKey get() = when (this) {
    Tab.LIBRARY -> ToLibrary
    Tab.DISCOVER -> ToDiscover
    Tab.DOWNLOADS -> ToDownloads
}

/** Who has something to read wants to go on with it, and everybody else wants to find something. */
@Composable
fun Yomu(graph: Graph, keys: Keys, handedOver: Uri?, onOpened: () -> Unit, sentTo: Intent?, onArrived: () -> Unit) {
    var isEmpty by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(graph) { if (isEmpty == null) isEmpty = graph.library.isEmpty() }
    val first = when (isEmpty) {
        null -> {
            val look = graph.settings.prefs.collectAsStateWithLifecycle().value.look
            return YomuTheme(look) { Box(Modifier.fillMaxSize().background(ink.ground)) }
        }
        true -> Tab.DISCOVER
        false -> Tab.LIBRARY
    }
    Yomu(graph, keys, first, handedOver, onOpened, sentTo, onArrived)
}

@Composable
private fun Yomu(graph: Graph, keys: Keys, first: Tab, handedOver: Uri?, onOpened: () -> Unit, sentTo: Intent?, onArrived: () -> Unit) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val stack = rememberNavBackStack(first.key)
    var notice by remember { mutableStateOf<Notice?>(null) }
    fun show(new: Notice) {
        notice?.onGone?.invoke()
        notice = new
    }
    // The list of free comics is read while nobody waits for it.
    LaunchedEffect(graph) { withContext(Dispatchers.IO) { graph.shelf.sources } }
    LaunchedEffect(graph) { graph.isFull.collect { show(Notice("Your phone is full. Free some room and try again.")) } }
    // Each time someone comes back to the app, there may be new chapters in the folders. Not more than once in a minute.
    var lookedAt by remember { mutableLongStateOf(0L) }
    LifecycleStartEffect(graph) {
        val now = SystemClock.elapsedRealtime()
        if (lookedAt == 0L || now - lookedAt > 60_000) {
            lookedAt = now
            graph.scope.launch { graph.library.lookAgain() }
        }
        // Downloads run for as long as the app is on the screen. A short look at another app doesn't cut off a page.
        val work = graph.scope.launch {
            graph.hasDownloads.first { it }
            graph.background.notes.clear()
            launch { graph.downloads.lookForNew() }
            launch { graph.background.watch() }
            graph.downloads.work()
        }
        graph.isSeen.value = true
        onStopOrDispose {
            graph.isSeen.value = false
            graph.scope.launch {
                delay(20_000)
                work.cancel()
            }
        }
    }
    val busy by produceState(false, graph) {
        graph.hasDownloads.first { it }
        graph.downloads.status.map { all -> all.values.any { it.active } }.distinctUntilChanged().collect { value = it }
    }
    // Asked when the first download has begun, because then it is clear what for. No is an answer, and nobody asks again.
    val askForNotes = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(busy) {
        if (busy && Build.VERSION.SDK_INT >= 33 && !prefs.askedForNotes && !graph.background.notes.areAllowed) {
            graph.settings.change { it.copy(askedForNotes = true) }
            askForNotes.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(sentTo) {
        val intent = sentTo ?: return@LaunchedEffect
        val series = intent.getLongExtra(Notes.SERIES, 0)
        val chapter = intent.getLongExtra(Notes.CHAPTER, 0)
        // The series may be gone since the note was written.
        val there = series != 0L && graph.library.seriesNow(series)?.hidden == false
        if (there || series == 0L) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            if (there) stack += ToSeries(series) else stack += ToDownloads
            if (there && chapter != 0L) stack += ToReader(series, chapter, SystemClock.elapsedRealtime())
        }
        onArrived()
    }
    LaunchedEffect(handedOver) {
        val file = handedOver ?: return@LaunchedEffect
        val chapter = graph.library.openFile(file)?.let { graph.library.chapterNow(it) }
        if (chapter == null) show(Notice("That file can’t be opened. Yomu reads CBZ and ZIP.")) else {
            // On top of the first tab, not of the comic that was open before.
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            stack += ToSeries(chapter.seriesId)
            stack += ToReader(chapter.seriesId, chapter.id, SystemClock.elapsedRealtime())
        }
        onOpened()
    }

    YomuTheme(prefs.look) {
        SystemBarColors(prefs.look, reading = stack.lastOrNull() is ToReader || stack.lastOrNull() == ToNight)
        Box(Modifier.fillMaxSize().background(ink.ground)) {
            val barHeight = if (stack.lastOrNull().tab != null && !hasRail()) BAR else 0.dp
            val back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
            // A quick second tap still reaches the screen below.
            fun go(to: NavKey) {
                if (stack.last() != to) stack += to
            }
            // The tab that the app began with is below the other two. So "back" leads there first, and then out of the app.
            fun choose(tab: Tab) {
                while (stack.size > 1) stack.removeAt(stack.lastIndex)
                go(tab.key)
            }
            val toDiscover = { choose(Tab.DISCOVER) }
            val toSearch = { go(ToSearch) }
            val toSeries = { id: Long -> go(ToSeries(id)) }
            // The series that was tapped next to the library. When a tablet is turned or folded and there is room for one of the two, it is this one.
            var beside by rememberSaveable { mutableStateOf<Long?>(null) }
            val sheets = rememberSaveable(saver = OpenSheets.Saver) { OpenSheets() }
            val twoSides = hasTwoSides()
            LaunchedEffect(twoSides) {
                val id = beside ?: sheets.open()
                if (twoSides || id == null) return@LaunchedEffect
                beside = null
                val top = stack.last()
                if (top is ToSeries) stack.removeAt(stack.lastIndex)
                if (top is ToSeries || top == ToLibrary) stack += ToSeries(id)
            }
            val toRead = { series: Long, chapter: Long -> go(ToReader(series, chapter)) }
            val toServer = { id: String? -> go(ToServer(id)) }
            // The three tabs lie side by side and not on top of each other, so nothing moves between them.
            val tabs = setOf(ToLibrary, ToDiscover, ToDownloads).mapTo(HashSet()) { it.toString() }
            NavDisplay(
                backStack = stack,
                onBack = { back() },
                transitionSpec = {
                    if (initialState.key in tabs && targetState.key in tabs) EnterTransition.None togetherWith ExitTransition.None else fadeIn(tween(200)) togetherWith fadeOut(tween(200))
                },
                popTransitionSpec = {
                    if (initialState.key in tabs && targetState.key in tabs) EnterTransition.None togetherWith ExitTransition.None else fadeIn(tween(200)) togetherWith fadeOut(tween(200))
                },
                entryProvider = entryProvider {
                    entry<ToLibrary> {
                        TabFrame(Tab.LIBRARY, busy, ::choose) {
                            LibraryScreen(graph, toSeries, toRead, onSettings = { go(ToSettings) }, toDiscover, toSearch, onServer = { toServer(null) }, onNotice = ::show, sheets, onStorage = { go(ToStorage) }, onBeside = { beside = it })
                        }
                    }
                    entry<ToDiscover> {
                        TabFrame(Tab.DISCOVER, busy, ::choose) { DiscoverScreen(graph, toSeries, toSearch, onServer = { toServer(null) }, onComic = { go(ToComic(it.source, it.series)) }, onComics = { go(ToComics) }, onKnown = { go(if (it == null) ToKnown else ToTitle(it)) }, onNotice = ::show) }
                    }
                    entry<ToSearch> { SearchScreen(graph, toSeries, toServer, onSource = { go(ToSource(it)) }, onComic = { go(ToComic(it.source, it.series)) }, onStorage = { go(ToStorage) }, onBack = { back() }, onNotice = ::show) }
                    entry<ToDownloads> {
                        TabFrame(Tab.DOWNLOADS, busy, ::choose) { DownloadsScreen(graph, toSeries, toRead, toDiscover, toServer, onStorage = { go(ToStorage) }, onKeepGoing = { go(ToKeepGoing) }, onNight = { go(ToNight) }, onNotice = ::show) }
                    }
                    entry<ToSeries> { key ->
                        if (hasTwoSides()) TabFrame(Tab.LIBRARY, busy, ::choose) {
                            LibraryScreen(graph, toSeries, toRead, onSettings = { go(ToSettings) }, toDiscover, toSearch, onServer = { toServer(null) }, onNotice = ::show, sheets, onStorage = { go(ToStorage) }, open = key.id, onBeside = { beside = it })
                        } else {
                            // Not for the page that is about to leave because a tablet was turned: another series takes its place, with what was chosen in it.
                            LaunchedEffect(key.id) { if (stack.lastOrNull() == key) sheets.only(key.id) }
                            SeriesScreen(graph, key.id, onRead = { go(ToReader(key.id, it)) }, onStorage = { go(ToStorage) }, onBack = { back() }, onGone = { stack.remove(key) }, onNotice = ::show, sheet = sheets.of(key.id))
                        }
                    }
                    entry<ToKnown> { KnownScreen(graph, onBack = { back() }) }
                    entry<ToTitle> { key -> TitleScreen(graph, key.id, onComic = { go(ToComic(it.source, it.series)) }, onBack = { back() }) }
                    entry<ToComics> { ComicsScreen(graph, onOpen = { go(ToComic(it.source, it.series)) }, onBack = { back() }) }
                    entry<ToComic> { key -> ComicScreen(graph, SeriesKey(key.source, key.series), toSeries, toServer, onStorage = { go(ToStorage) }, onBack = { back() }, onNotice = ::show) }
                    entry<ToSource> { key -> SourceScreen(graph, key.id, toSeries, toServer, onStorage = { go(ToStorage) }, onBack = { back() }, onNotice = ::show) }
                    entry<ToServer> { key ->
                        ServerScreen(
                            graph, key.id,
                            onDone = { id ->
                                stack.remove(key)
                                go(ToSource(id))
                            },
                            onBack = { back() }, onNotice = ::show,
                        )
                    }
                    entry<ToReader> { key ->
                        // Another series takes the place of this one, so that "back" doesn't lead through all of them.
                        ReaderScreen(
                            graph, key.seriesId, key.chapterId, keys,
                            onSeries = { id ->
                                stack.remove(key)
                                go(ToSeries(id))
                            },
                            onRead = { series, chapter ->
                                stack.remove(key)
                                go(ToReader(series, chapter))
                            },
                            onBack = { back() },
                        )
                    }
                    entry<ToSettings> { SettingsScreen(graph, toSeries, onStorage = { go(ToStorage) }, onKeepGoing = { go(ToKeepGoing) }, onBack = { back() }, onNotice = ::show) }
                    entry<ToKeepGoing> { KeepGoingScreen(graph, onNight = { go(ToNight) }, onBack = { back() }) }
                    entry<ToNight> { NightScreen(graph, onBack = { back() }) }
                    entry<ToStorage> { StorageScreen(graph, onBack = { back() }, onNotice = ::show) }
                },
            )
            notice?.let { now ->
                LaunchedEffect(now) {
                    delay(if (now.action == null) 5000 else 10_000)
                    notice = null
                    now.onGone()
                }
                Toast(
                    now.text,
                    listOfNotNull(now.other, now.action?.let { it to now.onAction }).map { (label, act) ->
                        label to {
                            notice = null
                            act()
                        }
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = maxOf(barHeight, LocalLowerEdge.current.height)).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** Dark signs on a light bar and the other way round, also when the app doesn't look like the phone. The reader is always dark. */
@Composable
private fun SystemBarColors(look: Look, reading: Boolean) {
    val view = LocalView.current
    val dark = reading || if (look == Look.PHONE) isSystemInDarkTheme() else look == Look.NIGHT
    LaunchedEffect(dark) {
        val window = (view.context as? android.app.Activity)?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
