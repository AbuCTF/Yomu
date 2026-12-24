package io.github.abuctf.yomu

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.runtime.remember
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
import io.github.abuctf.yomu.library.LibraryScreen
import io.github.abuctf.yomu.library.SeriesScreen
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.Toast
import io.github.abuctf.yomu.look.YomuTheme
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Keys
import io.github.abuctf.yomu.reader.ReaderScreen
import io.github.abuctf.yomu.settings.SettingsScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object ToLibrary : NavKey
@Serializable data object ToSettings : NavKey
@Serializable data class ToSeries(val id: Long) : NavKey

/** [handedOver] is when another app handed the file over. So the same file once more is a new reader. */
@Serializable data class ToReader(val seriesId: Long, val chapterId: Long, val handedOver: Long = 0) : NavKey

class MainActivity : ComponentActivity() {
    private val keys = Keys()
    private val graph get() = (application as YomuApp).graph
    private var handedOver by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        // Clear on every version. Android 8 and 9 would paint the lower bar white, with the white buttons of a dark screen on it.
        enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        // From the recent apps Android sends the last file again, and nobody asked for that.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handedOver = intent.fileToOpen()
        setContent { Yomu(graph, keys, handedOver) { handedOver = null } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.fileToOpen()?.let { handedOver = it }
    }

    private fun Intent.fileToOpen(): Uri? = if (action == Intent.ACTION_VIEW) data else null

    // Before Compose sees them, or the arrow keys would move its focus instead of the page. Lint takes the method for androidx's own.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        keys.press(event, graph.settings.prefs.value.volumeKeys) || super.dispatchKeyEvent(event)
}

/** A line at the bottom of the screen for a few seconds. */
data class Notice(val text: String, val action: String? = null, val onAction: () -> Unit = {})

@Composable
fun Yomu(graph: Graph, keys: Keys, handedOver: Uri?, onOpened: () -> Unit) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val stack = rememberNavBackStack(ToLibrary)
    var notice by remember { mutableStateOf<Notice?>(null) }
    // Each time someone comes back to the app, there may be new chapters in the folders. Not more than once in a minute.
    var lookedAt by remember { mutableLongStateOf(0L) }
    LifecycleStartEffect(graph) {
        val now = SystemClock.elapsedRealtime()
        if (lookedAt == 0L || now - lookedAt > 60_000) {
            lookedAt = now
            graph.scope.launch { graph.library.lookAgain() }
        }
        onStopOrDispose {}
    }
    LaunchedEffect(handedOver) {
        val file = handedOver ?: return@LaunchedEffect
        val chapter = graph.library.openFile(file)?.let { graph.library.chapterNow(it) }
        if (chapter == null) notice = Notice("That file can’t be opened. Yomu reads CBZ and ZIP.") else {
            // On top of the library, not of the comic that was open before.
            while (stack.size > 1) stack.removeAt(stack.lastIndex)
            stack += ToSeries(chapter.seriesId)
            stack += ToReader(chapter.seriesId, chapter.id, SystemClock.elapsedRealtime())
        }
        onOpened()
    }

    YomuTheme(prefs.look) {
        SystemBarColors(prefs.look, reading = stack.lastOrNull() is ToReader)
        Box(Modifier.fillMaxSize().background(ink.ground)) {
            val back = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
            // A quick second tap still reaches the screen below.
            fun go(to: NavKey) {
                if (stack.last() != to) stack += to
            }
            NavDisplay(
                backStack = stack,
                onBack = { back() },
                entryProvider = entryProvider {
                    entry<ToLibrary> {
                        LibraryScreen(
                            graph,
                            onSeries = { go(ToSeries(it)) },
                            onRead = { series, chapter -> go(ToReader(series, chapter)) },
                            onSettings = { go(ToSettings) },
                            onNotice = { notice = it },
                        )
                    }
                    entry<ToSeries> { key ->
                        SeriesScreen(graph, key.id, onRead = { go(ToReader(key.id, it)) }, onBack = { back() }, onGone = { stack.remove(key) }, onNotice = { notice = it })
                    }
                    entry<ToReader> { key -> ReaderScreen(graph, key.seriesId, key.chapterId, keys, onBack = { back() }) }
                    entry<ToSettings> { SettingsScreen(graph, onBack = { back() }, onNotice = { notice = it }) }
                },
            )
            notice?.let { now ->
                LaunchedEffect(now) {
                    delay(if (now.action == null) 5000 else 8000)
                    notice = null
                }
                Toast(
                    now.text, now.action,
                    onAction = {
                        notice = null
                        now.onAction()
                    },
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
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
