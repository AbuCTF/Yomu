package io.github.abuctf.yomu.downloads

/**
 * Chapters that are here only to be read. Somebody has opened them without keeping them, and they go by themselves some time after that. [left] says when each
 * of them was left, by its id, and 0 as long as somebody has it open or comes to it next.
 */
data class Passing(val left: Map<Long, Long> = emptyMap()) {
    operator fun contains(id: Long) = id in left

    operator fun plus(ids: Collection<Long>) = Passing(left + ids.associateWith { 0L })
    operator fun minus(ids: Collection<Long>) = Passing(left - ids.toSet())

    /** What comes of a look at [now]: how it stands, which of them [go], and how many milliseconds later the next one does, or null if none will. */
    class Look(val passing: Passing, val go: Set<Long>, val again: Long?)

    /** One that [isOpen] stays. One that isn't whole is only a request that nobody waits for any more, so it doesn't stay for long. */
    fun look(now: Long, stays: Long = STAYS, isOpen: (Long) -> Boolean, isWhole: (Long) -> Boolean): Look {
        // The clock of a phone can be put back.
        val since = left.mapValues { (id, at) -> if (isOpen(id)) 0 else if (at in 1..now) at else now }
        val rest = since.filterValues { it > 0 }.mapValues { (id, at) -> at + (if (isWhole(id)) stays else minOf(stays, STOPS)) - now }
        return Look(Passing(since), rest.filterValues { it <= 0 }.keys, rest.values.filter { it > 0 }.minOrNull())
    }

    override fun toString() = left.entries.joinToString(",") { (id, at) -> "$id:$at" }

    companion object {
        /** So long one stays after it was left. Whoever goes back to it by then finds it as it was. */
        const val STAYS = 10 * 60_000L

        /** The same for one that is still loading. The reader may only be opened anew, as when the phone is turned. */
        const val STOPS = 3_000L

        fun of(text: String?) = Passing(text.orEmpty().split(',').mapNotNull { one -> one.split(':').takeIf { it.size == 2 }?.let { (id, at) -> (id.toLongOrNull() ?: return@let null) to (at.toLongOrNull() ?: 0) } }.toMap())
    }
}
