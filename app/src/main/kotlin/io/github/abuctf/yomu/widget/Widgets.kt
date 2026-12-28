package io.github.abuctf.yomu.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.YomuApp
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.look.Look
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The chapter that was opened last, one tap away. */
class ContinueWidget : Widget()

/** What arrives, and how far it has come. */
class ArrivingWidget : Widget()

/** The five comics that were read last, each of them one tap away. */
class LastWidget : Widget()

abstract class Widget : AppWidgetProvider() {
    /** Also after the phone was started again, and after an update of the app. */
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context) { it.forget(ids) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = draw(context)

    private fun draw(context: Context, before: (Widgets) -> Unit = {}) {
        val graph = (context.applicationContext as YomuApp).graph
        val waiting = goAsync()
        graph.scope.launch {
            try {
                // Android gives a receiver ten seconds.
                withTimeoutOrNull(9000) {
                    before(graph.widgets)
                    graph.widgets.draw()
                }
                graph.widgets.follow()
            } finally {
                waiting?.finish()
            }
        }
    }
}

/** Draws the widgets anew when something has changed that is to be seen in them. Without a widget on the home screen it does nothing. */
class Widgets(private val context: Context, private val graph: Graph) {
    private val manager = AppWidgetManager.getInstance(context)
    private val drawing by lazy { Drawing(context) }
    private val one = Mutex()
    private var following: Job? = null

    /** What each widget looks like now. */
    private val shown = HashMap<Int, Any>()

    private class Kind(val provider: Class<out Widget>, val layout: Int, val size: SizeF, val face: suspend Graph.() -> Face)

    private val kinds = listOf(
        Kind(ContinueWidget::class.java, R.layout.widget_continue, SizeF(336f, 220f)) { goOnFace() },
        Kind(ArrivingWidget::class.java, R.layout.widget_arriving, SizeF(336f, 182f)) { arrivingFace() },
        Kind(LastWidget::class.java, R.layout.widget_last, SizeF(336f, 182f)) { lastFace() },
    )

    private fun placed(kind: Kind): IntArray = manager?.getAppWidgetIds(ComponentName(context, kind.provider)) ?: IntArray(0)

    /** Not every home screen takes one from an app. */
    val canAdd: Boolean get() = manager?.isRequestPinAppWidgetSupported == true

    /** Android asks where it should go. It is the one that shows what arrives. */
    fun askToAdd() {
        if (canAdd) manager?.requestPinAppWidget(ComponentName(context, ArrivingWidget::class.java), null, null)
    }

    /** For as long as Android lets the app live. While the app is open nobody sees a widget, so then it waits. */
    @Synchronized
    fun follow() {
        if (following?.isActive == true || kinds.all { placed(it).isEmpty() }) return
        following = graph.scope.launch {
            launch { looks().collect { draw() } }
            changes().conflate().collect { isArriving ->
                combine(graph.isSeen, isLit()) { isSeen, isLit -> !isSeen && isLit }.first { it }
                draw()
                if (kinds.all { placed(it).isEmpty() }) following?.cancel()
                // Pages can come several in a second, and nobody watches a home screen for them.
                delay(if (isArriving) 15_000 else 1000)
            }
        }
    }

    /** Something has changed that can be seen in a widget. True if it goes on changing, because pages arrive. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun changes(): Flow<Boolean> {
        val arriving = graph.hasDownloads.flatMapLatest { has ->
            if (has) graph.downloads.run { combine(calmStatus, engine.paused, graph.background.isRunning, isOnline, waitsForWifi) { calm, _, _, _, _ -> calm?.now?.active == true } } else flowOf(false)
        }
        val all = combine(graph.library.shelf, graph.library.nexts, graph.library.covers.places, graph.settings.prefs.map { it.look }.distinctUntilChanged(), arriving) { _, _, _, _, isArriving -> isArriving }
        // While the app is open nothing is drawn, so nobody has to count its chapters after every page. As soon as it is left, all of this comes anew.
        return graph.isSeen.flatMapLatest { isSeen -> if (isSeen) emptyFlow() else all }
    }

    /** The phone has become dark, or its text larger. */
    private fun looks(): Flow<Configuration> = callbackFlow {
        val calls = object : ComponentCallbacks {
            override fun onConfigurationChanged(new: Configuration) {
                trySend(new)
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(calls)
        awaitClose { context.unregisterComponentCallbacks(calls) }
    }.conflate()

    /** Whether somebody could see the home screen at all. */
    private fun isLit(): Flow<Boolean> = callbackFlow {
        val power = context.getSystemService(PowerManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.action == Intent.ACTION_SCREEN_ON)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        send(power.isInteractive)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    /** Android has thrown away what they showed. */
    fun forget(ids: IntArray) = synchronized(shown) { ids.forEach { shown.remove(it) } }

    /** Draws those that would look different from before. */
    suspend fun draw() = withContext(NonCancellable + Dispatchers.IO) {
        one.withLock {
            for (kind in kinds) {
                val ids = placed(kind)
                if (ids.isEmpty()) continue
                // A widget is no reason for the app to end, or for a download to stop.
                try {
                    val face = kind.face(graph)
                    for (id in ids) draw(id, kind.layout, face, sizes(id, kind.size))
                } catch (e: Exception) {
                    Log.w("Yomu", "A widget stays as it is", e)
                } catch (e: OutOfMemoryError) {
                    Log.w("Yomu", "A widget stays as it is", e)
                }
            }
        }
    }

    private fun draw(id: Int, layout: Int, face: Face, sizes: List<SizeF>) {
        val config = context.resources.configuration
        val isDark = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val look = graph.settings.prefs.value.look
        // Only what is said here decides how it looks. From Android 12 on it holds both lights, and the home screen takes the right one.
        val both = look == Look.PHONE && Build.VERSION.SDK_INT >= 31
        val new = listOf(face, sizes, look, if (look == Look.PHONE && !both) isDark else null, config.fontScale, config.densityDpi)
        if (synchronized(shown) { shown[id] } == new) return
        val dim = look == Look.DIMMED || look == Look.PHONE && isDark
        val views = views(layout, face, sizes, dim, both)
        manager.updateAppWidget(id, views)
        synchronized(shown) { shown[id] = new }
    }

    /** How large it is, upright and on its side. A phone that folds has more. */
    private fun sizes(id: Int, usual: SizeF): List<SizeF> {
        val options = manager.getAppWidgetOptions(id) ?: return listOf(usual)
        if (Build.VERSION.SDK_INT >= 31) {
            @Suppress("DEPRECATION")
            val all = options.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty().filter { it.width > 0 && it.height > 0 }.distinct()
            if (all.isNotEmpty()) return all.take(MOST_SIZES)
        }
        fun size(width: String, height: String) = SizeF(options.getInt(width).toFloat(), options.getInt(height).toFloat()).takeIf { it.width > 0 && it.height > 0 } ?: usual
        // The first is for a phone that is held upright.
        return listOf(
            size(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            size(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
        )
    }

    internal fun views(layout: Int, face: Face, sizes: List<SizeF>, dim: Boolean, both: Boolean = false): RemoteViews {
        val screen = context.resources.displayMetrics
        // Android takes no widget whose pictures have more than one and a half times the pixels of the screen.
        val room = 1.3f * screen.widthPixels * screen.heightPixels / sizes.distinct().sumOf { (it.width * it.height).toDouble() }.toFloat() / if (both) 2 else 1
        val scale = minOf(screen.density, 3f, sqrt(room))
        val all = sizes.distinct().associateWith { view(layout, drawing.places(face, it.width, it.height, scale), dim, both, scale) }
        return when {
            all.size == 1 -> all.values.single()
            Build.VERSION.SDK_INT >= 31 -> RemoteViews(all)
            else -> RemoteViews(all.getValue(sizes[1]), all.getValue(sizes[0]))
        }
    }

    private fun view(layout: Int, at: Places, dim: Boolean, both: Boolean, scale: Float) = RemoteViews(context.packageName, layout).apply {
        val face = at.face
        val density = context.resources.displayMetrics.density
        fun Float.px() = (this * density).toInt()
        if (both && Build.VERSION.SDK_INT >= 31) {
            setIcon(R.id.widget_picture, "setImageIcon", Icon.createWithBitmap(drawing.draw(at, false, scale)), Icon.createWithBitmap(drawing.draw(at, true, scale)))
        } else setImageViewBitmap(R.id.widget_picture, drawing.draw(at, dim, scale))
        setContentDescription(R.id.widget_picture, face.said)
        setTextViewText(R.id.widget_line, if (at.hasWords) at.line else "")
        // Whoever listens hears all of it.
        setContentDescription(R.id.widget_line, if (at.hasWords) face.line else null)
        setTextViewTextSize(R.id.widget_line, TypedValue.COMPLEX_UNIT_PX, at.textSize * density)
        setInt(R.id.widget_line, "setMaxLines", at.lines)
        setViewPadding(R.id.widget_line, at.left.px(), 0, at.right.px(), at.below.px())
        setOnClickPendingIntent(android.R.id.background, open(face.goes))
        if (face.art is Art.Row) {
            // The rest of it leads to the library, and the words in it are about a comic. A home screen keeps the last ones if there are none.
            setContentDescription(android.R.id.background, if (face.goes == Goes.Library) "Open Library" else null)
            // Each lies over its cover in the picture, in a room as large as the widget.
            val places = drawing.row(at, scale)
            for ((i, ids) in BOOKS.withIndex()) {
                val (room, cover) = ids
                val (book, place) = face.art.all.getOrNull(i) to places.getOrNull(i)
                setViewVisibility(room, if (book == null || place == null) View.GONE else View.VISIBLE)
                if (book == null || place == null) continue
                setViewPadding(room, place.left.px(), place.top.px(), (at.width - place.right).px(), (at.height - place.bottom).px())
                setContentDescription(cover, book.said)
                setOnClickPendingIntent(cover, open(Goes.ReadOn(book.series)))
            }
        }
        val sign = face.sign.takeIf { at.hasButton }
        setViewVisibility(R.id.widget_button, if (sign == null) View.GONE else View.VISIBLE)
        if (sign == null) return@apply
        if (Build.VERSION.SDK_INT >= 31 && layout == R.layout.widget_arriving) setViewLayoutMargin(R.id.widget_button, RemoteViews.MARGIN_BOTTOM, if (at.isAlone) (at.height - 48) / 2 else 10f, TypedValue.COMPLEX_UNIT_DIP)
        setImageViewResource(R.id.widget_sign, sign.icon)
        setContentDescription(R.id.widget_button, sign.words)
        val isMain = sign.isMain
        val (bright, dark) = face.light.shine(false) to face.light.shine(true)
        fun color(id: Int, day: Int, night: Int) {
            if (both && Build.VERSION.SDK_INT >= 31) setColorInt(id, "setColorFilter", day, night) else setInt(id, "setColorFilter", if (dim) night else day)
        }
        if (isMain) color(R.id.widget_round, bright.lamp, dark.lamp) else color(R.id.widget_round, bright.button, dark.button)
        if (isMain) color(R.id.widget_sign, bright.onLamp, dark.onLamp) else color(R.id.widget_sign, WHITE, WHITE)
        setOnClickPendingIntent(R.id.widget_button, sign.press?.let { graph.background.notes.press(it) } ?: open(sign.goes ?: face.goes))
    }

    private fun open(goes: Goes): PendingIntent = graph.background.notes.run {
        when (goes) {
            is Goes.Read -> open(8) { putExtra(Notes.SERIES, goes.series).putExtra(Notes.CHAPTER, goes.chapter) }
            is Goes.Comic -> open(8) { putExtra(Notes.SERIES, goes.series) }
            is Goes.ReadOn -> open(13) { putExtra(Notes.SERIES, goes.series).putExtra(Notes.READ_ON, true) }
            is Goes.Downloads -> open(if (goes.andGoOn) 9 else 10) { putExtra(Notes.TO, Notes.DOWNLOADS).putExtra(Notes.GO_ON, goes.andGoOn) }
            Goes.Discover -> open(11) { putExtra(Notes.TO, Notes.DISCOVER) }
            Goes.Library -> open(12) { putExtra(Notes.TO, Notes.LIBRARY) }
        }
    }

    private companion object {
        const val MOST_SIZES = 6
        const val WHITE = -1

        /** The room of each cover, and the part of it that can be pressed. */
        val BOOKS = listOf(R.id.widget_room_1 to R.id.widget_book_1, R.id.widget_room_2 to R.id.widget_book_2, R.id.widget_room_3 to R.id.widget_book_3, R.id.widget_room_4 to R.id.widget_book_4, R.id.widget_room_5 to R.id.widget_book_5)
    }
}
