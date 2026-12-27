package yomu.sources.catalog

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import yomu.source.ChapterList
import yomu.source.Problem
import yomu.source.Series
import yomu.source.SeriesKey
import yomu.source.SourceException

/**
 * The lists of the partners, on the phone. They come page by page and stay, so that somebody can look through all of them at once, also without
 * internet. Nothing in here is worth a backup, because all of it can be asked for again.
 *
 * [step] asks one site for one page. Who calls it decides when, and how long to wait before the next one. The site's own limits hold on top of
 * that, because it goes through the same [Listed] as everything else that is asked of the site.
 *
 * @param folder null keeps nothing
 */
class Catalog(private val folder: File?, partners: List<Listed>, private val clock: Clock = Clock.systemUTC()) {
    /** How much of one partner's list is here, and [mature] of its comics are for adults. [part] is up to 1. Its [genres] can take longer, where the site has to be asked for each of them. */
    data class Site(val id: String, val name: String, val count: Int, val part: Float, val isWhole: Boolean, val genres: Float, val asOf: Instant?, val mature: Int = 0)

    /** [entries] in no order. Made ready at once, because a page asks for it in its first frame. Of [grown] nothing is known yet but that they are for adults. */
    class State(val entries: List<Entry>, val sites: List<Site>, private val barred: Set<SeriesKey>, private val grown: Set<SeriesKey> = emptySet()) {
        private val byKey = entries.associateBy { it.key }
        private val genres = entries.filter { !it.mature }.flatMapTo(HashSet()) { it.genres }
        private val matureGenres = entries.filter { it.mature }.flatMapTo(HashSet()) { it.genres }

        operator fun get(key: SeriesKey): Entry? = byKey[key]

        /** Whether there is a comic of this [genre] for somebody who also wants those for adults, or doesn't. */
        fun has(genre: String, mature: Boolean = false): Boolean = genre in genres || mature && genre in matureGenres

        /** It has no place in Yomu, wherever it comes up. Or it is new, and nobody has looked yet whether it has one. */
        fun isBarred(key: SeriesKey): Boolean = key in barred

        /** Not for children, also if the list hasn't come to it yet. */
        fun isMature(key: SeriesKey): Boolean = byKey[key]?.mature ?: (key in grown)

        /** Does beforehand what the first search would have to wait for. */
        fun prepare() = entries.forEach { it.names; it.titleKey }
    }

    private val books = partners.map(::Book)
    private val _state = MutableStateFlow<State?>(null)

    /** Null until [open] has read what is there. */
    val state: StateFlow<State?> = _state
    val ids: List<String> = partners.map { it.id }
    private val opening = Mutex()

    /** Reads what is on the phone. Only the first time does anything. */
    suspend fun open() = opening.withLock {
        if (_state.value != null) return@withLock
        withContext(Dispatchers.IO) { for (book in books) book.read() }
        show()
    }

    /**
     * Asks the site [id] for the one page that is most needed now, and says whether there is more to ask for.
     * Throws what the source throws, and then nothing has changed.
     *
     * @param sparing on a connection that costs something: only as much of a list as makes it useful
     */
    suspend fun step(id: String, sparing: Boolean = false): Boolean {
        open()
        val book = books.firstOrNull { it.site.id == id } ?: return false
        val more = book.step(sparing)
        show()
        return more
    }

    /** Whether there is anything to ask [id] for. */
    suspend fun isDue(id: String, sparing: Boolean = false): Boolean {
        open()
        return books.firstOrNull { it.site.id == id }?.isDue(sparing) == true
    }

    /** The site was asked for one comic, and that says more of it than the list. [series] is null if only its chapters were asked for. */
    suspend fun learn(key: SeriesKey, series: Series?, chapters: ChapterList?) {
        open()
        val book = books.firstOrNull { it.site.id == key.source } ?: return
        if (book.learn(key.series, series, chapters)) show()
    }

    fun coverOf(entry: Entry) = entry.cover?.let { address -> books.firstOrNull { it.site.id == entry.key.source }?.site?.cover(address) }

    private val showing = Mutex()

    private suspend fun show() = showing.withLock {
        withContext(Dispatchers.Default) {
            fun all(some: Map<Book, Set<String>>) = some.flatMapTo(HashSet()) { (book, ids) -> ids.map { SeriesKey(book.site.id, it) } }
            _state.value = State(books.flatMap { it.entries() }, books.map { it.about() }, all(books.associateWith { it.barred() }), all(books.associateWith { it.grown() }))
        }
    }

    /**
     * One comic as the list says it. A higher [rank] had a new chapter later. [pass] is when it was last seen in the whole list. One that
     * [waits] is new at a site whose list doesn't say the genres, and isn't shown before the site was asked whether it may be.
     */
    internal class Row(val listed: Entry, val rank: Long, val pass: Int, words: Set<String>, val waits: Boolean = false) {
        val said = if (words.isEmpty()) null else Genres.read(words)
        val entry = if (said == null) listed.copy(rank = rank) else listed.copy(genres = listed.genres + said.genres, kind = listed.kind ?: said.kind, mature = listed.mature || said.mature, rank = rank)
        val isBarred = said?.barred == true
        val isShown get() = !isBarred && !waits
    }

    private sealed interface Task {
        /** The next page of the whole list. */
        data object Page : Task

        /** What is new since the last time. */
        data object New : Task

        /** The comics of a genre. With [judges] it is about what may be shown at all. */
        class Apart(val genre: GenreApart, val cursor: String?, val judges: Boolean) : Task
    }

    /** When it had begun, how many pages and comics of it were [read], and what leads on. */
    private class Place(val begun: String, val read: Int, val place: String, val cursor: String)

    /** What came so far of what is new. Only when all of it is here does it count, or a gap between two visits would never be noticed. */
    private class Fresh(val began: Instant, val dates: Map<String, Instant>) {
        val entries = ArrayList<Entry>()
        val barred = HashSet<String>()
        var cursor: String? = null
        var pages = 0
    }

    private inner class Book(val site: Listed) {
        private val file = folder?.let { File(it, "${site.id}.txt") }

        /** One question after the other. What is known by then can be read meanwhile, because a site can take its time. */
        private val asking = Mutex()
        private val turn = Mutex()
        private val rows = HashMap<String, Row>()

        /** Words about the genres of a comic that aren't from the list. */
        private val words = HashMap<String, MutableSet<String>>()
        private val barred = HashSet<String>()
        private val values = HashMap<String, String>()
        private var lines = 0
        private var fresh: Fresh? = null

        /** The genres that decide what is shown, where the list itself doesn't say them. */
        private val judges = site.genresApart.filter { it.decides }
        private val judgedBy = judges.joinToString(",") { it.id }

        /** One that is still to come was written while the clock of the phone was wrong. Without this nobody would be asked until then. */
        private fun time(name: String): Instant? = values[name]?.toLongOrNull()?.let(Instant::ofEpochMilli)?.takeIf { it <= clock.instant() + STALE }
        private fun some(name: String): Set<String> = values[name]?.split(',')?.toSet().orEmpty()
        private val pass get() = values["pass"]?.toIntOrNull() ?: 1
        private val pagesRead get() = values["read"]?.toIntOrNull() ?: 0


        /** Where the whole list was before something more urgent came. */
        private val back get() = values["back"]?.split(' ', limit = 4)?.takeIf { it.size == 4 }?.let { (begun, read, place, cursor) -> read.toIntOrNull()?.let { Place(begun, it, place, cursor) } }
        private val pagesAll get() = values["pages"]?.toIntOrNull()

        /** When somebody last saw what is at the top of the list. */
        private val lookedAt get() = listOfNotNull(time("asked"), time("begun")).maxOrNull()

        /** Somewhere in the whole list, and not at its end yet. */
        private val isRunning get() = time("whole").let { whole -> whole == null || time("begun")?.isAfter(whole) == true }

        suspend fun entries(): List<Entry> = turn.withLock { rows.values.mapNotNull { row -> row.entry.takeIf { row.isShown && it.key.series !in barred } } }

        suspend fun barred(): Set<String> = turn.withLock { barred + rows.filterValues { !it.isShown }.keys }

        suspend fun grown(): Set<String> = turn.withLock { words.filter { (id, said) -> id !in rows && Genres.read(said).mature }.keys.toSet() }

        suspend fun about(): Site = turn.withLock {
            val whole = time("whole") != null
            val apart = site.genresApart.size
            val shown = rows.filter { (id, row) -> row.isShown && id !in barred }.values
            Site(
                site.id, site.name, shown.size,
                part = if (whole) 1f else pagesAll?.takeIf { it > 0 }?.let { (maxOf(pagesRead, back?.read ?: 0) / it.toFloat()).coerceIn(0f, 1f) } ?: 0f,
                isWhole = whole, genres = if (apart == 0 || time("genres") != null) 1f else some("walked").size / apart.toFloat(), asOf = lookedAt, mature = shown.count { it.entry.mature },
            )
        }

        suspend fun isDue(sparing: Boolean) = turn.withLock { next(clock.instant(), sparing) != null }

        private fun next(now: Instant, sparing: Boolean): Task? {
            // Before everything else. What is new isn't shown until then.
            if (judges.isNotEmpty() && (time("judged") == null || values["by"] != judgedBy || rows.values.any { it.waits })) {
                val done = some("judging")
                return apart(judges.firstOrNull { it.id !in done } ?: judges.last(), judges = true)
            }
            if (fresh != null) return Task.New
            val asked = lookedAt
            // Also in the middle of a long list. What is new is what most people come for.
            if (if (asked == null) !isRunning else now >= asked + FRESH) return Task.New
            if (isRunning && !(sparing && pagesRead >= SPARING)) return Task.Page
            if (sparing) return null
            val walked = some("walked")
            site.genresApart.firstOrNull { it.id !in walked }?.let { return apart(it) }
            if (now >= time("whole")!! + WHOLE) return Task.Page
            val done = some("done")
            return site.genresApart.firstOrNull { it.id !in done }?.takeIf { now >= (time("genres") ?: Instant.EPOCH) + GENRES }?.let(::apart)
        }

        /** Where somebody was in a genre. The two have a place each, because the one that judges can come between two pages of the other. */
        private fun placeOf(judges: Boolean) = if (judges) "judgeAt" else "at"

        private fun apart(genre: GenreApart, judges: Boolean = false) = Task.Apart(genre, values[placeOf(judges)]?.takeIf { it.startsWith("${genre.id} ") }?.substringAfter(' '), judges)

        suspend fun step(sparing: Boolean): Boolean = asking.withLock {
            val now = clock.instant()
            val task = turn.withLock {
                next(now, sparing)?.also {
                    // The comic that these questions were for was looked at by itself meanwhile. If they stayed half asked, the next new one would only get the rest of them.
                    if ((it as? Task.Apart)?.judges != true && ("judging" in values || "judgeAt" in values)) append(set("judging" to null, "judgeAt" to null))
                }
            } ?: return@withLock false
            when (task) {
                Task.Page -> page(now)
                Task.New -> new(now, if (sparing) SPARING else MOST_NEW)
                is Task.Apart -> ofGenre(task, now)
            }
            turn.withLock { next(now, sparing) != null }
        }

        private suspend fun page(now: Instant) {
            // A month later all of it is asked for once more. That finds what has gone from the site.
            val (isNew, cursor) = turn.withLock { (!isRunning || time("begun") == null).let { it to if (it) null else values["cursor"] } }
            val page = try {
                site.listed(cursor)
            } catch (e: SourceException) {
                // The list has become shorter since the page before, and this one isn't there any more.
                if (cursor == null || e.problem != Problem.GONE) throw e
                ListPage(emptyList())
            }
            turn.withLock {
                val number = if (!isRunning) pass + 1 else pass
                val began = if (isNew) now else time("begun")!!
                val read = if (isNew) 0 else pagesRead
                val back = if (isNew) null else back
                val isKnown = page.entries.isNotEmpty() && page.entries.count { knows(it, now) } * 2 >= page.entries.size
                val out = ArrayList<String>()
                var place = if (isNew) 0L else values["place"]?.toLongOrNull() ?: 0L
                val entries = page.entries.inTheirOrder(if (isNew) null else time("oldest"), now, began)
                for (entry in entries) out += put(entry, began.toEpochMilli() - place++, number, now, emptyMap())
                out += bar(page.barred)
                out += set("pass" to "$number", "begun" to "${began.toEpochMilli()}", "read" to "${read + 1}", "place" to "$place", "cursor" to page.next, "pages" to (page.pages ?: pagesAll)?.toString())
                if (isNew || entries.any { it.newest != null }) out += set("oldest" to entries.oldest())
                if (back != null && page.next != null && read + 1 < back.read) {
                    if (isKnown) out += set("begun" to back.begun, "read" to "${back.read}", "place" to back.place, "cursor" to back.cursor, "back" to null, "oldest" to null)
                    append(out)
                    return
                }
                out += set("back" to null)
                // Some sites go on for ever.
                if (page.next == null || read + 1 >= MOST_PAGES) {
                    out += set("whole" to "${maxOf(now, began + Duration.ofMillis(1)).toEpochMilli()}", "cursor" to null)
                    forget(number)
                    write()
                } else append(out)
            }
        }

        /**
         * What wasn't in the whole list twice isn't on the site any more. Once can be chance: one that gets a chapter meanwhile goes to the top,
         * where that was already read. If a lot of them are missing, the list is what is wrong.
         */
        private fun forget(number: Int) {
            val gone = rows.filterValues { it.pass < number - 1 }.keys.toList()
            if (gone.size * 5 <= rows.size) rows.keys.removeAll(gone.toSet())
        }

        private suspend fun new(now: Instant, most: Int) {
            val before = turn.withLock { fresh }
            // One that was broken off long ago says nothing about now.
            val some = before?.takeIf { now < it.began + STALE } ?: Fresh(now, site.lately()).also {
                turn.withLock { fresh = it }
                // The dates are one question, and the list is the next one. If that one didn't come the last time, only an answer to it counts.
                if (before == null && it.dates.isNotEmpty()) return
            }
            val page = site.listed(some.cursor)
            turn.withLock {
                some.entries += page.entries
                some.barred += page.barred
                some.cursor = page.next
                some.pages++
                // A page can be full of what Yomu leaves out, and then says nothing. As long as the whole list wasn't read once, what is further down is new to the phone and not
                // to the site. Then it goes on until half a page of what is known has come by, because a single one can be at the top without anything new to see in it.
                val isNews = page.entries.isEmpty() || if (time("whole") == null) some.entries.count { knows(it, now) } * 2 < page.entries.size else !page.entries.all { knows(it, now) }
                if (isNews && page.next != null && some.pages < most) return
                // More has changed than anybody wants to ask for at once. So this was the beginning of the whole list, and the rest of it comes like the first time.
                val goesOn = isNews && page.next != null
                val number = if (goesOn && !isRunning) pass + 1 else pass
                val out = ArrayList<String>()
                val entries = some.entries.distinctBy { it.key }.inTheirOrder(null, now, some.began)
                entries.forEachIndexed { i, entry -> out += put(entry, some.began.toEpochMilli() - i, number, now, some.dates, isTop = true) }
                // It may have one for a comic further down.
                for ((id, date) in some.dates) rows[id]?.takeIf { it.listed.newest == null }?.let { out += put(it.listed.copy(newest = date), it.rank, it.pass, now, emptyMap()) }
                out += bar(some.barred)
                // If that one was further down already, it goes back there as soon as it comes to what is known.
                if (goesOn) out += set("back" to listOf(values["begun"], values["read"], values["place"], values["cursor"]).takeIf { isRunning && pagesRead > some.pages && null !in it }?.joinToString(" "), "oldest" to entries.oldest())
                if (goesOn) out += set("pass" to "$number", "begun" to "${some.began.toEpochMilli()}", "read" to "${some.pages}", "place" to "${some.entries.size}", "cursor" to page.next, "pages" to (page.pages ?: pagesAll)?.toString())
                out += set("asked" to "${some.began.toEpochMilli()}")
                fresh = null
                append(out)
            }
        }

        /** Nothing about it is new. One that was written while the clock was ahead isn't known, or it would stand before all others until then. */
        private fun knows(entry: Entry, now: Instant) = rows[entry.key.series]?.let { it.listed.isLike(entry) && !it.isAhead(now) } == true
        private fun Entry.isLike(other: Entry) = chapters == other.chapters && last == other.last && stand == other.stand
        private fun Row.isAhead(now: Instant) = rank > (now + STALE).toEpochMilli()

        private fun List<Entry>.oldest() = lastOrNull { it.newest != null }?.newest?.toEpochMilli()?.toString()

        /**
         * With dates that go along with the order of the site, which has the newest first. Some sites only say "3 weeks", counted from when each page comes.
         * Then the first comic of a page would seem newer than the last one of the page before, by as much time as has gone by between the two.
         */
        private fun List<Entry>.inTheirOrder(before: Instant?, now: Instant, began: Instant): List<Entry> {
            val most = Duration.between(began, now).coerceAtLeast(Duration.ZERO) + STALE
            var last = before
            return map { entry ->
                val said = entry.newest ?: return@map entry
                val newest = last?.takeIf { said > it && said <= it + most } ?: said
                last = newest
                if (newest == said) entry else entry.copy(newest = newest)
            }
        }

        private suspend fun ofGenre(task: Task.Apart, now: Instant) {
            val id = task.genre.id
            val page = site.ofGenre(id, task.cursor)
            turn.withLock {
                val news = page.items.filter { words.getOrPut(it, ::HashSet).add(task.genre.words) }
                for (one in news) rows[one]?.let { rows[one] = Row(it.listed, it.rank, it.pass, words[one].orEmpty(), it.waits) }
                val out = ArrayList<String>()
                if (task.judges && task.cursor == null && some("judging").isEmpty()) out += set("judges" to "${now.toEpochMilli()}")
                if (news.isNotEmpty()) out += line("g", task.genre.words, *news.toTypedArray())
                // Also for one that the list hasn't brought yet. The search can come across it before.
                if (task.genre.bars) out += bar(page.items.toSet())
                // The last ones to come are the first. So where nothing is new, the rest is known.
                val isDone = page.next == null || id in some("walked") && news.isEmpty()
                out += set(placeOf(task.judges) to page.next?.takeIf { !isDone }?.let { "$id $it" })
                if (isDone) out += done(id, task.judges, now)
                append(out)
            }
        }

        /** All comics of the genre [id] are known now. */
        private fun done(id: String, judges: Boolean, now: Instant): List<String> = buildList {
            val isFirst = id !in some("walked")
            fun with(name: String) = (some(name) + id).joinToString(",")
            fun isAll(name: String, genres: List<GenreApart>) = genres.all { it.id in some(name) }
            if (isFirst) addAll(set("walked" to with("walked")))
            else if (!judges) addAll(set("done" to with("done")))
            if (time("genres") == null && isAll("walked", site.genresApart) || isAll("done", site.genresApart)) addAll(set("genres" to "${now.toEpochMilli()}", "done" to null))
            if (!judges) return@buildList
            addAll(set("judging" to with("judging")))
            if (!isAll("judging", this@Book.judges)) return@buildList
            // What came to the site after the first of these questions may be missing in the answers.
            addAll(set("judged" to values["judges"], "by" to judgedBy, "judging" to null))
            for ((one, row) in rows.filterValues { it.waits }) add(text(Row(row.listed, row.rank, row.pass, words[one].orEmpty()).also { rows[one] = it }))
        }

        suspend fun learn(id: String, series: Series?, chapters: ChapterList?): Boolean = turn.withLock {
            val genres = series?.genres.orEmpty()
            val isBarred = if (Genres.read(genres).barred) bar(setOf(id)) else emptyList()
            val row = rows[id]
            val news = genres.filter { it.isNotBlank() }.map(::clean).let { some -> if (some.isEmpty()) some else some.filter(words.getOrPut(id, ::HashSet)::add) }
            val said = words[id].orEmpty()
            if (row == null) {
                // The list hasn't come to it yet. The search has, and wants to know if it is for adults.
                append(news.map { line("g", it, id) } + isBarred)
                return@withLock isBarred.isNotEmpty() || Genres.read(news).mature
            }
            val before = row.entry
            val listed = row.listed.copy(
                newest = listOfNotNull(row.listed.newest, chapters?.chapters?.mapNotNull { it.published }?.maxOrNull()).maxOrNull(),
                maker = row.listed.maker ?: series?.authors?.joinToString(", ")?.takeIf { it.isNotBlank() },
            )
            // Its own page says all of its genres. If it says none, somebody still has to look.
            val next = Row(listed, row.rank, row.pass, said, row.waits && genres.isEmpty())
            rows[id] = next
            if (next.entry == before && next.isShown == row.isShown && isBarred.isEmpty()) return@withLock false
            append(news.map { line("g", it, id) } + text(next) + isBarred)
            true
        }

        /** The date of the newest chapter stays as long as there is no newer one. "3 weeks" is less than what was known when it was new. */
        private fun put(entry: Entry, rank: Long, number: Int, now: Instant, dates: Map<String, Instant>, isTop: Boolean = false): String {
            val id = entry.key.series
            val before = rows[id]
            val old = before?.listed
            val isSame = old != null && old.chapters == entry.chapters && old.last == entry.last
            val said = entry.newest ?: dates[id]
            // A day that hasn't come yet is from a clock that was wrong.
            val known = old?.newest?.takeIf { it <= now + NEAR }
            // Its page has said when the new chapter came, before the list knew of it.
            val learned = known?.takeIf { lookedAt?.isBefore(it) == true }
            // It is at the top of the list and wasn't there the last time, which was a short while ago.
            val seen = now.takeIf { isTop && !isSame && time("whole") != null && (entry.chapters ?: 0) >= (old?.chapters ?: 0) && lookedAt?.let { now < it + NEAR } == true }
            // The first time, the genres were asked for just before the list. Whatever came to the site after that is in none of them yet.
            val waits = before?.waits ?: (judges.isNotEmpty() && (isTop || time("whole") != null || time("judged")?.let { now >= it && now < it + JUST } != true))
            val row = Row(entry.copy(newest = if (isSame) known ?: said else said ?: learned ?: seen, maker = entry.maker ?: old?.maker), if (isSame && !before.isAhead(now)) maxOf(rank, before.rank) else rank, number, words[id].orEmpty(), waits)
            rows[id] = row
            return text(row)
        }

        private fun bar(some: Set<String>): List<String> {
            val news = some.filter(barred::add)
            return if (news.isEmpty()) emptyList() else listOf(line("b", *news.toTypedArray()))
        }

        private fun set(vararg some: Pair<String, String?>): List<String> = some.map { (name, value) ->
            if (value.isNullOrEmpty()) values -= name else values[name] = value
            line("s", name, value.orEmpty())
        }

        // The file. Each line stands for itself, and a later one counts more. So a page is added without writing all of it again.

        private fun text(row: Row): String = row.listed.run {
            line(
                "c", key.series, title, cover.orEmpty(), chapters?.toString().orEmpty(), last.orEmpty(), newest?.toEpochMilli()?.toString().orEmpty(), stand?.name.orEmpty(), kind?.name.orEmpty(),
                genres.joinToString("|"), if (mature) "1" else "", rating?.toString().orEmpty(), maker.orEmpty(), row.rank.toString(), row.pass.toString(), if (row.waits) "1" else "",
            )
        }

        private fun readRow(parts: List<String>) {
            if (parts.size != 16) return
            fun at(i: Int) = parts[i].takeIf { it.isNotEmpty() }
            val id = at(1) ?: return
            val entry = Entry(
                SeriesKey(site.id, id), at(2) ?: return, at(3), at(4)?.toIntOrNull(), at(5), at(6)?.toLongOrNull()?.let(Instant::ofEpochMilli), at(7)?.let { name -> Stand.entries.firstOrNull { it.name == name } },
                at(8)?.let { name -> Kind.entries.firstOrNull { it.name == name } }, at(9)?.split('|')?.mapTo(LinkedHashSet()) { shared.getOrPut(it) { it } }.orEmpty(), at(10) != null, at(11)?.toFloatOrNull(), at(12),
            )
            rows[id] = Row(entry, at(13)?.toLongOrNull() ?: 0, at(14)?.toIntOrNull() ?: 1, emptySet(), at(15) != null)
        }

        /** Each genre is there once, and not once for each comic. */
        private val shared = HashMap<String, String>()

        fun read() {
            val text = try {
                file?.takeIf { it.isFile }?.readText() ?: return
            } catch (_: IOException) {
                return
            }
            val all = text.split('\n')
            // From another Yomu, or broken. If it stayed, whatever is added to it would be lost with it.
            if (all.first() != HEAD) {
                file.delete()
                return
            }
            // The last one is empty, or was cut off as the phone went out.
            for (line in all.subList(1, all.size - 1)) {
                val parts = line.split('\t')
                when (parts[0]) {
                    "c" -> readRow(parts)
                    "g" -> if (parts.size > 2) for (id in parts.subList(2, parts.size)) words.getOrPut(id, ::HashSet).add(shared.getOrPut(parts[1]) { parts[1] })
                    "b" -> barred += parts.drop(1)
                    "s" -> if (parts.size == 3) if (parts[2].isEmpty()) values -= parts[1] else values[parts[1]] = parts[2]
                }
            }
            for ((id, said) in words) rows[id]?.let { rows[id] = Row(it.listed, it.rank, it.pass, said, it.waits) }
            lines = all.size
            if (all.last().isNotEmpty()) write()
        }

        private fun append(some: List<String>) {
            if (file == null || some.isEmpty()) return
            if (!file.isFile || lines > 2 * rows.size + SLACK) return write()
            try {
                file.appendText(some.joinToString("") { it + "\n" })
                lines += some.size
            } catch (_: IOException) {
                // No room. What is missing is asked for again some day, but half a line would spoil the next one.
                file.delete()
            }
        }

        /** All of it anew. */
        private fun write() {
            if (file == null) return
            val part = File(file.path + ".part")
            try {
                file.parentFile?.mkdirs()
                val byWord = HashMap<String, MutableList<String>>()
                for ((id, said) in words) for (word in said) byWord.getOrPut(word, ::ArrayList) += id
                val all = listOf(HEAD) + values.map { (name, value) -> line("s", name, value) } + rows.values.map(::text) + byWord.map { (word, ids) -> line("g", word, *ids.toTypedArray()) } +
                    (if (barred.isEmpty()) emptyList() else listOf(line("b", *barred.toTypedArray())))
                part.bufferedWriter().use { out -> for (line in all) out.append(line).append('\n') }
                Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE)
                lines = all.size
            } catch (_: IOException) {
                part.delete()
            }
        }
    }

    private companion object {
        const val HEAD = "yomu-catalog 1"
        const val SLACK = 2000

        /** The first page of a list says what is new. */
        val FRESH: Duration = Duration.ofHours(12)

        /** All of it, to find what has gone. */
        val WHOLE: Duration = Duration.ofDays(30)
        val GENRES: Duration = Duration.ofDays(7)
        val NEAR: Duration = Duration.ofDays(1)
        val STALE: Duration = Duration.ofHours(1)

        /** Nobody puts a comic on a site and into its genres while these are being asked for. */
        val JUST: Duration = Duration.ofMinutes(15)

        /** So many pages of a list are worth it on a connection that costs something. They are the comics with the newest chapters. */
        const val SPARING = 20
        const val MOST_NEW = 40
        const val MOST_PAGES = 1500

        fun clean(text: String) = text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

        fun line(vararg parts: String): String = parts.joinToString("\t", transform = ::clean)
    }
}
