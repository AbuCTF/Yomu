package io.github.abuctf.yomu.downloads

import kotlin.math.abs
import yomu.engine.Net
import yomu.engine.State
import yomu.engine.Status
import yomu.engine.Why
import yomu.source.ChapterKey

/** How it stands with the whole line. */
enum class Stand {
    /** Nothing is in it. */
    DONE,

    /** Pages arrive. */
    GOING,

    /** Nothing has come for a while, and nobody knows why: "5 of 8 pages, slow right now". */
    SLOW,

    /** What it was waiting for is there again, but no page has come yet: "5 of 8 pages, starting again". */
    AGAIN,

    /** Each chapter says for what. */
    WAITING,
}

/**
 * What screens, notes and the widget show. The downloader tries again and again on a bad line, and nobody can read words that change with every try.
 *
 * [all] is the same as [Downloads.status], except that short gaps and tries that lead to nothing don't show. [now] is the chapter that
 * arrives, or that will be the first one to go on. [left] and [allLeft] are how many milliseconds it and the whole line still take, or null if
 * nobody can say. They are rounded for [timeWords].
 */
data class Calm(val all: Map<ChapterKey, Status>, val going: Stand, val now: Status?, val left: Long? = null, val allLeft: Long? = null)

/** What the downloader and the phone say at one moment. */
internal class Heard(
    val all: Map<ChapterKey, Status>, val net: Net,
    /** When the last byte came. */
    val lastByteAt: Long,
    /** When somebody has asked it to try again. */
    val tappedAt: Long,
    /** Milliseconds since the phone started, as all other times here. Only [wall] is the time of day. */
    val now: Long, val wall: Long,
    val bytesPerSecond: Long = 0, val bytesLeft: Long = 0,
)

/** What is [shown] at one moment, and what the next one has to know of it. */
internal class Moment(
    val shown: Calm,
    /** Look again at this time, even if nothing is heard until then. */
    val again: Long?,
    val heard: Heard, val seen: Map<ChapterKey, Seen>, val since: Long, val isMoving: Boolean, val backAt: Long?, val arrivals: Int,
)

/** What the downloader says about a chapter, and since when. */
internal data class Seen(val why: Why?, val isTried: Boolean, val at: Long)

/** A gap that is shorter than this doesn't show. */
private const val GAP = 4000L

/** After so long without a byte it is slow. */
private const val QUIET = 10_000L

/** So long a line has to be back before anybody hears of it. */
private const val BACK = 2000L

/** Nothing comes before somebody has done something, so there is nothing to wait for. */
private val AT_ONCE = setOf(Why.PAUSED, Why.DISK_FULL, Why.SIGN_IN, Why.SOURCE_MISSING)

/** These end when the phone has another line. */
private val OF_THE_LINE = setOf(Why.NO_CONNECTION, Why.NEEDS_WIFI, Why.SERVER_NOT_REACHABLE)

/** Their words name the time when it goes on. The others try again every few seconds, and nobody needs to know. */
private val WITH_A_TIME = setOf(Why.SERVER_BUSY, Why.LINE_TOO_BAD, Why.PAGE_REFUSED)

private val turn = compareBy<Status>({ it.lane }, { it.place })

/** What to show after [before], now that this was [heard]. Without a [before] that is what the downloader says. */
internal fun calm(before: Moment?, heard: Heard): Moment {
    val now = heard.now
    val open = heard.all.filterValues { it.state == State.WANTED || it.toFix > 0 }
    val seen = open.mapValues { (key, status) ->
        val why = status.why.takeIf { !status.active }
        before?.seen?.get(key)?.takeIf { it.why == why && it.isTried == status.active } ?: Seen(why, status.active, now)
    }
    if (open.isEmpty()) return Moment(Calm(heard.all, Stand.DONE, null), null, heard, seen, now, isMoving = false, backAt = null, arrivals = 0)
    val tried = open.values.filter { it.active }.sortedWith(turn)
    // Pause and "Go on" show at once, and so does the first chapter that comes into an empty line.
    val isPaused = seen.values.any { it.why == Why.PAUSED }
    if (before == null || before.shown.going == Stand.DONE || isPaused != before.seen.values.any { it.why == Why.PAUSED }) {
        val first = tried.firstOrNull() ?: open.values.minWith(turn)
        val going = if (tried.isEmpty() && first.why != null) Stand.WAITING else Stand.GOING
        return moment(heard, seen, first.label.key, going, now, isMoving = tried.isNotEmpty(), backAt = null, arrivals = 0, before = null) { _, status -> status }
    }

    val was = before.shown
    val arrived = heard.all.filter { (key, status) -> before.heard.all[key]?.let { status.isFurtherThan(it) } == true }.keys
    val backAt = if (heard.net == before.heard.net) before.backAt else now.takeIf { heard.net.isBetterThan(before.heard.net) }
    /** Its reason has lasted. Where nothing was going there is no gap to wait for. */
    fun isStuck(key: ChapterKey) = seen.getValue(key).let { it.why != null && (it.why in AT_ONCE || !before.isMoving || now - it.at >= GAP) }

    var current = was.now?.label?.key?.takeIf { it in open }
    var going = was.going
    var since = before.since
    var isMoving = before.isMoving
    fun becomes(what: Stand, with: ChapterKey?) {
        if (what != going || what == Stand.GOING) since = now
        going = what
        isMoving = what != Stand.WAITING
        current = with ?: current ?: open.values.minWith(turn).label.key
    }

    if (arrived.isNotEmpty()) {
        val next = tried.firstOrNull { it.label.key in arrived } ?: tried.firstOrNull() ?: current?.let(open::get)?.takeIf { was.all[it.label.key]?.why == null }
            ?: open.values.filter { it.why == null }.minWithOrNull(turn)
        becomes(if (next == null) Stand.WAITING else Stand.GOING, next?.label?.key)
    } else if (was.going == Stand.WAITING) {
        // Not one that is only tried again: somebody has just asked for it, or its source has nothing to do with the trouble.
        val other = tried.firstOrNull { was.all[it.label.key]?.why == null }
        val isLineBack = backAt != null && now - backAt >= BACK && seen.any { (key, it) -> it.why == null && was.all[key]?.why in OF_THE_LINE }
        val isTime = was.now?.let { it.why in WITH_A_TIME && it.until != null && heard.wall >= it.until!! } == true
        if (other != null) becomes(Stand.GOING, other.label.key)
        else if (isLineBack || isTime || heard.tappedAt >= before.since && heard.tappedAt > 0) becomes(Stand.AGAIN, tried.firstOrNull()?.label?.key)
        else becomes(Stand.WAITING, current)
    } else {
        val at = current
        if (at == null || isStuck(at)) {
            val next = tried.firstOrNull() ?: if (at == null) open.values.filter { it.why == null }.minWithOrNull(turn) else null
            becomes(if (next == null) Stand.WAITING else if (at == null) was.going else Stand.GOING, next?.label?.key)
        } else if (seen.getValue(at).let { it.why == null && !it.isTried }) tried.firstOrNull()?.let { current = it.label.key }
        if (tried.isNotEmpty()) isMoving = true
    }
    if ((going == Stand.GOING || going == Stand.AGAIN) && isMoving && !open.getValue(current!!).isBeingChecked && now - maxOf(heard.lastByteAt, since) >= QUIET) going = Stand.SLOW

    val hasBegunAgain = going == Stand.AGAIN && was.going != Stand.AGAIN || heard.tappedAt > 0 && now - heard.tappedAt < GAP
    val alive = arrived.mapTo(HashSet()) { it.source }
    val arrivals = if (going != Stand.GOING) 0 else (if (was.going == Stand.GOING) before.arrivals else 0) + arrived.sumOf { key -> (heard.all.getValue(key).done - (before.heard.all[key]?.done ?: 0)).coerceAtLeast(1) }
    return moment(heard, seen, current!!, going, since, isMoving, backAt.takeIf { going == Stand.WAITING }, arrivals, before) { key, status ->
        val old = was.all[key]
        val new = seen.getValue(key)
        val lasts = now - new.at >= GAP
        val why = when {
            old == null || key !in before.seen -> new.why
            new.why in AT_ONCE || old.why in AT_ONCE -> new.why
            new.why != null -> if (lasts || old.why == null && !before.isMoving) new.why else old.why
            // The downloader only tries it, or has just stopped naming a reason.
            hasBegunAgain || status.label.source in alive || !new.isTried && lasts -> null
            else -> old.why
        }
        if (!status.active && why == status.why) status else status.copy(active = false, why = why, until = if (why == new.why) status.until else old?.until)
    }
}

private fun moment(
    heard: Heard, seen: Map<ChapterKey, Seen>, current: ChapterKey, going: Stand, since: Long, isMoving: Boolean, backAt: Long?, arrivals: Int, before: Moment?, others: (ChapterKey, Status) -> Status,
): Moment {
    val all = heard.all.mapValues { (key, status) ->
        if (key !in seen) status
        else if (key != current || going == Stand.WAITING) others(key, status)
        else if (status.active && status.why == null) status else status.copy(active = true, why = null, until = null)
    }
    val now = all.getValue(current)
    val old = before?.shown
    // After two pages the speed is that of this line, and not of the one before.
    val isKnown = arrivals >= 2 && heard.bytesPerSecond > 0
    val left = now.bytesLeft()?.takeIf { isKnown }?.let { steady(old?.left?.takeIf { old.now?.label?.key == current }, it * 1000 / heard.bytesPerSecond) }
    val allLeft = heard.bytesLeft.takeIf { isKnown && it > 0 }?.let { steady(old?.allLeft, it * 1000 / heard.bytesPerSecond) }
    val times = seen.filter { (key, it) -> it.why != all.getValue(key).why || it.isTried != all.getValue(key).active }.map { it.value.at + GAP } + listOfNotNull(
        (maxOf(heard.lastByteAt, since) + QUIET).takeIf { (going == Stand.GOING || going == Stand.AGAIN) && isMoving && !now.isBeingChecked },
        backAt?.plus(BACK), now.until?.takeIf { going == Stand.WAITING && now.why in WITH_A_TIME }?.let { heard.now + it - heard.wall },
    )
    return Moment(Calm(all, going, now, left, allLeft), times.filter { it > heard.now }.minOrNull(), heard, seen, since, isMoving, backAt, arrivals)
}

/** All of it is here, and is only looked at or unpacked. */
private val Status.isBeingChecked get() = total > 0 && done >= total

/** A page more, or a megabyte of a file, or the whole chapter. */
private fun Status.isFurtherThan(old: Status) = state == State.READY && old.state == State.WANTED || if (inMegabytes == old.inMegabytes) done > old.done else old.inMegabytes && done > 0

private fun Net.isBetterThan(old: Net) = online && (!old.online || wifi && !old.wifi || !metered && old.metered)

/** [ms], rounded up to whole minutes, and from ten on to every fifth. What was shown [before] stays unless this is another number by a whole step or a fifth. */
internal fun steady(before: Long?, ms: Long): Long {
    val step = if (ms <= 10 * 60_000) 60_000L else 5 * 60_000L
    if (before != null && abs(ms - before) < minOf(step, before / 5)) return before
    return ((ms + step - 1) / step).coerceAtLeast(1) * step
}
