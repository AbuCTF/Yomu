package yomu.sources.opds

import okhttp3.HttpUrl
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SourceException

/**
 * Finds the series in a catalog made of folders. A feed that lists books is a series; anything else leads deeper.
 *
 * OPDS does not say which of the two a link leads to, so it takes opening it. To keep that cheap, a long list
 * is taken to hold one kind of thing and only its first entry is opened, lists that repeat known series are dropped
 * after a page, and the walk only goes on when somebody asks for more.
 *
 * @param open fetches a feed
 * @param card how a folder looks in a list of series
 */
internal class Walk(
    start: HttpUrl,
    private val own: OwnServer,
    private val open: suspend (HttpUrl) -> Feed,
    private val card: (Folder, Feed?) -> SeriesCard,
) {
    val found = mutableListOf<SeriesCard>()
    val done: Boolean get() = steps.isEmpty()

    private val known = HashSet<String>()
    private val opened = HashSet<HttpUrl>()
    private val last = mutableListOf<SeriesCard>()
    private val steps = ArrayDeque<Step>()
    private val broken = HashSet<HttpUrl>()
    private var asked = 0

    init {
        steps += Enter(Folder(start, "", null), 0)
    }

    /** Walks on until there are enough series after the first [from], or until it has asked the server often enough for now. */
    suspend fun goOn(from: Int) {
        var requests = 0
        while (steps.isNotEmpty()) {
            val fresh = found.size - from
            if (fresh >= ENOUGH || (requests >= PATIENCE && fresh > 0) || requests >= MOST_AT_ONCE) return
            val step = steps.last()
            if (step.url in opened || own.id(step.url) in known) {
                steps.removeLast()
                step.next(null)
                continue
            }
            requests++
            // The step stays in place until its answer is here, so a lost connection loses nothing.
            val feed = try {
                open(step.url)
            } catch (e: SourceException) {
                // One broken folder must not hide the others. A broken page also hides all the pages after it, so that
                // is said once and tried again before the walk goes on without them.
                if (asked == 0 || (step is More && broken.add(step.url)) || e.problem == Problem.BUSY || e.problem == Problem.SIGN_IN) throw e
                null
            }
            steps.removeLast()
            opened += step.url
            asked++
            step.next(feed)
            if (asked >= MOST_EVER) steps.clear()
        }
        found += last
        last.clear()
    }

    private abstract class Step(val url: HttpUrl) {
        /** @param feed null when there is nothing to learn from this address, or nothing new */
        abstract fun next(feed: Feed?)
    }

    private inner class Enter(private val folder: Folder, private val depth: Int) : Step(folder.url) {
        override fun next(feed: Feed?) {
            if (feed != null) enter(folder, feed, depth)
        }
    }

    private fun enter(folder: Folder, feed: Feed, depth: Int) {
        // Straight under the start, lists of books tend to be "Recently added" and the like. They come after the real series.
        if (feed.books.isNotEmpty()) add(folder, feed, into = if (depth == 1) last else found)
        if (depth >= DEEPEST || feed.folders.isEmpty()) return
        if (feed.folders.size <= SHORT_LIST && feed.next == null) {
            enterAll(if (depth == 0) inGoodOrder(feed.folders) else feed.folders, depth + 1)
        } else if (feed.folders.any { own.id(it.url) in known }) {
            addAll(folder, feed)
        } else {
            steps += Sample(folder, feed, 0, depth + 1)
        }
    }

    /**
     * calibre-web lists letters, authors and publishers before its series, and all of them look like series.
     * Kavita's "Recently Updated" has the libraries' series once more, with a number behind each title, so it comes last.
     */
    private fun inGoodOrder(folders: List<Folder>): List<Folder> {
        return folders.sortedBy {
            when (it.url.pathSegments.lastOrNull(String::isNotEmpty)) {
                "series" -> 0
                "recently-updated" -> 2
                else -> 1
            }
        }
    }

    private fun enterAll(folders: List<Folder>, depth: Int) {
        folders.filter { own.id(it.url) !in known }.asReversed().forEach { steps += Enter(it, depth) }
    }

    /** Opens one entry of a long list to learn what the list holds. */
    private inner class Sample(
        private val folder: Folder,
        private val list: Feed,
        private val index: Int,
        private val depth: Int,
    ) : Step(list.folders[index].url) {
        override fun next(feed: Feed?) {
            val sample = list.folders[index]
            when {
                feed != null && feed.books.isNotEmpty() -> {
                    add(sample, feed)
                    addAll(folder, list)
                }
                feed != null && feed.folders.isNotEmpty() -> {
                    list.next?.let { steps += More(folder, it, series = false, depth) }
                    enterAll(list.folders, depth)
                    enter(sample, feed, depth)
                }
                index + 1 < minOf(list.folders.size, 5) -> steps += Sample(folder, list, index + 1, depth)
                else -> addAll(folder, list)
            }
        }
    }

    /** A further page of a long list. */
    private inner class More(private val folder: Folder, url: HttpUrl, private val series: Boolean, private val depth: Int) : Step(url) {
        override fun next(feed: Feed?) {
            if (feed == null) return
            if (feed.books.isNotEmpty()) add(folder, feed)
            if (series) {
                addAll(folder, feed)
            } else {
                feed.next?.let { steps += More(folder, it, series = false, depth) }
                enterAll(feed.folders, depth)
            }
        }
    }

    private fun addAll(folder: Folder, list: Feed) {
        val before = known.size
        list.folders.forEach { add(it, null) }
        // Nothing new on a whole page: this is a list from before in another order. But Kavita, which says how long a list
        // is, starts with one of series being read, and those can fill the first page of a library.
        if (known.size > before || list.total != null) list.next?.let { steps += More(folder, it, series = true, DEEPEST) }
    }

    private fun add(folder: Folder, feed: Feed?, into: MutableList<SeriesCard> = found) {
        if (known.add(own.id(folder.url))) into += card(folder, feed)
    }

    private companion object {
        const val ENOUGH = 20
        const val PATIENCE = 12
        const val MOST_AT_ONCE = 40
        const val MOST_EVER = 3000
        const val SHORT_LIST = 30
        const val DEEPEST = 6
    }
}
