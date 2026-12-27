package io.github.abuctf.yomu.moving

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.Purpose
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.rows
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.LibraryElsewhere
import yomu.comic.readMihonBackup
import yomu.source.ChapterSource
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.opds.NoSearch
import yomu.sources.search.SameTitle

/** What the file knows of a comic, and of one in the library only what this phone doesn't know yet. */
class Along(
    /** In so many chapters somebody is further. */
    val places: Int = 0,
    /** Somebody's own lists that it goes on. */
    val lists: List<String> = emptyList(),
    /** For so many chapters it says when they were read. */
    val times: Int = 0,
    /** What it stands in the library as once it is there, if that is set aside. Null for one that is there already, because it stays as somebody has it. */
    val aim: Aim? = null,
) {
    val isNothing: Boolean get() = places == 0 && lists.isEmpty() && times == 0 && aim == null

    fun withoutTimes() = if (times == 0) this else Along(places, lists, 0, aim)
}

/** What came of one comic of the file. */
sealed interface End {
    /** The names of those that didn't answer, although they may have it. */
    val silent: Set<String> get() = emptySet()

    /** Nobody has looked for it yet. */
    data object Coming : End

    /** A place that Yomu knows has it, and [next] says where somebody goes on. It isn't in the library before somebody wants that. If the one that the file names is [silent], this is another one. */
    class Found(val offer: Offer, val next: String, val along: Along = Along(), override val silent: Set<String> = emptySet()) : End

    /** In the library as [series]. What the file still brings [along] can be taken over. It [isNew] if it came out of the file, and then it can be one that [isStill], so nobody waits for its chapters. */
    class Here(val series: Long, val along: Along = Along(), val isNew: Boolean = false, val isStill: Boolean = false) : End

    /** Nobody has it, as far as anybody has answered. */
    class Nowhere(override val silent: Set<String> = emptySet()) : End
}

class Mover(val id: Int, val comic: Elsewhere, val end: End = End.Coming, val isWanted: Boolean = true) {
    val along: Along get() = when (end) {
        is End.Found -> end.along
        is End.Here -> end.along
        else -> Along()
    }
}

/** Why there is nothing to see of a file. */
enum class NoFile { UNREADABLE, OTHER, EMPTY }

/** A file of another app, from the moment that somebody has picked it. */
data class Moving(
    /** Which file it is. Whatever still comes of the one before doesn't count any more. */
    val file: Any,
    val comics: List<Mover> = emptyList(), val isReading: Boolean = false, val why: NoFile? = null,
    /** Somebody's own ones in the order that they have there. */
    val lists: List<String> = emptyList(),
    /** False if a part of the file is damaged or missing. */
    val isWhole: Boolean = true,
    val isLooking: Boolean = false,
    /** The names of those that were asked for the comics. */
    val asked: List<String> = emptyList(),
    /** Those among them that say nothing before somebody signs in again: their names by their ids. */
    val signIns: Map<String, String> = emptyMap(),
    /** The names of those that have no search. */
    val unsearchable: Set<String> = emptySet(),
    /** Chapters are being asked for, and each comic has its turn. */
    val isGetting: Boolean = false,
    /** So many of them are in the library by now, out of so many. Null while nobody has asked for that. */
    val putting: Pair<Int, Int>? = null,
    val isFull: Boolean = false,
) {
    val found: List<Mover> get() = comics.filter { it.end is End.Found }
    val wanted: List<Mover> get() = found.filter { it.isWanted }

    /** In the library already, but the file knows more of them. */
    val further: List<Mover> get() = comics.filter { it.end is End.Here && !it.end.along.isNothing }
    val missing: List<Mover> get() = comics.filter { it.end is End.Nowhere }
    val left: Int get() = comics.count { it.end == End.Coming }

    /** The ones that came out of the file, the last one that was read first. */
    val new: List<Long> get() = comics.mapNotNull { mover -> (mover.end as? End.Here)?.takeIf { it.isNew }?.series }

    /** Those among them that somebody goes on with. Of the others no chapter comes before they do. */
    val going: List<Mover> get() = comics.filter { it.end is End.Here && it.end.isNew && !it.end.isStill }
    val silent: Set<String> get() = comics.flatMapTo(LinkedHashSet()) { it.end.silent }

    /** What [mover] stands in the library as once it is there. The file can have the same comic under two names that only its source knows, and then both of them count. */
    fun aimOf(mover: Mover): Aim? {
        val key = (mover.end as? End.Found)?.offer?.key
        val same = wanted.filter { (it.end as End.Found).offer.key == key }
        // What somebody has said on this phone is the same for all of them.
        return if (same.distinctBy { it.along.aim }.size < 2) mover.along.aim else Elsewhere(same.flatMap { it.comic.comics }).aim
    }

    /** For somebody who keeps no history. */
    fun withoutTimes() = copy(comics = comics.map { mover ->
        when (val end = mover.end) {
            is End.Found -> Mover(mover.id, mover.comic, End.Found(end.offer, end.next, end.along.withoutTimes(), end.silent), mover.isWanted)
            is End.Here -> Mover(mover.id, mover.comic, End.Here(end.series, end.along.withoutTimes(), end.isNew, end.isStill), mover.isWanted)
            else -> mover
        }
    })

    /** Without the ones that are [gone]. */
    fun without(gone: Set<Long>) = if (gone.isEmpty()) this else copy(comics = comics.filter { it.end !is End.Here || it.end.series !in gone })
}

/**
 * Takes over a library from Mihon or Tachiyomi, with the places in it, the history, somebody's own lists, and what they have set aside. Yomu asks the sources
 * that it has anyway for each title, and nobody else. What they don't have stays on a list, and nothing is guessed.
 *
 * It goes on while somebody does something else in the app. If Android ends that, somebody has to pick the file once more, and what is in the library by then is known at once.
 */
class MovingIn(private val context: Context, private val db: Db, private val library: Library, private val settings: Settings, private val scope: CoroutineScope, downloads: () -> Downloads) {
    private val downloads by lazy(downloads)
    private val _now = MutableStateFlow<Moving?>(null)

    /** Null as long as nobody has picked a file. */
    val now: StateFlow<Moving?> = _now

    private val _isDone = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** All of them were looked for. */
    val isDone: SharedFlow<Unit> = _isDone
    private var job: Job? = null

    /** Those that don't answer at all right now, and how often in a row each has failed. */
    private val silent = ConcurrentHashMap.newKeySet<String>()
    private val unsearchable = ConcurrentHashMap.newKeySet<String>()
    private val signIns = ConcurrentHashMap<String, String>()
    private val failed = ConcurrentHashMap<String, Int>()

    fun open(file: Uri) {
        job?.cancel()
        val begun = Moving(file = Any(), isReading = true)
        _now.value = begun
        job = scope.launch {
            val nothing = null to emptyList<Elsewhere>()
            val (read, comics) = withContext(Dispatchers.IO) {
                try {
                    val read = context.contentResolver.openInputStream(file)?.use(::readMihonBackup)
                    read to if (read is LibraryElsewhere.Comics) together(read.comics) else emptyList()
                } catch (_: IOException) {
                    nothing
                } catch (_: RuntimeException) {
                    // Every storage app has its own way to say that a file is gone, or that it isn't for others.
                    nothing
                } catch (_: OutOfMemoryError) {
                    nothing
                }
            }
            val why = if (read == null) NoFile.UNREADABLE else if (read !is LibraryElsewhere.Comics) NoFile.OTHER else if (comics.isEmpty()) NoFile.EMPTY else null
            change(begun.file) { it.copy(comics = comics.mapIndexed { i, comic -> Mover(i, comic) }, lists = (read as? LibraryElsewhere.Comics)?.lists.orEmpty().names(), isReading = false, isLooking = why == null, why = why, isWhole = (read as? LibraryElsewhere.Comics)?.isWhole != false) }
            if (why == null) look(begun.file)
        }
    }

    private fun change(file: Any, how: (Moving) -> Moving) = _now.update { if (it?.file === file) how(it) else it }

    /** Somebody wants to know once more, and only those are looked for that a source didn't answer for. */
    fun again() {
        val now = _now.value ?: return
        if (now.isLooking || now.putting != null) return
        change(now.file) { it.copy(comics = it.comics.map { one -> if (one.end.silent.isNotEmpty()) Mover(one.id, one.comic, isWanted = one.isWanted) else one }, isLooking = true) }
        job = scope.launch { look(now.file) }
    }

    fun want(id: Int, yes: Boolean) = _now.update { now -> now?.copy(comics = now.comics.map { if (it.id == id) Mover(it.id, it.comic, it.end, yes) else it }) }

    /** The other one that somebody wants to pick begins anew. */
    fun forget() {
        job?.cancel()
        _now.value = null
    }

    private fun Moving.with(id: Int, end: End) = copy(comics = comics.map { if (it.id == id) Mover(id, it.comic, end, it.isWanted) else it })

    private suspend fun look(file: Any) {
        silent.clear()
        failed.clear()
        signIns.clear()
        unsearchable.clear()
        change(file) { it.copy(isLooking = true, signIns = emptyMap(), unsearchable = emptySet()) }
        downloads.start()
        val asked = downloads.sources.all().map { it.name }
        change(file) { it.copy(asked = (it.asked + asked).distinct()) }
        val there = inLibrary()
        val turns = ConcurrentLinkedQueue(_now.value?.comics.orEmpty().filter { it.end == End.Coming })
        coroutineScope {
            repeat(AT_ONCE) {
                launch(Dispatchers.Default) {
                    while (true) {
                        val mover = turns.poll() ?: break
                        val end = there[SameTitle(mover.comic.title).key]?.let { here(it, mover.comic) } ?: find(mover.comic)
                        change(file) { it.with(mover.id, end).copy(signIns = signIns.toMap(), unsearchable = unsearchable.toSet()) }
                    }
                }
            }
        }
        change(file) { it.copy(isLooking = false) }
        _isDone.tryEmit(Unit)
    }

    /** All that is in the library by the names that it has. Its own title counts more than the other names of another one. */
    private suspend fun inLibrary(): Map<String, Long> {
        val names = HashMap<String, Long>()
        for (origin in downloads.origins.first()) origin.details?.allTitles().orEmpty().forEach { names[SameTitle(it).key] = origin.seriesId }
        for (row in library.shelf.first()) names[SameTitle(row.series.title).key] = row.series.id
        return names
    }

    private suspend fun here(series: Long, comic: Elsewhere): End.Here = End.Here(series, news(series, comic)?.run { Along(places.size, lists, times.size) } ?: Along())

    /** What there is to write down for the comic that is called [key]. */
    private class News(val key: String, val places: List<Progress>, val lists: List<String>, val times: List<Sitting>)

    /** What the file knows, and this phone doesn't. Null if it isn't there any more. */
    private suspend fun news(series: Long, comic: Elsewhere): News? {
        val dao = db.library()
        val (key, title) = dao.series(series)?.takeIf { !it.hidden }?.let { it.key to it.title } ?: return null
        val rows = dao.chapters(series)
        val now = System.currentTimeMillis()
        val on = dao.listsOf(key).mapTo(HashSet()) { it.lowercase() }
        return News(
            key, comic.placesIn(rows, key, db.downloads().origin(series)?.sourceName, now).newer(dao.progress(key)), comic.lists.filter { it.lowercase() !in on },
            comic.daysIn(rows, key, title, now).longer(dao.sittingsOf(key)),
        )
    }

    /** What somebody means to do with a comic that isn't in the library. What they have said about that on this phone counts more than the file, also if it was long ago, and so does it if they have read in it here since then. */
    private suspend fun saidOf(key: String, comic: Elsewhere): Purpose? = db.library().purpose(key) ?: comic.aim?.takeIf { db.library().progress(key).none { it.at > comic.readAt.coerceAtLeast(1) } }?.let {
        // As old as the file says, so a backup of another phone with a newer one still counts more.
        Purpose(key, it, comic.readAt.coerceIn(1, System.currentTimeMillis()))
    }

    /** What a source has said, or nothing at all if it [isSilent]. */
    private class Answer<T>(val what: T?, val isSilent: Boolean = false)

    private suspend fun find(comic: Elsewhere): End = coroutineScope {
        val sources = downloads.sources.all()
        val title = SameTitle(comic.title)
        val answers = sources.map { source -> async { source to ask(source) { search(source, title) } } }.awaitAll()
        val unheard = answers.filter { it.second.isSilent }.mapTo(LinkedHashSet()) { it.first.name }
        // The site that somebody had it from has the same chapters under the same numbers. If it is there, nobody else has to be asked.
        val (same, others) = answers.mapNotNull { (source, answer) -> answer.what?.let { source to it } }.partition { (source, _) -> comic.isFrom(source.name) }
        for (some in listOf(same, others)) {
            val looks = some.map { (source, card) -> async { source to ask(source) { downloads.look(card) } } }.awaitAll()
            looks.filter { it.second.isSilent }.mapTo(unheard) { it.first.name }
            val offer = looks.mapNotNull { it.second.what }.maxByOrNull { it.list.chapters.size } ?: continue
            // It can be in the library under another name.
            offer.home?.let { return@coroutineScope here(it, comic) }
            val rows = offer.rows()
            val chapters = rows.map { it.chapter }
            val now = System.currentTimeMillis()
            val places = comic.placesIn(chapters, "", offer.sourceName, now)
            val along = Along(places.size, comic.lists, comic.daysIn(chapters, "", "", now).size, saidOf(downloads.keyOf(offer), comic)?.aim?.takeIf { it.isStill })
            return@coroutineScope End.Found(offer, comic.nextWords(rows, places, offer.sourceName), along, silent = unheard.filterTo(HashSet()) { comic.isFrom(it) })
        }
        End.Nowhere(unheard)
    }

    private suspend fun search(source: ChapterSource, title: SameTitle): SeriesCard? {
        for (words in title.questions) title.among(withContext(Dispatchers.IO) { source.search(words) }.items)?.let { return it }
        return null
    }

    /** Waits for the internet, and asks a second time if the line breaks off. A source that has failed for several comics in a row is left alone for the others. */
    private suspend fun <T : Any> ask(source: ChapterSource, what: suspend () -> T?): Answer<T> {
        repeat(2) {
            if (source.name in unsearchable) return Answer(null)
            if (source.id in silent) return Answer(null, isSilent = true)
            if (!source.limits.local) downloads.connection.first { it.online }
            var pause = PAUSE
            try {
                val answer = withTimeoutOrNull(PATIENCE) { Answer(what()) }
                if (answer != null) {
                    failed.remove(source.id)
                    return answer
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: NoSearch) {
                unsearchable += source.name
                return Answer(null)
            } catch (e: SourceException) {
                when (e.problem) {
                    // It has answered, and the answer is no.
                    Problem.GONE, Problem.NOT_ALLOWED -> return Answer<T>(null).also { failed.remove(source.id) }
                    // That needs somebody, and not another question.
                    Problem.SIGN_IN -> {
                        signIns[source.id] = source.name
                        silent += source.id
                    }
                    Problem.BUSY -> pause = (e.retryAfterMs ?: 0).coerceIn(PAUSE, LONGEST)
                    Problem.BROKEN -> {}
                }
            } catch (_: IOException) {
            } catch (_: RuntimeException) {
                // A page that is nothing like the one that it was made for.
            }
            delay(pause)
        }
        // The phone may have lost its connection in between, and that says nothing about the source.
        if (source.limits.local || downloads.connection.value.online) if ((failed.merge(source.id, 1) { some, one -> some + one } ?: 0) >= MOST_FAILED) silent += source.id
        return Answer(null, isSilent = true)
    }

    private val putting = Mutex()

    /** Puts all that was found and is wanted into the library, with what the file knows of it. No chapter comes because of that before somebody asks for it. */
    suspend fun putIn() = putting.withLock {
        // As on the page: without those that somebody has taken out of the library since, and without a history if they keep none.
        val now = _now.value?.let { it.without(gone(it, emptySet())) }?.let { if (settings.prefs.value.history) it else it.withoutTimes() } ?: return@withLock
        // The last one that was read goes last, and so it stands on top.
        val some = (now.wanted + now.further).sortedBy { it.comic.readAt }
        if (some.isEmpty()) return@withLock
        change(now.file) { it.copy(putting = 0 to some.size, isFull = false) }
        // In the order that they have in the file, and not in the one in which the comics come.
        val behind = withContext(Dispatchers.IO) { library.endOfLists() }
        val order = now.lists.withIndex().associate { (i, name) -> name.lowercase() to behind + i }
        // The file can have the same comic under two names that only its source knows.
        val same = some.groupBy { (it.end as? End.Found)?.offer?.key }
        try {
            for ((i, mover) in some.withIndex()) {
                val end = mover.end
                // Somebody can still leave one out that hasn't had its turn.
                if (_now.value?.comics?.firstOrNull { it.id == mover.id }?.isWanted == false) continue
                val (series, isNew) = when (end) {
                    is End.Found -> add(end.offer, same.getValue(end.offer.key).let { all -> if (all.size == 1) mover.comic else Elsewhere(all.flatMap { it.comic.comics }) })
                    is End.Here -> end.series to end.isNew
                    else -> continue
                }
                takeOver(series, mover.comic, order)
                if (end is End.Found) halfway -= end.offer.key
                val isStill = db.library().aim(series).isStill
                change(now.file) { it.with(mover.id, End.Here(series, isNew = isNew, isStill = isStill)).copy(putting = i + 1 to some.size) }
            }
        } catch (_: IOException) {
            change(now.file) { it.copy(isFull = true) }
        } finally {
            change(now.file) { it.copy(putting = null) }
        }
    }

    /** The next chapters of [some] that were put in. It goes on when somebody leaves the page, and until it is done nobody can ask for more. */
    fun getNext(some: List<Long>) {
        val now = _now.value ?: return
        if (now.isGetting) return
        change(now.file) { it.copy(isGetting = true) }
        scope.launch {
            try {
                downloads.getNext(some)
            } finally {
                change(now.file) { it.copy(isGetting = false) }
            }
        }
    }

    /** The comics of [some] that somebody has taken out of the library again. One that isn't in this [shelf] yet can also be on its way there. */
    suspend fun gone(some: Moving, shelf: Set<Long>): Set<Long> = withContext(Dispatchers.IO) {
        some.comics.mapNotNull { (it.end as? End.Here)?.series }.filterTo(HashSet()) { it !in shelf && db.library().series(it)?.hidden != false }
    }

    /** Those that the phone had no room for any more halfway. They are in the library by now, but still new. */
    private val halfway = HashSet<SeriesKey>()

    private suspend fun isThere(offer: Offer) = (db.downloads().origin(offer.key.source, offer.key.series)?.seriesId ?: offer.home)?.let { db.library().series(it)?.hidden } == false

    private suspend fun add(offer: Offer, comic: Elsewhere): Pair<Long, Boolean> = withContext(Dispatchers.IO) {
        val wasThere = isThere(offer)
        val begun = try {
            written { downloads.begin(offer, emptySet(), null, said = saidOf(downloads.keyOf(offer), comic)) }
        } catch (e: IOException) {
            if (!wasThere && isThere(offer)) halfway += offer.key
            throw e
        }
        val series = begun.series
        // One that somebody has added in the meantime stays as they have chosen it.
        val isNew = begun.isNew || offer.key in halfway
        if (isNew) {
            halfway += offer.key
            written {
                val ahead = settings.prefs.value.stayAhead
                db.downloads().run {
                    // Whoever has closed the question about the others isn't asked again because of one that is set aside.
                    if (begun.aim.isStill) waitAgain(series) else wait(setOf(series), Waiting.MOVED_TOLD)
                    choose(series, Keep.NEXT, newToo = offer.series.finished != true)
                    ahead(series, ahead)
                }
            }
        }
        series to isNew
    }

    /** A list that isn't here yet gets the place in this [order]. */
    private suspend fun takeOver(series: Long, comic: Elsewhere, order: Map<String, Int>) = withContext(Dispatchers.IO) {
        written {
            db.withTransaction {
                val news = news(series, comic) ?: return@withTransaction
                news.places.chunked(500).forEach { db.library().save(it) }
                // Whoever doesn't want a history here doesn't want the other one either.
                if (settings.prefs.value.history) news.times.chunked(500).forEach { db.library().saveSittings(it) }
                for (list in news.lists) library.newList(list, order[list.lowercase()])?.let { library.putOn(it, listOf(news.key)) }
                if (comic.readAt > 0) db.library().openedOnce(series, comic.readAt.coerceAtMost(System.currentTimeMillis()))
            }
        }
        // The next chapters of one that is set aside come when somebody goes on with it, and nobody has to be asked about them before that. One that somebody only picks chapters of has none.
        if (db.library().aim(series).isStill && db.downloads().origin(series)?.keep == Keep.NEXT) downloads.getNext(listOf(series))
    }

    /** The database has its own word for a full phone. */
    private suspend fun <T> written(block: suspend () -> T): T = try {
        block()
    } catch (e: android.database.sqlite.SQLiteException) {
        throw IOException(e)
    }

    private companion object {
        /** So many comics are looked for at the same time. Each source sees to it by itself that it isn't asked too often. */
        const val AT_ONCE = 3
        const val PATIENCE = 60_000L
        const val PAUSE = 1_000L
        const val LONGEST = 60_000L
        const val MOST_FAILED = 3
    }
}
