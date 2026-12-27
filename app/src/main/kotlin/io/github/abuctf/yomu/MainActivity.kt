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
import androidx.activity.compose.LocalActivity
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent
import io.github.abuctf.yomu.background.KeepGoingScreen
import io.github.abuctf.yomu.background.NightScreen
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.data.LocalCovers
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.DownloadsScreen
import io.github.abuctf.yomu.downloads.Stand
import io.github.abuctf.yomu.downloads.StorageScreen
import io.github.abuctf.yomu.downloads.unsavedWords
import io.github.abuctf.yomu.library.HistoryScreen
import io.github.abuctf.yomu.library.LibraryScreen
import io.github.abuctf.yomu.library.OpenFile
import io.github.abuctf.yomu.library.OpenSheets
import io.github.abuctf.yomu.library.SeriesScreen
import io.github.abuctf.yomu.look.Arriving
import io.github.abuctf.yomu.look.FIRST
import io.github.abuctf.yomu.look.Frames
import io.github.abuctf.yomu.look.Growing
import io.github.abuctf.yomu.look.Growth
import io.github.abuctf.yomu.look.Lights
import io.github.abuctf.yomu.look.LocalArriving
import io.github.abuctf.yomu.look.LocalLights
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.LocalToTop
import io.github.abuctf.yomu.look.LowerEdge
import io.github.abuctf.yomu.look.Tab
import io.github.abuctf.yomu.look.Tabs
import io.github.abuctf.yomu.look.WithTabs
import io.github.abuctf.yomu.look.YomuTheme
import io.github.abuctf.yomu.look.barHeight
import io.github.abuctf.yomu.look.hasRail
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.moving.MovingScreen
import io.github.abuctf.yomu.reader.Keys
import io.github.abuctf.yomu.reader.ReaderScreen
import io.github.abuctf.yomu.search.CatalogScreen
import io.github.abuctf.yomu.search.ComicScreen
import io.github.abuctf.yomu.search.ComicsScreen
import io.github.abuctf.yomu.search.DiscoverScreen
import io.github.abuctf.yomu.search.LocalInFront
import io.github.abuctf.yomu.search.SearchScreen
import io.github.abuctf.yomu.search.ServerScreen
import io.github.abuctf.yomu.search.SourceScreen
import io.github.abuctf.yomu.search.TitleScreen
import io.github.abuctf.yomu.settings.CreditsScreen
import io.github.abuctf.yomu.settings.NewerScreen
import io.github.abuctf.yomu.settings.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import yomu.source.SeriesKey
import yomu.sources.catalog.Listed

@Serializable data object ToLibrary : NavKey
@Serializable data object ToDiscover : NavKey
@Serializable data object ToSearch : NavKey
@Serializable data object ToDownloads : NavKey
@Serializable data object ToSettings : NavKey
@Serializable data object ToStorage : NavKey

/** What was read on which day. */
@Serializable data object ToHistory : NavKey

/** Whose work is in the app. */
@Serializable data object ToCredits : NavKey

/** From another app into this one. */
@Serializable data object ToMoving : NavKey

/** What is different in a newer Yomu. */
@Serializable data object ToNewer : NavKey

/** What to do about a phone that stops downloads. */
@Serializable data object ToKeepGoing : NavKey

/** A dark screen that stays on until everything is here. */
@Serializable data object ToNight : NavKey
@Serializable data class ToSeries(val id: Long) : NavKey

/** All the series of one source. */
@Serializable data class ToSource(val id: String) : NavKey

/** Everything that the partners have, or that one of them has, with filters. [genre] is what somebody came for. Each [visit] begins with that, and not with the filters of the one before. */
@Serializable data class ToCatalog(val partner: String? = null, val genre: String? = null, val visit: Long = 0) : NavKey
@Serializable data class ToTitle(val id: String) : NavKey
@Serializable data class ToComics(val mood: String? = null, val freeOnly: Boolean = false, val all: Boolean = false) : NavKey

/** The page of one comic. Each [visit] begins at its top, and "back" leads to where somebody was. */
@Serializable data class ToComic(val source: String, val series: String, val visit: Long = 0) : NavKey

/** A new server, or signing in to one again. */
@Serializable data class ToServer(val id: String? = null) : NavKey

/** [handedOver] is when another app handed the file over. So the same file once more is a new reader. With [comesBack] it was open when Yomu left the screen, and goes on right there. */
@Serializable data class ToReader(val seriesId: Long, val chapterId: Long, val handedOver: Long = 0, val comesBack: Boolean = false) : NavKey

/** The same screen about the same thing, whenever somebody came there. */
private fun NavKey.isLike(other: NavKey) = withoutVisit() == other.withoutVisit()
private fun NavKey.withoutVisit() = when (this) {
    is ToCatalog -> copy(visit = 0)
    is ToComic -> copy(visit = 0)
    else -> this
}

/**
 * Puts [to] on top. From one comic to a similar one, and from that back to the first, or to the comics of its genre: each of them is there once,
 * and so every way back has an end.
 */
internal fun MutableList<NavKey>.lead(to: NavKey) {
    if (to is ToComic || to is ToCatalog) removeAll { it.isLike(to) }
    // What was between two that are the same is gone, and nobody wants to go back from a screen to itself.
    for (i in lastIndex downTo 1) if (this[i] == this[i - 1]) removeAt(i)
    add(to)
}

/** What a screen is called, here and in everything that keeps something for it. The library has a name of its own for it, and that one is a secret. */
private fun nameOf(screen: NavKey): Any = screen.toString()
private val READER = nameOf(ToReader(0, 0)).toString().substringBefore('(') + "("
private val Any.isReader get() = toString().startsWith(READER)

/** Three of them have a tab, and on those that belong to one the tabs are still there. */
private val NavKey?.hasTabs get() = tab != null || this == ToSearch || this is ToComics || this is ToCatalog

/** At the side of the screen the tabs are in nobody's way. Only what is read has all of it, and what stays on all night. */
private val NavKey?.hasRail get() = this !is ToReader && this != ToNight

/** With room for the tabs on every screen that has them. A phone that is turned doesn't make another screen of it. */
private inline fun <reified K : NavKey> EntryProviderScope<NavKey>.shows(noinline content: @Composable (K) -> Unit) = entry<K>(clazzContentKey = { nameOf(it) }) { key ->
    WithTabs(if (hasRail()) key.hasRail else key.hasTabs) { content(key) }
}

class MainActivity : ComponentActivity() {
    private val keys = Keys()
    private val searches = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val graph get() = (application as YomuApp).graph
    private var handedOver by mutableStateOf<Uri?>(null)
    private var sentTo by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val start = installSplashScreen()
        // White signs in both bars, because every page is dark enough for them.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        graph.settings.shade?.let { window.setBackgroundDrawable(it.page.toArgb().toDrawable()) }
        // From the recent apps Android sends the last file again, and nobody asked for that.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
        // Unless Android closed Yomu before that file was open. A large one takes a while, and somebody can look at something else meanwhile.
        savedInstanceState?.getString(FILE)?.let { handedOver = it.toUri() }
        if (savedInstanceState == null && handedOver == null && sentTo == null) hold(start, graph)
        setContent { Yomu(graph, keys, handedOver, { handedOver = null }, sentTo, { sentTo = null }, searches) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        handedOver?.let { outState.putString(FILE, it.toString()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let { handedOver = it }
        // Only from one of our own notes and widgets.
        if ((intent.hasExtra(Notes.TO) || intent.hasExtra(Notes.SERIES)) && graph.background.notes.isOurs(intent)) sentTo = intent
    }

    // Before Compose sees them, or the arrow keys would move its focus instead of the page. Lint takes the method for androidx's own.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        // The reader may lie below a file that is just being opened, and nobody sees it turn its pages.
        handedOver == null && keys.press(event, graph.settings.prefs.value.volumeKeys) || super.dispatchKeyEvent(event) || press(event)

    /** What a keyboard can do everywhere. The release belongs to the press, or Android would make a second "back" of it. */
    private fun press(event: KeyEvent): Boolean {
        val isFirst = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        return when {
            event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers() -> true.also { if (isFirst) onBackPressedDispatcher.onBackPressed() }
            event.keyCode == KeyEvent.KEYCODE_F && event.isCtrlPressed -> true.also { if (isFirst) searches.tryEmit(Unit) }
            else -> false
        }
    }

    private companion object {
        const val FILE = "file"
    }
}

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

/** What was being read when Yomu left the screen, if that is less than two hours ago. Phones with little memory end an app early, and nobody should have to notice. */
private suspend fun Graph.wasReading(): ToReader? {
    val (chapter, at) = settings.leftOpen ?: return null
    // Only once. If it ends the app, the next start leads to the library.
    settings.leftOpen = null
    if (System.currentTimeMillis() - at !in 0 until 2 * 60 * 60_000L) return null
    val row = library.chapterNow(chapter)?.takeIf { it.state != State.GONE } ?: return null
    val series = library.seriesNow(row.seriesId)?.takeIf { !it.hidden } ?: return null
    // It was read to its end and made room for others. Opening it would download it again.
    if (row.state == State.AWAY && library.progress(series, row)?.finished == true) return null
    return ToReader(row.seriesId, row.id, comesBack = true)
}

/** Who has something to read wants to go on with it, and everybody else wants to find something. */
@Composable
fun Yomu(graph: Graph, keys: Keys, handedOver: Uri?, onOpened: () -> Unit, sentTo: Intent?, onArrived: () -> Unit, searches: Flow<Unit>) {
    var isEmpty by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var reading by remember { mutableStateOf<ToReader?>(null) }
    val context = LocalContext.current
    LaunchedEffect(graph) {
        if (isEmpty == null) {
            if (handedOver == null && sentTo == null) reading = graph.wasReading()
            isEmpty = graph.library.isEmpty()
        }
        // What the version before has drawn on the home screen may lead nowhere in this one.
        if (withContext(Dispatchers.IO) { context.hasOpened() }) graph.scope.launch {
            graph.widgets.draw()
            graph.shortcuts.draw()
        }
    }
    val lights = remember(graph) { Lights(graph.settings.shade ?: FIRST) }
    val look by remember(graph) { graph.settings.prefs.map { it.look } }.collectAsStateWithLifecycle(remember(graph) { graph.settings.prefs.value.look })
    LifecycleStartEffect(lights) { onStopOrDispose { graph.settings.shade = lights.light.shade } }
    YomuTheme(look, lights) {
        when (isEmpty) {
            null -> Opening()
            else -> Yomu(graph, keys, if (isEmpty == true) Tab.DISCOVER else Tab.LIBRARY, reading, handedOver, onOpened, sentTo, onArrived, searches)
        }
    }
}

@Composable
private fun Yomu(graph: Graph, keys: Keys, first: Tab, reading: ToReader?, handedOver: Uri?, onOpened: () -> Unit, sentTo: Intent?, onArrived: () -> Unit, searches: Flow<Unit>) {
    val stack = rememberNavBackStack(*listOfNotNull(first.key, reading?.let { ToSeries(it.seriesId) }, reading).toTypedArray())
    val notices = remember(graph) { Notices(graph.scope) { graph.scope.launch { if (graph.hasDownloads.first()) graph.downloads.undoIsOver() } } }
    // It goes with the screen too, and nobody can press it any more.
    DisposableEffect(notices) { onDispose { notices.now?.let(notices::end) } }
    // The list of free comics is read while nobody waits for it.
    LaunchedEffect(graph) {
        withContext(Dispatchers.IO) { graph.shelf.sources }
        graph.lists.open()
    }
    LaunchedEffect(graph) { graph.isFull.collect { notices.show(Notice(unsavedWords(withContext(Dispatchers.IO) { graph.library.files.free() }))) } }
    LifecycleStartEffect(graph) {
        graph.scope.launch { graph.library.lookNow() }
        // Downloads run for as long as the app is on the screen. A short look at another app doesn't cut off a page.
        val work = graph.scope.launch {
            graph.hasDownloads.first { it }
            graph.background.notes.clear()
            graph.downloads.showTruth()
            launch { graph.downloads.lookForNew() }
            launch { graph.background.watch() }
            graph.downloads.work()
        }
        graph.isSeen.value = true
        onStopOrDispose {
            graph.isSeen.value = false
            // The reader itself says what is open in it.
            if (stack.lastOrNull() !is ToReader) graph.settings.leftOpen = null
            graph.scope.launch { graph.widgets.follow() }
            graph.scope.launch {
                // The reader writes down its place in the same moment.
                delay(1000)
                graph.shortcuts.draw()
            }
            graph.scope.launch {
                delay(20_000)
                work.cancel()
            }
        }
    }
    // How far the chapter has come that is arriving, or the first one that waits. Null while there is none.
    val arriving by produceState<Arriving?>(null, graph) {
        graph.hasDownloads.first { it }
        graph.downloads.calmStatus.map { calm -> calm?.now?.let { it.done / it.total.coerceAtLeast(1).toFloat() to (calm.going != Stand.GOING) } }
            .distinctUntilChanged().collect { value = it?.let { (part, waits) -> Arriving(part, waits) } }
    }
    val busy by remember { derivedStateOf { arriving != null } }
    // Asked when somebody closes the reader while chapters still come, or new ones will, because then it is clear what for. No is an answer, and nobody asks again.
    val askForNotes = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val isReading = stack.lastOrNull() is ToReader
    var wasReading by rememberSaveable { mutableStateOf(isReading) }
    LaunchedEffect(isReading) {
        val hasClosed = wasReading && !isReading
        wasReading = isReading
        graph.isReading.value = isReading
        val getsNews = busy || graph.known.origins.value?.any { (it.newToo || it.tellNew) && it.finished != true } == true
        if (hasClosed && getsNews && Build.VERSION.SDK_INT >= 33 && !graph.background.notes.hasPermission && graph.asks.mayAsk(Ask.NOTES)) askForNotes.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    // Somebody who has left for the test finds what came of it, even if the phone has ended Yomu in between.
    LaunchedEffect(graph) {
        val trial = withContext(Dispatchers.IO) { graph.background.beat.trial }
        if (trial.isOn.value && ToKeepGoing !in stack) stack += ToKeepGoing
        // If something else was asked in this visit, the next one is early enough. And nothing comes over a chapter that somebody reads.
        combine(trial.isWanted, graph.isSeen, graph.isReading) { wanted, seen, reads -> wanted && seen && !reads }.distinctUntilChanged().collect { yes ->
            if (!yes) return@collect
            // The sheet goes down first.
            delay(100)
            if (!graph.asks.mayAsk(Ask.STEPS)) return@collect
            // Somebody may have opened a chapter in this very moment.
            snapshotFlow { stack.lastOrNull() !is ToReader }.first { it }
            if (!trial.isWanted.value) return@collect
            trial.shown()
            if (stack.last() != ToKeepGoing) stack += ToKeepGoing
        }
    }
    LaunchedEffect(sentTo) {
        val intent = sentTo ?: return@LaunchedEffect
        val series = intent.getLongExtra(Notes.SERIES, 0)
        // The series may be gone since the note was written.
        val there = series != 0L && graph.library.seriesNow(series)?.hidden == false
        val chapter = if (there && intent.getBooleanExtra(Notes.READ_ON, false)) graph.library.nexts.first()[series]?.chapter?.id ?: 0L else intent.getLongExtra(Notes.CHAPTER, 0)
        if (there || series == 0L) {
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            val to = if (there) ToSeries(series) else when (intent.getStringExtra(Notes.TO)) {
                Notes.DISCOVER -> ToDiscover
                Notes.LIBRARY -> ToLibrary
                Notes.SEARCH -> ToSearch.also { graph.finder.type("") }
                else -> ToDownloads
            }
            if (stack.last() != to) stack += to
            if (intent.getBooleanExtra(Notes.GO_ON, false)) graph.downloads.pause(false)
            if (there && chapter != 0L) stack += ToReader(series, chapter, SystemClock.elapsedRealtime())
        }
        onArrived()
    }
    // Whoever has picked a folder wants to see what is in it. Only once, or it would end what they are reading by then.
    LaunchedEffect(graph) {
        graph.library.wantsToShow.filter { it }.collect {
            graph.library.wantsToShow.value = false
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            if (stack.last() != ToLibrary) stack += ToLibrary
        }
    }

    val lights = LocalLights.current
    val window = LocalActivity.current?.window
    val context = LocalContext.current
    val frames = remember(context) { Frames(context) }
    val growth = remember(frames) { Growth { frames.areInTime } }
    LaunchedEffect(lights, growth) { lights.follow(growth) { stack.map(::nameOf) } }
    LaunchedEffect(growth, window) { if (window != null) snapshotFlow { growth.isMoving }.collectLatest { if (it) frames.watch(window) } }
    val toTop = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    // What each tab looked like when somebody left it. The stack forgets a screen that is taken from it.
    val left = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalArriving provides { arriving }, LocalCovers provides graph.library.covers, LocalLowerEdge provides remember { LowerEdge() }, LocalToTop provides toTop) {
        Box(Modifier.fillMaxSize().page()) {
            val back = {
                if (stack.size > 1) {
                    growth.close(nameOf(stack.last()), nameOf(stack[stack.lastIndex - 1]))
                    stack.removeAt(stack.lastIndex)
                }
            }
            // A quick second tap still reaches the screen below.
            fun go(to: NavKey) {
                if (stack.last().isLike(to)) return
                // The page of a comic comes out of the card that was touched.
                if (to is ToSeries || to is ToComic || to is ToTitle) growth.open(nameOf(to), nameOf(stack.last())) else growth.end()
                stack.lead(to)
            }
            // The tab that the app began with is below the other two. So "back" leads there first, and then out of the app.
            fun choose(tab: Tab) {
                if (stack.last() == tab.key) return Unit.also { toTop.tryEmit(Unit) }
                while (stack.size > 1 && stack.last() != tab.key) stack.removeAt(stack.lastIndex)
                go(tab.key)
            }
            val toDiscover = { choose(Tab.DISCOVER) }
            // A new search begins empty. The one before is among the recent ones.
            val toSearch = {
                graph.finder.type("")
                go(ToSearch)
            }
            // A line that comes by itself waits until nobody reads, and until every other one has gone. One of those may have an "Undo". Whoever is [there] by then has seen it already.
            suspend fun hasRoomFor(there: Any): Boolean {
                fun isFree() = stack.last() == there || notices.now == null && stack.last().let { it !is ToReader && it != ToNight }
                // Two of them can wait for the same moment, and then the second one waits for the first.
                while (!isFree()) snapshotFlow { isFree() }.first { it }
                return stack.last() != there
            }
            LaunchedEffect(graph) {
                graph.movingIn.isDone.collectLatest {
                    if (hasRoomFor(ToMoving) && graph.movingIn.now.value?.isLooking == false) notices.show(Notice("Yomu has looked for your comics", "Show") { go(ToMoving) })
                }
            }
            LaunchedEffect(graph) {
                combine(graph.newer.release, graph.isSeen) { release, seen -> release.takeIf { seen } }.distinctUntilChanged().collectLatest { release ->
                    if (release == null || !withContext(Dispatchers.IO) { graph.newer.isUntold(release) }) return@collectLatest
                    val isNews = hasRoomFor(ToNewer)
                    graph.newer.told(release)
                    if (isNews) notices.show(Notice("Yomu ${release.version} is out", "What’s new") { go(ToNewer) })
                }
            }
            LaunchedEffect(searches) { searches.collect { if (ToSearch in stack) while (stack.last() != ToSearch) stack.removeAt(stack.lastIndex) else toSearch() } }
            val toSeries = { id: Long -> go(ToSeries(id)) }
            val sheets = rememberSaveable(saver = OpenSheets.Saver) { OpenSheets() }
            val toRead = { series: Long, chapter: Long -> go(ToReader(series, chapter)) }
            val toServer = { id: String? -> go(ToServer(id)) }
            val toComic = { key: SeriesKey -> go(ToComic(key.source, key.series, SystemClock.elapsedRealtime())) }
            fun toCatalog(partner: String? = null, genre: String? = null) = go(ToCatalog(partner, genre, SystemClock.elapsedRealtime()))
            val toGenre = { genre: String -> toCatalog(genre = genre) }
            // The three tabs lie side by side and not on top of each other, so nothing moves between them. Everywhere else the one is gone before the other comes, because two texts on one ground can't be read.
            val tabs = setOf(ToLibrary, ToDiscover, ToDownloads).mapTo(HashSet(), ::nameOf)
            val (search, discover) = nameOf(ToSearch) to nameOf(ToDiscover)
            fun change(from: Any, to: Any) = when {
                from in tabs && to in tabs || growth.isBetween(from, to) -> EnterTransition.None togetherWith ExitTransition.None
                // It gets dark, and light again. The one that is lit is never drawn over the other.
                to.isReader && !from.isReader -> fadeIn(tween(200)) togetherWith fadeOut(tween(100))
                from.isReader && !to.isReader -> fadeIn(tween(150, delayMillis = 50)) togetherWith fadeOut(tween(200))
                // Between Discover and the search, the search does it itself, because its field stays.
                else -> (if (from == discover && to == search) EnterTransition.None else fadeIn(tween(130, delayMillis = 70))) togetherWith (if (from == search && to == discover) ExitTransition.None else fadeOut(tween(70)))
            }
            NavDisplay(
                backStack = stack,
                onBack = { back() },
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), remember(lights, growth) {
                    NavEntryDecorator(onPop = {
                        lights.forget(it)
                        growth.forget(it)
                    }) { entry -> CompositionLocalProvider(LocalInFront provides (stack.lastOrNull()?.let(::nameOf) == entry.contentKey)) { Growing(growth, entry.contentKey) { entry.Content() } } }
                }),
                transitionSpec = { change(initialState.key, targetState.key) },
                popTransitionSpec = { change(initialState.key, targetState.key) },
                predictivePopTransitionSpec = { edge ->
                    if (initialState.key !in tabs || targetState.key !in tabs) growth.close(initialState.key, targetState.key, if (edge == NavigationEvent.EDGE_RIGHT) 1 else -1)
                    change(initialState.key, targetState.key)
                },
                entryProvider = entryProvider {
                    shows<ToLibrary> {
                        left.SaveableStateProvider(Tab.LIBRARY.name) {
                            LibraryScreen(graph, toSeries, toRead, onHistory = { go(ToHistory) }, onSettings = { go(ToSettings) }, toDiscover, toSearch, onServer = { toServer(null) }, onComic = { toComic(it) }, onDownloads = { choose(Tab.DOWNLOADS) }, onMoveIn = { go(ToMoving) }, onNotice = notices::show)
                        }
                    }
                    shows<ToDiscover> {
                        left.SaveableStateProvider(Tab.DISCOVER.name) { DiscoverScreen(graph, toSeries, toRead, toSearch, toServer, onStorage = { go(ToStorage) }, toComic, onPartner = { id -> if (id == null || graph.shelf.sources.any { it.id == id && it is Listed }) toCatalog(id) else go(ToSource(id)) }, onComics = { go(ToComics(it)) }, onFreeComics = { go(ToComics(freeOnly = true)) }, onNotice = notices::show) }
                    }
                    shows<ToSearch> {
                        SearchScreen(graph, toSeries, toServer, onSource = { go(ToSource(it)) }, toComic, onComics = { go(ToComics(all = true)) }, onCatalog = { toCatalog() }, onKnown = { go(ToTitle(it)) }, onStorage = { go(ToStorage) }, onBack = { back() }, onNotice = notices::show, besideDiscover = (if (stack.last() == ToSearch) stack.getOrNull(stack.size - 2) else stack.last()) == ToDiscover)
                    }
                    shows<ToDownloads> {
                        left.SaveableStateProvider(Tab.DOWNLOADS.name) { DownloadsScreen(graph, toSeries, toRead, toDiscover, onComic = { toComic(it) }, toServer, onStorage = { go(ToStorage) }, onSettings = { go(ToSettings) }, onKeepGoing = { go(ToKeepGoing) }, onNight = { go(ToNight) }, onNotice = notices::show) }
                    }
                    shows<ToSeries> { key ->
                        LaunchedEffect(key.id) { sheets.only(key.id) }
                        SeriesScreen(graph, key.id, onRead = { go(ToReader(key.id, it)) }, onStorage = { go(ToStorage) }, toServer, onBack = { back() }, onGone = { stack.remove(key) }, onNotice = notices::show, sheet = sheets.of(key.id), onDownloads = { choose(Tab.DOWNLOADS) }, onGenre = toGenre, onComic = toComic)
                    }
                    shows<ToTitle> { key -> TitleScreen(graph, key.id, toComic, onBack = { back() }) }
                    shows<ToComics> { key -> ComicsScreen(graph, key.mood, toComic, toSearch, onBack = { back() }, freeOnly = key.freeOnly, all = key.all) }
                    shows<ToCatalog> { key -> CatalogScreen(graph, key.partner, key.genre, toComic, toSearch, onBack = { back() }) }
                    shows<ToComic> { key ->
                        // The comic is written down before it opens, and somebody can have gone back meanwhile.
                        ComicScreen(graph, SeriesKey(key.source, key.series), onRead = { series, chapter -> if (stack.last() == key) toRead(series, chapter) }, toSeries, toServer, onStorage = { go(ToStorage) }, onBack = { back() }, onNotice = notices::show, sheets, onDownloads = { choose(Tab.DOWNLOADS) }, onGenre = toGenre, onComic = toComic)
                    }
                    shows<ToSource> { key -> SourceScreen(graph, key.id, toSeries, toServer, onStorage = { go(ToStorage) }, onBack = { back() }, onNotice = notices::show, onComic = { toComic(it) }) }
                    shows<ToServer> { key ->
                        ServerScreen(
                            graph, key.id,
                            onDone = { id ->
                                stack.remove(key)
                                go(ToSource(id))
                            },
                            onGone = {
                                // Its list goes with it, if somebody came from there.
                                key.id?.let { stack.remove(ToSource(it)) }
                                back()
                            },
                            onBack = { back() }, onNotice = notices::show,
                        )
                    }
                    shows<ToReader> { key ->
                        // Another series takes the place of this one, so that "back" doesn't lead through all of them.
                        ReaderScreen(
                            graph, key.seriesId, key.chapterId, keys,
                            onRead = { series, chapter ->
                                stack.remove(key)
                                go(ToReader(series, chapter))
                            },
                            onDiscover = toDiscover, onComic = { toComic(it) }, onBack = { back() }, onNotice = notices::show, comesBack = key.comesBack,
                        )
                    }
                    shows<ToSettings> { SettingsScreen(graph, toSeries, onStorage = { go(ToStorage) }, onKeepGoing = { go(ToKeepGoing) }, toServer, onSource = { go(ToSource(it)) }, onCredits = { go(ToCredits) }, onMoveIn = { go(ToMoving) }, onNewer = { go(ToNewer) }, onBack = { back() }, onNotice = notices::show) }
                    shows<ToMoving> {
                        MovingScreen(
                            graph, toSeries,
                            onSearch = { title ->
                                graph.finder.go(title)
                                go(ToSearch)
                            },
                            toServer, onLibrary = { choose(Tab.LIBRARY) }, onBack = { back() }, onNotice = notices::show,
                        )
                    }
                    shows<ToNewer> { NewerScreen(graph, onBack = { back() }) }
                    shows<ToCredits> { CreditsScreen(graph, onBack = { back() }) }
                    shows<ToKeepGoing> { KeepGoingScreen(graph, onNight = { go(ToNight) }, onBack = { back() }) }
                    shows<ToNight> { NightScreen(graph, onBack = { back() }) }
                    shows<ToHistory> { HistoryScreen(graph, toSeries, onComic = { toComic(it) }, onBack = { back() }, onNotice = notices::show) }
                    shows<ToStorage> { StorageScreen(graph, onBack = { back() }, onNotice = notices::show) }
                },
            )
            val open = stack.lastOrNull()
            val areThere = if (hasRail()) open.hasRail else open.hasTabs
            // On what was opened from a tab, that one stays lit, and a tap on it goes back to it.
            Tabs(stack.lastOrNull { it.tab != null }.tab ?: Tab.LIBRARY, areThere, busy, ::choose)
            // Over the tabs too. Its only button stands where they are.
            if (handedOver != null) OpenFile(
                graph, handedOver,
                onChapter = { chapter ->
                    // On top of the first tab, not of the comic that was open before.
                    while (stack.size > 1) stack.removeAt(stack.lastIndex)
                    stack += ToSeries(chapter.seriesId)
                    stack += ToReader(chapter.seriesId, chapter.id, SystemClock.elapsedRealtime())
                    onOpened()
                },
                onStorage = { go(ToStorage) }, onEnd = onOpened,
            )
            NoticeHost(notices, if (handedOver != null || areThere && !hasRail()) barHeight() else 0.dp)
        }
    }
}
