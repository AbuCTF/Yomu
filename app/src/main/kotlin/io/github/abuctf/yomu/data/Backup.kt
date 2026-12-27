package io.github.abuctf.yomu.data

import androidx.room.withTransaction
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.place
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import yomu.comic.Shape
import yomu.source.ChapterKey

/**
 * One file with everything that can't be downloaded again: how far somebody is in each chapter, which comics are in the library, what they mean to do with them, what they have read on which day, their own reading lists, and what they chose.
 *
 * It names titles, and nothing else that is private: no servers, no sign-ins, nothing that was searched for.
 *
 * [aim] is what the downloader does with a status, for a comic that it brings chapters of.
 */
class Backup(private val db: Db, private val settings: Settings, private val aim: suspend (seriesId: Long, aim: Aim, at: Long) -> Unit, private val isForEverybody: (source: String) -> Boolean) {
    private val dao = db.library()
    private val downloads = db.downloads()

    @Serializable
    private class Content(val yomu: Int, val savedAt: Long, val places: List<Place>, val settings: Prefs? = null, val library: List<Comic> = emptyList(), val statuses: List<Status> = emptyList(), val history: List<Read> = emptyList(), val lists: List<Listing> = emptyList())

    /** Named after what it means and not after the table, which can change. */
    @Serializable
    private class Place(val series: String, val chapter: String, val page: Int = 0, val inPage: Double = 0.0, val part: Double = 0.0, val finished: Boolean = false, val at: Long)

    /** What somebody means to do with a comic. As with a [Place], that can be one which this phone doesn't know yet. */
    @Serializable
    private class Status(val series: String, val status: Aim = Aim.READING, val at: Long)

    /** That somebody has read in a chapter on one day, counted from 1 January 1970, and for so many milliseconds. */
    @Serializable
    private class Read(val day: Long, val series: String, val chapter: String, val title: String = series, val name: String = chapter, val time: Long = 0, val at: Long = 0)

    /** A reading list, and the series on it. */
    @Serializable
    private class Listing(val name: String, val series: List<String> = emptyList())

    /**
     * A comic that everybody can get from its [source]. Those from a server of one's own aren't in here, because Yomu couldn't ask it: the file
     * doesn't say where it is, and one that is added again is another one. Somebody's own files come back with their folder.
     */
    @Serializable
    private class Comic(
        val source: String, val id: String, val series: String, val title: String, val sourceName: String, val authors: String = "", val license: String? = null, val credit: String? = null, val finished: Boolean? = null,
        val keep: Keep = Keep.PICKED, val ahead: Int = 20, val newToo: Boolean = false, val wished: Int? = null, val shape: Shape? = null, val rightToLeft: Boolean = false, val addedAt: Long = 0, val openedAt: Long = 0,
        val chapters: List<Item> = emptyList(), val tellNew: Boolean = false,
    )

    /** [pages] are how many it had for whoever has read in it. By the time it comes again, there can be more. */
    @Serializable
    private class Item(val id: String, val key: String, val name: String, val title: String? = null, val volume: String? = null, val number: String? = null, val pages: Int? = null)

    sealed interface Result {
        /**
         * [newer] places were further than what this phone knew, out of [all]. And these [comics] are in the library again, by the ids of their series.
         * Some places [wait] for comics that this phone doesn't know, such as somebody's own files. An empty library says that itself, see [Library.placesWait].
         */
        class Done(val newer: Int, val all: Int, val comics: Set<Long>, val wait: Boolean) : Result
        data object NotOurs : Result
        data object TooNew : Result
    }

    /** The file, and [what] says whether there is anything else in it than in another one. */
    class Made(val bytes: ByteArray, val what: Int)

    suspend fun make(now: Long = System.currentTimeMillis()): Made = withContext(Dispatchers.IO) {
        val places = dao.allProgress().map { Place(it.seriesKey, it.chapterKey, it.page, it.inPage, it.part, it.finished, it.at) }
        val chosen = settings.prefs.value.copy(searches = emptyList(), titles = emptyList(), askedForNotes = false, savedAt = 0)
        val read = places.groupBy({ it.series }, { it.chapter }).mapValues { it.value.toHashSet() }
        val library = downloads.origins().filter { isForEverybody(it.source) }.sortedBy { it.seriesId }.mapNotNull { comic(it, read) }
        val statuses = dao.purposes().map { Status(it.seriesKey, it.aim, it.at) }
        val history = dao.allSittings().map { Read(it.day, it.seriesKey, it.chapterKey, it.title, it.chapter, it.time, it.at) }
        val listed = dao.listed().groupBy({ it.list }, { it.seriesKey })
        val lists = dao.lists().map { Listing(it.name, listed[it.id].orEmpty()) }
        fun file(at: Long) = JSON.encodeToString(Content(VERSION, at, places, chosen, library, statuses, history, lists)).encodeToByteArray()
        Made(file(now), file(0).contentHashCode())
    }

    /** [read] are the chapters of each series that somebody has a place in. */
    private suspend fun comic(origin: Origin, read: Map<String, Set<String>>): Comic? {
        val series = dao.series(origin.seriesId) ?: return null
        fun pages(row: Chapter) = if (read[series.key]?.contains(row.key) == true) PageNotes.read(row.notes)?.size else null
        val chapters = dao.chapters(series.id).mapNotNull { row -> row.download?.let { Item(it.chapter, row.key, row.fileName, row.title, row.volume, row.number, pages(row)) } }
        return Comic(
            origin.source, origin.series, series.key, series.title, origin.sourceName, origin.authors, origin.licenseUrl, origin.credit, origin.finished,
            origin.keep, origin.ahead, origin.newToo, origin.wished, series.chosenShape, series.rightToLeft, series.addedAt, series.openedAt, chapters, origin.tellNew,
        )
    }

    /** What was read last counts, no matter whether it is in the file or on this phone. A comic that is in the library already stays as it is. */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun bringBack(from: InputStream, withSettings: Boolean = true): Result {
        // Its number always comes first. Whoever picks the wrong file may pick a very large one, and that isn't read as a whole.
        val file = from.buffered()
        file.mark(FIRST)
        val start = file.upTo(FIRST).decodeToString()
        file.reset()
        if (!OURS.containsMatchIn(start)) return Result.NotOurs
        val content = try {
            // A newer one may have the rest in another shape.
            val whole = JSON.decodeFromStream<JsonObject>(file)
            if ((whole["yomu"]?.jsonPrimitive?.intOrNull ?: return Result.NotOurs) > VERSION) return Result.TooNew
            JSON.decodeFromJsonElement<Content>(whole)
        } catch (_: SerializationException) {
            return Result.NotOurs
        } catch (_: IllegalArgumentException) {
            return Result.NotOurs
        } catch (_: OutOfMemoryError) {
            return Result.NotOurs
        }
        val here = dao.allProgress().associate { (it.seriesKey to it.chapterKey) to it.at }
        val newer = content.places.filter { it.at > (here[it.series to it.chapter] ?: 0) }
        if (newer.isNotEmpty()) withContext(Dispatchers.IO) { downloads.write(listOf(Note(BROUGHT_BACK, "1"))) }
        newer.chunked(500).forEach { some -> dao.save(some.map { Progress(it.series, it.chapter, it.page.coerceAtLeast(0), it.inPage, it.part, it.finished, it.at) }) }
        bringBackStatuses(content.statuses)
        // The same day of the same chapter can be on both phones already, and then it was still read only once.
        val sat = dao.allSittings().associateBy { Triple(it.day, it.seriesKey, it.chapterKey) }
        val now = System.currentTimeMillis()
        content.history.filter { it.day in 0..dayOf(now) && it.time.coerceAtLeast(0) > (sat[Triple(it.day, it.series, it.chapter)]?.time ?: -1) }
            .chunked(500).forEach { some -> dao.saveSittings(some.map { Sitting(it.day, it.series, it.chapter, it.title, it.name, it.time.coerceIn(0, DAY), it.at.coerceAtMost(now)) }) }
        // What is on a list of either phone is on it from now on.
        for (list in content.lists) putBack(list, now)
        val comics = content.library.filter { isForEverybody(it.source) && it.series.isNotBlank() && it.chapters.isNotEmpty() }.mapNotNullTo(LinkedHashSet()) { comic -> db.withTransaction { putBack(comic) } }
        val there = dao.allKeys().toHashSet()
        // An older file doesn't know of new versions, and then says yes. Whoever doesn't want that question to be asked on this phone has said so here.
        if (withSettings) content.settings?.let { chosen -> settings.change { now -> chosen.sane().copy(searches = now.searches, titles = now.titles, askedForNotes = now.askedForNotes, savedAt = now.savedAt, kept = now.kept, tellsNewer = now.tellsNewer && chosen.tellsNewer) } }
        return Result.Done(newer.size, content.places.size, comics, wait = dao.hasSeries() && newer.any { it.series !in there })
    }

    private suspend fun putBack(list: Listing, now: Long) = db.withTransaction {
        val name = list.name.listName() ?: return@withTransaction
        val all = dao.lists()
        val id = all.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id ?: dao.insert(OwnList(name = name, position = (all.maxOfOrNull { it.position } ?: 0) + 1))
        list.series.filter { it.isNotBlank() }.map { Listed(id, it, now) }.chunked(500).forEach { dao.putOn(it) }
    }

    /** What was chosen last counts. It says what is downloaded as well, but not of a comic that waits until somebody asks for a chapter. */
    private suspend fun bringBackStatuses(statuses: List<Status>) {
        val here = dao.purposes().associateBy { it.seriesKey }
        // One from a time that hasn't come yet would win against everything that somebody chooses until then.
        val now = System.currentTimeMillis()
        val newer = statuses.filter { it.at > (here[it.series]?.at ?: 0) }.map { Purpose(it.series, it.status, it.at.coerceAtMost(now)) }
        val waiting = downloads.waiting()
        val coming = newer.filter { (here[it.seriesKey]?.aim ?: Aim.READING) != it.aim }.mapNotNull { one ->
            val series = dao.seriesByKey(one.seriesKey)?.takeIf { !it.hidden && it.id !in waiting } ?: return@mapNotNull null
            if (downloads.origin(series.id) == null) null else series.id to one
        }
        val others = newer - coming.map { it.second }.toSet()
        others.chunked(500).forEach { dao.savePurposes(it) }
        // Nothing of these comes now. But who waits for new chapters has to hear of them once somebody goes on.
        for (one in others) if (one.aim == Aim.GATHERS) dao.seriesByKey(one.seriesKey)?.let { downloads.origin(it.id) }?.let { downloads.choose(it.seriesId, it.keep, newToo = true) }
        for ((id, one) in coming) aim(id, one.aim, one.at)
    }

    /** None of its chapters is here, and none comes before somebody asks for one: that is written down together with the comic. */
    private suspend fun putBack(comic: Comic): Long? {
        // The clock of the other phone may have been ahead. With a time that hasn't come yet, no chapter would be new until then.
        val now = System.currentTimeMillis()
        val addedAt = comic.addedAt.coerceAtMost(now)
        val known = downloads.origin(comic.source, comic.id)
        val id = if (known != null) {
            // On this phone somebody has taken it out of the library, and now wants back what the file has.
            if (dao.series(known.seriesId)?.hidden != true) return null
            known.seriesId
        } else {
            val there = dao.seriesByKey(comic.series)
            // Another comic of the same name is here already. What was read is in the places.
            if (there != null && downloads.origin(there.id) != null) return null
            val id = there?.id ?: dao.insert(Series(key = comic.series, title = comic.title, chosenShape = comic.shape, rightToLeft = comic.rightToLeft, addedAt = addedAt, openedAt = comic.openedAt.coerceAtMost(now)))
            downloads.save(
                Origin(
                    id, comic.source, comic.id, comic.sourceName, comic.authors, comic.finished, comic.credit, comic.license,
                    comic.keep, comic.ahead.coerceIn(1, 1000), comic.newToo, comic.wished?.coerceIn(1, 1000), tellNew = comic.tellNew,
                ),
            )
            // Somebody's own files go first, as always.
            val files = dao.chapters(id)
            val taken = files.mapTo(HashSet()) { it.key }
            dao.insert(comic.chapters.filter { taken.add(it.key) }.distinctBy { it.id }.mapIndexed { i, one ->
                Chapter(
                    seriesId = id, key = one.key, position = files.size + i, volume = one.volume, number = one.number, title = one.title, fileName = one.name,
                    kind = Kind.DOWNLOAD, place = ChapterKey(comic.source, comic.id, one.id).place, state = State.AWAY, addedAt = addedAt,
                    // As for one that was taken off this phone: its place is among so many pages, and nothing else is known about them.
                    notes = PageNotes.write(List((one.pages ?: 0).coerceIn(0, MOST_PAGES)) { PageNote(null) }),
                )
            })
            id
        }
        dao.hide(id, false)
        // Those that were put aside before it was taken out don't come by themselves either.
        if (dao.aim(id) == Aim.READING) downloads.noneAside(id)
        downloads.wait(setOf(id), Waiting.FROM_FILE)
        return id
    }

    private companion object {
        const val VERSION = 1

        const val DAY = 86_400_000L

        /** No chapter is that long. Somebody may have changed the file. */
        const val MOST_PAGES = 10_000

        /** So many bytes are enough to know one, whoever has written it. */
        const val FIRST = 200
        val OURS = Regex("""^\s*\{\s*"yomu"\s*:""")

        /** An older Yomu leaves out what it doesn't know, and a newer one takes its own choice for what is missing. */
        val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true; explicitNulls = false }
    }
}
