package io.github.abuctf.yomu.reader

/**
 * How long somebody reads. It counts from one movement of the page to the next, but never more than [MOST] of that: whoever hasn't moved it for longer
 * has put the phone away with the page open.
 */
internal class Watch(private val clock: () -> Long) {
    private var since: Long? = null
    private var time = 0L

    /** The app isn't on the screen. Whatever moves there does so by itself. */
    private var isAway = false

    /** What nobody has [take]n yet. */
    val waiting: Long
        get() {
            count()
            return time
        }

    /** Another chapter is on the screen, and what nobody has [take]n of the last one was only a look. Whoever is back in one goes on with what was [waiting] there. */
    fun begins(waiting: Long = 0) {
        time = waiting
        since = clock().takeIf { !isAway }
    }

    fun moves() {
        count()
        since = clock().takeIf { !isAway }
    }

    /** There is nothing to read, until something [moves] again. */
    fun rests() {
        count()
        since = null
    }

    fun leaves() {
        rests()
        isAway = true
    }

    fun comesBack() {
        isAway = false
        since = clock()
    }

    /** What has come together since the last time, in milliseconds. Less than a second waits for more. */
    fun take(): Long {
        count()
        return if (time < 1_000) 0 else time.also { time = 0 }
    }

    private fun count() {
        val from = since ?: return
        val now = clock()
        time += (now - from).coerceIn(0, MOST)
        since = now
    }

    private companion object {
        const val MOST = 120_000L
    }
}
