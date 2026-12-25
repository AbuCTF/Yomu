package io.github.abuctf.yomu

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.splashscreen.SplashScreen
import androidx.lifecycle.lifecycleScope
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.widget.goOnWith
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps Android's start screen until the Library is there with the picture at its top, so that all of it comes at once. */
fun ComponentActivity.hold(start: SplashScreen, graph: Graph) {
    var isWaiting = true
    start.setKeepOnScreenCondition { isWaiting }
    lifecycleScope.launch {
        withTimeoutOrNull(700) {
            withContext(Dispatchers.Default) { graph.loadTop() }
            // The screen below has asked for the same meanwhile, and finds the picture in memory.
            repeat(3) { awaitFrame() }
        }
        isWaiting = false
    }
}

/** What the app shows first: the Library, or Discover for as long as nothing is in it. */
private suspend fun Graph.loadTop() {
    val (shelf, nexts) = known.library.filterNotNull().first()
    if (shelf.isEmpty()) {
        known.free.filterNotNull().first()
        return
    }
    val series = goOnWith(shelf, nexts)?.takeIf { it.mayCrop }?.series ?: return
    val covers = library.covers
    listOf(covers.place(series.id) to (covers.places.value[series.id] ?: 0), covers.scene(series.id) to series.scene, covers.cover(series.id) to series.cover).firstOrNull { (file, _) -> file.exists() }?.let { (file, version) -> covers.load(file, version) }
}

/** Nearly always it is gone before anybody can see it. An update can have a lot to do with a large library. */
@Composable
fun Opening() {
    val context = LocalContext.current
    var isSlow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(2000)
        isSlow = true
    }
    Box(Modifier.fillMaxSize().page().padding(32.dp), Alignment.Center) {
        if (isSlow) Text(if (remember { context.isUpdated() && context.start().contains("version") }) "Getting your library ready after the update" else "Getting your library ready", modifier = Modifier.widthIn(max = 296.dp), align = TextAlign.Center)
    }
}

private fun Context.start() = getSharedPreferences("start", Context.MODE_PRIVATE)
private fun Context.isUpdated(): Boolean = start().getInt("version", 0) != BuildConfig.VERSION_CODE

/** The library is open, so whatever this version had to change in it is done. True if it is the first time for this version. */
fun Context.hasOpened(): Boolean = isUpdated().also { if (it) start().edit { putInt("version", BuildConfig.VERSION_CODE) } }
