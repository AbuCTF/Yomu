package yomu.sources.opds

import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import yomu.source.ArchiveRef
import yomu.source.ArchiveSource
import yomu.source.Chapter
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.Rights
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceCheck
import yomu.source.SourceException
import yomu.source.seriesKey
import yomu.sources.marker
import yomu.sources.net.SourceClient
import yomu.sources.net.sameServer
import yomu.sources.xml.BadXml
import yomu.sources.xml.Node
import yomu.sources.xml.parseXml

/**
 * An OPDS 1.2 catalog on the user's own server: Ubooquity, calibre-web, codex, Stump, and Komga or Kavita
 * for those who would rather use the catalog address.
 *
 * A feed that lists comics is a series and its entries are the chapters, in the order of the feed. Chapters come as
 * whole CBZ files through [archive]. Streaming single pages is an offer to read along, not to keep a copy, so a
 * chapter that can only be streamed is not downloaded.
 *
 * @param start the catalog's first page. Series ids are relative to it, see [OwnServer]
 */
class OpdsSource(
    override val id: String,
    override val name: String,
    private val client: SourceClient,
    private val start: HttpUrl = client.address,
    private val clock: TimeSource = TimeSource.Monotonic,
) : ChapterSource, ArchiveSource {
    override val limits: Limits get() = client.limits

    private val own = OwnServer(client.address, start)

    private val browsing = Mutex()
    private val walks = LinkedHashMap<Int, Walk>()
    private var lastWalk = 0

    /** A walk that has shown nothing yet. */
    private var beginning: Walk? = null

    /** What lists called a series. calibre-web puts its own name, the [catalog]'s, over every feed. */
    private val names = ConcurrentHashMap<String, String>()

    @Volatile
    private var catalog: String? = null

    private val reading = Mutex()
    private val shelves = LinkedHashMap<String, Shelf>()

    @Volatile
    private var search: SearchTemplate? = null

    override suspend fun check(): SourceCheck {
        val feed = client.expecting("OPDS catalog") { feed(start) }
        return SourceCheck(
            serverName = feed.title.ifEmpty { null },
            warnings = listOfNotNull(
                feed.strangers.takeIf { it.isNotEmpty() }?.let {
                    val mine = if (it.any { other -> other.startsWith("${start.host}:") }) "${start.host}:${start.port}" else start.host
                    "This catalog links to ${it.sorted().take(3).joinToString()}. Yomu only follows links to $mine, the address you added"
                },
                "Yomu found no comics at this address".takeIf { feed.books.isEmpty() && feed.folders.isEmpty() },
            ),
        )
    }

    /**
     * Opens folders until it has some series to show, and goes on from there with the next page.
     * A page can be empty and still have a next one, when a catalog has many folders without comics.
     */
    override suspend fun browse(cursor: String?): Paged<SeriesCard> = browsing.withLock {
        if (cursor == null) {
            // Kept until it has something to show. On a bad line each try would start from nothing, and never get there.
            val walk = beginning ?: Walk(start, own, ::feed, ::card).also { beginning = it }
            walk.goOn(0)
            beginning = null
            walks[++lastWalk] = walk
            if (walks.size > 3) walks.remove(walks.keys.first())
            return@withLock Paged(walk.found.toList(), "$lastWalk/${walk.found.size}".takeUnless { walk.done })
        }
        val number = cursor.substringBefore('/').toIntOrNull()
        val from = cursor.substringAfter('/').toIntOrNull() ?: 0
        val walk = walks[number]?.takeIf { from in 0..it.found.size }
            ?: throw SourceException(Problem.BROKEN, "This list is out of date. Open it again")
        walk.goOn(from)
        Paged(walk.found.drop(from), "$number/${walk.found.size}".takeUnless { walk.done })
    }

    /**
     * A catalog that offers no search says so. "Nothing found" would sound as if the title were not there.
     * A server that answers with chapters instead of series gets one entry, "Results for ...", that holds them.
     */
    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.trim()
        if (words.isEmpty()) return Paged(emptyList())
        if (cursor != null) return results(own.url(cursor), null)
        val template = searchTemplate() ?: throw SourceException(Problem.BROKEN, NO_SEARCH)
        val found = results(template.fill(words, own) ?: throw SourceException(Problem.BROKEN, NO_SEARCH), words)
        // Komga takes the signs in "Re:Zero" for search commands and then finds nothing.
        val plain = words.replace(SIGNS, " ").trim()
        if (found.items.isNotEmpty() || plain == words || plain.isEmpty()) return found
        return results(template.fill(plain, own) ?: return found, words)
    }

    /** @param words null on a further page */
    private suspend fun results(url: HttpUrl, words: String?): Paged<SeriesCard> {
        val found = feed(url)
        val chapters = Folder(url, "$RESULTS_FOR\"$words\"", null).takeIf { words != null && found.books.isNotEmpty() }
        return Paged(
            listOfNotNull(chapters?.let { card(it, found) }) + found.folders.filterNot { it.isCollection }.map { card(it, null) }.distinctBy { it.key },
            found.next?.let(own::id)?.takeIf { it != own.id(url) },
        )
    }

    override suspend fun series(key: SeriesKey): Series {
        val url = own.url(key.series)
        val feed = feed(url)
        return Series(
            card = card(Folder(url, names[key.series]?.takeIf { feed.title == catalog }.orEmpty(), null), feed),
            rights = Rights(Permission.OWN_SERVER),
            authors = feed.books.flatMap { it.authors }.distinct(),
            language = feed.books.map { it.language }.distinct().singleOrNull(),
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val shelf = read(key.series)
        reading.withLock { keep(key.series, shelf) }
        val chapters = shelf.books.map { (id, book) ->
            Chapter(
                key = key.chapter(id),
                title = book.title.ifEmpty { "Untitled" },
                published = book.published,
                // Not the entry's date: Kavita writes the current time there, and Komga moves it when a title is edited.
                revision = book.bytes?.toString(),
                pageCount = book.pageCount,
                bytes = book.bytes,
            )
        }
        return ChapterList(chapters, chapters.marker()).takeIf { it.marker != marker }
    }

    override suspend fun archive(chapter: ChapterKey): ArchiveRef? {
        val book = book(chapter, again = true)
        val file = book.file ?: return null
        // The length in a feed is a hint. calibre-web rewrites a file as it hands it out.
        return ArchiveRef(file.toString(), client.headersFor(file), book.type, pageCount = book.pageCount)
    }

    /** Never returns pages: either [archive] has the chapter as one file, or it may not or cannot be downloaded. */
    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val book = book(chapter, again = false)
        throw when {
            book.file != null -> SourceException(Problem.BROKEN, "This chapter comes as one file, not page by page")
            book.otherType != null -> SourceException(Problem.BROKEN, "The server only has this chapter as ${kind(book.otherType)}. Yomu opens CBZ and ZIP")
            else -> SourceException(Problem.NOT_ALLOWED, "This server lets you read the chapter online but does not offer it for download")
        }
    }

    private fun kind(type: String) = when (type) {
        "application/vnd.comicbook-rar", "application/vnd.comicbook+rar", "application/x-cbr", "application/vnd.rar", "application/x-rar-compressed" -> "a CBR file"
        "application/x-cb7", "application/x-7z-compressed" -> "a CB7 file"
        "application/x-cbt", "application/x-tar" -> "a CBT file"
        "application/pdf" -> "a PDF"
        "application/epub+zip" -> "an EPUB"
        else -> "another kind of file"
    }

    private fun card(folder: Folder, feed: Feed?): SeriesCard {
        val key = SeriesKey(id, own.id(folder.url))
        if (folder.title.isNotEmpty()) names[key.series] = folder.title
        return SeriesCard(
            key = key,
            title = folder.title.ifEmpty { feed?.title.orEmpty() }.ifEmpty { name },
            cover = (folder.cover ?: feed?.cover ?: feed?.books?.firstNotNullOfOrNull { it.cover })?.let(client::image),
            chapterCount = feed?.bookCount,
        )
    }

    /** A series as it was read a moment ago. Bulk downloads ask for one chapter after the other. */
    private inner class Shelf(val books: Map<String, Book>) {
        private val readAt = clock.markNow()
        val handedOut = HashSet<String>()
        val isFresh: Boolean get() = readAt.elapsedNow() < 10.minutes
    }

    /** @param again a chapter that is asked for a second time did not work the first time, so the feed is read again */
    private suspend fun book(chapter: ChapterKey, again: Boolean): Book = reading.withLock {
        val series = chapter.seriesKey.series
        val shelf = shelves[series]?.takeIf { it.isFresh && chapter.chapter in it.books && !(again && chapter.chapter in it.handedOut) }
            ?: read(series).also { keep(series, it) }
        // calibre-web sends an empty list when its database is in trouble. That does not make the chapter gone.
        if (shelf.books.isEmpty()) throw SourceException(Problem.BROKEN, "The server sent an empty list for this series")
        if (again) shelf.handedOut += chapter.chapter
        shelf.books[chapter.chapter] ?: throw SourceException(Problem.GONE, "No longer on the server")
    }

    private suspend fun read(series: String): Shelf {
        val books = mutableListOf<Book>()
        val addresses = HashSet<HttpUrl>()
        val pages = HashSet<HttpUrl>()
        var hasFolders = false
        var barren = 0
        var next: HttpUrl? = own.url(series)
        while (next != null && pages.add(next)) {
            val feed = try {
                feed(next)
            } catch (e: SourceException) {
                // Only gone when the catalog itself is still there.
                if (e.problem == Problem.GONE) client.running("The catalog") { feed(start) }
                throw e
            }
            hasFolders = hasFolders || feed.folders.isNotEmpty()
            // A page of nothing but novels says nothing about the page after it.
            barren = if (feed.books.isEmpty()) barren + 1 else 0
            books += feed.books
            // Some servers offer a next page forever, with the same books on it.
            val isRepeat = feed.books.isNotEmpty() && feed.books.count { addresses.add(it.address) } == 0
            next = feed.next.takeUnless { isRepeat || (books.isEmpty() && barren == 10) }
            if (barren >= 50 || pages.size >= 2000 || books.size > 50_000) throw SourceException(Problem.BROKEN, "This list is far too long to be a series")
        }
        if (books.isEmpty() && hasFolders) throw SourceException(Problem.BROKEN, "This is a folder with other series in it. Add one of those instead")
        return Shelf(identify(books))
    }

    private fun keep(series: String, shelf: Shelf) {
        shelves.remove(series)
        shelves[series] = shelf
        if (shelves.size > 3) shelves.remove(shelves.keys.first())
    }

    private fun identify(books: List<Book>): Map<String, Book> {
        // Kavita repeats the chapter to go on with at the top, as "Continue Reading from". The later one is in its place.
        val once = books.asReversed().distinctBy { it.address }.asReversed()
        val ids = once.map { own.lasting(it.serverId) }
        val uses = ids.groupingBy { it }.eachCount()
        return once.withIndex().associateTo(LinkedHashMap()) { (i, book) ->
            (ids[i]?.takeIf { uses[it] == 1 } ?: own.id(book.address)) to book
        }
    }

    private suspend fun searchTemplate(): SearchTemplate? {
        search?.let { return it }
        val feed = feed(start)
        val found = feed.search ?: feed.searchDescription?.let { url ->
            xml(url).second.all("Url")
                .firstOrNull { it.attribute("type").orEmpty().startsWith("application/atom+xml") && "{searchTerms" in it.attribute("template").orEmpty() }
                ?.let { SearchTemplate(it.attribute("template").orEmpty(), url) }
        }
        return found.also { search = it }
    }

    private suspend fun feed(url: HttpUrl): Feed {
        val (address, root) = xml(url)
        if (root.name != "feed") throw SourceException(Problem.BROKEN, NO_CATALOG)
        return Feed(address, root, own).also { if (url == start) catalog = it.title }
    }

    private suspend fun xml(url: HttpUrl): Pair<HttpUrl, Node> {
        val reply = client.send(url, accept = "application/atom+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.1")
        if (!client.address.sameServer(reply.url)) {
            throw SourceException(Problem.BROKEN, "The server sent us to ${reply.url.host}. Add that address instead if it is yours")
        }
        val head = reply.body.decodeToString(0, minOf(reply.body.size, 300)).removePrefix("\uFEFF").trimStart()
        if (head.startsWith("{")) throw SourceException(Problem.BROKEN, "This is a newer kind of catalog (OPDS 2). Use the server's OPDS 1.2 address")
        if (Regex("^<(!doctype )?html", RegexOption.IGNORE_CASE).containsMatchIn(head)) throw SourceException(Problem.BROKEN, NO_CATALOG)
        return try {
            reply.url to parseXml(reply.body)
        } catch (e: BadXml) {
            throw SourceException(Problem.BROKEN, "Could not read the catalog", cause = e)
        }
    }

    internal companion object {
        /** How the title begins of a card that stands for the chapters a search found. */
        const val RESULTS_FOR = "Results for "
        private val SIGNS = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private const val NO_SEARCH = "This catalog has no search. Open it to look for a title"
        private const val NO_CATALOG = "There is a web page at this address, not a catalog. Look for the OPDS address in the server's settings"
    }
}
