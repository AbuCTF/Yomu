package io.github.abuctf.yomu.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import io.github.abuctf.yomu.downloads.merge
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.reader.canShow
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import yomu.comic.ChapterName
import yomu.comic.ComicInfo
import yomu.comic.FoundChapter
import yomu.comic.FoundSeries
import yomu.comic.Item
import yomu.comic.Shape
import yomu.comic.Slot
import yomu.comic.findSeries
import yomu.comic.inOrder
import yomu.comic.isComicFile
import yomu.comic.isOtherComicFile
import yomu.comic.readChapterName
import yomu.comic.readSeriesName
import yomu.comic.seriesKey
import yomu.comic.shapeOf
import yomu.comic.withoutComicEnding
import yomu.source.PageRef
import yomu.sources.shelf.Picture
import yomu.sources.shelf.ShelfItem

/** What came of adding files. */
sealed interface Added {
    /** [whole] is false if the storage app hasn't listed everything yet. The rest comes when Yomu looks again. [other] files are left out, see [Nothing]. */
    data class Done(val series: List<String>, val newChapters: Int, val firstSeries: Long, val whole: Boolean = true, val other: Int = 0) : Added

    /** [other] files were comics of a kind that Yomu can't read. */
    data class Nothing(val other: Int, val whole: Boolean = true) : Added
    data object TooMany : Added
    data object NoAccess : Added

    /** Somebody has sent the folder away while it was looked through. */
    data object Forgotten : Added
}

/** The comics on this phone and what was read of them. */
class Library(
    private val context: Context,
    private val db: Db,
    val files: ComicFiles,
    val covers: Covers,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.library()
    private val adding = Mutex()

    /** What the reader shows of a page until it is there. */
    val copies = SoftCopies(File(context.filesDir, "copies")) { files.free() }

    /** Hears of a download that had all its pages, and then one of them couldn't be opened after all. */
    var onBadDownload: (Chapter) -> Unit = {}

    /** What the list of free comics has for a series with this source, or null if it isn't in it. The first look reads the list, so not on the main thread. */
    var listed: (Origin) -> ShelfItem? = { null }

    /** Colors of covers that were looked at before the series was in the library. */
    val lights = CoverLights(dao)

    /** How many files were found so far, while a folder is being looked through. Null otherwise. */
    val looking: StateFlow<Int?> get() = lookingState.asStateFlow()
    private val lookingState = MutableStateFlow<Int?>(null)

    /** The names of the folders that somebody has just picked. The first one is being looked through, and the others wait for that. */
    val picked: StateFlow<List<String>> get() = pickedState.asStateFlow()
    private val pickedState = MutableStateFlow(emptyList<String>())

    /** Somebody has just picked a folder and wants to see the library with it. Whoever shows that sets it back, so that it comes with the picking and never later. */
    val wantsToShow = MutableStateFlow(false)

    /** The name of the last one, if there was nothing in it, until somebody has read that. */
    val foundNothingIn = MutableStateFlow<String?>(null)

    val shelf: Flow<List<SeriesRow>> = dao.shelf()

    /** The chapter to go on with, for each series that has one. */
    val nexts: Flow<Map<Long, ChapterRow>> = dao.nexts().map { all -> all.associateBy { it.chapter.seriesId } }

    /** A comic that only came with the app isn't in here before somebody reads or downloads it. */
    suspend fun isEmpty(): Boolean = !dao.hasSeries()

    /**
     * The library is empty, and somebody's places are back already. They wait for the files of their comics. The comics of a backup file come a moment
     * after its places, so this isn't said before that.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val placesWait: Flow<Boolean> = flow {
        var before: Empty? = null
        emitAll(dao.placesWait().distinctUntilChanged().transformLatest { now ->
            val was = before
            before = now
            if (was == Empty.YES && now == Empty.WAITS) delay(500)
            emit(now == Empty.WAITS)
        })
    }

    /** Folders that somebody has just sent away, see [letGo]. */
    private val leaving = MutableStateFlow(emptySet<String>())
    val roots: Flow<List<Root>> = combine(dao.rootsFlow(), leaving) { all, gone -> all.filter { it.uri !in gone } }

    /** Goes up with every look at all folders. */
    private val looks = MutableStateFlow(0)

    /** Lost ones that somebody has just picked again. */
    private val pickedAgain = MutableStateFlow(emptySet<String>())

    /**
     * The folders that Yomu may not look into anymore. Somebody took that back in Android, or they stayed behind on the old phone.
     * One that was picked again is among them until it was looked through, because its files aren't back before that.
     */
    val lost: Flow<List<Root>> = combine(dao.rootsFlow(), pickedAgain, looks) { all, again, _ ->
        val allowed = allowed()
        all.filter { it.uri !in allowed || it.uri in again }
    }.flowOn(Dispatchers.IO)

    private fun allowed(): Set<String> = context.contentResolver.persistedUriPermissions.mapTo(HashSet()) { it.uri.toString() }

    val unchecked: Flow<Int> = dao.uncheckedCount()
    val stored: Flow<List<Stored>> = db.downloads().stored()

    fun series(id: Long): Flow<Series?> = dao.seriesFlow(id)
    fun chapters(seriesId: Long): Flow<List<ChapterRow>> = dao.chapterRows(seriesId)

    /** The first one that can be read without internet and wasn't read yet. */
    fun firstReady(seriesId: Long): Flow<Chapter?> = dao.firstReady(seriesId).distinctUntilChanged()
    suspend fun seriesNow(id: Long): Series? = dao.series(id)
    suspend fun chaptersNow(seriesId: Long): List<Chapter> = dao.chapters(seriesId)
    suspend fun chapterNow(id: Long): Chapter? = dao.chapter(id)

    /** Everything that Yomu didn't download itself. */
    suspend fun filesNow(): List<KnownFile> = dao.allFiles()

    // Adding

    /** One folder that somebody has picked at a time. A large one can take minutes. */
    private val picking = Mutex()

    /** With [shows] the library shows itself with the folder in it, while that is looked through. */
    suspend fun addFolder(tree: Uri, shows: Boolean = true): Added = withContext(Dispatchers.IO) {
        lookingState.compareAndSet(null, 0)
        val uri = tree.toString()
        // Once more after the note, because [lookNow] may have read that before.
        leaving.update { it - uri }
        noteLeaving { it - uri }
        leaving.update { it - uri }
        try {
            // Before Android gives the folder back, or it would not be among the [lost] ones any more.
            if (uri !in allowed() && dao.roots().any { it.uri == uri }) pickedAgain.update { it + uri }
            try {
                context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                return@withContext Added.NoAccess
            }
            foundNothingIn.value = null
            // Before anything has to be waited for. A minute later somebody may be reading.
            if (shows) wantsToShow.value = true
            val name = files.folderName(tree)
            pickedState.update { it + name }
            try {
                picking.withLock { lookInto(tree, shows) }
            } finally {
                pickedState.update { it - name }
            }
        } finally {
            pickedAgain.update { it - uri }
            if (pickedState.value.isEmpty()) lookingState.value = null
        }
    }

    private suspend fun lookInto(tree: Uri, shows: Boolean): Added {
        lookingState.value = 0
        val before = dao.allFiles().mapTo(HashSet()) { it.id }
        // Without the lock, for the same reason as in [walk].
        val walked = try {
            files.walk(tree) { lookingState.value = it }
        } catch (_: IOException) {
            return Added.NoAccess
        } catch (_: SecurityException) {
            return Added.NoAccess
        }
        val found = findSeries(walked.folder)
        if (found.isEmpty() && walked.whole) {
            if (shows) foundNothingIn.value = walked.folder.name
            return Added.Nothing(walked.folder.countOther())
        }
        return lookThrough {
            // Nothing comes between this and what [walk] does, because both hold the lock.
            if (tree.toString() in leaving.value && dao.roots().none { it.uri == tree.toString() }) return@lookThrough Added.Forgotten
            dao.save(Root(tree.toString(), walked.folder.name, now()))
            if (found.isEmpty()) return@lookThrough Added.Nothing(0, whole = false)
            val copies = giveBack(found, before)
            // Whoever gives a lost folder back wants what was in the library, and nothing that they had taken out of it. Whoever adds one wants all of it.
            save(found, unhide = shows || tree.toString() !in pickedAgain.value).copy(whole = walked.whole, other = walked.folder.countOther()).also { copies.forEach(files::drop) }
        }
    }

    /**
     * Somebody has opened a file out of this folder while it was looked through, and Yomu has made a copy because it didn't know the file yet.
     * The chapter gets the real one, and stays the same chapter with what was read in it. Returns the copies that nobody needs any more.
     */
    private suspend fun giveBack(found: List<FoundSeries<Doc>>, before: Set<Long>): List<String> {
        val copies = dao.allFiles().filter { it.isCopy && it.id !in before && it.state != State.GONE }
        if (copies.isEmpty()) return emptyList()
        val there = found.flatMap { it.chapters }.filter { kindOf(it) == Kind.ZIP }.groupBy { it.ref.bytes }
        return copies.mapNotNull { copy ->
            val own = there[copy.bytes].orEmpty().firstOrNull { files.isSame(it.ref.uri, copy.place) } ?: return@mapNotNull null
            dao.chapter(copy.id)?.let { dao.update(listOf(it.copy(place = own.ref.uri))) }
            copy.place
        }
    }

    suspend fun addFiles(picked: List<Uri>): Added = lookThrough {
        val items = picked.map { Item(files.nameOf(it) ?: it.lastPathSegment.orEmpty(), it) }
        val comics = items.filter { isComicFile(it.name) }
        val other = items.count { isOtherComicFile(it.name) }
        if (comics.isEmpty()) return@lookThrough Added.Nothing(other)
        if (context.contentResolver.persistedUriPermissions.size + comics.size > MOST_KEPT) return@lookThrough Added.TooMany
        val kept = comics.map { item ->
            try {
                context.contentResolver.takePersistableUriPermission(item.ref, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                return@lookThrough Added.NoAccess
            }
            Item(item.name, Doc(item.ref.toString(), files.sizeOf(item.ref)))
        }
        save(findSeries(kept), unhide = true).copy(other = other)
    }

    /** A file that another app hands over. Android lends it only for now, so Yomu keeps a copy. Returns its chapter. */
    suspend fun openFile(uri: Uri): Long? = try {
        openFile(uri) {}
    } catch (_: IOException) {
        null
    }

    /** The same for somebody who wants to know how far it is, and why it didn't work: then it throws, most often an [OpenException]. */
    suspend fun openFile(uri: Uri, onBytes: (Long) -> Unit): Long = lookThrough {
        val copy = files.keepCopy(uri, files.nameOf(uri) ?: "Comic", onBytes) { place, new ->
            // The one that was opened before under this name may be the damaged one that this file is to repair.
            val old = dao.chapterAt(place.toString())
            old == null || old.state == State.BROKEN || old.state == State.GONE || old.state == State.FLAWED && files.isRepairOf(place, new)
        }
        val place = copy.place.toString()
        val bytes = files.sizeOf(copy.place)
        if (copy.isNew && dao.chapterAt(place) == null) {
            // It may be in a folder that was picked. Then it is in the library already, and one of it is enough.
            val own = dao.allFiles().firstOrNull { it.kind == Kind.ZIP && it.bytes == bytes && it.state != State.GONE && files.isSame(it.place, place) }
            if (own != null) {
                files.drop(place)
                dao.hide(own.seriesId, false)
                return@lookThrough own.id
            }
        }
        save(findSeries(listOf(Item(copy.name, Doc(place, bytes)))), unhide = true)
        val chapter = dao.chapterAt(place) ?: throw IOException("not in the library")
        if (copy.isNew) dao.checkAgain(chapter.id)
        chapter.id
    }

    /** One walk through the folders at a time. A large shelf can take minutes. */
    private val walking = Mutex()
    @Volatile private var walkedAt: Long? = null

    /** Somebody has come back to the app. There may be new chapters in the folders, but not a minute after the last look, and not while there is one. */
    suspend fun lookNow() {
        // The app ended before all was done for one that somebody had sent away. It may be off the list already, and the rest of it is still to do.
        val left = withContext(Dispatchers.IO) { leavingNote() }.map { Root(it, "", 0) }.filter(::letGo)
        // Or it was picked again in this moment.
        val gone = withContext(Dispatchers.IO) { leavingNote() }.let { note -> left.filter { root -> (root.uri in note).also { if (!it) keepFolder(root) } } }
        if (gone.isNotEmpty()) return gone.forEach { look(without = it) }
        if (walking.isLocked || walkedAt?.let { SystemClock.elapsedRealtime() - it < 60_000 } == true) return
        lookAgain()
    }

    /** Looks for all files again. New chapters come in by themselves, and files that are gone are marked. Whoever asks for it while there is a look gets one of their own after it. */
    suspend fun lookAgain() = look(without = null)

    private suspend fun look(without: Root?) {
        walking.withLock {
            walk(without)
            walkedAt = SystemClock.elapsedRealtime()
        }
        check()
    }

    /** With a folder that it goes [without], that one is forgotten. */
    private suspend fun walk(without: Root?) = withContext(Dispatchers.IO) {
        // So the [lost] folders are known before their chapters are marked.
        looks.update { it + 1 }
        val allowed = allowed()
        val roots = dao.roots().filter { it.uri != without?.uri }
        val known = dao.allFiles()
        val gone = ArrayList<KnownFile>()
        val back = ArrayList<KnownFile>()

        // Without the lock, because it can take a while, and a file that someone wants to open now goes first.
        val found = ArrayList<FoundSeries<Doc>>()
        for (root in roots) {
            val inside = known.filter { it.place.startsWith(root.uri + "/document/") }
            if (root.uri !in allowed) {
                // The permission was taken back, or stayed on the old phone when Android moved the rest to a new one.
                gone += inside
                continue
            }
            val walked = try {
                files.walk(Uri.parse(root.uri))
            } catch (_: FileNotFoundException) {
                // Deleted, or on a memory card that is out. Nothing is forgotten because of a card.
                if (files.isDeleted(Uri.parse(root.uri))) gone += inside
                continue
            } catch (_: Exception) {
                continue
            }
            val series = findSeries(walked.folder)
            found += series
            if (!walked.whole) continue
            val there = series.flatMapTo(HashSet()) { one -> one.chapters.map { it.ref.uri } }
            gone += inside.filter { it.place !in there }
        }
        for (file in known) if (roots.none { file.place.startsWith(it.uri + "/document/") }) {
            // Without asking, if it was in a folder that was taken away.
            val isThere = (file.isCopy || file.place in allowed) && files.isThere(file.place)
            if (!isThere) gone += file else if (file.state == State.GONE) back += file
        }

        adding.withLock {
            if (without != null) {
                // Somebody has picked it again meanwhile.
                if (without.uri !in leaving.value) return@withLock noteLeaving { it - without.uri }
                // And sent it away once more, which they can still take back.
                if (without.uri !in leavingNote()) return@withLock
                // It may have been looked through until just now, and then more is in it than before.
                gone.removeAll { without.holds(it.place) }
                gone += dao.allFiles().filter { without.holds(it.place) }
            }
            val theirs = if (without == null) emptyMap() else gone.filter { !it.hidden && without.holds(it.place) }.associate { it.seriesId to it.seriesKey }
            // Somebody can take a comic out themselves while all of this goes on.
            val hid = HashSet<Long>()
            suspend fun hasNothingLeft(series: Long) = db.downloads().origin(series) == null && dao.chapters(series).all { file -> file.state == State.GONE && roots.none { it.holds(file.place) } }
            // First what is gone. If the same chapter was found under another name, it then takes its place.
            db.withTransaction {
                for (file in gone) if (file.state != State.GONE) dao.mark(file.id, file.place, State.GONE)
                for (file in back) dao.mark(file.id, file.place, State.NEW)
                if (without != null) {
                    dao.forgetRoot(without.uri)
                    // Its comics go in the same moment, or the library would say that their files can't be opened. The others may only have to be found in another folder.
                    val there = found.mapTo(HashSet()) { seriesKey(it.title) }
                    for ((id, key) in theirs) if (key !in there && hasNothingLeft(id)) {
                        dao.hide(id, true)
                        hid += id
                    }
                }
            }
            if (found.isNotEmpty()) save(found, unhide = false, gone.mapNotNullTo(HashSet()) { file -> file.id.takeIf { file.state != State.GONE } })
            if (without == null) return@withLock
            db.withTransaction {
                for (id in theirs.keys) if (hasNothingLeft(id)) dao.hide(id, true) else {
                    if (id in hid) dao.hide(id, false)
                    if (db.downloads().origin(id) != null) continue
                    // The rest of it is somewhere else. What was only in here goes, or it would count as damaged for good.
                    val all = dao.chapters(id)
                    val away = all.filter { it.state == State.GONE && without.holds(it.place) }
                    val key = theirs.getValue(id)
                    for (chapter in away) {
                        // A file with a new name has kept its old key until now. When it comes back, it is known by its name alone.
                        val next = keyOf(ChapterName(volume = chapter.volume, number = chapter.number), chapter.fileName)
                        // One with a name of its own is a second file with that number, and whatever was read under that number stays as it is.
                        val isSecond = chapter.key.startsWith("$next ${chapter.fileName.lowercase()}")
                        if (next != chapter.key && !isSecond && all.none { it.key == next } && dao.progress(key, next) == null) moveProgress(key, chapter.key, key, next)
                        dao.deleteChapter(chapter.id)
                    }
                    if (away.isNotEmpty()) putInOrder(id)
                }
            }
            noteLeaving { it - without.uri }
            // Whoever has picked it again since then has given the permission anew.
            if (without.uri in leaving.value) runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(without.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    /** Whatever brings files into the library does it one after the other. After that they are looked at. */
    private suspend fun <T> lookThrough(block: suspend () -> T): T = withContext(Dispatchers.IO) { adding.withLock { block() } }.also { check() }

    /** Everything that is known about the library while files come into it. */
    private class Round(
        val claims: Map<String, KnownFile>,
        known: List<KnownFile>,
        /** Someone adds these files right now, so what was taken out of the library may come back. */
        val unhide: Boolean,
        /** What was there until this round. */
        val justGone: Set<Long>,
        val roots: List<Root>,
        /** Files that were picked one by one, with the address that Android gave for them. */
        val ownAddress: Map<String, String>,
        /** The same for all of them. Comics that came together stand in the order of their names, and not in that of a few milliseconds. */
        val at: Long,
    ) {
        val pickedFolders = roots.mapTo(HashSet()) { seriesKey(readSeriesName(it.name)) }

        /** Where the files of a comic went that somebody has divided: the keys of the others, by the number of the one before. */
        val heirs = HashMap<Long, HashSet<String>>()
        val claimed = claims.values.mapTo(HashSet()) { it.id }
        val filesOf = known.groupBy { it.seriesId }

        /** A comic that has left the library with its folder, see [forgetFolder]. It is back as soon as its files turn up in another one. One whose folder leaves right now was taken out before that. */
        fun hasLeft(series: Long): Boolean = filesOf[series].orEmpty().let { all ->
            all.isNotEmpty() && all.all { file -> file.state == State.GONE && file.id !in justGone && "/tree/" in file.place && roots.none { it.holds(file.place) } }
        }

        /** A series that is only called "Chapter 12" or "Volume 1", because its file or folder was picked by itself. */
        fun isPart(series: KnownFile): Boolean =
            isPart(series.seriesKey) || filesOf.getValue(series.seriesId).singleOrNull()?.let { seriesKey(it.fileName.withoutComicEnding()) } == series.seriesKey

        fun isPart(key: String): Boolean = readChapterName(key).let { it.series == null && (it.number != null || it.volume != null) }

        /** Whether a chapter that works may leave its series for the one that was found. */
        fun mayMove(file: KnownFile, to: String): Boolean = file.state == State.GONE || unhide && (file.hidden || !isPart(to) && isPart(file))
    }

    private class Saved(val home: Series?, val seriesId: Long, val new: Int)

    private suspend fun save(found: List<FoundSeries<Doc>>, unhide: Boolean, gone: Set<Long> = emptySet()): Added.Done {
        val everything = found.map { series -> series to series.chapters.map { FoundFile(seriesKey(series.title), it) } }
        val all = everything.flatMap { it.second }
        val moved = markMoved(all)
        val known = dao.allFiles()
        val round = Round(
            whichIsWhich(all.distinctBy { it.document }, known), known, unhide, gone + moved,
            dao.roots(),
            context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.associateBy(::documentOf),
            now(),
        )
        var new = 0
        val placed = HashSet<String>()
        // Most of the time nothing has happened since the last look, and then nobody has to write down anything.
        val (same, others) = everything.partition { (item, its) -> !unhide && isSame(item, its, round) }
        for ((_, its) in same) its.forEach { placed += it.document }
        // Names that are new go first. A series can follow its files to one of them, before other files take its old name.
        val (named, unnamed) = others.partition { dao.seriesByKey(seriesKey(it.first.title)) != null }
        for ((item, its) in unnamed + named) {
            val saved = db.withTransaction { saveSeries(item, its.filter { placed.add(it.document) }, round) } ?: continue
            new += saved.new

            // Not with the rest, because a storage app can take its time, and nobody could write down a place meanwhile.
            val cover = item.cover
            if (cover != null && (saved.home?.coverOf != 0L || !covers.cover(saved.seriesId).exists())) {
                runCatching { files.readPicture(cover) }.getOrNull()?.let { saveCover(saved.seriesId, it, of = 0) }
            }
        }
        val (firstItem, firstFiles) = everything.first()
        val first = dao.seriesByKey(seriesKey(firstItem.title))?.id ?: firstFiles.firstNotNullOfOrNull { round.claims[it.document] }?.let { dao.chapter(it.id) }?.seriesId ?: 0L
        // What stays out isn't in the library, so nobody hears that it is.
        val out = if (unhide) emptySet() else dao.allFiles().filter { it.hidden }.mapTo(HashSet()) { it.seriesKey }
        val titles = found.map { it.title }
        return Added.Done(titles.filter { seriesKey(it) !in out }.ifEmpty { titles }, new, first)
    }

    /** Every file of it is where it was, as it was, and its cover is here. */
    private suspend fun isSame(item: FoundSeries<Doc>, files: List<FoundFile>, round: Round): Boolean {
        val key = seriesKey(item.title)
        val known = files.map { file ->
            val row = round.claims[file.document] ?: return false
            val isIt = row.seriesKey == key && row.state != State.GONE && row.fileName == file.chapter.fileName && (file.bytes < 0 || file.bytes == row.bytes) && row.place == (round.ownAddress[file.document] ?: file.chapter.ref.uri)
            if (isIt) row else return false
        }
        if (item.cover == null) return true
        val id = known.firstOrNull()?.seriesId ?: return false
        return dao.series(id)?.coverOf == 0L && covers.cover(id).exists()
    }

    /**
     * Looks for the old place of files that turn up somewhere new, and marks them as gone if they aren't there any more.
     * Returns those.
     *
     * Someone can rename the folder that was picked, or copy everything to a larger memory card, and pick it again. Or
     * rename a folder and put other comics under its old name.
     */
    private suspend fun markMoved(found: List<FoundFile>): Set<Long> {
        val known = dao.allFiles()
        val here = found.associateBy { it.document }
        fun KnownFile.isStillIn(file: FoundFile) = file.bytes == bytes || file.bytes <= 0 || bytes <= 0
        val byDocument = known.groupBy { documentOf(it.place) }
        val strangers = found.filter { file -> file.bytes > 0 && byDocument[file.document].orEmpty().none { it.isStillIn(file) } }.groupBy { it.bytes to it.kind }
        if (strangers.isEmpty()) return emptySet()
        val gone = known.filter { row ->
            row.state != State.GONE &&
                strangers[row.bytes to row.kind].orEmpty().any { it.chapter.fileName == row.fileName || it.chapter.name.number == row.number } &&
                (here[documentOf(row.place)]?.let { !row.isStillIn(it) } ?: !files.isThere(row.place))
        }
        if (gone.isNotEmpty()) db.withTransaction { gone.forEach { dao.mark(it.id, it.place, State.GONE) } }
        return gone.mapTo(HashSet()) { it.id }
    }

    private suspend fun saveSeries(item: FoundSeries<Doc>, all: List<FoundFile>, round: Round): Saved? {
        val old = homeOf(item, all, round)
        val itemKey = seriesKey(item.title)
        // What works already in another series stays there, and doesn't come in a second time.
        val files = all.filter { file -> round.claims[file.document].let { it == null || it.seriesId == old?.id || round.mayMove(it, itemKey) } }
        if (files.isEmpty() && old == null) return null
        val id = old?.id ?: dao.insert(Series(key = itemKey, title = item.title, addedAt = round.at))
        val key = old?.key ?: itemKey
        if (old?.hidden == true && (round.unhide || round.hasLeft(id))) dao.hide(id, false)

        val byKey = dao.chapters(id).associateByTo(LinkedHashMap()) { it.key }
        val byId = byKey.values.associateBy { it.id }
        val changed = LinkedHashMap<Long, Chapter>()
        fun change(chapter: Chapter) {
            changed[chapter.id] = chapter
            byKey[chapter.key] = chapter
        }

        /** The key for a file, and the chapter whose place it takes, if there is one without a file that works. */
        fun placeFor(file: FoundFile): Pair<String, Chapter?> {
            // Several files can have the same number. All are kept, the others under their own names.
            val chapterKey = keyOf(file.chapter.name, file.chapter.fileName)
            val ownKey = "$chapterKey ${file.chapter.fileName.lowercase()}"
            return (sequenceOf(chapterKey, ownKey) + generateSequence(2) { it + 1 }.map { "$ownKey $it" }).firstNotNullOf { tryKey ->
                val there = byKey[tryKey]
                if (there == null) tryKey to null
                else if (there.id !in round.claimed && (there.state == State.GONE || there.state == State.BROKEN || there.state == State.AWAY)) tryKey to there
                else null
            }
        }

        val left = HashSet<Long>()
        for (file in files) {
            val claim = round.claims[file.document] ?: continue
            val here = byId[claim.id]
            if (here != null) {
                here.at(file.chapter, round).let { if (it != here) change(it) }
                continue
            }
            // It was in another series before. What was read of it comes along, and it stays the same row, because someone
            // may be reading it.
            val was = dao.chapter(claim.id) ?: continue
            val (newKey, there) = placeFor(file)
            if (there != null) dao.deleteChapter(there.id)
            change(was.copy(seriesId = id, key = newKey, position = Int.MAX_VALUE, state = State.NEW).at(file.chapter, round))
            left += was.seriesId
            dao.series(was.seriesId)?.let { moveProgress(it.key, was.key, key, newKey) }
        }

        val new = ArrayList<Chapter>()
        for (file in files) {
            if (file.document in round.claims) continue
            val name = file.chapter.name
            val (newKey, there) = placeFor(file)
            if (there != null) {
                change(there.at(file.chapter, round))
                continue
            }
            // The same file a second time, such as a copy on another card. One that someone wants to open now always comes in.
            if (file.bytes > 0 && !file.isCopy && byKey.values.any { it.state != State.GONE && it.fileName == file.chapter.fileName && it.bytes == file.bytes && it.kind == file.kind && it.volume == name.volume }) continue
            val row = Chapter(
                seriesId = id, key = newKey, position = Int.MAX_VALUE, volume = name.volume, number = name.number, title = name.title,
                fileName = file.chapter.fileName, kind = file.kind, place = file.chapter.ref.uri, bytes = file.bytes.coerceAtLeast(0), addedAt = now(),
            )
            byKey[newKey] = row
            new += row
        }
        if (changed.isNotEmpty()) dao.update(changed.values.toList())
        if (new.isNotEmpty()) dao.insert(new)
        for (other in left) {
            val was = dao.series(other)?.key ?: continue
            val heirs = round.heirs.getOrPut(other, ::HashSet).also { it += key }
            if (dao.deleteIfEmpty(other) == 0) continue
            covers.forget(other)
            // Nothing of it is left, so this one stands where it stood, and so do others that have got some of it just now.
            for (heir in heirs - key) dao.alsoListed(was, heir)
            dao.moveListed(was, key)
        }
        putInOrder(id)
        return Saved(old, id, new.size)
    }

    /** What was read goes along with the chapter. If something was read at the new place as well, the later one counts. */
    private suspend fun moveProgress(series: String, chapter: String, newSeries: String, newChapter: String) {
        dao.moveSittings(series, chapter, newSeries, newChapter)
        val read = dao.progress(series, chapter) ?: return
        val there = dao.progress(newSeries, newChapter)
        val later = if (there == null || read.at >= there.at) read else there
        dao.save(later.copy(seriesKey = newSeries, chapterKey = newChapter, finished = read.finished || there?.finished == true))
        dao.forgetProgress(series, listOf(chapter))
    }

    /** The series that these files belong to, or null if it is a new one. */
    private suspend fun homeOf(item: FoundSeries<Doc>, files: List<FoundFile>, round: Round): Series? {
        val key = seriesKey(item.title)
        dao.seriesByKey(key)?.let { return it }
        val known = files.mapNotNull { round.claims[it.document] }
        val (id, mine) = known.groupBy { it.seriesId }.maxByOrNull { it.value.size } ?: return null
        val series = dao.series(id) ?: return null
        val all = round.filesOf.getValue(id)
        val allIds = all.mapTo(HashSet()) { it.id }
        val ids = mine.mapTo(HashSet()) { it.id }
        // Some of it is somewhere else, went to another series in this round, or something else came into it.
        val isSplit = all.any { it.id !in ids && (it.state != State.GONE && !it.isCopy || it.id in round.claimed) } || dao.chapters(id).any { it.id !in allIds }
        if (mine.all { it.state == State.GONE }) {
            // Its folder has a new name, if most of what was there until now is here. One file that was moved isn't the series.
            val before = all.filter { !it.isCopy }.let { rows -> rows.filter { it.id in round.justGone }.ifEmpty { rows } }
            if (isSplit || before.count { it.id in ids } * 2 <= before.size) return null
        } else {
            if (known.any { it.seriesId != id && !round.mayMove(it, key) }) return null
            if (mine.size < files.size && !round.isPart(key) && round.isPart(mine.first())) {
                // First someone picked one chapter, and now the folder with all of them.
                if (isSplit) return null
            } else if (isSplit || series.key !in round.pickedFolders || key in round.pickedFolders) {
                // The same files in the same place. The title only changes with what else is in the picked folder, so the old
                // one stays, unless it was only the name of that folder.
                return series
            }
        }
        dao.moveProgress(series.key, key)
        dao.movePurpose(series.key, key)
        dao.moveSittings(series.key, key)
        dao.moveListed(series.key, key)
        dao.rename(id, key, item.title)
        return dao.series(id)
    }

    /** This chapter with the file that was found for it. The key stays, because what was read hangs on it. */
    private fun Chapter.at(found: FoundChapter<Doc>, round: Round): Chapter {
        val file = found.ref
        val document = documentOf(file.uri)
        val sameFile = documentOf(place) == document
        val name = found.name
        // While a list is still loading, a size can be missing in it. That says nothing about the file.
        val size = if (file.bytes >= 0) file.bytes else if (sameFile) bytes else 0
        // With an address of its own, it can still be opened when the folder around it is forgotten.
        val address = round.ownAddress[document] ?: file.uri
        val moved = if (sameFile && fileName == found.fileName) copy(place = address, bytes = size, volume = volume ?: name.volume)
        else copy(place = address, bytes = size, fileName = found.fileName, kind = kindOf(found), volume = name.volume, number = name.number, title = name.title, dropped = false)
        // The same file with another size is another file.
        return if (sameFile && bytes == size && state != State.GONE) moved else moved.copy(state = State.NEW, notes = "", tries = 0)
    }

    private suspend fun putInOrder(seriesId: Long) {
        val rows = dao.chapters(seriesId)
        if (rows.any { it.kind == Kind.DOWNLOAD }) {
            // Its source knows the order. Only what came in as a file has to find its place.
            val (new, old) = rows.partition { it.position == Int.MAX_VALUE }
            val moved = merge(old, new).mapIndexedNotNull { i, chapter -> if (chapter.position == i) null else chapter.copy(position = i) }
            if (moved.isNotEmpty()) dao.update(moved)
            return
        }
        val sorted = inOrder(rows.map { FoundChapter(ChapterName(null, it.volume, it.number, it.title), it.fileName, it, it.kind == Kind.FOLDER) }).map { it.ref }
        val moved = sorted.mapIndexedNotNull { i, chapter -> if (chapter.position == i) null else chapter.copy(position = i) }
        if (moved.isNotEmpty()) dao.update(moved)
    }

    suspend fun remove(seriesId: Long) = dao.hide(seriesId, true)
    suspend fun putBack(seriesId: Long) {
        dao.hide(seriesId, false)
        check()
    }

    /** Comics of one's own files that somebody has taken out. Nothing else shows them, and they can be put back. */
    val takenOut: Flow<List<Series>> = dao.takenOut()

    /**
     * Takes chapters out of the list of their comic because their files were deleted, and returns those. What was read of them stays, so a file that comes back goes on there.
     *
     * One that may only be away for now stays: its folder was lost or can't be reached, its memory card is out, or nobody can tell. So does one of a comic with a source,
     * which can bring it again, and the last one of a comic. Whoever is [sure] that a file is gone knows more than Yomu.
     */
    suspend fun forget(chapters: List<Chapter>, sure: Boolean = false): List<Chapter> = withContext(Dispatchers.IO) {
        val allowed = allowed()
        val roots = dao.roots()
        val answers = HashMap<String, Boolean>()
        // Without the lock, because a storage app can take its time.
        val gone = chapters.filter { chapter ->
            val root = roots.firstOrNull { chapter.place.startsWith(it.uri + "/document/") }
            val isOver = when {
                sure -> true
                root != null -> answers.getOrPut(root.uri) { root.uri in allowed && files.hasAll(Uri.parse(root.uri)) }
                // Yomu may not look at it any more, so it wouldn't come back by itself either.
                chapter.place !in allowed && !chapter.place.startsWith("file:") -> true
                else -> files.wouldHave(Uri.parse(chapter.place))
            }
            isOver && !files.isThere(chapter.place)
        }.associate { it.id to it.place }
        adding.withLock {
            db.withTransaction {
                val now = gone.keys.mapNotNull { dao.chapter(it) }.filter { it.kind != Kind.DOWNLOAD && it.state == State.GONE && it.place == gone[it.id] && db.downloads().origin(it.seriesId) == null }
                now.groupBy { it.seriesId }.filter { (series, some) -> some.size < dao.chapters(series).size }.values.flatten().onEach { dao.deleteChapter(it.id) }
            }
        }
    }

    /** As it was before [forget]. A file that has come back since then has its chapter already. */
    suspend fun bringBack(chapters: List<Chapter>) = adding.withLock {
        db.withTransaction {
            for ((series, some) in chapters.groupBy { it.seriesId }) {
                if (dao.series(series) == null) continue
                val there = dao.chapters(series).mapTo(HashSet()) { it.key }
                dao.insert(some.filter { it.key !in there })
                putInOrder(series)
            }
        }
    }

    /** Takes a folder out of the list, and nothing else yet. False if somebody has done that already. */
    fun letGo(root: Root): Boolean = root.uri !in leaving.getAndUpdate { it + root.uri }

    /** Takes back [letGo]. */
    fun keepFolder(root: Root) = leaving.update { it - root.uri }

    /**
     * For when nobody can take back [letGo] any more. The comics that are nowhere else leave the library with their folder, and are back with all that was
     * read of them once somebody picks it again.
     */
    suspend fun forgetFolder(root: Root) {
        if (root.uri !in leaving.value) return
        noteLeaving { it + root.uri }
        look(without = root)
    }

    /** The folders that [forgetFolder] isn't done with. All others are looked through for that, which can take minutes, and the app may end before. */
    private suspend fun leavingNote(): Set<String> = db.downloads().note(LEAVING)?.lines().orEmpty().filterTo(LinkedHashSet()) { it.isNotEmpty() }

    private suspend fun noteLeaving(change: (Set<String>) -> Set<String>) = withContext(Dispatchers.IO) {
        db.withTransaction {
            val before = leavingNote()
            val after = change(before)
            if (after != before) db.downloads().change(mapOf(LEAVING to after.joinToString("\n").ifEmpty { null }))
        }
    }

    // Checking

    private val checking = Mutex()
    private val quiet = Executors.newFixedThreadPool(2) { work ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            work.run()
        }, "check")
    }.asCoroutineDispatcher()

    /**
     * Looks at every page of every chapter that wasn't looked at yet, quietly, two chapters at a time. After that it is [tidy]: the whole
     * library is gone through for pictures that nobody needs any more and for colors that have changed. One more chapter is no reason for it.
     */
    fun check(tidy: Boolean = true) {
        askedAgain = true
        if (tidy) needsTidying = true
        rounds.update { it + 1 }
        scope.launch {
            // Whoever is at it already looks at [askedAgain] once more when it is done.
            if (!checking.tryLock()) return@launch
            try {
                while (askedAgain) {
                    askedAgain = false
                    val busy = HashSet<Long>()
                    val turn = Mutex()
                    val workers = List(2) {
                        launch(quiet) {
                            while (true) {
                                val chapter = turn.withLock { dao.nextUnchecked(busy.toList())?.also { busy += it.id } } ?: break
                                checkNow(chapter)
                                turn.withLock { busy -= chapter.id }
                            }
                        }
                    }
                    workers.forEach { it.join() }
                }
            } finally {
                checking.unlock()
            }
            // Asked in the moment before the lock was open again.
            if (askedAgain) check(tidy = false)
            drawMissing()
            copyMissing()
        }.invokeOnCompletion { rounds.update { it - 1 } }
    }

    @Volatile private var askedAgain = false
    @Volatile private var needsTidying = false

    /** Held by whoever makes or removes a picture. So the one of a source and one out of a file never end up in each other's place. */
    private val learning = Mutex()

    private val rounds = MutableStateFlow(0)

    /** Until no file is open anymore, neither for a check nor for a picture. */
    @VisibleForTesting
    suspend fun rest() {
        rounds.first { it == 0 }
    }

    private suspend fun checkNow(chapter: Chapter) {
        var notes = emptyList<PageNote>()
        fun state() = if (notes.all { it.trouble == null }) State.READY else if (notes.all { it.size == null }) State.BROKEN else State.FLAWED
        // The app ended three times while it looked at this one. Most likely Android's own decoder did it, so go without.
        val careful = chapter.tries >= 3
        dao.trying(chapter.id)
        copies.forget(chapter.id)
        val state = try {
            openWhole(chapter).use { opened ->
                notes = opened.check(::canShow) { bytes, size -> careful || canDecode(bytes, size) }
                // The cover needs the decoder too. With the result written down first, that can't end the app again and again.
                if (careful) checked(chapter, state(), notes)
                learn(chapter, notes, opened)
                if (careful) {
                    dao.pictureChanged(chapter.id, false)
                    copies.leaveOut(chapter.id)
                } else {
                    // From here on it can be read. Its pictures are an extra, and whatever happens to them says nothing about it.
                    checked(chapter, state(), notes)
                    draw(chapter, notes, opened)
                }
            }
            state()
        } catch (e: CancellationException) {
            throw e
        } catch (e: OpenException) {
            if (e.trouble == OpenTrouble.GONE || e.trouble == OpenTrouble.NOT_NOW) State.GONE else State.BROKEN
        } catch (_: IOException) {
            // It went away in the middle, such as a memory card. Yomu looks for it again the next time.
            State.GONE
        } catch (_: Exception) {
            State.BROKEN
        } catch (_: OutOfMemoryError) {
            // That says nothing about the chapter.
            State.GONE
        }
        // Without this line the same chapter would come again and again. So whatever happens above ends here.
        if (state == State.GONE) dao.lost(chapter.id, chapter.place, chapter.bytes)
        else checked(chapter, state, notes)
        if (chapter.kind == Kind.DOWNLOAD && state != State.READY) onBadDownload(chapter)
    }

    /** Writes down what was found. A download can have more pages than the last time, because its source fills it up. Whoever had read all of it has something to read again then. */
    private suspend fun checked(chapter: Chapter, state: State, notes: List<PageNote>) = db.withTransaction {
        // As they are now. Whoever has read in the longer one already has changed them since, see [keepPlace].
        val known = if (chapter.kind == Kind.DOWNLOAD) dao.chapter(chapter.id)?.let { PageNotes.read(it.notes) }.orEmpty() else emptyList()
        if (dao.checked(chapter.id, chapter.place, chapter.bytes, state, notes.size, PageNotes.write(notes)) == 0) return@withTransaction
        val place = dao.series(chapter.seriesId)?.let { dao.progress(it.key, chapter.key) } ?: return@withTransaction
        // Cut into fewer pages, its end is the last of those. A place behind all that were here is from another phone and stays, and so does one in a chapter that only lacks its last pages.
        val isCut = place.finished && notes.isNotEmpty() && place.page in notes.size until known.size && known.any { it.size != null } && notes.firstNewIn(known) == null
        val fits = if (isCut) place.copy(page = notes.size - 1, inPage = 0.0) else place
        val firstNew = fits.firstNew(known, notes)
        if (firstNew != null) dao.save(fits.inLonger(firstNew, notes.size)) else if (isCut) dao.save(fits)
        if (firstNew != null && place.finished) dao.isNew(chapter.id, now())
    }

    /** Pictures of its art for the lists, and a large one of the series. */
    private suspend fun draw(chapter: Chapter, notes: List<PageNote>, opened: OpenChapter) {
        if (db.downloads().origin(chapter.seriesId)?.mayCrop == false) return dao.pictureChanged(chapter.id, false)
        val pages = Covers.Pages(opened.slots.filterIndexed { i, _ -> notes.getOrNull(i)?.let { it.size != null && it.trouble == null } == true }.mapNotNull { (it as? Slot.File)?.file }.take(6).map { it::read })
        // One that ends the whole app is tried three times.
        dao.trying(chapter.id)
        try {
            drawScene(chapter, pages)
            learning.withLock {
                // It may just have been joined with a source that allows no changes.
                val mayCrop = db.downloads().origin(chapter.seriesId)?.mayCrop != false
                dao.pictureChanged(chapter.id, mayCrop && covers.saveChapter(chapter.id, pages))
            }
        } catch (_: IOException) {
            notNow += chapter.id
            dao.forgetTries(chapter.id)
        } catch (_: OutOfMemoryError) {
            notNow += chapter.id
        }
    }

    private suspend fun drawScene(chapter: Chapter, pages: Covers.Pages) = learning.withLock {
        val series = dao.series(chapter.seriesId) ?: return@withLock
        if (db.downloads().origin(series.id)?.mayCrop == false) return@withLock
        val isFirst = dao.firstChapter(series.id) == chapter.id
        // Another chapter only stands in until the first one is here. It gives no more than the pages that are looked at anyway.
        val isThere = series.scene > 0 && covers.scene(series.id).exists()
        // One that somebody has chosen for the list stays, whatever comes.
        if (isThere && (!isFirst || series.sceneOf != null)) return@withLock
        val found = covers.saveScene(series.id, pages, most = if (isFirst) 6 else 3)
        if (found) learnLight(series.id)
        if (found || !isThere) dao.sceneChanged(series.id, found)
    }

    /** The large picture that the list has for this series, if it isn't here yet and the series may have it. */
    suspend fun missingScene(origin: Origin): Picture? {
        val scene = listed(origin)?.takeIf { it.mayCrop && origin.mayCrop }?.scene ?: return null
        val series = dao.series(origin.seriesId) ?: return null
        return scene.takeIf { series.sceneOf != fileName(scene.page) || !covers.scene(series.id).exists() }
    }

    /** The cover that the list has for this series: chosen for it, and there without the internet. A site may only have the picture of its newest chapter. */
    fun listedCover(origin: Origin): PageRef? = listed(origin)?.cover?.page

    /** It takes the place of one that was cut out of a chapter, and stays. */
    suspend fun saveScene(seriesId: Long, scene: Picture, picture: ByteArray) = learning.withLock {
        // It may be out of the library again by now, or joined with a source that allows no changes.
        if (db.downloads().origin(seriesId)?.mayCrop != true || !covers.saveScene(seriesId, picture, scene.focusX, scene.focusY)) return@withLock
        learnLight(seriesId)
        dao.sceneChanged(seriesId, true, of = fileName(scene.page))
    }

    private val drawing = Mutex()

    /** Chapters that couldn't be read when their picture was due. Not again before the app is started anew. */
    private val notNow: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /**
     * Pictures and colors for whatever was here before Yomu made any. Only of files that are on this phone: the others would
     * have to come over the internet for it, and nobody has asked for that.
     */
    private suspend fun drawMissing(): Unit = withContext(quiet) {
        if (!drawing.tryLock()) return@withContext
        try {
            if (needsTidying) tidy()
            for (id in dao.withoutTones(ComicLight.RULE)) learning.withLock { learnLight(id) }
            for (id in dao.withoutPicture()) {
                val chapter = dao.chapter(id)?.takeIf { it.picture == 0 && it.state != State.NEW && id !in notNow && files.isNear(it) } ?: continue
                try {
                    files.open(chapter).use { draw(chapter, PageNotes.read(chapter.notes).orEmpty(), it) }
                } catch (_: IOException) {
                    notNow += id
                }
            }
        } finally {
            drawing.unlock()
        }
        // Asked by somebody who has found the lock taken.
        if (needsTidying) drawMissing()
    }

    private suspend fun tidy() {
        needsTidying = false
        covers.keepOnly(dao::allChapterIds)
        // Until version 0.1.22 there were cut ones of these.
        for (id in db.downloads().keptWhole()) covers.forgetCuts(id)
        // The list can be newer than the series, and have other colors for it than the last time.
        for (origin in db.downloads().origins()) learning.withLock { dao.series(origin.seriesId)?.let { series -> chosenLight(series)?.takeIf { it.tones() != series.tones }?.let { keepLight(series.id, it) } } }
        dao.forgetCoverLights(most = 2000)
    }

    private val copying = Mutex()

    /** Small copies for the reader, one chapter after the other. Those that have come since the last one was made get their turn as well. */
    private suspend fun copyMissing() = withContext(quiet) {
        copying.withLock {
            copies.keepOnly(dao.onThisPhone())
            // Those that have a copy, can't get one or failed. The list is read anew each time, but nobody asks about these again.
            val over = HashSet<Long>()
            while (copies.hasRoom()) {
                val chapter = dao.readable().firstNotNullOfOrNull { id ->
                    if (id in over || id in notNow) return@firstNotNullOfOrNull null
                    val row = if (copies.isDone(id)) null else dao.chapter(id)?.takeIf { files.isNear(it) }
                    if (row == null) over += id
                    // One that is being looked at again has its turn later.
                    row?.takeIf { it.state == State.READY || it.state == State.FLAWED }
                } ?: break
                try {
                    files.open(chapter).use { opened -> copies.make(chapter.id, opened.slots.map { slot -> (slot as? Slot.File)?.file?.let { it::read } }) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    over += chapter.id
                } catch (_: OutOfMemoryError) {
                    over += chapter.id
                }
            }
        }
    }

    /** The license of a series that was only in files allows no changes. So whatever shows only a part of its pages goes. */
    suspend fun keepWhole(seriesId: Long) = learning.withLock {
        for (chapter in dao.chapters(seriesId)) covers.chapter(chapter.id).delete()
        covers.forgetCuts(seriesId)
        covers.cover(seriesId).delete()
        db.withTransaction {
            dao.allPictures(seriesId, -1)
            dao.scene(seriesId, -1)
            dao.forgetCover(seriesId)
        }
    }

    /** The other way around: it is only files again, and its pictures and colors are made out of them. */
    suspend fun mayCut(seriesId: Long) {
        learning.withLock {
            covers.scene(seriesId).delete()
            db.withTransaction {
                dao.allPictures(seriesId, 0)
                dao.scene(seriesId, 0)
            }
            learnLight(seriesId)
        }
        check()
    }

    /** [of] is the chapter that the picture is from, or 0 if it was made to be a cover. */
    suspend fun saveCover(seriesId: Long, picture: ByteArray, of: Long) = learning.withLock { put(seriesId, picture, of) }

    private suspend fun put(seriesId: Long, picture: ByteArray, of: Long) {
        if (!covers.saveCover(seriesId, picture, whole = db.downloads().origin(seriesId)?.mayCrop == false)) return
        // First its light. Then nothing changes its color while somebody looks at it.
        learnLight(seriesId)
        dao.coverChanged(seriesId, of)
    }

    /** The part of a page where somebody stopped reading. The [spot] says which part that is, for whoever wants to go on from the picture itself. */
    suspend fun savePlace(seriesId: Long, page: PageFile, spot: Spot) = learning.withLock {
        if (db.downloads().origin(seriesId)?.mayCrop != false && runCatching { covers.savePlace(seriesId, page.read(), spot.spotInPage) }.getOrDefault(false)) dao.spot(seriesId, spot.spotChapter, spot.spotPage, spot.spotInPage)
    }

    /** Whether earlier chapters were read somewhere else isn't asked a second time. */
    suspend fun earlierAsked(seriesId: Long) = dao.earlierAsked(seriesId)

    private suspend fun learnLight(seriesId: Long) {
        keepLight(seriesId, dao.series(seriesId)?.let { chosenLight(it) } ?: covers.light(seriesId) ?: return)
    }

    /** The colors that were chosen for a series. No picture of it changes them. */
    private suspend fun chosenLight(series: Series): ComicLight? =
        ComicLight.picked(series.title) ?: db.downloads().origin(series.id)?.let(listed)?.light?.takeIf { it.rule == ComicLight.RULE }?.run { ComicLight(page, pageStrength, lamp, lampStrength) }

    private suspend fun keepLight(seriesId: Long, light: ComicLight) = dao.tones(seriesId, light.page, light.pageStrength, light.lamp, light.lampStrength, ComicLight.RULE)

    /** For a series that has just come and has no picture yet: the colors of the list, or those that its [cover] had where somebody has found it. */
    suspend fun firstLight(seriesId: Long, cover: PageRef?) = learning.withLock {
        val series = dao.series(seriesId) ?: return@withLock
        (chosenLight(series) ?: cover?.takeIf { series.tones == null }?.let { lights.of(it) })?.let { keepLight(seriesId, it) }
    }

    /** A folder on a server can still be loading, and half of its pages would look like a whole chapter. */
    suspend fun openWhole(chapter: Chapter): OpenChapter {
        if (chapter.kind == Kind.DOWNLOAD) files.startDownloads()
        repeat(4) {
            val opened = files.open(chapter)
            if (opened.whole) return opened
            opened.close()
            delay(1000)
        }
        throw IOException("${chapter.fileName} is still loading")
    }

    /** See [ComicFiles.arriving]. */
    fun arriving(chapter: Chapter, wanted: Int = 0, shown: Int = 0): Arriving = files.arriving(chapter.place, wanted, shown)

    /** Without the ones that somebody has taken out again since. Kept from one screen to the next. */
    val waiting: StateFlow<Waiting?> = db.downloads().waitingFlow()
        .map { now -> now?.ids?.filterTo(LinkedHashSet()) { dao.series(it)?.hidden == false }?.takeIf { it.isNotEmpty() }?.let { Waiting(it, now.why) } }.stateIn(scope, SharingStarted.WhileSubscribed(), null)

    /** All that wait right now. Empty and not null if there is none. */
    val waitingNow: Flow<Set<Long>> = db.downloads().waitingFlow().map { it?.ids.orEmpty() }.distinctUntilChanged()

    /** What the library says about them, or null if nobody needs to hear of it again. They still get nothing before somebody asks. */
    suspend fun tell(why: String?) = withContext(Dispatchers.IO) { db.downloads().change(mapOf("waiting why" to why)) }

    /** The first chapter that is looked at says how to read the series. */
    private suspend fun learn(chapter: Chapter, notes: List<PageNote>, opened: OpenChapter) = learning.withLock {
        shapeSeen(chapter.seriesId, notes, opened.info)
        val series = dao.series(chapter.seriesId) ?: return@withLock
        // The first chapter has the cover. Another one only stands in until that one was looked at.
        val better = series.coverOf != 0L && series.coverOf != chapter.id && dao.firstChapter(series.id) == chapter.id
        if (series.cover == 0 || better || !covers.cover(series.id).exists()) {
            val page = opened.slots.filterIndexed { i, _ -> notes[i].size != null }.firstNotNullOfOrNull { (it as? Slot.File)?.file } ?: return@withLock
            runCatching { page.read() }.getOrNull()?.let { put(series.id, it, of = chapter.id) }
        }
    }

    /** Strip or pages, and in which direction. Also from the reader, which may open a chapter before it was checked. */
    suspend fun shapeSeen(seriesId: Long, notes: List<PageNote>, info: ComicInfo?) {
        val sizes = notes.mapNotNull { it.size }
        if (sizes.isNotEmpty()) dao.guessShape(seriesId, if (info?.strip == true) Shape.STRIP else shapeOf(sizes), info?.rightToLeft == true)
    }

    suspend fun chooseShape(seriesId: Long, shape: Shape) = dao.chooseShape(seriesId, shape)
    suspend fun chooseDirection(seriesId: Long, rightToLeft: Boolean) = dao.chooseDirection(seriesId, rightToLeft)

    /** Where it comes from, or null for a series that only has files. */
    fun origin(seriesId: Long): Flow<Origin?> = db.downloads().originFlow(seriesId)

    suspend fun lookAt(chapterId: Long) {
        dao.checkAgain(chapterId)
        check()
    }

    // Reading

    suspend fun opened(seriesId: Long) = dao.opened(seriesId, now())

    fun aim(seriesId: Long): Flow<Aim> = dao.aimFlow(seriesId).distinctUntilChanged()

    /** Only for one of somebody's own files. For all others the downloader has something to do as well, see [io.github.abuctf.yomu.downloads.Downloads.aim]. */
    suspend fun aim(seriesId: Long, aim: Aim) = dao.aim(seriesId, aim, now())

    suspend fun progress(series: Series, chapter: Chapter): Progress? = dao.progress(series.key, chapter.key)

    /** Somebody has read a page of anything. */
    suspend fun hasRead(): Boolean = dao.hasRead()

    /**
     * A chapter that was finished stays finished, also when someone looks into it again.
     *
     * A download can get more pages at any time, and a place is always one among those that [Chapter.notes] are about. So [seen] says which pages
     * the reader has: fewer if they have come while it was open, and more if nobody has looked at them yet. Only what was finished on another phone
     * can be further on, and stays there: a second look at the few that are here is not kept.
     */
    suspend fun keepPlace(series: Series, chapter: Chapter, page: Int, inPage: Double, part: Double, finished: Boolean, seen: List<PageNote> = PageNotes.read(chapter.notes).orEmpty()) = db.withTransaction {
        // Its file may have been moved to another series in the meantime.
        val row = dao.chapter(chapter.id)
        val key = row?.let { dao.series(it.seriesId) }?.let { it.key to row.key } ?: (series.key to chapter.key)
        val before = dao.progress(key.first, key.second)
        val place = Progress(key.first, key.second, page, inPage, part, finished, now())
        val known = if (row?.kind == Kind.DOWNLOAD) PageNotes.read(row.notes).orEmpty() else emptyList()
        var wasFinished = before?.finished == true
        val hasMore = if (known.isEmpty()) row?.kind == Kind.DOWNLOAD && row.state == State.NEW && seen.isNotEmpty() else known.firstNewIn(seen) != null
        // So many pages the place is one of. If they were cut anew, nobody can say which of the old ones it was.
        var count = if (hasMore && known.isNotEmpty()) known.size else maxOf(known.size, seen.size)
        if (row != null && hasMore) {
            val firstNew = before?.takeIf { it.finished }?.firstNew(known, seen)
            // Who had read all that there was and only looks into it again goes on with the first new page, once Yomu has looked at those.
            if (firstNew == null || finished || page >= firstNew) {
                dao.notes(row.id, PageNotes.write(seen))
                count = seen.size
                if (firstNew != null) wasFinished = false
            }
        }
        // Yomu may have found more pages since this was opened, and that more than once. Whoever has the shorter one open doesn't see them before they open it again.
        val hasChanged = row?.kind == Kind.DOWNLOAD && row.notes != chapter.notes
        val behind = if (hasChanged) seen.firstNewIn(known) else null
        val isAtTop = before != null && !before.finished && before.inPage == 0.0
        // Only [inLonger] leaves a place that is exactly so far in it, and not somebody who reads.
        val isPut = isAtTop && known.isNotEmpty() && abs(before.part - before.page.toDouble() / known.size) < 1e-6
        dao.save(when {
            // All of it was read where it has more pages than here, such as on another phone. A place among these few would take that back, and the others would be new when they come.
            before != null && before.finished && row?.kind == Kind.DOWNLOAD && count > 0 && before.page >= count -> before.copy(at = now())
            // It was put at the first new one because all others were read. Another look at those doesn't take it back, and neither does the end of a shorter one.
            isAtTop && behind != null && before.page >= behind -> before.copy(at = now())
            // Or they were in it already when it was opened, and only Yomu hadn't looked at them yet.
            isPut && hasChanged && !finished && page < before.page -> before.copy(at = now())
            behind != null -> place.inLonger(behind, known.size).copy(finished = wasFinished)
            else -> place.copy(finished = finished || wasFinished)
        })
    }

    // Lists

    /** Somebody's own lists in their order. A comic that leaves the library is on them again when it comes back. */
    val lists: Flow<List<ReadingList>> = combine(dao.listsFlow(), dao.listedFlow()) { lists, listed ->
        val keys = listed.groupBy({ it.list }, { it.seriesKey })
        lists.map { ReadingList(it.id, it.name, keys[it.id].orEmpty().toHashSet()) }
    }.distinctUntilChanged()

    /** If there is one with this name already, it is that one. Otherwise it goes behind all others, or to a [place] among them. Null for a name with nothing in it. */
    suspend fun newList(name: String, place: Int? = null): Long? {
        val clean = name.listName() ?: return null
        return db.withTransaction { dao.lists().let { all -> all.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.id ?: dao.insert(OwnList(name = clean, position = place ?: endOf(all))) } }
    }

    /** Behind the last list. */
    suspend fun endOfLists(): Int = endOf(dao.lists())

    private fun endOf(all: List<OwnList>) = (all.maxOfOrNull { it.position } ?: 0) + 1

    /** False if another one has that name, or if there is nothing in it. */
    suspend fun renameList(id: Long, name: String): Boolean {
        val clean = name.listName() ?: return false
        return db.withTransaction { dao.lists().none { it.id != id && it.name.equals(clean, ignoreCase = true) }.also { if (it) dao.renameList(id, clean) } }
    }

    suspend fun putFirst(list: Long) = dao.firstList(list)

    /** Nothing is downloaded for that, and nothing goes. */
    suspend fun putOn(list: Long, series: Collection<String>) = db.withTransaction {
        if (dao.lists().any { it.id == list }) now().let { at -> series.map { Listed(list, it, at) }.chunked(500).forEach { dao.putOn(it) } }
    }

    suspend fun takeOff(list: Long, series: String) = dao.takeOff(list, series)

    /** The comics on it stay where they are. What went comes back, for "Undo". */
    suspend fun deleteList(id: Long): GoneList? = db.withTransaction {
        dao.lists().firstOrNull { it.id == id }?.let { list -> GoneList(list, dao.listed().filter { it.list == id }).also { dao.deleteList(id) } }
    }

    /** After "Undo". A list that was made with the same name in the meantime takes it in. */
    suspend fun bringBack(gone: GoneList) = db.withTransaction {
        val id = dao.lists().firstOrNull { it.name.equals(gone.list.name, ignoreCase = true) }?.id ?: dao.insert(gone.list)
        gone.listed.map { it.copy(list = id) }.chunked(500).forEach { dao.putOn(it) }
    }

    // History

    fun today(): Long = dayOf(now())

    /** Somebody has read for so long in it, since this was written down the last time. */
    suspend fun sat(series: Series, chapter: Chapter, time: Long, day: Long = today()) {
        if (time > 0) db.withTransaction {
            // As in [keepPlace].
            val row = dao.chapter(chapter.id)
            val home = row?.let { dao.series(it.seriesId) }
            val (comic, one) = if (home == null) series to chapter else home to row
            val at = now()
            if (dao.sitsOn(day, comic.key, one.key, comic.title, one.label(), time, at) == 0) dao.saveSittings(listOf(Sitting(day, comic.key, one.key, comic.title, one.label(), time, at)))
        }
    }

    /** The last [days] days on which somebody has read, the newest first, and on each the comic they came to last. */
    fun history(days: Int): Flow<List<ReadDay>> = combine(dao.sittings(days), dao.satWith(), db.downloads().allOriginsFlow()) { sittings, comics, origins ->
        val byKey = comics.associateBy { it.key }
        val from = origins.associateBy { it.seriesId }
        sittings.groupBy { it.day }.map { (day, all) ->
            ReadDay(day, all.groupBy { it.seriesKey }.map { (key, some) -> ReadComic(day, key, byKey[key], from[byKey[key]?.id], some.sortedBy { it.at }) }.sortedByDescending { it.at })
        }.sortedByDescending { it.day }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /** For each day on which Yomu has measured it, the first one first. */
    val dayTimes: Flow<List<DayTime>> = dao.dayTimes()

    /** How long somebody has read in it so far, as far as Yomu has measured that. */
    fun timeIn(seriesId: Long): Flow<Long> = dao.timeIn(seriesId).distinctUntilChanged()

    /** This was never read, as far as anybody else has to know. What went comes back, for "Undo". How far somebody is stays as it is. */
    suspend fun forget(comic: ReadComic): List<Sitting> = db.withTransaction {
        dao.sittingsOf(comic.day, comic.key).also { all -> all.chunked(500).forEach { some -> dao.forgetSittings(comic.day, comic.key, some.map { it.chapterKey }) } }
    }

    suspend fun forgetHistory(): List<Sitting> = db.withTransaction { dao.allSittings().also { dao.forgetSittings() } }

    /** After "Undo". What was read in the meantime counts too. */
    suspend fun remember(sittings: List<Sitting>) = db.withTransaction {
        val since = dao.allSittings().associateBy { Triple(it.day, it.seriesKey, it.chapterKey) }
        sittings.map { old -> since[Triple(old.day, old.seriesKey, old.chapterKey)]?.let { it.copy(time = it.time + old.time) } ?: old }.chunked(500).forEach { dao.saveSittings(it) }
    }

    /** The strip went through these by itself, and nobody has read them after all. Whatever somebody has read in them before that is still in the history, without what they have [slept]. */
    suspend fun wasNotRead(series: Series, chapters: List<Chapter>, slept: List<Slept>) = db.withTransaction {
        setRead(series, chapters, false)
        for ((where, some) in slept.groupBy { it.day to it.chapter }) {
            val chapter = dao.chapter(where.second) ?: continue
            dao.satLess(where.first, dao.series(chapter.seriesId)?.key ?: continue, chapter.key, some.sumOf { it.time })
        }
    }

    /** Chapters that a strip went through by itself, as long as "Back to" can say that nobody has read them. Kept, because nothing may take them away until then. */
    suspend fun ranAlone(chapters: List<Long>) = withContext(Dispatchers.IO) { if (chapters != ranAlone()) db.downloads().write(listOf(Note(RAN_ALONE, chapters.joinToString(",")))) }

    suspend fun ranAlone(): List<Long> = db.downloads().note(RAN_ALONE).orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    suspend fun setRead(series: Series, chapters: List<Chapter>, read: Boolean) {
        if (read) dao.save(chapters.map { Progress(series.key, it.key, 0, 0.0, 1.0, finished = true, at = now()) })
        // In parts, because up to Android 11 a query can't take more than 999 values.
        else chapters.chunked(500).forEach { some -> dao.forgetProgress(series.key, some.map { it.key }) }
    }

    /** As it was before [setRead], with the places in those that were only started. The [rows] are from before it. */
    suspend fun setBack(series: Series, rows: List<ChapterRow>) = db.withTransaction {
        setRead(series, rows.map { it.chapter }, false)
        dao.save(rows.mapNotNull { row -> row.readAt?.let { Progress(series.key, row.chapter.key, row.page ?: 0, row.inPage ?: 0.0, row.part ?: 0.0, row.finished == true, it) } })
    }

    private companion object {
        /** A [Note] with the addresses of the folders that are being forgotten. */
        const val LEAVING = "folders that leave"
        /** Android keeps this many files open for one app, and drops the oldest without a word. */
        val MOST_KEPT = if (Build.VERSION.SDK_INT >= 30) 500 else 120
        const val RAN_ALONE = "ran alone"
    }
}

/**
 * The number of the first page in [longer] that isn't one of these. The last of them may have made room for it, such as a card that says that there is more to come.
 * Null if there aren't more pages, and with another one in front, or cut in other places, because nobody knows where a place is in it then.
 * One page alone may only have said that the chapter comes later, and then all of them are new, also if nobody knows its size. If it was nearly as long as they are together, it was cut.
 * Only their sizes say so, and in a book all of them can have the same.
 */
internal fun List<PageNote>.firstNewIn(longer: List<PageNote>): Int? {
    if (size >= longer.size) return null
    if (size == 1 && single().size == null) return 0
    val same = zip(longer).takeWhile { (one, other) -> one.size == null || other.size == null || one.size == other.size }.size
    return same.takeIf { it > 0 && it * 2 >= size || size == 1 && height() * 1.5 < longer.height() }
}

/** Of all of them, one below the other, if each is as wide as the screen. */
private fun List<PageNote>.height(): Double = sumOf { note -> note.size?.let { it.height.toDouble() / it.width } ?: 0.0 }

/** The first page that somebody who had read all of it hasn't seen, if the chapter had the pages [known] and has those in [now]. Null if there is none. */
private fun Progress.firstNew(known: List<PageNote>, now: List<PageNote>): Int? {
    val first = known.firstNewIn(now) ?: return null
    // One behind those pages was made where there were more of them, such as on another phone. At the end of a strip the page at the top of the screen can be a little before the last.
    return if (page < known.size) first else (page + 1).takeIf { finished && it < now.size - 2 }
}

/** The same place, now that the chapter has [now] pages, and those from [had] on are new. Whoever had read all of it goes on with the first new one, also if they have looked into it again since. */
internal fun Progress.inLonger(had: Int, now: Int): Progress =
    if (finished || page >= had) copy(page = had, inPage = 0.0, part = had.toDouble() / now, finished = false) else copy(part = part * had / now)

internal fun keyOf(name: ChapterName, fileName: String): String = when {
    name.number != null && name.volume != null -> "v${name.volume} ${name.number}"
    name.number != null -> name.number!!
    name.volume != null -> "v${name.volume}"
    else -> seriesKey(fileName.withoutComicEnding())
}

private fun yomu.comic.Folder<Doc>.countOther(): Int = files.count { isOtherComicFile(it.name) } + folders.sumOf { it.countOther() }

/** The chapter to go on with: the one that was started last, or else the first one that isn't read yet. */
fun List<ChapterRow>.next(): ChapterRow? {
    val started = filter { it.isStarted }.maxByOrNull { it.readAt ?: 0 }
    val lastRead = indexOfLast { it.isRead }
    val after = drop(lastRead + 1).firstOrNull { !it.isRead }
    if (started != null && (after == null || (started.readAt ?: 0) >= (getOrNull(lastRead)?.readAt ?: 0))) return started
    return after ?: firstOrNull { !it.isRead }
}

fun Chapter.with(progress: Progress?) = ChapterRow(this, progress?.page, progress?.inPage, progress?.part, progress?.finished, progress?.at)

/** Where somebody is: at the chapter they have started, and otherwise at the one after the last that they finished. */
fun List<ChapterRow>.place(): Int = next()?.takeIf { it.isStarted }?.let(::indexOf) ?: (indexOfLast { it.isRead } + 1)

/** What is still to read from there on. */
fun List<ChapterRow>.unread(): List<ChapterRow> = drop(place()).filter { !it.isRead }

/** "Chapter 44", "Volume 3", or its name if it has no number. */
fun Chapter.label(): String = chapterLabel(number, volume, title, fileName)

internal fun chapterLabel(number: String?, volume: String?, title: String?, fileName: String): String = when {
    number != null -> "Chapter $number"
    volume != null -> "Volume $volume"
    else -> title ?: fileName.withoutComicEnding()
}

/** One of somebody's own lists, with the keys of the comics on it. Some of them may not be in the library right now. */
data class ReadingList(val id: Long, val name: String, val keys: Set<String>)

class GoneList(val list: OwnList, val listed: List<Listed>)

/** It has to fit on a button. */
internal const val LONGEST_NAME = 40

/** In one line and without spaces around it, or null if nothing is left. */
internal fun String.listName(): String? = trim().replace(SPACES, " ").take(LONGEST_NAME).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }.trimEnd().ifEmpty { null }

private val SPACES = Regex("\\s+")

/** What somebody has read in one comic on one day. [series] is null once there is nothing left of it in the library, and [origin] if it only has files. */
data class ReadComic(val day: Long, val key: String, val series: Series?, val origin: Origin?, val chapters: List<Sitting>) {
    val title: String get() = series?.title ?: chapters.last().title
    val time: Long get() = chapters.sumOf { it.time }
    val at: Long get() = chapters.last().at
}

data class ReadDay(val day: Long, val comics: List<ReadComic>) {
    val time: Long get() = comics.sumOf { it.time }
}

/** So much of the [time] that was written down for a [chapter] on that [day] went by without anybody. */
class Slept(val day: Long, val chapter: Long, val time: Long)

/** The day of the calendar, where the phone is now. */
internal fun dayOf(at: Long): Long = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

/** "Chapter 44" in the middle of a sentence. */
fun Chapter.lowLabel(): String = if (number != null || volume != null) label().replaceFirstChar { it.lowercase() } else label()

/** "44. The wrong address", or as much of it as there is. */
fun Chapter.fullTitle(): String = when {
    title == null -> label()
    number != null -> "$number. $title"
    volume != null -> "Volume $volume. $title"
    else -> title
}
