package io.github.abuctf.yomu

import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.DownloadDao
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Origin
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import yomu.sources.shelf.Shelf
import yomu.sources.shelf.ShelfItem

/**
 * What the screens show, kept from one screen to the next. So each of them begins with all of it, in its first frame.
 *
 * Null is "not known yet", and that is something else than "nothing". A screen that doesn't know yet leaves the place empty.
 */
class Known(own: Library, downloads: DownloadDao, shelf: () -> Shelf, isSeen: StateFlow<Boolean>, private val scope: CoroutineScope) {
    /** Kept up to date while the app is in sight or somebody reads it. After that the last value stays. */
    private val whileSeen = SharingStarted { readers -> combine(readers, isSeen) { count, seen -> if (count > 0 || seen) SharingCommand.START else SharingCommand.STOP }.distinctUntilChanged() }
    private fun <T : Any> Flow<T>.known(): StateFlow<T?> = map<T, T?> { it }.stateIn(scope, whileSeen, null)

    /** Everything that is in the library. */
    val comics: StateFlow<List<SeriesRow>?> = own.shelf.known()

    /** The same with the chapter to go on with for each of them, by the id of the series. Both at once, because the first frame needs both. */
    val library: StateFlow<Pair<List<SeriesRow>, Map<Long, ChapterRow>>?> = combine(own.shelf, own.nexts, ::Pair).known()
    val origins: StateFlow<List<Origin>?> = downloads.originsFlow().known()

    /** The comics that Yomu knows from the start. */
    val free: StateFlow<List<ShelfItem>?> = flow { emitAll(shelf().items) }.flowOn(Dispatchers.IO).known()
}
