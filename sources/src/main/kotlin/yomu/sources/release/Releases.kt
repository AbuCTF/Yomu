package yomu.sources.release

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.net.SourceClient

/** One thing that is different in a new version, and the part of the app it is about. That is null if nobody has named one. */
@Serializable
data class Change(val part: String? = null, val what: String)

/** A Yomu that is newer than the one on the phone. [file] is the app itself, with so many [bytes], and [page] says all about it. */
@Serializable
data class Release(val version: String, val file: String, val bytes: Long, val page: String, val changes: List<Change> = emptyList())

/**
 * The versions of Yomu that came out on GitHub.
 *
 * Every phone sends the very same question, without the version that it has. So the answer says nothing about who asks, and GitHub
 * learns no more than anybody does whose page is opened.
 */
class Releases(client: OkHttpClient, address: HttpUrl = "https://api.github.com/".toHttpUrl(), private val home: String = "https://github.com/AbuCTF/Yomu/") {
    private val client = SourceClient(client, address, maxBytes = 2L * 1024 * 1024)
    private val all = address.newBuilder().addPathSegments("repos/AbuCTF/Yomu/releases").build()

    /** The newest one if it is newer than [version], with everything that has changed since. Null if there is none. */
    suspend fun newerThan(version: String): Release? {
        val have = version.numbers() ?: return null
        val last = try {
            // The list is ten times as large, and on most days there is nothing new.
            ask(all.newBuilder().addPathSegment("latest").build(), Record.serializer())
        } catch (e: SourceException) {
            // None has come out yet.
            if (e.problem == Problem.GONE) return null
            throw e
        }
        val newest = last.takeIf { it.isOut && it.isNewer(have) } ?: return null
        // It comes out a moment before its file is there.
        val app = newest.files.firstOrNull { it.name.endsWith(".apk") && it.state in setOf(null, "uploaded") && it.bytes > 0 && it.address.startsWith("${home}releases/download/") } ?: return null
        val between = try {
            ask(all.newBuilder().addQueryParameter("per_page", "$MOST").build(), ListSerializer(Record.serializer())).filter { it.isOut && it.isNewer(have) && !it.isNewer(newest.numbers!!) }
        } catch (_: SourceException) {
            // What the newest one says is better than nothing.
            listOf(newest)
        }
        val changes = between.sortedWith { a, b -> compare(b.numbers!!, a.numbers!!) }.flatMap { changesIn(it.body.orEmpty()) }.distinct()
        return Release(newest.numbers!!.joinToString("."), app.address, app.bytes, "${home}releases/tag/${newest.tag}", changes.take(CHANGES))
    }

    private suspend fun <T> ask(url: HttpUrl, type: KSerializer<T>): T = client.json(url, type, what = "the list of versions")

    @Serializable
    private class Record(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val body: String? = null,
        @SerialName("assets") val files: List<Asset> = emptyList(),
    ) {
        val numbers get() = tag.numbers()
        val isOut get() = !draft && !prerelease && numbers != null
        fun isNewer(than: List<Int>) = compare(numbers!!, than) > 0
    }

    @Serializable
    private class Asset(val name: String, @SerialName("size") val bytes: Long = 0, @SerialName("browser_download_url") val address: String, val state: String? = null)

    companion object {
        private const val MOST = 30
        private const val CHANGES = 100

        /** What only those want to know who build it themselves. */
        private val NOT_FOR_READERS = setOf("build", "ci", "docs", "readme", "scripts", "tests", "not tried")

        /** Whether [version] is newer than [than], such as 0.1.10 and 0.1.9. False if one of them is no version. */
        fun isNewer(version: String, than: String): Boolean = compare(version.numbers() ?: return false, than.numbers() ?: return false) > 0

        private fun String.numbers(): List<Int>? = removePrefix("v").split('.').map { it.toIntOrNull()?.takeIf { number -> number >= 0 } ?: return null }

        private fun compare(a: List<Int>, b: List<Int>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val (one, other) = a.getOrElse(i) { 0 } to b.getOrElse(i) { 0 }
                if (one != other) return one.compareTo(other)
            }
            return 0
        }

        /** The notes of a release are a list with a line for each change, such as "- reader: a page stays where it was". */
        internal fun changesIn(notes: String): List<Change> = notes.lines().mapNotNull { line ->
            val text = line.trim().takeIf { it.startsWith("- ") || it.startsWith("* ") }?.drop(2)?.trim()?.ifEmpty { null } ?: return@mapNotNull null
            val part = text.substringBefore(": ", "").takeIf { it.length in 1..24 && it.none { sign -> sign in "`\"“.,(" } }
            if (part == null) Change(what = text) else Change(part, text.substringAfter(": ").trim()).takeIf { it.what.isNotEmpty() && part.lowercase() !in NOT_FOR_READERS }
        }
    }
}
