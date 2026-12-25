package yomu.sources.kavita

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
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
import yomu.sources.marker
import yomu.sources.net.SourceClient

/**
 * A Kavita server (https://www.kavitareader.com), signed in with an API key.
 *
 * Pages come from the reader's own address. The one in Kavita's OPDS feed would mark every
 * downloaded page as read on the server.
 */
class KavitaSource(
    override val id: String,
    override val name: String,
    private val client: SourceClient,
) : ChapterSource {
    override val limits: Limits get() = client.limits

    override suspend fun check(): SourceCheck {
        if (client.apiKey == null) throw SourceException(Problem.SIGN_IN, NO_KEY)
        val me = client.expecting("Kavita") { account() }
        return SourceCheck(
            serverName = "Kavita",
            version = me.kavitaVersion,
            warnings = listOfNotNull(NO_DOWNLOADS.takeUnless { me.mayDownload }),
        )
    }

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val page = cursor?.toIntOrNull() ?: 1
        val url = url("Series", "v2").newBuilder()
            .addQueryParameter("PageNumber", page.toString())
            .addQueryParameter("PageSize", PAGE_SIZE.toString())
            .build()
        val reply = client.send(url, post = BY_NAME, accept = "application/json")
        val series = client.read(reply, ListSerializer(SeriesDto.serializer()), "the series list")
        val pages = reply.header("Pagination")?.let { header ->
            runCatching { SourceClient.lenient.decodeFromString(Pagination.serializer(), header).totalPages }.getOrNull()
        }
        val more = if (pages != null) page < pages else series.size == PAGE_SIZE
        return Paged(series.filter { it.format != EPUB }.map { it.card() }, (page + 1).toString().takeIf { more })
    }

    /** Kavita returns its best 15 and has no second page. */
    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        if (query.isBlank()) return Paged(emptyList())
        val url = url("Search", "search").newBuilder()
            .addQueryParameter("queryString", query.trim())
            .addQueryParameter("includeChapterAndFiles", "false")
            .build()
        val found = client.json(url, SearchResults.serializer(), what = "the search results")
        return Paged(found.series.filter { it.format != EPUB }.map { it.card() })
    }

    override suspend fun series(key: SeriesKey): Series {
        val dto = client.json(url("Series", key.series), SeriesDto.serializer(), what = "the series")
        val meta = client.json(
            url("Series", "metadata").newBuilder().addQueryParameter("seriesId", key.series).build(),
            SeriesMeta.serializer(),
            what = "the series details",
        )
        return Series(
            card = dto.card(),
            rights = Rights(Permission.OWN_SERVER),
            authors = (meta.writers + meta.pencillers).map { it.name }.filter { it.isNotBlank() }.distinct(),
            description = meta.summary.ifBlank { null },
            language = meta.language.ifBlank { null },
            finished = when (meta.publicationStatus) {
                0, 1 -> false
                2, 3, 4 -> true
                else -> null
            },
            webUrl = client.address.newBuilder().addPathSegment("library").addPathSegment(dto.libraryId.toString())
                .addPathSegment("series").addPathSegment(dto.id.toString()).build().toString(),
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val url = url("Series", "volumes").newBuilder().addQueryParameter("seriesId", key.series).build()
        val volumes = client.json(url, ListSerializer(VolumeDto.serializer()), maxBytes = LONG_LIST, what = "the chapters")
        // Kavita's own reading order: numbered volumes, then chapters without a volume, then specials.
        val chapters = volumes
            .sortedWith(compareBy({ it.rank }, { it.minNumber }))
            .flatMap { volume -> volume.chapters.sortedBy { it.sortOrder }.filter { it.format != EPUB }.map { it.chapter(key, volume) } }
            .distinctBy { it.key }
        return ChapterList(chapters, chapters.marker()).takeIf { it.marker != marker }
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        if (!client.running("Kavita") { account() }.mayDownload) throw SourceException(Problem.NOT_ALLOWED, NO_DOWNLOADS)
        // Kavita turns a page down without the key in its address, even when the header has it.
        val key = client.apiKey ?: throw SourceException(Problem.SIGN_IN, NO_KEY)
        fun about(path: Array<String>) = url(*path).newBuilder().addQueryParameter("chapterId", chapter.chapter)
        val dto = client.json(about(arrayOf("Series", "chapter")).build(), ChapterDto.serializer(), what = "the chapter")
        if (dto.format == EPUB) throw SourceException(Problem.BROKEN, "This is a text book, not a comic")
        val pdf = (dto.format == PDF).toString()
        val shapes = try {
            client.json(
                about(arrayOf("Reader", "file-dimensions")).addQueryParameter("extractPdf", pdf).build(),
                ListSerializer(Shape.serializer()),
                what = "the pages",
            )
        } catch (e: SourceException) {
            // This is the first time Kavita unpacks the file, and it only says "error 500" when it cannot.
            throw if (e.problem == Problem.BROKEN) SourceException(Problem.BROKEN, "Kavita could not read the file of this chapter", cause = e) else e
        }
        fun image(page: Int) = about(arrayOf("Reader", "image"))
            .addQueryParameter("page", page.toString())
            .addQueryParameter("extractPdf", pdf)
            .addQueryParameter("apiKey", key)
            .build()

        // The list of shapes stops at the first image Kavita cannot measure, so on its own it could hide the rest of
        // the chapter. The page count is no better alone: it is old when the file was replaced since the last scan.
        // Past the last page Kavita sends that one again instead of an error. Its tag tells: same tag, same picture.
        var count = maxOf(dto.pages, shapes.size)
        if (count > MOST_PAGES) throw SourceException(Problem.BROKEN, "Kavita says that this chapter has $count pages, and no chapter is that long")
        var last: String? = null
        while (count > maxOf(shapes.size, 1)) {
            last = last ?: tag(image(count - 1)) ?: break
            if (tag(image(count - 2)) != last) break
            count--
        }
        if (count == 0) throw SourceException(Problem.BROKEN, "Kavita found no pages in this chapter")
        val byPage = shapes.associateBy { it.pageNumber }
        val file = dto.revision().hashCode().toUInt().toString(16)
        return List(count) { page ->
            val url = image(page)
            val shape = byPage[page]
            PageRef(
                url = url.toString(),
                // The file shows here, or one swapped during a download would go unnoticed. Kavita gives no page sizes,
                // and no name for pages it could not measure.
                name = "$file/$page",
                // Kavita packs pictures too, which hides their size, and an empty one then looks like a lost connection.
                headers = client.headersFor(url) + ("Accept-Encoding" to "identity"),
                width = shape?.width?.takeIf { it > 0 },
                height = shape?.height?.takeIf { it > 0 },
            )
        }
    }

    /** Null when Kavita does not say or cannot send the page. It is still a page then, and the engine will report it. */
    private suspend fun tag(page: HttpUrl): String? = try {
        client.send(page, headers = mapOf("Range" to "bytes=0-0")).header("ETag")
    } catch (e: SourceException) {
        if (e.problem == Problem.BROKEN || e.problem == Problem.GONE) null else throw e
    }

    private suspend fun account(): Account = client.json(url("Account"), Account.serializer(), what = "your account")

    private fun url(vararg path: String): HttpUrl =
        client.address.newBuilder().addPathSegment("api").apply { path.forEach { addPathSegment(it) } }.build()

    private fun cover(series: Int) =
        client.image(url("Image", "series-cover").newBuilder().addQueryParameter("seriesId", series.toString()).build())

    private fun SeriesDto.card() = SeriesCard(
        key = SeriesKey(this@KavitaSource.id, id.toString()),
        title = name,
        otherTitles = listOf(localizedName, originalName).filter { it.isNotBlank() && it != name }.distinct(),
        cover = cover(id),
    )

    private fun Found.card() = SeriesCard(
        key = SeriesKey(this@KavitaSource.id, seriesId.toString()),
        title = name,
        otherTitles = listOf(localizedName, originalName).filter { it.isNotBlank() && it != name }.distinct(),
        cover = cover(seriesId),
        chapterCount = chapterCount.takeIf { it > 0 },
    )

    private fun ChapterDto.chapter(series: SeriesKey, volume: VolumeDto): Chapter {
        val numbered = !isSpecial && minNumber > NO_NUMBER
        val label = if (numbered) range.ifBlank { number }.ifBlank { null } else null
        val volumeLabel = volume.name.takeIf { volume.rank == 0 && it.isNotBlank() }
        return Chapter(
            key = series.chapter(id.toString()),
            title = titleName.ifBlank { null }
                ?: label?.let { "Chapter $it" }
                ?: volumeLabel?.takeUnless { isSpecial }?.let { "Volume $it" }
                ?: title.ifBlank { range }.ifBlank { "Special" },
            number = label,
            volume = volumeLabel,
            published = date(releaseDate) ?: date(createdUtc),
            revision = revision().ifEmpty { null },
            pageCount = pages.takeIf { it > 0 },
            bytes = files.sumOf { it.bytes }.takeIf { it > 0 },
        )
    }

    /** Kavita writes year 1 for "no date", and leaves the zone off dates it calls UTC. */
    private fun date(text: String): Instant? =
        runCatching { LocalDateTime.parse(text.removeSuffix("Z")).toInstant(ZoneOffset.UTC) }.getOrNull()
            ?.takeIf { it > Instant.EPOCH.minusSeconds(200L * 365 * 24 * 3600) }

    private companion object {
        const val PAGE_SIZE = 100
        const val MOST_PAGES = 10_000

        /** Kavita names every picture of every chapter in one answer, and has no way to ask for less. */
        const val LONG_LIST = 40L * 1024 * 1024
        const val EPUB = 3
        const val PDF = 4
        const val NO_NUMBER = -99_999f
        const val NO_KEY = "Kavita needs an API key. You find it in Kavita under your account's settings"
        const val NO_DOWNLOADS = "This Kavita account may not download. Ask whoever runs the server for the Download role"

        /** Every series, sorted by name. */
        const val BY_NAME =
            """{"id":0,"name":null,"statements":[],"combination":1,"sortOptions":{"sortField":1,"isAscending":true},"entityType":0,"limitTo":0}"""
    }
}

@Serializable
private class Account(val roles: Set<String> = emptySet(), val kavitaVersion: String? = null) {
    val mayDownload: Boolean get() = "Download" in roles || "Admin" in roles
}

@Serializable
private class Pagination(val totalPages: Int)

@Serializable
private class SeriesDto(
    val id: Int,
    val name: String = "",
    val originalName: String = "",
    val localizedName: String = "",
    val libraryId: Int = 0,
    val format: Int = 1,
)

@Serializable
private class SearchResults(val series: List<Found> = emptyList())

@Serializable
private class Found(
    val seriesId: Int,
    val name: String = "",
    val originalName: String = "",
    val localizedName: String = "",
    val format: Int = 1,
    val chapterCount: Int = 0,
)

@Serializable
private class SeriesMeta(
    val summary: String = "",
    val language: String = "",
    val publicationStatus: Int = -1,
    val writers: List<Person> = emptyList(),
    val pencillers: List<Person> = emptyList(),
)

@Serializable
private class Person(val name: String = "")

@Serializable
private class VolumeDto(val name: String = "", val minNumber: Float = 0f, val chapters: List<ChapterDto> = emptyList()) {
    /** Kavita keeps chapters without a volume in volume -100000 and specials in volume 100000. */
    val rank: Int get() = when {
        minNumber <= -100_000f -> 1
        minNumber >= 100_000f -> 2
        else -> 0
    }
}

@Serializable
private class ChapterDto(
    val id: Int,
    val range: String = "",
    val number: String = "",
    val minNumber: Float = 0f,
    val sortOrder: Float = 0f,
    val pages: Int = 0,
    val isSpecial: Boolean = false,
    val title: String = "",
    val titleName: String = "",
    val releaseDate: String = "",
    val createdUtc: String = "",
    val format: Int = 1,
    val files: List<FileDto> = emptyList(),
) {
    /** Another text when a file is added, removed or swapped. */
    fun revision(): String = files.sortedBy { it.id }.joinToString("+") { "${it.id}:${it.bytes}" }
}

@Serializable
private class FileDto(val id: Int = 0, val bytes: Long = 0)

@Serializable
private class Shape(val pageNumber: Int, val width: Int = 0, val height: Int = 0)
