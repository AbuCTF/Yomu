package io.github.abuctf.yomu.data

import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * One file with everything that can't be downloaded again: how far somebody is in each chapter, and what they chose.
 *
 * It names titles, and nothing else that is private: no servers, no sign-ins, nothing that was searched for.
 */
class Backup(private val dao: LibraryDao, private val settings: Settings) {
    @Serializable
    private class Content(val yomu: Int, val savedAt: Long, val places: List<Place>, val settings: Prefs? = null)

    /** Named after what it means and not after the table, which can change. */
    @Serializable
    private class Place(val series: String, val chapter: String, val page: Int = 0, val inPage: Double = 0.0, val part: Double = 0.0, val finished: Boolean = false, val at: Long)

    sealed interface Result {
        /** [newer] places were further than what this phone knew, out of [all]. */
        class Done(val newer: Int, val all: Int) : Result
        data object NotOurs : Result
        data object TooNew : Result
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun save(to: OutputStream) {
        val now = System.currentTimeMillis()
        val places = dao.allProgress().map { Place(it.seriesKey, it.chapterKey, it.page, it.inPage, it.part, it.finished, it.at) }
        val chosen = settings.prefs.value.copy(searches = emptyList(), titles = emptyList(), askedForNotes = false, savedAt = 0)
        JSON.encodeToStream(Content(VERSION, now, places, chosen), to)
        to.flush()
        settings.change { it.copy(savedAt = now) }
    }

    /** What was read last counts, no matter whether it is in the file or on this phone. */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun bringBack(from: InputStream): Result {
        val content = try {
            // Its number comes first. A newer one may have the rest in another shape.
            val whole = JSON.decodeFromStream<JsonObject>(from)
            if ((whole["yomu"]?.jsonPrimitive?.intOrNull ?: return Result.NotOurs) > VERSION) return Result.TooNew
            JSON.decodeFromJsonElement<Content>(whole)
        } catch (_: SerializationException) {
            return Result.NotOurs
        } catch (_: IllegalArgumentException) {
            return Result.NotOurs
        }
        val here = dao.allProgress().associate { (it.seriesKey to it.chapterKey) to it.at }
        val newer = content.places.filter { it.at > (here[it.series to it.chapter] ?: 0) }
        newer.chunked(500).forEach { some -> dao.save(some.map { Progress(it.series, it.chapter, it.page.coerceAtLeast(0), it.inPage, it.part, it.finished, it.at) }) }
        content.settings?.let { chosen -> settings.change { now -> chosen.sane().copy(searches = now.searches, titles = now.titles, askedForNotes = now.askedForNotes, savedAt = now.savedAt) } }
        return Result.Done(newer.size, content.places.size)
    }

    private companion object {
        const val VERSION = 1

        /** An older Yomu leaves out what it doesn't know, and a newer one takes its own choice for what is missing. */
        val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
    }
}
