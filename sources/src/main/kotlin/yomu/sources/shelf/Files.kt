package yomu.sources.shelf

import java.math.BigInteger
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import yomu.source.Chapter
import yomu.source.Layout
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Permission
import yomu.source.Rights
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.sources.net.SourceClient
import yomu.sources.search.KnownTitle
import yomu.sources.search.TitleKind
import yomu.sources.search.officialPlace
import yomu.sources.search.titleKey

// The files of the shelf, as scripts/shelf writes them. Both sides ignore what they don't know, so a list can say more
// than this version of the app understands. Only when old words get another meaning does FORMAT go up.

internal const val FORMAT = 1

/** `list.json`: every series, in the order to show them. */
@Serializable
internal class ListFile(
    val format: Int = 0,
    /** Year first, so that the later one is the greater one: "2026-12-24T18:00:00Z". */
    val made: String = "",
    val places: List<JsonElement> = emptyList(),
    val series: List<JsonElement> = emptyList(),
    /** Well-known titles that are only published elsewhere. */
    val elsewhere: List<JsonElement> = emptyList(),
)

/** A site that has comics of the shelf. One source each, so that one that is down doesn't stop the others. */
@Serializable
internal class Place(val id: String, val name: String, val perSecond: Double = 1.0, val atOnce: Int = 2) {
    val limits get() = Limits(perSecond.coerceIn(0.1, 10.0), atOnce.coerceIn(1, 6))
}

@Serializable
internal class Entry(
    val id: String,
    val title: String,
    val place: String,
    /** The series' name at a source that keeps its own chapter list, such as "en" at Pepper&Carrot. */
    val at: String? = null,
    val also: List<String> = emptyList(),
    val authors: List<String> = emptyList(),
    val artist: String? = null,
    val publisher: String? = null,
    val status: String? = null,
    val line: String? = null,
    val about: String? = null,
    val genres: List<String> = emptyList(),
    val moods: List<String> = emptyList(),
    val language: String? = null,
    val layout: String? = null,
    val finished: Boolean? = null,
    val permission: String = "",
    val license: String? = null,
    val licenseUrl: String? = null,
    val credit: String? = null,
    val statedAt: String? = null,
    val web: String? = null,
    val cover: Art? = null,
    val scene: Art? = null,
    val light: Lamps? = null,
    val chapters: Int? = null,
    val bytes: Long? = null,
    val changed: String? = null,
    val mature: Boolean = false,
    /** Changes when the list of chapters does. */
    val rev: String = "",
) {
    /** Null when something is missing that every comic here must have. Who made it, why it may be copied, and who says so. */
    fun rights(): Rights? {
        val why = when (permission) {
            "public domain" -> Permission.PUBLIC_DOMAIN
            "license" -> Permission.OPEN_LICENSE
            "creator" -> Permission.CREATOR_SAYS_YES
            else -> return null
        }
        if (license.isNullOrBlank() || credit.isNullOrBlank() || web(statedAt) == null) return null
        return Rights(why, license, web(licenseUrl), credit, web(statedAt))
    }

    /** @param site the name of a site with comics of many makers. It never made one of them itself, and lists up to v0.1.50 said so where nobody knew who did */
    fun series(key: SeriesKey, rights: Rights, cover: PageRef?, site: String? = null) = Series(
        card = SeriesCard(key, title.trim(), also.filter { it.isNotBlank() }, cover, chapters),
        rights = rights,
        authors = authors.filter { it != site },
        description = about ?: line,
        language = language,
        layout = when (layout) {
            "strip" -> Layout.VERTICAL
            "left to right" -> Layout.LEFT_TO_RIGHT
            "right to left" -> Layout.RIGHT_TO_LEFT
            else -> null
        },
        finished = finished,
        webUrl = web(web),
        artist = artist,
        publisher = publisher,
        status = status,
        genres = genres,
    )

    val changedOn: LocalDate? get() = date(changed)
    val mayCrop: Boolean get() = "ND" !in license.orEmpty().uppercase().split(' ', '-')
}

/** A title that nobody may copy: what it is, in our own words, and where its publisher has it. No picture, because that belongs to the publisher too. */
@Serializable
internal class Elsewhere(
    val title: String,
    val also: List<String> = emptyList(),
    val authors: List<String> = emptyList(),
    val kind: String? = null,
    val genres: List<String> = emptyList(),
    val line: String? = null,
    val about: String? = null,
    val finished: Boolean? = null,
    val mature: Boolean = false,
    val places: List<Link> = emptyList(),
) {
    @Serializable
    class Link(val url: String, val language: String? = null)

    /** Null without a place that is really a publisher's. */
    fun known(): KnownTitle? = KnownTitle(
        id = "yomu:" + titleKey(title),
        title = title.trim().ifEmpty { return null },
        otherTitles = also.filter { it.isNotBlank() },
        places = places.mapNotNull { officialPlace(it.url, "publisher", it.language) }.distinctBy { it.url }.ifEmpty { return null },
        kind = TitleKind.entries.firstOrNull { it.name.equals(kind, ignoreCase = true) },
        authors = authors,
        line = line,
        description = about,
        genres = genres,
        finished = finished,
        mature = mature,
    )
}

/**
 * @property file its place beside the list, "covers/aurora-1f3a.webp". The name changes with the picture
 * @property url for a picture that is only at the comic's own site
 */
@Serializable
internal class Art(
    val file: String? = null,
    val url: String? = null,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val width: Int? = null,
    val height: Int? = null,
) {
    fun at(address: String) = Picture(
        PageRef(address, name = file, width = width, height = height),
        x.coerceIn(0f, 1f), y.coerceIn(0f, 1f),
    )
}

@Serializable
internal class Lamps(val rule: Int = 0, val page: Float = 0f, val pageStrength: Float = 0f, val lamp: Float = 0f, val lampStrength: Float = 0f) {
    fun light() = if (rule < 1) null else Light(page.mod(360f), strength(pageStrength), lamp.mod(360f), strength(lampStrength), rule)

    /** More than any screen can show would only be a mistake in the list. */
    private fun strength(value: Float) = value.coerceIn(0f, 0.4f)
}

/** `series/<id>.json`: the chapters of one series and all their pages. */
@Serializable
internal class SeriesFile(
    val id: String,
    val rev: String = "",
    /** What the addresses of the pages start with. */
    val base: String = "",
    /**
     * Nobody changes these files any more, so size and checksum have to match to the last byte. Not for a creator's own
     * site: there a typo that was put right would look like a broken page.
     */
    val exact: Boolean = false,
    /** "png": other endings that a page's address can have. Only for lists that were written down without a look at each page. */
    val endings: List<String> = emptyList(),
    val chapters: List<ChapterEntry> = emptyList(),
)

@Serializable
internal class ChapterEntry(
    val id: String,
    val title: String,
    val number: String? = null,
    val volume: String? = null,
    val date: String? = null,
    /** One line for each page: address, bytes, width x height, SHA-256 or the start of it. What isn't known is a "-" or left out. */
    val pages: List<String> = emptyList(),
    /** The whole chapter as one CBZ instead: address, bytes, number of pages. */
    val file: String? = null,
) {
    fun chapter(key: SeriesKey): Chapter {
        val parts = if (file != null) listOf(Line(file)) else pages.map(::Line)
        return Chapter(
            key = key.chapter(id),
            title = title,
            number = number,
            volume = volume,
            published = date(date)?.atStartOfDay()?.toInstant(ZoneOffset.UTC),
            // Not the sizes: a page that somebody has measured in the meantime is still the same page.
            revision = fingerprint(parts.map { it.identity }),
            pageCount = if (file != null) parts[0].count else pages.size,
            bytes = parts.map { it.bytes }.takeIf { null !in it }?.sumOf { it ?: 0 },
        )
    }
}

internal class Line(text: String) {
    private val words = text.split(' ')
    val address: String get() = words[0]
    val bytes: Long? get() = words.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 }
    val count: Int? get() = words.getOrNull(2)?.toIntOrNull()
    private val size get() = words.getOrNull(2)?.split('x')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }
    private val sum get() = words.getOrNull(3)?.takeIf { it.length >= 8 }

    /** Changes with the file, if the list has its checksum, and else only with its address. */
    val identity: String get() = address + (sum?.let { "#" + it.take(8) } ?: "")

    /** The same page with other endings. Not once somebody has looked: then the address is right. */
    fun others(endings: List<String>): List<Line> = if (words.size > 1) emptyList() else endings.map { Line(address.substringBeforeLast('.') + "." + it) }

    /** Null for an address without encryption, whatever a list says. Only the tests have a [base] without. */
    fun url(base: HttpUrl): HttpUrl? = base.resolve(address)?.takeIf { it.isHttps || it.scheme == base.scheme && it.host == base.host }

    fun page(base: HttpUrl, exact: Boolean, headers: Map<String, String>): PageRef? = url(base)?.let { url ->
        PageRef(
            url = url.toString(),
            name = identity,
            headers = headers,
            bytes = bytes.takeIf { exact },
            sha256 = sum?.takeIf { exact && it.length == 64 },
            width = size?.get(0),
            height = size?.get(1),
        )
    }
}

internal fun <T> decode(bytes: ByteArray, type: KSerializer<T>): T? = runCatching { SourceClient.lenient.decodeFromString(type, bytes.decodeToString()) }.getOrNull()

internal fun <T> JsonElement.read(type: KSerializer<T>): T? = runCatching { SourceClient.lenient.decodeFromJsonElement(type, this) }.getOrNull()

/** An address for the browser. Only https, whatever a list says. */
internal fun web(address: String?): String? = address?.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString()

private fun date(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

internal fun fingerprint(lines: List<String>): String =
    BigInteger(1, MessageDigest.getInstance("SHA-256").digest(lines.joinToString("\n").encodeToByteArray()).copyOf(9)).toString(36)
