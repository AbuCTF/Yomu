package io.github.abuctf.yomu.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.room.withTransaction
import io.github.abuctf.yomu.reader.canShow
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import yomu.comic.readSeriesName
import yomu.comic.seriesKey
import yomu.comic.shapeOf
import yomu.comic.withoutComicEnding

/** What came of adding files. */
sealed interface Added {
    /** [whole] is false if the storage app hasn't listed everything yet. The rest comes when Yomu looks again. */
    data class Done(val series: List<String>, val newChapters: Int, val firstSeries: Long, val whole: Boolean = true) : Added

    /** [other] files were comics of a kind that Yomu can't read. */
    data class Nothing(val other: Int, val whole: Boolean = true) : Added
    data object TooMany : Added
    data object NoAccess : Added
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

    /** How many files were found so far, while a folder is being looked through. Null otherwise. */
    val looking: StateFlow<Int?> get() = lookingState.asStateFlow()
    private val lookingState = MutableStateFlow<Int?>(null)

    val shelf: Flow<List<SeriesRow>> = dao.shelf()
    val roots: Flow<List<Root>> = dao.rootsFlow()
    val unchecked: Flow<Int> = dao.uncheckedCount()

    fun series(id: Long): Flow<Series?> = dao.seriesFlow(id)
    fun chapters(seriesId: Long): Flow<List<ChapterRow>> = dao.chapterRows(seriesId)
    suspend fun seriesNow(id: Long): Series? = dao.series(id)
    suspend fun chaptersNow(seriesId: Long): List<Chapter> = dao.chapters(seriesId)
    suspend fun chapterNow(id: Long): Chapter? = dao.chapter(id)

    // Adding

    suspend fun addFolder(tree: Uri): Added = lookThrough {
        try {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            return@lookThrough Added.NoAccess
        }
        val walked = try {
            files.walk(tree) { lookingState.value = it }
        } catch (_: IOException) {
            return@lookThrough Added.NoAccess
        } catch (_: SecurityException) {
            return@lookThrough Added.NoAccess
        }
        val found = findSeries(walked.folder)
        if (found.isEmpty() && walked.whole) return@lookThrough Added.Nothing(walked.folder.countOther())
        dao.save(Root(tree.toString(), walked.folder.name, now()))
        if (found.isEmpty()) Added.Nothing(0, whole = false) else save(found, unhide = true).copy(whole = walked.whole)
    }

    suspend fun addFiles(picked: List<Uri>): Added = lookThrough {
        val items = picked.map { Item(files.nameOf(it) ?: it.lastPathSegment.orEmpty(), it) }
        val comics = items.filter { isComicFile(it.name) }
        if (comics.isEmpty()) return@lookThrough Added.Nothing(items.count { isOtherComicFile(it.name) })
        if (context.contentResolver.persistedUriPermissions.size + comics.size > MOST_KEPT) return@lookThrough Added.TooMany
        val kept = comics.map { item ->
            try {
                context.contentResolver.takePersistableUriPermission(item.ref, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                return@lookThrough Added.NoAccess
            }
            Item(item.name, Doc(item.ref.toString(), files.sizeOf(item.ref)))
        }
        save(findSeries(kept), unhide = true)
    }

    /** A file that another app hands over. Android lends it only for now, so Yomu keeps a copy. Returns its chapter. */
    suspend fun openFile(uri: Uri): Long? = lookThrough {
        val copy = try {
            files.keepCopy(uri, files.nameOf(uri) ?: "Comic") { place, new ->
                // The one that was opened before under this name may be the damaged one that this file is to repair.
                val old = dao.chapterAt(place.toString())
                old == null || old.state == State.BROKEN || old.state == State.GONE || old.state == State.FLAWED && files.isRepairOf(place, new)
            }
        } catch (_: IOException) {
            return@lookThrough null
        }
        val place = copy.place.toString()
        val bytes = files.sizeOf(copy.place)
        if (copy.isNew && dao.chapterAt(place) == null) {
            // It may be in a folder that was picked. Then it is in the library already, and one of it is enough.
            val own = dao.allFiles().firstOrNull { it.kind == Kind.ZIP && it.bytes == bytes && it.state != State.GONE && files.isSame(it.place, copy) }
            if (own != null) {
                files.drop(copy)
                dao.hide(own.seriesId, false)
                return@lookThrough own.id
            }
        }
        save(findSeries(listOf(Item(copy.name, Doc(place, bytes)))), unhide = true)
        val chapter = dao.chapterAt(place) ?: return@lookThrough null
        if (copy.isNew) dao.checkAgain(chapter.id)
        chapter.id
    }

    /** Looks for all files again. New chapters come in by themselves, and files that are gone are marked. */
    suspend fun lookAgain() = withContext(Dispatchers.IO) {
        val allowed = context.contentResolver.persistedUriPermissions.mapTo(HashSet()) { it.uri.toString() }
        val roots = dao.roots()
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
            // First what is gone. If the same chapter was found under another name, it then takes its place.
            db.withTransaction {
                for (file in gone) if (file.state != State.GONE) dao.mark(file.id, file.place, State.GONE)
                for (file in back) dao.mark(file.id, file.place, State.NEW)
            }
            if (found.isNotEmpty()) save(found, unhide = false)
        }
        check()
    }

    private suspend fun <T> lookThrough(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        lookingState.value = 0
        try {
            adding.withLock { block() }
        } finally {
            lookingState.value = null
        }
    }.also { check() }

    /** Everything that is known about the library while files come into it. */
    private class Round(val claims: Map<String, KnownFile>, known: List<KnownFile>, val pickedFolders: Set<String>) {
        val claimed = claims.values.mapTo(HashSet()) { it.id }
        val filesOf = known.groupBy { it.seriesId }
    }

    private class Saved(val home: Series?, val seriesId: Long, val new: Int)

    private suspend fun save(found: List<FoundSeries<Doc>>, unhide: Boolean): Added.Done {
        val everything = found.map { series -> series to series.chapters.map { FoundFile(seriesKey(series.title), it) } }
        val known = markMoved(everything.flatMap { it.second })
        val round = Round(
            whichIsWhich(everything.flatMap { it.second }.distinctBy { it.document }, known), known,
            dao.roots().mapTo(HashSet()) { seriesKey(readSeriesName(it.name)) },
        )
        var new = 0
        var first = 0L
        val placed = HashSet<String>()
        for ((item, all) in everything) {
            val saved = db.withTransaction { saveSeries(item, all.filter { placed.add(it.document) }, round, unhide) }
            if (first == 0L) first = saved?.seriesId ?: round.claims[all.first().document]?.seriesId ?: 0L
            if (saved == null) continue
            new += saved.new

            // Not with the rest, because a storage app can take its time, and nobody could write down a place meanwhile.
            val cover = item.cover
            if (cover != null && (saved.home?.coverOf != 0L || !covers.cover(saved.seriesId).exists())) {
                val done = runCatching { covers.saveCover(saved.seriesId, files.readPicture(cover)) }.getOrDefault(false)
                if (done) dao.coverChanged(saved.seriesId, 0)
            }
        }
        return Added.Done(found.map { it.title }, new, first)
    }

    /**
     * Looks for the old place of files that turn up somewhere new, and marks them as gone there if they are.
     *
     * Someone can rename the folder that was picked, or copy everything to a larger memory card, and pick it again.
     */
    private suspend fun markMoved(found: List<FoundFile>): List<KnownFile> {
        val known = dao.allFiles()
        val documents = known.mapTo(HashSet()) { documentOf(it.place) }
        val strangers = found.filter { it.document !in documents && it.bytes > 0 }.groupBy { it.bytes to it.kind }
        if (strangers.isEmpty()) return known
        val here = found.mapTo(HashSet()) { it.document }
        val gone = known.filter { row ->
            row.state != State.GONE &&
                strangers[row.bytes to row.kind].orEmpty().any { it.chapter.fileName == row.fileName || it.chapter.name.number == row.number } &&
                documentOf(row.place) !in here && !files.isThere(row.place)
        }
        if (gone.isEmpty()) return known
        db.withTransaction { gone.forEach { dao.mark(it.id, it.place, State.GONE) } }
        return dao.allFiles()
    }

    private suspend fun saveSeries(item: FoundSeries<Doc>, all: List<FoundFile>, round: Round, unhide: Boolean): Saved? {
        val old = homeOf(item, all, round)
        // What works already in another series stays there, and doesn't come in a second time.
        val (elsewhere, files) = all.partition { file -> round.claims[file.document].let { it != null && it.seriesId != old?.id && it.state != State.GONE } }
        if (unhide) elsewhere.mapNotNull { round.claims[it.document]?.takeIf { row -> row.hidden }?.seriesId }.distinct().forEach { dao.hide(it, false) }
        if (files.isEmpty() && old == null) return null
        val id = old?.id ?: dao.insert(Series(key = seriesKey(item.title), title = item.title, addedAt = now()))
        val key = old?.key ?: seriesKey(item.title)
        if (old?.hidden == true && unhide) dao.hide(id, false)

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
                else if (there.id !in round.claimed && (there.state == State.GONE || there.state == State.BROKEN)) tryKey to there
                else null
            }
        }

        val left = HashSet<Long>()
        for (file in files) {
            val claim = round.claims[file.document] ?: continue
            val here = byId[claim.id]
            if (here != null) {
                here.at(file.chapter).let { if (it != here) change(it) }
                continue
            }
            // It was in another series before. What was read of it comes along.
            val was = dao.chapter(claim.id) ?: continue
            val (newKey, there) = placeFor(file)
            if (there != null) {
                change(there.at(file.chapter))
                dao.deleteChapter(was.id)
            } else {
                change(was.copy(seriesId = id, key = newKey, position = Int.MAX_VALUE).at(file.chapter))
            }
            left += was.seriesId
            val read = dao.series(was.seriesId)?.let { dao.progress(it.key, was.key) }
            if (read != null && dao.progress(key, newKey) == null) dao.save(read.copy(seriesKey = key, chapterKey = newKey))
        }

        val new = ArrayList<Chapter>()
        for (file in files) {
            if (file.document in round.claims) continue
            val name = file.chapter.name
            val (newKey, there) = placeFor(file)
            if (there != null) {
                change(there.at(file.chapter))
                continue
            }
            // The same file a second time, such as a copy on another card. One that someone wants to open now always comes in.
            if (file.bytes > 0 && !file.isCopy && byKey.values.any { it.state != State.GONE && it.fileName == file.chapter.fileName && it.bytes == file.bytes && it.kind == file.kind && it.volume == name.volume }) continue
            val row = Chapter(
                seriesId = id, key = newKey, position = Int.MAX_VALUE, volume = name.volume, number = name.number, title = name.title,
                fileName = file.chapter.fileName, kind = file.kind, place = file.chapter.ref.uri, bytes = file.bytes, addedAt = now(),
            )
            byKey[newKey] = row
            new += row
        }
        if (changed.isNotEmpty()) dao.update(changed.values.toList())
        if (new.isNotEmpty()) dao.insert(new)
        for (other in left) if (dao.deleteIfEmpty(other) > 0) covers.forget(other)
        putInOrder(id)
        return Saved(old, id, new.size)
    }

    /** The series that these files belong to, or null if it is a new one. */
    private suspend fun homeOf(item: FoundSeries<Doc>, files: List<FoundFile>, round: Round): Series? {
        val key = seriesKey(item.title)
        dao.seriesByKey(key)?.let { return it }
        val known = files.mapNotNull { round.claims[it.document] }
        val (id, mine) = known.groupBy { it.seriesId }.maxByOrNull { it.value.size } ?: return null
        val series = dao.series(id) ?: return null
        val all = round.filesOf.getValue(id)
        val ids = mine.mapTo(HashSet()) { it.id }
        fun KnownFile.works() = state != State.GONE && !isCopy
        // Some of it is somewhere else, or went to another series in this round.
        val isSplit = all.any { it.id !in ids && (it.works() || it.id in round.claimed) }
        if (mine.all { it.state == State.GONE }) {
            // Its folder has a new name. Half of its chapters have to be here, or be all there is here: one file that was moved isn't the series.
            val before = all.count { !it.isCopy }
            if (isSplit || mine.size * 2 <= before && mine.size * 2 <= files.size) return null
        } else {
            if (known.any { it.seriesId != id }) return null
            // The same files in the same place. The title only changes with what else is in the picked folder, so the old one stays,
            // unless it was only the name of that folder.
            if (isSplit || series.key !in round.pickedFolders || key in round.pickedFolders) return series
        }
        dao.moveProgress(series.key, key)
        dao.rename(id, key, item.title)
        return dao.series(id)
    }

    /** This chapter with the file that was found for it. The key stays, because what was read hangs on it. */
    private fun Chapter.at(found: FoundChapter<Doc>): Chapter {
        val file = found.ref
        val sameFile = documentOf(place) == documentOf(file.uri)
        val name = found.name
        val moved = if (sameFile && fileName == found.fileName) copy(place = file.uri, bytes = file.bytes, volume = volume ?: name.volume)
        else copy(place = file.uri, bytes = file.bytes, fileName = found.fileName, kind = kindOf(found), volume = name.volume, number = name.number, title = name.title)
        // The same file with another size is another file.
        return if (sameFile && bytes == file.bytes && state != State.GONE) moved else moved.copy(state = State.NEW, notes = "", tries = 0)
    }

    private suspend fun putInOrder(seriesId: Long) {
        val rows = dao.chapters(seriesId)
        val sorted = inOrder(rows.map { FoundChapter(ChapterName(null, it.volume, it.number, it.title), it.fileName, it, it.kind == Kind.FOLDER) }).map { it.ref }
        val moved = sorted.mapIndexedNotNull { i, chapter -> if (chapter.position == i) null else chapter.copy(position = i) }
        if (moved.isNotEmpty()) dao.update(moved)
    }

    suspend fun remove(seriesId: Long) = dao.hide(seriesId, true)
    suspend fun putBack(seriesId: Long) {
        dao.hide(seriesId, false)
        check()
    }

    suspend fun forgetFolder(root: Root) {
        dao.forgetRoot(root.uri)
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(root.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        dao.markUnder(root.uri + "/document/")
        // Its files may also be in another folder that was picked.
        lookAgain()
    }

    // Checking

    private val checking = Mutex()
    private val quiet = Executors.newFixedThreadPool(2) { work ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            work.run()
        }, "check")
    }.asCoroutineDispatcher()

    /** Looks at every page of every chapter that wasn't looked at yet, quietly, two chapters at a time. */
    fun check() {
        scope.launch {
            if (!checking.tryLock()) {
                askedAgain = true
                return@launch
            }
            try {
                do {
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
                } while (askedAgain)
            } finally {
                checking.unlock()
            }
        }
    }

    @Volatile private var askedAgain = false
    private val learning = Mutex()

    private suspend fun checkNow(chapter: Chapter) {
        var notes = emptyList<PageNote>()
        // The app ended three times while it looked at this one. Most likely Android's own decoder did it, so go without.
        val careful = chapter.tries >= 3
        dao.trying(chapter.id)
        val state = try {
            openWhole(chapter).use { opened ->
                notes = opened.check(::canShow) { bytes, size -> careful || canDecode(bytes, size) }
                if (!careful) learn(chapter, notes, opened)
            }
            if (notes.all { it.trouble == null }) State.READY else if (notes.all { it.size == null }) State.BROKEN else State.FLAWED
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
        else dao.checked(chapter.id, chapter.place, chapter.bytes, state, notes.size, PageNotes.write(notes))
    }

    /** A folder on a server can still be loading, and half of its pages would look like a whole chapter. */
    private suspend fun openWhole(chapter: Chapter): OpenChapter {
        repeat(4) {
            val opened = files.open(chapter)
            if (opened.whole) return opened
            opened.close()
            delay(1000)
        }
        throw IOException("${chapter.fileName} is still loading")
    }

    /** The first chapter that is looked at says how to read the series. */
    private suspend fun learn(chapter: Chapter, notes: List<PageNote>, opened: OpenChapter) = learning.withLock {
        shapeSeen(chapter.seriesId, notes, opened.info)
        val series = dao.series(chapter.seriesId) ?: return@withLock
        // The first chapter has the cover. Another one only stands in until that one was looked at.
        val better = series.coverOf != 0L && series.coverOf != chapter.id && dao.firstChapter(series.id) == chapter.id
        if (series.cover == 0 || better || !covers.cover(series.id).exists()) {
            val page = opened.slots.filterIndexed { i, _ -> notes[i].size != null }.firstNotNullOfOrNull { (it as? Slot.File)?.file } ?: return@withLock
            val saved = runCatching { covers.saveCover(series.id, page.read()) }.getOrDefault(false)
            if (saved) dao.coverChanged(series.id, chapter.id)
        }
    }

    /** Strip or pages, and in which direction. Also from the reader, which may open a chapter before it was checked. */
    suspend fun shapeSeen(seriesId: Long, notes: List<PageNote>, info: ComicInfo?) {
        val sizes = notes.mapNotNull { it.size }
        if (sizes.isNotEmpty()) dao.guessShape(seriesId, if (info?.strip == true) Shape.STRIP else shapeOf(sizes), info?.rightToLeft == true)
    }

    suspend fun chooseShape(seriesId: Long, shape: Shape) = dao.chooseShape(seriesId, shape)
    suspend fun chooseDirection(seriesId: Long, rightToLeft: Boolean) = dao.chooseDirection(seriesId, rightToLeft)

    suspend fun lookAt(chapterId: Long) {
        dao.checkAgain(chapterId)
        check()
    }

    // Reading

    suspend fun opened(seriesId: Long) = dao.opened(seriesId, now())

    suspend fun progress(series: Series, chapter: Chapter): Progress? = dao.progress(series.key, chapter.key)

    /** A chapter that was finished stays finished, also when someone looks into it again. */
    suspend fun keepPlace(series: Series, chapter: Chapter, page: Int, inPage: Double, part: Double, finished: Boolean) {
        // Its file may have been moved to another series in the meantime.
        val key = dao.chapter(chapter.id)?.let { row -> dao.series(row.seriesId)?.let { it.key to row.key } } ?: (series.key to chapter.key)
        val before = dao.progress(key.first, key.second)
        dao.save(Progress(key.first, key.second, page, inPage, part, finished || before?.finished == true, now()))
    }

    suspend fun setRead(series: Series, chapters: List<Chapter>, read: Boolean) {
        if (read) dao.save(chapters.map { Progress(series.key, it.key, 0, 0.0, 1.0, finished = true, at = now()) })
        // In parts, because up to Android 11 a query can't take more than 999 values.
        else chapters.chunked(500).forEach { some -> dao.forgetProgress(series.key, some.map { it.key }) }
    }

    private companion object {
        /** Android keeps this many files open for one app, and drops the oldest without a word. */
        val MOST_KEPT = if (Build.VERSION.SDK_INT >= 30) 500 else 120
    }
}

private fun keyOf(name: ChapterName, fileName: String): String = when {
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

/** "Chapter 44", "Volume 3", or its name if it has no number. */
fun Chapter.label(): String = when {
    number != null -> "Chapter $number"
    volume != null -> "Volume $volume"
    else -> title ?: fileName.withoutComicEnding()
}

/** "Chapter 44" in the middle of a sentence. */
fun Chapter.lowLabel(): String = if (number != null || volume != null) label().replaceFirstChar { it.lowercase() } else label()

/** "44. The wrong address", or as much of it as there is. */
fun Chapter.fullTitle(): String = when {
    title == null -> label()
    number != null -> "$number. $title"
    volume != null -> "Volume $volume. $title"
    else -> title
}
