package io.github.abuctf.yomu.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.DocumentsContract
import io.github.abuctf.yomu.reader.canShow
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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
import yomu.comic.readChapterName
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
            files.keepCopy(uri, files.nameOf(uri) ?: "Comic") { place ->
                // The one that was opened before under this name may be the damaged one that this file is to repair.
                val old = dao.chapterAt(place.toString())
                old == null || old.state == State.FLAWED || old.state == State.BROKEN || old.state == State.GONE
            }
        } catch (_: IOException) {
            return@lookThrough null
        }
        val place = copy.place.toString()
        save(findSeries(listOf(Item(copy.name, Doc(place, files.sizeOf(copy.place))))), unhide = true)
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
            } catch (_: Exception) {
                // A memory card that is out. Nothing is forgotten because of it.
                continue
            }
            val series = findSeries(walked.folder)
            found += series
            if (!walked.whole) continue
            val there = series.flatMapTo(HashSet()) { one -> one.chapters.map { it.ref.uri } }
            gone += inside.filter { it.place !in there }
        }
        for (file in known) if (roots.none { file.place.startsWith(it.uri + "/document/") }) {
            if (!files.isThere(file.place)) gone += file else if (file.state == State.GONE) back += file
        }

        adding.withLock {
            // First what is gone. If the same chapter was found under another name, it then takes its place.
            for (file in gone) if (file.state != State.GONE) dao.mark(file.id, file.place, State.GONE)
            for (file in back) dao.mark(file.id, file.place, State.NEW)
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

    private suspend fun save(found: List<FoundSeries<Doc>>, unhide: Boolean): Added.Done {
        var new = 0
        var first = 0L
        val known = dao.allFiles()
        val everywhere = known.groupBy { documentOf(it.place) }
        val lost = known.groupByTo(HashMap()) { it.seriesId }.filterValues { files -> files.all { it.state == State.GONE } }
        val placed = HashSet<String>()
        for (item in found) {
            val key = seriesKey(item.title)
            val old = dao.seriesByKey(key) ?: renamed(item, lost)
            // What is in the library already under another title stays there, and doesn't come in a second time.
            val chapters = item.chapters.filter { chapter ->
                val document = documentOf(chapter.ref.uri)
                document !in placed && everywhere[document].orEmpty().none { it.seriesId != old?.id && !it.hidden && it.state != State.GONE }
            }
            if (chapters.isEmpty() && old == null) {
                if (first == 0L) first = everywhere[documentOf(item.chapters.first().ref.uri)]?.firstOrNull { !it.hidden }?.seriesId ?: 0L
                continue
            }
            val id = old?.id ?: dao.insert(Series(key = key, title = item.title, addedAt = now()))
            if (first == 0L) first = id
            if (old?.hidden == true && unhide) dao.hide(id, false)

            val byKey = dao.chapters(id).associateByTo(LinkedHashMap()) { it.key }
            val byDocument = byKey.values.associateByTo(HashMap()) { documentOf(it.place) }
            val changed = LinkedHashMap<Long, Chapter>()
            fun change(chapter: Chapter) {
                changed[chapter.id] = chapter
                byKey[chapter.key] = chapter
                byDocument[documentOf(chapter.place)] = chapter
            }
            for (chapter in chapters) {
                val file = chapter.ref
                placed += documentOf(file.uri)
                val same = byDocument[documentOf(file.uri)]
                if (same != null) {
                    // The same file with another size is another file.
                    if (same.bytes != file.bytes || same.state == State.GONE) change(same.copy(place = file.uri, bytes = file.bytes, state = State.NEW))
                    continue
                }
                fun Chapter.now() = copy(place = file.uri, bytes = file.bytes, fileName = chapter.fileName, kind = kindOf(chapter), state = State.NEW, notes = "")
                val moved = byKey.values.firstOrNull { it.state == State.GONE && it.fileName == chapter.fileName && it.bytes == file.bytes && file.bytes > 0 }
                if (moved != null) {
                    change(moved.now())
                    continue
                }
                // Several files can have the same number. All are kept, the others under their own names.
                val chapterKey = keyOf(chapter.name, chapter.fileName)
                val ownKey = "$chapterKey ${chapter.fileName.lowercase()}"
                for (tryKey in sequenceOf(chapterKey, ownKey) + generateSequence(2) { it + 1 }.map { "$ownKey $it" }) {
                    val there = byKey[tryKey]
                    if (there == null) {
                        val row = Chapter(
                            seriesId = id, key = tryKey, position = Int.MAX_VALUE, volume = chapter.name.volume, number = chapter.name.number,
                            title = chapter.name.title, fileName = chapter.fileName, kind = kindOf(chapter), place = file.uri, bytes = file.bytes, addedAt = now(),
                        )
                        val saved = row.copy(id = dao.insert(row))
                        byKey[tryKey] = saved
                        byDocument[documentOf(file.uri)] = saved
                        new++
                    } else if (there.state == State.GONE || there.state == State.BROKEN) {
                        change(there.now())
                    } else {
                        continue
                    }
                    break
                }
            }
            if (changed.isNotEmpty()) dao.update(changed.values.toList())
            putInOrder(id)

            val cover = item.cover
            if (cover != null && (old?.coverOf != 0L || !covers.cover(id).exists())) {
                val saved = runCatching { covers.saveCover(id, files.readPicture(cover)) }.getOrDefault(false)
                if (saved) dao.coverChanged(id, 0)
            }
        }
        return Added.Done(found.map { it.title }, new, first)
    }

    /** A series whose files are all gone, while the same files turned up under another title: its folder has a new name. */
    private suspend fun renamed(item: FoundSeries<Doc>, lost: Map<Long, List<KnownFile>>): Series? {
        val files = item.chapters.mapTo(HashSet()) { it.fileName to it.ref.bytes }
        val (id, before) = lost.entries.maxByOrNull { (_, chapters) -> chapters.count { (it.fileName to it.bytes) in files } } ?: return null
        // More than half of them, or a single file with a common name and no size could take over a stranger's place.
        if (before.count { it.bytes > 0 && (it.fileName to it.bytes) in files } * 2 <= before.size) return null
        val series = dao.series(id) ?: return null
        // Taken by another title in the same round.
        if (dao.chapters(id).any { it.state != State.GONE }) return null
        val key = seriesKey(item.title)
        dao.moveProgress(series.key, key)
        dao.rename(id, key, item.title)
        return dao.series(id)
    }

    /** The same document has another address in each folder that was picked. This one stays the same. */
    private fun documentOf(place: String): String {
        val uri = Uri.parse(place)
        val id = if (uri.scheme == "content") runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() else null
        return if (id == null) place else "${uri.authority} $id"
    }

    private fun kindOf(chapter: FoundChapter<Doc>) = if (chapter.isFolder) Kind.FOLDER else Kind.ZIP

    private suspend fun putInOrder(seriesId: Long) {
        val rows = dao.chapters(seriesId)
        val sorted = inOrder(rows.map { FoundChapter(ChapterName(null, it.volume, it.number, it.title), it.fileName, it, it.kind == Kind.FOLDER) }).map { it.ref }
        val moved = sorted.mapIndexedNotNull { i, chapter -> if (chapter.position == i) null else chapter.copy(position = i) }
        if (moved.isNotEmpty()) dao.update(moved)
    }

    suspend fun remove(seriesId: Long) = dao.hide(seriesId, true)
    suspend fun putBack(seriesId: Long) = dao.hide(seriesId, false)

    suspend fun forgetFolder(root: Root) {
        dao.forgetRoot(root.uri)
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(root.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        for (file in dao.allFiles()) if (file.place.startsWith(root.uri + "/document/")) dao.mark(file.id, file.place, State.GONE)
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
        val state = try {
            files.open(chapter).use { opened ->
                notes = opened.check(::canShow, ::canDecode)
                learn(chapter, notes, opened)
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
            State.BROKEN
        }
        // Without this line the same chapter would come again and again. So whatever happens above ends here.
        if (state == State.GONE) dao.mark(chapter.id, chapter.place, state) else dao.checked(chapter.id, chapter.place, state, notes.size, PageNotes.write(notes))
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
        val before = dao.progress(series.key, chapter.key)
        dao.save(Progress(series.key, chapter.key, page, inPage, part, finished || before?.finished == true, now()))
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
