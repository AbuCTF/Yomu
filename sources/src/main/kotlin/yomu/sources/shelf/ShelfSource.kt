package yomu.sources.shelf

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import yomu.source.ArchiveRef
import yomu.source.ArchiveSource
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Problem
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.net.SourceClient
import yomu.sources.search.Fit
import yomu.sources.search.Title
import yomu.sources.search.fit

/** The comics of the shelf that are at one site. Only the pages come from there: what there is, the shelf knows. */
internal class ShelfSource(private val shelf: Shelf, place: Place) : ChapterSource, ArchiveSource {
    override val id = place.id
    override val name = place.name
    override val limits = place.limits

    private val client by lazy { SourceClient(shelf.client, "https://$id.invalid/".toHttpUrl(), limits = limits) }
    private val items get() = shelf.items.value.filter { it.key.source == id }

    override suspend fun browse(cursor: String?): Paged<SeriesCard> = Paged(items.map { it.series.card })

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val typed = Title(query)
        if (typed.words.isEmpty()) return Paged(emptyList())
        fun ShelfItem.names() = listOf(series.card.title) + series.card.otherTitles + series.authors
        return Paged(items.filter { item -> item.names().any { fit(typed, Title(it)) != Fit.REST } }.map { it.series.card })
    }

    override suspend fun series(key: SeriesKey): Series = items.firstOrNull { it.key == key }?.series ?: throw gone()

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        // Somebody who has a comic already may never open the shelf again, and is told of new chapters all the same.
        if (marker != null) shelf.refresh()
        val list = read(key)
        val chapters = list.chapters.map { it.chapter(key) }
        // Not only the list's own mark: chapters inside the app can come and go with a new version of the app.
        val now = fingerprint(chapters.map { "${it.key.chapter} ${it.title} ${it.number} ${it.volume} ${it.revision}" })
        return if (now == marker) null else ChapterList(chapters, now)
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        shelf.insidePages(chapter)?.let { return it }
        val (list, entry) = find(chapter)
        if (entry.pages.isEmpty()) throw SourceException(Problem.BROKEN, "The list has no pages for this chapter")
        val base = list.base.toHttpUrlOrNull()
        // A chapter with a hole in it must not count as complete.
        fun page(line: Line) = base?.let { line.page(it, list.exact, HEADERS) } ?: throw SourceException(Problem.BROKEN, "The list has a page Yomu cannot read")
        val lines = entry.pages.map(::Line)
        if (list.endings.isEmpty()) return lines.map(::page)
        return coroutineScope { lines.map { line -> async { right(page(line), line.others(list.endings).map(::page)) } }.awaitAll() }
    }

    private val looked = ConcurrentHashMap<String, PageRef>()

    /** The one that is really there. If none is, or the site doesn't say, the first: the downloader knows what to do with a page that is missing. */
    private suspend fun right(page: PageRef, others: List<PageRef>): PageRef {
        if (others.isEmpty()) return page
        looked[page.url]?.let { return it }
        val found = (listOf(page) + others).firstOrNull { client.has(it.url.toHttpUrl()) != false } ?: page
        // A chapter that is asked for again after the line broke goes on from here.
        return found.also { looked[page.url] = it }
    }

    override suspend fun archive(chapter: ChapterKey): ArchiveRef? {
        if (isInside(chapter)) return null
        val (list, entry) = find(chapter)
        val file = Line(entry.file ?: return null)
        val url = list.base.toHttpUrlOrNull()?.let(file::url) ?: throw SourceException(Problem.BROKEN, "The list has a file Yomu cannot read")
        return ArchiveRef(url.toString(), HEADERS, "application/vnd.comicbook+zip", file.bytes, file.count)
    }

    override fun isInside(chapter: ChapterKey): Boolean = shelf.insidePages(chapter) != null

    private suspend fun read(key: SeriesKey): SeriesFile = shelf.read(items.firstOrNull { it.key == key } ?: throw gone())

    private suspend fun find(chapter: ChapterKey): Pair<SeriesFile, ChapterEntry> {
        val list = read(SeriesKey(chapter.source, chapter.series))
        return list to (list.chapters.firstOrNull { it.id == chapter.chapter } ?: throw gone())
    }

    private fun gone() = SourceException(Problem.GONE, "This is no longer in Yomu's list")

    private companion object {
        val HEADERS = mapOf("User-Agent" to "Yomu")
    }
}
