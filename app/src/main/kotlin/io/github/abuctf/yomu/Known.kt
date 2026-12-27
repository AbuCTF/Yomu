package io.github.abuctf.yomu

import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.DownloadDao
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.ReadingList
import io.github.abuctf.yomu.data.Root
import io.github.abuctf.yomu.data.SeriesRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withTimeoutOrNull
import yomu.source.SeriesKey
import yomu.sources.catalog.Own
import yomu.sources.shelf.Shelf
import yomu.sources.shelf.ShelfItem

/**
 * What the screens show, kept from one screen to the next. So each of them begins with all of it, in its first frame.
 *
 * Null is "not known yet", and that is something else than "nothing". A screen that doesn't know yet leaves the place empty.
 */
class Known(own: Library, downloads: DownloadDao, shelf: () -> Shelf, isSeen: StateFlow<Boolean>, private val isReading: StateFlow<Boolean>, private val scope: CoroutineScope) {
    /** Kept up to date while the app is in sight or somebody reads it. After that the last value stays. */
    private val whileSeen = SharingStarted { readers -> combine(readers, isSeen) { count, seen -> if (count > 0 || seen) SharingCommand.START else SharingCommand.STOP }.distinctUntilChanged() }
    private fun <T : Any> Flow<T>.known(): StateFlow<T?> = map<T, T?> { it }.stateIn(scope, whileSeen, null)

    /**
     * Each page that is turned is written down, and for each of them every chapter of the library would be counted again. Nobody sees
     * that from inside a chapter, so until it is closed this only looks now and then.
     */
    private fun <T> Flow<T>.seldom(): Flow<T> = transform {
        emit(it)
        if (isReading.value) withTimeoutOrNull(15_000) { isReading.first { reads -> !reads } }
    }

    /** Everything in the library, with the chapter to go on with for each of them, by the id of the series. Both at once, because the first frame needs both. */
    val library: StateFlow<Pair<List<SeriesRow>, Map<Long, ChapterRow>>?> = combine(own.shelf.seldom(), own.nexts.seldom(), ::Pair).known()

    /** The same without the chapters. */
    val comics: StateFlow<List<SeriesRow>?> = library.map { it?.first }.stateIn(scope, whileSeen, null)
    val origins: StateFlow<List<Origin>?> = downloads.originsFlow().known()

    /** Somebody's own reading lists. */
    val lists: StateFlow<List<ReadingList>?> = own.lists.known()

    /** Where all of them are from, and what they are called. The two above are new with every page that somebody reads, and this one is only new when it is something else. */
    val owned: StateFlow<Own?> = combine(origins.filterNotNull(), comics.filterNotNull()) { from, rows -> from.mapTo(HashSet()) { SeriesKey(it.source, it.series) } to rows.mapTo(HashSet()) { it.series.title } }
        .distinctUntilChanged().map { (keys, titles) -> Own(keys, titles) }.flowOn(Dispatchers.Default).known()

    /** The folders that Yomu may not look into anymore. */
    val lost: StateFlow<List<Root>?> = own.lost.known()

    /** See [Library.placesWait]. */
    val placesWait: StateFlow<Boolean?> = own.placesWait.known()

    /** The comics that Yomu knows from the start. */
    val free: StateFlow<List<ShelfItem>?> = flow { emitAll(shelf().items) }.flowOn(Dispatchers.IO).known()
}
