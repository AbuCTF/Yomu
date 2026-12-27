package io.github.abuctf.yomu.search

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import yomu.engine.Net
import yomu.source.ChapterList
import yomu.source.PageRef
import yomu.source.Series
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.catalog.Catalog
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Wanted
import yomu.sources.open.PARTNERS

/**
 * The lists of the partners' comics, and what keeps them up to date.
 *
 * Each site is asked for one page after the other, with a pause between them, and only while somebody has Yomu open and isn't reading. That is no more
 * than somebody asks for who leafs through its list, and the site's own limits hold on top of it. On a connection that costs something only the first
 * pages come, unless [getAll] was tapped.
 *
 * @param catalog made only when it is needed, and not on the main thread
 */
class PartnerLists(private val catalog: () -> Catalog, private val scope: CoroutineScope, private val isSeen: Flow<Boolean>, private val isReading: Flow<Boolean>, private val net: () -> StateFlow<Net>, private val pauses: Pauses = Pauses()) {
    /** In milliseconds. [watched] is while somebody looks at the lists, and waits for them. */
    data class Pauses(val usual: Long = 3_000, val watched: Long = 1_500, val idle: Long = 30 * 60_000, val failed: Long = 60_000, val refused: Long = 15 * 60_000, val longest: Long = 2 * 60 * 60_000)

    private val _state = MutableStateFlow<Catalog.State?>(null)

    /** Null until what is on the phone was read, and that begins with [open]. */
    val state: StateFlow<Catalog.State?> = _state
    private val _trouble = MutableStateFlow<Map<String, Exception>>(emptyMap())

    /** Why the last page of a site didn't come, by its id. */
    val trouble: StateFlow<Map<String, Exception>> = _trouble
    private val _wantsAll = MutableStateFlow(false)

    /** Somebody wants all of it, whatever the connection costs. Until Yomu is closed. */
    val wantsAll: StateFlow<Boolean> = _wantsAll
    private val made by lazy(catalog)
    private val isOpen = AtomicBoolean()
    private val hasBegun = AtomicBoolean()
    private val watchers = AtomicInteger()
    private val again = MutableStateFlow(0)

    /** What the screen has shown of them last, by what was wanted. Somebody who comes back from a comic finds it as it was, in the first frame. */
    internal val walls = object : LinkedHashMap<Wanted, Wall>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Wanted, Wall>) = size > 4
    }

    /** Reads what is on the phone, and asks nobody. Only the first time does anything. */
    fun open() {
        if (!isOpen.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            made.open()
            made.state.collect { _state.value = it }
        }
    }

    /** The same, and from there on it asks the sites for what is missing. */
    fun begin() {
        open()
        if (!hasBegun.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) { for (id in made.ids) launch { keep(id) } }
    }

    /** Somebody looks at the lists from now on, until what comes back is called. */
    fun watch(): () -> Unit {
        begin()
        watchers.incrementAndGet()
        return { watchers.decrementAndGet() }
    }

    fun getAll() {
        _wantsAll.value = true
    }

    /** Somebody doesn't want to wait until a site is asked once more by itself. */
    fun again() = again.update { it + 1 }

    /** What a site says about one comic is more than what its list says. Of one that no partner has there is nothing to learn. */
    fun learn(key: SeriesKey, series: Series?, chapters: ChapterList?) {
        if (key.source in PARTNERS) scope.launch(Dispatchers.IO) { if (key.source in made.ids) made.learn(key, series, chapters) }
    }

    /** Only for something out of [state]. */
    fun cover(entry: Entry): PageRef? = made.coverOf(entry)

    private suspend fun keep(id: String) {
        var failures = 0
        while (true) {
            combine(isSeen, isReading, net()) { seen, reads, net -> seen && !reads && net.online }.first { it }
            val sparing = isSparing()
            if (!made.isDue(id, sparing)) {
                withTimeoutOrNull(pauses.idle) { combine(net(), _wantsAll) { _, _ -> isSparing() }.first { it != sparing } }
                continue
            }
            try {
                made.step(id, sparing)
                failures = 0
                _trouble.update { it - id }
                delay(if (watchers.get() > 0) pauses.watched else pauses.usual)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Also if its page is another one than Yomu knows. Everything else goes on without the list.
                rest(id, e, longer(if (e is IOException) pauses.failed else pauses.refused, failures++))
            }
        }
    }

    private fun isSparing() = net().value.metered && !_wantsAll.value

    /** Three times as long after each time that nothing came. */
    private fun longer(pause: Long, failures: Int): Long {
        var long = pause
        repeat(failures.coerceAtMost(8)) { long = (long * 3).coerceAtMost(pauses.longest) }
        return long
    }

    /** A site that has said for how long it wants to be left alone is left alone for so long, whatever is tapped. One that couldn't be reached is asked again as soon as there is another connection. */
    private suspend fun rest(id: String, why: Exception, pause: Long) {
        val (before, tapped) = net().value to again.value
        _trouble.update { it + (id to why) }
        delay((why as? SourceException)?.retryAfterMs ?: 0)
        withTimeoutOrNull(pause) { combine(net(), again) { now, taps -> taps != tapped || why is IOException && now != before }.first { it } }
    }
}
