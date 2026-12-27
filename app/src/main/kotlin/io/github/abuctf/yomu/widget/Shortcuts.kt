package io.github.abuctf.yomu.widget

import android.content.Context
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.util.Log
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.data.SeriesRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the icon of the app offers when a finger rests on it: the comics that were read last, and the search. */
class Shortcuts(private val context: Context, private val graph: Graph) {
    private val manager = context.getSystemService(ShortcutManager::class.java)
    private val one = Mutex()

    /** What the icon offers now. Android only takes a few changes from an app that nobody sees. */
    private var shown: List<Any?>? = null

    suspend fun draw() = withContext(Dispatchers.IO) {
        one.withLock {
            val shelf = graph.library.shelf.first()
            val some = lastRead(shelf, graph.library.nexts.first()).take(COMICS)
            val now = some.map { listOf(it.series.id, it.series.title, it.mayCrop, graph.library.covers.cover(it.series.id).lastModified()) }
            // An icon is no reason for the app to end.
            try {
                forgetGone(shelf.mapTo(HashSet()) { it.key })
                if (now != shown && manager?.setDynamicShortcuts(some.mapIndexed(::comic) + search(some.size)) == true) shown = now
            } catch (e: RuntimeException) {
                Log.w("Yomu", "The icon offers what it did before", e)
            }
        }
    }

    private val SeriesRow.key get() = "$COMIC${series.id}"

    /** It goes on wherever somebody is by then, so it stays right for years if somebody puts it on the home screen. */
    private fun comic(rank: Int, row: SeriesRow): ShortcutInfo = ShortcutInfo.Builder(context, row.key).setRank(rank)
        .setShortLabel(row.series.title.ifBlank { "Comic" }).setIcon(Icon.createWithAdaptiveBitmap(graph.iconOf(row, (108 * context.resources.displayMetrics.density).toInt())))
        .setIntent(graph.background.notes.intent { putExtra(Notes.SERIES, row.series.id).putExtra(Notes.READ_ON, true) }).build()

    private fun search(rank: Int): ShortcutInfo = ShortcutInfo.Builder(context, "search").setRank(rank)
        .setShortLabel("Search").setLongLabel("Search for a title").setIcon(Icon.createWithResource(context, R.drawable.shortcut_search))
        .setIntent(graph.background.notes.intent { putExtra(Notes.TO, Notes.SEARCH) }).build()

    /** One that somebody has put on the home screen stays there, and says why it leads nowhere. It wakes up again with its comic. */
    private fun forgetGone(here: Set<String>) {
        val (there, gone) = manager?.pinnedShortcuts.orEmpty().filter { it.id.startsWith(COMIC) }.partition { it.id in here }
        gone.filter { it.isEnabled }.map { it.id }.ifEmpty { null }?.let { manager?.disableShortcuts(it, "This comic isn’t in your library any more") }
        there.filter { !it.isEnabled }.map { it.id }.ifEmpty { null }?.let { manager?.enableShortcuts(it) }
    }

    private companion object {
        /** With the search that makes four, and most phones show no more. */
        const val COMICS = 3
        const val COMIC = "comic "
    }
}
