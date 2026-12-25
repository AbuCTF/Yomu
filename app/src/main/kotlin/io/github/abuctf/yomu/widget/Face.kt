package io.github.abuctf.yomu.widget

import androidx.annotation.DrawableRes
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.background.Press
import io.github.abuctf.yomu.background.arrives
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.downloads.Calm
import io.github.abuctf.yomu.downloads.Queue
import io.github.abuctf.yomu.downloads.Reach
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.place
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.downloads.routeTo
import io.github.abuctf.yomu.downloads.trouble
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.look.ComicLight
import java.io.File
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.Shape
import yomu.engine.Status
import yomu.engine.Why

/** What a widget says and shows. Two that are equal look the same, so nothing is drawn a second time. */
internal data class Face(val name: String, val line: String, val light: ComicLight, val art: Art, val goes: Goes, val sign: Sign? = null, /** What a screen reader says instead of [name]. */ val said: String = name)

/** Where a tap leads. */
internal sealed interface Goes {
    data class Read(val series: Long, val chapter: Long) : Goes
    data class Comic(val series: Long) : Goes
    data object Library : Goes
    data object Discover : Goes

    /** [andGoOn] ends a pause. A download may only start while the app is on the screen, so that is where this leads. */
    data class Downloads(val andGoOn: Boolean = false) : Goes
}

/** The round button. It either [goes] somewhere or does what [Press] can do. The one that [isMain] has the color of the lamp. */
internal data class Sign(@param:DrawableRes val icon: Int, val words: String, val goes: Goes? = null, val press: String? = null, val isMain: Boolean = true)

/** A file and when it was written. One that is made anew keeps its name. */
internal data class Shot(val file: File, val at: Long)

private fun File.shot() = if (exists()) Shot(this, lastModified()) else null

internal sealed interface Art {
    /** Melts into the page behind the name. [middle] is how far down the part of it is that stays in sight. Without a [shot] it is the one of the empty library. */
    data class Melting(val shot: Shot?, val middle: Float) : Art

    /** For a comic that has no picture, or one that may not be cut. */
    data class Name(val comic: String) : Art

    /** Side by side, and in more than one row if there is room for that. [whole] ones may not be cut. */
    data class Tiles(val all: List<Tile>, val next: Int, val whole: Boolean = false) : Art

    /** A chapter that comes as one file has no pages yet. Its picture fills from the left. */
    data class Filling(val shot: Shot?, val comic: String, val part: Float, val waits: Boolean) : Art
}

/** Without a [shot] only an outline, with a [number] if it is a page that isn't here yet. */
internal data class Tile(val shot: Shot? = null, val number: Int? = null)

private val FIND = Sign(R.drawable.widget_discover, "Find something to read", Goes.Discover)

/** As in the library: the comic somebody has read last, and before that the one that was added last. One where all is read only if there is no other. */
internal fun goOnWith(shelf: List<SeriesRow>, nexts: Map<Long, ChapterRow>): SeriesRow? =
    shelf.sortedWith(compareByDescending<SeriesRow> { it.series.openedAt }.thenByDescending { it.series.addedAt }).let { all -> all.firstOrNull { it.series.id in nexts } ?: all.firstOrNull() }

/** The chapter that somebody is in the middle of. */
internal suspend fun Graph.goOnFace(): Face {
    val nexts = library.nexts.first()
    val row = goOnWith(library.shelf.first(), nexts)
        ?: return Face("Nothing to continue yet", FIND.words, ComicLight.PEPPER_AND_CARROT, Art.Melting(null, 0.4f), Goes.Discover, FIND)
    val series = row.series
    val covers = library.covers
    val next = nexts[series.id]
    val scene = covers.scene(series.id).shot()?.let { Art.Melting(it, 0.35f) }
    val cover = covers.cover(series.id).shot()?.let { Art.Melting(it, 0.3f) }
    // The place belongs to a chapter that was begun. The next one has nothing to do with it.
    val place = if (next?.isStarted == true) covers.place(series.id).shot()?.let { Art.Melting(it, 0.4f) } else null
    val art = if (row.mayCrop) place ?: scene ?: cover ?: Art.Name(series.title) else Art.Name(series.title)
    if (next == null) return Face(series.title, "You’ve read ${if (row.total == 1) "it" else "all ${row.total} chapters"}", series.light, art, Goes.Comic(series.id), FIND)
    val chapter = next.chapter
    val isNumbered = chapter.number != null || chapter.volume != null
    // The name of the chapter. Without one, a number says nothing until the comic stands beside it.
    val name = chapter.title?.takeIf { isNumbered } ?: series.title
    val how = next.placeWords(series) ?: if (chapter.state == State.AWAY || chapter.state == State.GONE) "not on this phone" else "on this phone"
    val goes = Goes.Read(series.id, chapter.id)
    return Face(
        name, "${chapter.label()}, $how", series.light, art, goes,
        Sign(R.drawable.widget_play, if (next.isStarted || row.read > 0) "Continue" else "Read ${chapter.lowLabel()}", goes), said = if (name == series.title) name else "${series.title}, $name",
    )
}

/** "42% read" in a long strip, and "5 of 12 pages read" in one that is read page by page. */
private fun ChapterRow.placeWords(series: Series): String? =
    if (!isStarted) null else if ((part ?: 0.0) < 0.999 && (series.chosenShape ?: series.shape) == Shape.STRIP) "${Math.round((part ?: 0.0) * 100).coerceIn(1, 99)}% read" else readWords()?.replaceFirstChar { it.lowercase() }

/**
 * How the downloads stand. Nobody may look again for hours, and a phone can freeze the app right after this, so it only says
 * what stays true: [lastPageAt] is a time of day, and there is never a time left.
 */
internal class Standing(val calm: Calm, val isPaused: Boolean, val isRunning: Boolean, val lastPageAt: Long, private val line: Why?) {
    val left = Queue(calm.all.values).coming.size

    /** What keeps this one from going on. While nobody downloads, only the phone itself can tell. */
    fun why(now: Status): Why? = now.why.takeIf { !now.active } ?: line.takeIf { !isRunning && !(it == Why.NEEDS_WIFI && now.onMobile) }
}

internal suspend fun Graph.standing(): Standing {
    downloads.start()
    val line = if (!downloads.isOnline.first()) Why.NO_CONNECTION else if (downloads.waitsForWifi.first()) Why.NEEDS_WIFI else null
    // It hears of the last chapter a moment after the downloader, and this may be the last time that anybody looks.
    val calm = withTimeoutOrNull(1000) { downloads.calmStatus.first { it != null && it.all.mapValues { (_, one) -> one.state } == downloads.status.value.mapValues { (_, one) -> one.state } } } ?: downloads.calmStatus.filterNotNull().first()
    return Standing(calm, downloads.engine.paused.value, background.isRunning.value, downloads.engine.pace.value.lastProgress, line)
}

/** The chapter that arrives, page by page. */
internal suspend fun Graph.arrivingFace(): Face {
    val shelf = library.shelf.first()
    if (hasDownloads.first()) {
        val standing = standing()
        standing.calm.run { arrives ?: now }?.let { return arrivingFace(it, standing, shelf) }
    }
    val last = shelf.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }
    val count = shelf.sumOf { it.total - it.away }
    if (count == 0) return Face("Nothing is downloading", "Chapters you download arrive here", ComicLight.PEPPER_AND_CARROT, Art.Tiles(emptyList(), 0), Goes.Discover, FIND)
    // Nothing is on its way, so there is room for what can be read.
    val covers = last.take(MOST_TILES).filter { it.mayCrop }.mapNotNull { library.covers.cover(it.series.id).shot() }.map { Tile(it) }
    return Face("Nothing is downloading", "${countWords(count, "chapter")} on this phone", last.first().series.light, Art.Tiles(covers, 0), Goes.Library, Sign(R.drawable.widget_library, "Open Library", Goes.Library))
}

private suspend fun Graph.arrivingFace(now: Status, standing: Standing, shelf: List<SeriesRow>): Face {
    val label = now.label
    val origin = downloads.origins.first().firstOrNull { it.source == label.source && it.series == label.series }
    val row = shelf.firstOrNull { it.series.id == origin?.seriesId }
    val why = standing.why(now)
    val reach = downloads.reach.value
    val reason = why?.let { trouble(it, routeTo(label.source, origin?.sourceName ?: "The source", reach), now.until).line }
    val isForAll = why == Why.NO_CONNECTION && reach == Reach.NONE || why == Why.NEEDS_WIFI || why == Why.DISK_FULL
    val name = label.chapterTitle.ifEmpty { label.seriesTitle }
    val left = countWords(standing.left.coerceAtLeast(1), "chapter")
    val hour = standing.lastPageAt.takeIf { it > 0 }?.let { " at ${clockWords(it)}" }.orEmpty()
    val isStopped = !standing.isPaused && why == null && !standing.isRunning
    val line = when {
        standing.isPaused -> "Paused, $left"
        // The whole line waits for these. The others are about one source, and need all the room.
        why != null && isForAll -> "$reason, $left"
        reason != null -> reason
        isStopped -> "Stopped$hour"
        else -> listOfNotNull(now.words().takeIf { it != name }, now.pageWords()?.let { if (now.done > 0) it + hour else it } ?: "starting").joinToString(", ").replaceFirstChar { it.uppercase() }
    }
    val whole = row?.mayCrop == false
    val art = if (now.inMegabytes) {
        val picture = row?.takeIf { !whole }?.series?.id?.let { id -> library.covers.scene(id).shot() ?: library.covers.cover(id).shot() }
        Art.Filling(picture, label.seriesTitle, now.done / now.total.coerceAtLeast(1).toFloat(), waits = why != null || standing.isPaused || isStopped)
    } else {
        val here = downloads.pages(label.key.place)
        val tiles = if (here.isEmpty()) List(now.total) { Tile(number = it + 1) } else here.mapIndexed { i, page -> Tile(page.file?.shot(), i + 1) }
        val next = here.indexOfFirst { it.file == null && !it.isGone }.let { if (it < 0) here.lastIndex else it }.coerceAtLeast(0)
        // More than fit into the largest widget nobody sees.
        val from = (next - MOST_TILES).coerceAtLeast(0)
        Art.Tiles(tiles.subList(from, minOf(tiles.size, next + MOST_TILES)), next - from, whole)
    }
    val sign = when {
        standing.isPaused || isStopped -> Goes.Downloads(andGoOn = true).let { Sign(R.drawable.widget_play, "Go on", it) }
        why?.needsYou == true -> null
        else -> Sign(R.drawable.widget_pause, "Pause", press = Press.PAUSE, isMain = false)
    }
    return Face(name, line, row?.series?.light ?: ComicLight.of(label.seriesTitle), art, Goes.Downloads(), sign, said = if (name == label.seriesTitle) name else "${label.seriesTitle}, $name")
}

/** On a tablet a widget can be as large as the screen. */
internal const val MOST_TILES = 24
