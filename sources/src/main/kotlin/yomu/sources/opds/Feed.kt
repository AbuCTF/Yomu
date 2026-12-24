package yomu.sources.opds

import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import okhttp3.HttpUrl
import yomu.sources.xml.Node

/** One page of an OPDS 1.2 catalog: a list of [books], of [folders], or both. */
internal class Feed(private val url: HttpUrl, root: Node, private val own: OwnServer) {
    private val base = root.attribute("base")?.let(url::resolve) ?: url
    private val links = root.all("link").map(::Link)
    private val entries = root.all("entry").map(::Entry)

    /** Kavita writes "Name - Storyline" over the chapters of a series. */
    val title: String = root.first("title")?.allText().orEmpty().removeSuffix(" - Storyline")
    val books: List<Book> = entries.mapNotNull { it.book() }
    val folders: List<Folder> = entries.mapNotNull { it.folder() }
    val next: HttpUrl? = links.firstOrNull { it.rel == "next" }?.url
    val cover: HttpUrl? = cover(links)

    /** How many entries all pages hold together, when the server says. */
    val total: Int? = root.first("totalResults")?.text?.toIntOrNull()
    val bookCount: Int? get() = if (next == null) books.distinctBy { it.address }.size else total

    /** Other servers that parts of this catalog are on. Links to them are left alone. */
    val strangers: Set<String> = (links + entries.flatMap { it.links })
        .filter { it.url == null && (it.type == ATOM || it.isFree) }
        .mapNotNull { link -> base.resolve(link.href)?.let { if (it.host == url.host) "${it.host}:${it.port}" else it.host } }.toSet()

    val search: SearchTemplate? = links.firstOrNull { it.rel == "search" && it.type == ATOM && "{searchTerms" in it.href }?.let { SearchTemplate(it.href, base) }
    val searchDescription: HttpUrl? = links.firstOrNull { it.rel == "search" && it.type == "application/opensearchdescription+xml" }?.url

    private fun cover(links: List<Link>): HttpUrl? =
        (links.firstOrNull { it.rel == "http://opds-spec.org/image/thumbnail" } ?: links.firstOrNull { it.rel == "http://opds-spec.org/image" })?.url

    inner class Link(private val node: Node) {
        val href = node.attribute("href").orEmpty()
        val rel = node.attribute("rel")?.trim().orEmpty()
        val fullType = node.attribute("type").orEmpty().lowercase()
        val type = fullType.substringBefore(';').trim()
        val url: HttpUrl? = own.resolve(base, href).takeIf { href.isNotBlank() }
        val count = node.attribute("count")?.toIntOrNull()?.takeIf { it > 0 }
        val length = node.attribute("length")?.toLongOrNull()?.takeIf { it > 0 }

        /** Something to keep, as opposed to buy, borrow, subscribe to or sample. */
        val isFree = rel == ACQUISITION || rel == "$ACQUISITION/open-access"

        /** A price, or a license file that only leads to the book, is spelled out inside the link. */
        private val isDirect = isFree && node.children.none { it.name == "indirectAcquisition" || it.name == "price" }

        /** Kavita names the first picture of a chapter that is a folder of them, and then sends all of them in one ZIP. */
        val isComic = isDirect && (type in COMICS || (type.startsWith("image/") && (count ?: 0) > 1))
        val isOtherComic = isDirect && type in OTHER_COMICS
    }

    private inner class Entry(private val node: Node) {
        val links = node.all("link").map(::Link)

        // Kavita can put a circle that fills up in front of a title, to show how far it has been read.
        private val title = node.first("title")?.allText().orEmpty().replace(Regex("^[⭘○◔◑◕●⬤]\\s+"), "")

        fun book(): Book? {
            val stream = links.firstOrNull { it.rel == "http://vaemendis.net/opds-pse/stream" }
            val file = links.firstOrNull { it.isComic && it.url != null }
            // Listed although Yomu cannot open it. Left out, it would be a missing chapter nobody hears about.
            val other = links.firstOrNull { it.isOtherComic }
            val address = file?.url ?: stream?.url ?: other?.url ?: return null
            return Book(
                serverId = node.first("id")?.text.orEmpty(),
                address = address,
                file = file?.url,
                type = file?.type?.takeIf { it in COMICS },
                otherType = (other ?: links.firstOrNull { it.isFree })?.type,
                title = title,
                cover = cover(links),
                pageCount = stream?.count ?: file?.count,
                bytes = file?.length,
                published = date(node.first("published")?.text ?: node.first("issued")?.text),
                authors = node.all("author").mapNotNull { it.first("name")?.text?.ifEmpty { null } },
                language = node.first("language")?.text?.ifEmpty { null }?.let { LANGUAGES[it.lowercase()] ?: it },
            )
        }

        fun folder(): Folder? {
            if (links.any { it.rel.startsWith(ACQUISITION) || it.rel == "http://vaemendis.net/opds-pse/stream" }) return null
            val link = links.firstOrNull { it.type == ATOM && "type=entry" !in it.fullType && it.rel !in NOT_DEEPER } ?: return null
            return link.url?.let { Folder(it, title, cover(links)) }
        }
    }

    private fun date(text: String?): Instant? = text?.trim()?.let {
        runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(it.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
    }

    private companion object {
        const val ATOM = "application/atom+xml"
        const val ACQUISITION = "http://opds-spec.org/acquisition"
        val COMICS = setOf("application/vnd.comicbook+zip", "application/x-cbz", "application/zip", "application/x-zip-compressed")
        val OTHER_COMICS = setOf(
            "application/vnd.comicbook-rar", "application/vnd.comicbook+rar", "application/x-cbr", "application/vnd.rar", "application/x-rar-compressed",
            "application/x-cb7", "application/x-7z-compressed", "application/x-cbt", "application/x-tar",
        )

        /** calibre-web says "kor" where others say "ko". */
        val LANGUAGES: Map<String, String> by lazy {
            Locale.getISOLanguages().associateBy { runCatching { Locale.forLanguageTag(it).isO3Language }.getOrDefault("") }
        }
        val NOT_DEEPER = setOf("self", "alternate", "related", "start", "up", "next", "previous", "prev", "first", "last", "search", "via", "edit")
    }
}

/** A search address with `{searchTerms}` in it. */
internal class SearchTemplate(private val text: String, private val from: HttpUrl) {
    fun fill(words: String, own: OwnServer): HttpUrl? = own.resolve(
        from,
        SLOT.replace(text) {
            when (it.groupValues[1]) {
                "searchTerms" -> URLEncoder.encode(words, "UTF-8").replace("+", "%20")
                "startPage", "startIndex" -> "1"
                else -> ""
            }
        },
    )

    private companion object {
        val SLOT = Regex("\\{(?:\\w+:)?(\\w+)\\??\\}")
    }
}

internal class Folder(val url: HttpUrl, val title: String, val cover: HttpUrl?) {
    /** Kavita's search also finds collections, which hold series. Only the address of the cover tells them apart. */
    val isCollection: Boolean get() = cover?.pathSegments?.last() == "collection-cover"
}

/**
 * @property address tells books apart when the server's ids do not
 * @property file null when the server shows the book but does not hand it out in a format Yomu opens
 * @property otherType what it does hand out
 */
internal class Book(
    val serverId: String,
    val address: HttpUrl,
    val file: HttpUrl?,
    val type: String?,
    val otherType: String?,
    val title: String,
    val cover: HttpUrl?,
    val pageCount: Int?,
    val bytes: Long?,
    val published: Instant?,
    val authors: List<String>,
    val language: String?,
)
