package io.github.abuctf.yomu

import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.downloads.Choice
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Offer
import yomu.source.ChapterKey

/** What the sheet does if somebody takes all chapters, the next few or some of them. Returns the id of the series. */
suspend fun Downloads.take(offer: Offer, keep: Keep, newToo: Boolean, picked: Set<ChapterKey> = emptySet(), ahead: Int = 20): Long {
    val away = offer.list.chapters.map { it.key }.filter { it !in offer.here }
    val some = when (keep) {
        Keep.ALL -> away
        Keep.NEXT -> away.take(ahead)
        Keep.PICKED -> away.filter { it in picked }
    }
    return begin(offer, some.toSet(), Choice(keep, newToo, some.size.coerceAtLeast(1))).series
}
