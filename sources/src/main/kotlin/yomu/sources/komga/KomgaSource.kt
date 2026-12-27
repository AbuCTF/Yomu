package yomu.sources.komga

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import yomu.source.Chapter
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.Layout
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
import yomu.sources.marker
import yomu.sources.net.SourceClient

/**
 * A Komga server (https://komga.org), 1.19 or newer: older ones lack the list requests used here,
 * and 2.0 drops the ones they had instead.
 *
 * A Komga "book" is a chapter. Pages come from `/pages/{n}`, which hands out the original file as long as
 * no conversion is asked for. The neighbouring `/raw` serves PDF books only, whatever its description says.
 */
class KomgaSource(
    override val id: String,
    override val name: String,
    private val client: SourceClient,
) : ChapterSource {
    override val limits: Limits get() = client.limits

    override suspend fun check(): SourceCheck {
        val me = client.expecting("Komga") { account() }
        return SourceCheck(serverName = "Komga", warnings = listOfNotNull(NO_DOWNLOADS.takeUnless { me.mayDownload }))
    }

    override suspend fun browse(cursor: String?): Paged<SeriesCard> =
        list(cursor, "metadata.titleSort,asc", buildJsonObject {})

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        if (query.isBlank()) return Paged(emptyList())
        // No sort: Komga then puts the best match first.
        return list(cursor, sort = null, buildJsonObject { put("fullTextSearch", plainWords(query.trim())) })
    }

    override suspend fun series(key: SeriesKey): Series {
        val dto = client.json(url("api", "v1", "series", key.series), SeriesDto.serializer(), what = "the series")
        val meta = dto.metadata
        return Series(
            card = dto.card(),
            rights = Rights(Permission.OWN_SERVER),
            authors = dto.booksMetadata.authors.map { it.name }.distinct(),
            description = meta.summary.ifBlank { dto.booksMetadata.summary }.ifBlank { null },
            language = meta.language.ifBlank { null },
            layout = when (meta.readingDirection) {
                "WEBTOON", "VERTICAL" -> Layout.VERTICAL
                "RIGHT_TO_LEFT" -> Layout.RIGHT_TO_LEFT
                "LEFT_TO_RIGHT" -> Layout.LEFT_TO_RIGHT
                else -> null
            },
            finished = meta.finished,
            webUrl = url("series", dto.id).toString(),
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val body = buildJsonObject {
            put(
                "condition",
                buildJsonObject {
                    put(
                        "allOf",
                        buildJsonArray {
                            add(buildJsonObject { put("seriesId", operator("is", key.series)) })
                            add(buildJsonObject { put("deleted", buildJsonObject { put("operator", "isFalse") }) })
                        },
                    )
                },
            )
        }.toString()
        // A book that goes while we read moves the rest up, and one of them would slip between two parts of the list.
        var books = books(body)
        repeat(2) { if (books == null) books = books(body) }
        val found = books ?: throw SourceException(Problem.BUSY, "Komga is changing this series right now", retryAfterMs = 60_000)
        val chapters = found.distinctBy { it.id }.map { it.chapter(key) }
        // Taken from the list itself: Komga's own date on a series does not promise to move when one file is swapped.
        return ChapterList(chapters, chapters.marker()).takeIf { it.marker != marker }
    }

    /** Null when the number of books changed on the way. */
    private suspend fun books(body: String): List<BookDto>? {
        val books = mutableListOf<BookDto>()
        val ids = HashSet<String>()
        var page = 0
        var total: Int? = null
        while (true) {
            val url = url("api", "v1", "books", "list").newBuilder()
                .addQueryParameter("page", page.toString())
                .addQueryParameter("size", PAGE_SIZE.toString())
                .addQueryParameter("sort", "metadata.numberSort,asc")
                .build()
            val part = client.json(url, BookPage.serializer(), post = body, what = "the chapters")
            if (total != null && part.totalElements != total) return null
            total = part.totalElements
            books += part.content
            if (part.last || part.content.isEmpty()) return books
            // Only here, because a healthy last page can hold nothing but a book that was there already. And never what has come so far, or the rest would look removed.
            if (part.content.count { ids.add(it.id) } == 0 || books.size > MOST_BOOKS) throw SourceException(Problem.BROKEN, "This list is far too long to be a series")
            page++
        }
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        if (!client.running("Komga") { account() }.mayDownload) throw SourceException(Problem.NOT_ALLOWED, NO_DOWNLOADS)
        val book = client.json(url("api", "v1", "books", chapter.chapter), BookDto.serializer(), what = "the chapter")
        // Komga keeps a removed book in its trash and still lists the pages, though none can be fetched.
        if (book.deleted) throw SourceException(Problem.GONE, "No longer on the server")
        when (book.media.status) {
            "ERROR", "UNSUPPORTED" -> throw SourceException(Problem.BROKEN, "Komga could not read this file")
            // Komga answers "not found" for the pages of a file it has not opened yet.
            "UNKNOWN", "OUTDATED" -> throw SourceException(Problem.BUSY, "Komga is still reading this file", retryAfterMs = 60_000)
        }
        val image = book.media.mediaProfile == "DIVINA" || (book.media.mediaProfile == "EPUB" && book.media.epubDivinaCompatible)
        if (!image && book.media.mediaProfile != "PDF") {
            throw SourceException(Problem.BROKEN, if (book.media.mediaProfile == "EPUB") "This is a text book, not a comic" else "Komga could not read this file")
        }
        // Komga leaves these out of the list of pages and calls the book ready, so the hole would never show.
        book.media.damagedPages().let {
            if (it.isNotEmpty()) throw SourceException(Problem.BROKEN, "The file on the server has pages that cannot be read: ${it.joinToString()}")
        }
        val pages = client.json(url("api", "v1", "books", chapter.chapter, "pages"), ListSerializer(PageDto.serializer()), what = "the pages")
        if (pages.isEmpty()) throw SourceException(Problem.BROKEN, "Komga found no pages in this chapter")
        // Komga finds a picture by its name, so of two with one name it sends the same one twice.
        if (image && pages.groupBy { it.fileName }.values.any { same -> same.mapNotNull { it.sizeBytes }.distinct().size > 1 }) {
            throw SourceException(Problem.BROKEN, "Two pages in this file have the same name, and Komga can only send one of them")
        }
        return pages.sortedBy { it.number }.map { page ->
            val url = url("api", "v1", "books", chapter.chapter, "pages", page.number.toString()).newBuilder()
                // Or a request that accepts anything gets a page of a PDF as a PDF.
                .addQueryParameter("contentNegotiation", "false")
                .build()
            PageRef(
                url = url.toString(),
                // Without page sizes only the file itself shows that it was swapped during a download.
                name = "${page.number}/${if (image) page.fileName else book.revision}",
                headers = client.headersFor(url),
                // A PDF page is drawn by the server when asked for. Its size is not known beforehand, and its shape
                // is only roughly what the list says.
                bytes = page.sizeBytes?.takeIf { image && it > 0 },
                width = page.width?.takeIf { image && it > 0 },
                height = page.height?.takeIf { image && it > 0 },
            )
        }
    }

    private suspend fun list(cursor: String?, sort: String?, search: JsonObject): Paged<SeriesCard> {
        val page = cursor?.toIntOrNull() ?: 0
        val url = url("api", "v1", "series", "list").newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("size", PAGE_SIZE.toString())
            .apply { if (sort != null) addQueryParameter("sort", sort) }
            .build()
        val reply = client.json(url, SeriesPage.serializer(), post = search.toString(), what = "the series list")
        return Paged(reply.content.filterNot { it.deleted }.map { it.card() }, if (reply.last) null else (page + 1).toString())
    }

    override fun pageOf(chapter: ChapterKey): String? = url("book", chapter.chapter).toString()

    private suspend fun account(): User = client.json(url("api", "v2", "users", "me"), User.serializer(), what = "your account")

    private fun operator(name: String, value: String) = buildJsonObject {
        put("operator", name)
        put("value", value)
    }

    private fun url(vararg path: String): HttpUrl =
        client.address.newBuilder().apply { path.forEach { addPathSegment(it) } }.build()

    private fun SeriesDto.card() = SeriesCard(
        key = SeriesKey(this@KomgaSource.id, id),
        title = metadata.title.ifBlank { name },
        otherTitles = metadata.alternateTitles.map { it.title }.filter { it.isNotBlank() }.distinct(),
        cover = client.image(url("api", "v1", "series", id, "thumbnail")),
        chapterCount = booksCount,
        finished = metadata.finished,
    )

    private fun BookDto.chapter(series: SeriesKey) = Chapter(
        key = series.chapter(id),
        title = metadata.title.ifBlank { name },
        number = metadata.number.ifBlank { null },
        published = metadata.releaseDate?.let { runCatching { LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull() }
            ?: runCatching { Instant.parse(created) }.getOrNull(),
        revision = revision,
        pageCount = media.pagesCount.takeIf { it > 0 },
        bytes = sizeBytes.takeIf { it > 0 },
    )

    /** Komga reads the search text as a query, where "Re:Zero" finds nothing and OR in capitals finds everything. */
    private fun plainWords(typed: String) = typed.lowercase().map { if (it in QUERY_SIGNS) "\\$it" else "$it" }.joinToString("")

    private companion object {
        const val PAGE_SIZE = 100
        const val MOST_BOOKS = 50_000
        const val QUERY_SIGNS = "\\+-!():^[]\"{}~*?|&/"
        const val NO_DOWNLOADS = "This Komga account may not download. Ask whoever runs the server to allow it"
    }
}

@Serializable
private class User(val roles: Set<String> = emptySet()) {
    val mayDownload: Boolean get() = "FILE_DOWNLOAD" in roles && "PAGE_STREAMING" in roles
}

@Serializable
private class SeriesPage(val content: List<SeriesDto> = emptyList(), val last: Boolean = true)

@Serializable
private class BookPage(val content: List<BookDto> = emptyList(), val last: Boolean = true, val totalElements: Int = 0)

@Serializable
private class SeriesDto(
    val id: String,
    val name: String = "",
    val booksCount: Int = 0,
    val deleted: Boolean = false,
    val metadata: SeriesMeta = SeriesMeta(),
    val booksMetadata: BooksMeta = BooksMeta(),
)

@Serializable
private class SeriesMeta(
    val title: String = "",
    val status: String = "",
    val summary: String = "",
    val readingDirection: String = "",
    val language: String = "",
    val alternateTitles: List<OtherTitle> = emptyList(),
) {
    val finished: Boolean?
        get() = when (status) {
            "ENDED", "ABANDONED" -> true
            "ONGOING", "HIATUS" -> false
            else -> null
        }
}

@Serializable
private class OtherTitle(val title: String = "")

@Serializable
private class BooksMeta(val authors: List<Author> = emptyList(), val summary: String = "")

@Serializable
private class Author(val name: String = "")

@Serializable
private class BookDto(
    val id: String,
    val name: String = "",
    val created: String = "",
    val fileLastModified: String = "",
    val sizeBytes: Long = 0,
    val deleted: Boolean = false,
    val media: Media = Media(),
    val metadata: BookMeta = BookMeta(),
) {
    /** The file's date and size, because its hash is empty until the server has got round to it. */
    val revision: String get() = "$fileLastModified/$sizeBytes"
}

@Serializable
private class Media(
    val status: String = "",
    val mediaProfile: String = "",
    val pagesCount: Int = 0,
    val epubDivinaCompatible: Boolean = false,
    val comment: String = "",
) {
    /** The comment is "ERR_1007 [002.jpg, notes.txt]" when some entries could not be read. */
    fun damagedPages(): List<String> = comment.substringAfter("ERR_1007 [", "").substringBeforeLast(']').split(", ")
        .filter { it.substringAfterLast('.').lowercase() in IMAGES }

    private companion object {
        val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "jxl", "heic", "heif", "bmp", "tif", "tiff", "jfif")
    }
}

@Serializable
private class BookMeta(val title: String = "", val number: String = "", val releaseDate: String? = null)

@Serializable
private class PageDto(
    val number: Int,
    val fileName: String = "",
    val width: Int? = null,
    val height: Int? = null,
    val sizeBytes: Long? = null,
)
