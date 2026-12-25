package yomu.source

/** The source's own ids. Titles are labels and never identify anything. */
data class ChapterKey(val source: String, val series: String, val chapter: String)

/** What the download engine needs from a source, and nothing more. Search, series and chapter lists are in [ChapterSource]. */
interface PageSource {
    /** Random and given once per added server or catalog, so a server can move to a new address and keep its downloads. */
    val id: String
    val limits: Limits get() = Limits()

    /**
     * Every page of the chapter in reading order, with addresses that work now.
     * The engine calls it again when a chapter resumes, when a page is refused, and once more after the last page.
     * Throws [SourceException] for anything the user or the engine has to react to; an IOException means trouble on the line.
     * A chapter that may not be downloaded throws [Problem.NOT_ALLOWED], so no page of it is ever handed out.
     */
    suspend fun pages(chapter: ChapterKey): List<PageRef>

    /** True for a chapter that came inside the app. Its pages need no connection, so nothing has to wait for one. */
    fun isInside(chapter: ChapterKey): Boolean = false
}

/**
 * One page. Give every fact the source knows: each one makes the page check stronger.
 *
 * [url] and [headers] can hold the user's password or key. Never save or log them, and drop
 * [headers] when a redirect leads to another server.
 */
data class PageRef(
    val url: String,
    /** The source's own name for the page, the same on every call. Null if it has none; the engine then goes by position. */
    val name: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /** Only set when the source hands out the file unchanged, so the size has to match exactly. */
    val bytes: Long? = null,
    val sha256: String? = null,
    val width: Int? = null,
    val height: Int? = null,
) {
    override fun toString(): String = "PageRef(name=$name, bytes=$bytes, ${width}x$height)"
}

/** [local] is a server on the user's own network: it needs Wi-Fi but not working internet. */
data class Limits(val requestsPerSecond: Double = 1.0, val atOnce: Int = 2, val local: Boolean = false)

enum class Problem { SIGN_IN, NOT_ALLOWED, BUSY, GONE, BROKEN }

open class SourceException(
    val problem: Problem,
    message: String,
    val retryAfterMs: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause)
