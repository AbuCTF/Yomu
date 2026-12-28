package io.github.abuctf.yomu

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Damage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.downloads.Dates
import io.github.abuctf.yomu.downloads.Help
import io.github.abuctf.yomu.downloads.Load
import io.github.abuctf.yomu.downloads.MadeRoom
import io.github.abuctf.yomu.downloads.Queue
import io.github.abuctf.yomu.downloads.Reach
import io.github.abuctf.yomu.downloads.Route
import io.github.abuctf.yomu.downloads.THE_SITE
import io.github.abuctf.yomu.downloads.Trouble
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.stuckWords
import io.github.abuctf.yomu.downloads.trouble
import io.github.abuctf.yomu.downloads.unsavedWords
import io.github.abuctf.yomu.downloads.whenWords
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.library.Usual
import io.github.abuctf.yomu.library.changeWords
import io.github.abuctf.yomu.library.comesWords
import io.github.abuctf.yomu.library.factWords
import io.github.abuctf.yomu.library.licenseName
import io.github.abuctf.yomu.library.lineWords
import io.github.abuctf.yomu.library.numbered
import io.github.abuctf.yomu.library.order
import io.github.abuctf.yomu.library.peopleWords
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.stillWords
import io.github.abuctf.yomu.library.withLicenseInOnePiece
import io.github.abuctf.yomu.library.words
import io.github.abuctf.yomu.look.LookAt
import java.lang.reflect.Proxy
import java.security.cert.CertificateNotYetValidException
import java.time.Instant
import java.time.ZoneOffset
import javax.net.ssl.SSLHandshakeException
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.junit.Test
import yomu.engine.Label
import yomu.engine.Status
import yomu.engine.Why

/** What the page of a comic says about it and about its chapters. */
class WordsTest {
    private fun row(number: Int, state: State = State.AWAY, title: String? = null, kind: Kind = Kind.DOWNLOAD, bytes: Long = 0, part: Double? = null, finished: Boolean? = null) =
        ChapterRow(Chapter(id = number + 100L, seriesId = 1, key = "$number", position = number, number = "$number", title = title, fileName = "$number.cbz", kind = kind, place = "$number", bytes = bytes, state = state, pages = 12, addedAt = 0), null, null, part, finished, null)

    private fun some(count: Int, vararg here: IntRange) = List(count) { i -> row(i + 1, if (here.any { i + 1 in it }) State.READY else State.AWAY) }

    @Test
    fun `the chapters that are here are named, if there is nothing between them`() {
        assertThat(factWords(some(39), null, null)).isEqualTo("39 chapters. New ones now and then.")
        assertThat(factWords(some(39), true, null)).isEqualTo("39 chapters, finished.")
        assertThat(factWords(some(39, 13..20), false, null)).isEqualTo("39 chapters. 13 to 20 are ready to read.")
        assertThat(factWords(some(39, 13..13), true, null)).isEqualTo("39 chapters, finished.")
        assertThat(factWords(some(39, 1..3, 8..9), null, null)).isEqualTo("39 chapters. 5 of them are ready to read.")
        assertThat(factWords(some(8, 1..8), null, "Home")).isEqualTo("8 chapters, from Home. All are ready to read.")
        assertThat(factWords(some(1, 1..1), true, null)).isEqualTo("1 chapter, finished.")
        // One that misses a page or is still looked at says something else in its own line.
        assertThat(factWords(some(6, 1..4) + row(7, State.FLAWED) + row(8, State.NEW), null, null)).isEqualTo("8 chapters. 1 to 4 are ready to read.")
        assertThat(factWords(listOf(row(1, State.READY, kind = Kind.ZIP), row(2, State.READY, kind = Kind.ZIP)), null, null)).isEqualTo("2 chapters.")
    }

    @Test
    fun `people are named as somebody would say it`() {
        assertThat(peopleWords("David Revoy")).isEqualTo("David Revoy")
        assertThat(peopleWords("Oliver Knörzer, Puri Andini")).isEqualTo("Oliver Knörzer and Puri Andini")
        assertThat(peopleWords("James Boyle, Jennifer Jenkins, Keith Aoki")).isEqualTo("James Boyle, Jennifer Jenkins and Keith Aoki")
        assertThat(peopleWords("")).isEmpty()
    }

    @Test
    fun `a line never breaks in the middle of a license`() {
        val breaks = Regex("[ ]|-(?!\u2060)")
        val words = "Vattu by Evan Dahm, rice-boy.com, CC BY-NC-SA 3.0 US".withLicenseInOnePiece()
        assertThat(words.substringBefore("CC")).isEqualTo("Vattu by Evan Dahm, rice-boy.com, ")
        assertThat(words.substringAfter("com, ")).doesNotContainMatch(breaks.toPattern())
        assertThat(words.replace('\u00A0', ' ').replace("\u2060", "")).isEqualTo("Vattu by Evan Dahm, rice-boy.com, CC BY-NC-SA 3.0 US")
        assertThat("Pepper&Carrot by David Revoy, CC BY 4.0. Smaller".withLicenseInOnePiece()).endsWith("CC\u00A0BY\u00A04.0. Smaller")
    }

    @Test
    fun `what matters in a picture stays in sight, and nothing is left empty`() {
        fun shift(x: Float, y: Float, width: Int, height: Int) = LookAt(x, y).align(IntSize(360, 540), IntSize(width, height), LayoutDirection.Ltr).let { it.x to it.y }
        // Enough room: it begins at its upper edge.
        assertThat(shift(0.55f, 0.25f, 360, 400)).isEqualTo(0 to 0)
        assertThat(shift(0.55f, 0.5f, 360, 240)).isEqualTo(0 to -174)
        assertThat(shift(0.5f, 0.95f, 360, 240)).isEqualTo(0 to -300)
        assertThat(shift(0.9f, 0f, 200, 540)).isEqualTo(-160 to 0)
        assertThat(shift(0f, 0f, 200, 540)).isEqualTo(0 to 0)
    }

    @Test
    fun `a license has its usual name`() {
        assertThat(licenseName("https://creativecommons.org/licenses/by-nc-sa/3.0/us/")).isEqualTo("CC BY-NC-SA 3.0 US")
        assertThat(licenseName("https://creativecommons.org/licenses/by/4.0/")).isEqualTo("CC BY 4.0")
        assertThat(licenseName("https://creativecommons.org/publicdomain/zero/1.0/")).isEqualTo("CC0")
        assertThat(licenseName("https://example.org/terms")).isEqualTo("License")
    }

    private fun line(row: ChapterRow, waits: Status? = null, next: Boolean = false, usual: Usual = Usual.NONE, plain: Boolean = false) = lineWords(row, waits, "Komga", next, usual, plain)

    /** The line to a site whose certificate isn’t valid yet, or not any more. */
    private class Refusing(private val host: String) : Interceptor.Chain by Proxy.newProxyInstance(Interceptor::class.java.classLoader, arrayOf(Interceptor.Chain::class.java), { _, _, _ -> null }) as Interceptor.Chain {
        override fun request(): Request = Request.Builder().url("https://$host/").build()
        override fun proceed(request: Request): Response = throw SSLHandshakeException("date").initCause(CertificateNotYetValidException())
    }

    @Test
    fun `the line of a chapter says which one it is and what is with it`() {
        fun waits(done: Int, why: Why? = null, active: Boolean = false) = Status(Label("", "", ""), yomu.engine.State.WANTED, done, 8, active = active, why = why)
        assertThat(line(row(14, State.READY, "The Dragon’s Tooth"))).isEqualTo("Chapter 14, on this phone")
        // Its name is "Chapter 14" already.
        assertThat(line(row(14, State.READY))).isEqualTo("On this phone")
        assertThat(line(row(13, State.READY, "The Pyjama Party", part = 0.4))).isEqualTo("Chapter 13, 4 of 12 pages read")
        // Only pages that were read to their end count, and before the first one there is none to name.
        assertThat(line(row(13, State.READY, "The Pyjama Party", part = 0.05))).isEqualTo("Chapter 13, 5% read")
        assertThat(line(row(12, State.READY, "Autumn Clearout", part = 1.0, finished = true))).isEqualTo("Chapter 12, read")
        // Somebody has only jumped there.
        assertThat(line(row(13, State.READY, "The Pyjama Party", part = 1.0))).isEqualTo("Chapter 13, at its last page")
        // 29.0 / 50 * 50 is a little less than 29, and 1.0 / 49 * 49 a little less than 1.
        fun read(pages: Int, of: Int) = line(row(13, State.READY, "The Pyjama Party", part = pages.toDouble() / of).let { it.copy(chapter = it.chapter.copy(pages = of)) })
        assertThat(read(29, of = 50)).isEqualTo("Chapter 13, 29 of 50 pages read")
        assertThat(read(1, of = 49)).isEqualTo("Chapter 13, 1 of 49 pages read")
        assertThat(line(row(12, title = "Autumn Clearout", bytes = 12_000_000, part = 1.0, finished = true))).isEqualTo("Chapter 12, read, 12 MB")
        assertThat(line(row(17, title = "A Fresh Start", bytes = 12_000_000))).isEqualTo("Chapter 17, 12 MB")
        assertThat(line(row(17, title = "A Fresh Start"))).isEqualTo("Chapter 17, 12 pages")
        assertThat(line(row(17, title = "A Fresh Start"), usual = Usual(9_000_000, 1_000_000))).isEqualTo("Chapter 17, about 12 MB")
        assertThat(line(row(22, title = "The Voting System", bytes = 13_000_000), waits(0), next = true)).isEqualTo("Chapter 22, next")
        assertThat(line(row(23, title = "Take a Chance", bytes = 15_000_000), waits(0))).isEqualTo("Chapter 23, 15 MB")
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, active = true))).isEqualTo("Chapter 21, 5 of 8 pages")
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, Why.NO_CONNECTION))).isEqualTo("Chapter 21, 5 of 8 pages, waiting for internet")
        // A name keeps its large letter.
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, Why.SERVER_BUSY))).isEqualTo("Chapter 21, 5 of 8 pages, Komga needs a break")
        assertThat(line(row(21), waits(0, Why.PAGES_GONE))).isEqualTo("Komga doesn’t have some pages anymore")
        assertThat(line(row(9, State.GONE, "The Remedy"))).isEqualTo("Chapter 9, the file isn’t there anymore")
        // Its folder has to be picked again, and nothing is wrong with the file.
        assertThat(lineWords(row(9, State.GONE, "The Remedy"), isLost = true)).isEqualTo("Chapter 9, 12 pages")
        assertThat(lineWords(row(9, State.GONE, part = 0.4), isLost = true)).isEqualTo("4 of 12 pages read")
        // It is only here to be read.
        assertThat(lineWords(row(9, State.READY, "The Remedy"), passes = true)).isEqualTo("Chapter 9, on this phone for now")
        assertThat(lineWords(row(9, State.READY, "The Remedy"))).isEqualTo("Chapter 9, on this phone")
        // The number stands beside it.
        assertThat(line(row(3, bytes = 21_000_000), plain = true)).isEqualTo("21 MB to download")
        assertThat(line(row(3, State.READY, "Salt"), plain = true)).isEqualTo("On this phone")
    }

    @Test
    fun `whatever stops a chapter has its own sentence, and nobody gets the blame for somebody else`() {
        fun Trouble.all() = listOfNotNull(title, words, help?.words)
        val site = Route(THE_SITE, reach = Reach.PROVEN)
        val home = Route("Home server", isHome = true, reach = Reach.PROVEN)
        val none = Reach.NONE
        assertThat(trouble(Why.NO_CONNECTION, Route(THE_SITE, reach = none)).all()).isEqualTo(listOf("No internet right now", "It carries on by itself when you’re online again."))
        assertThat(trouble(Why.NO_CONNECTION, Route(THE_SITE, reach = Reach.SILENT)).all().first()).isEqualTo("This Wi-Fi has no internet")
        assertThat(trouble(Why.NO_CONNECTION, Route(THE_SITE, reach = Reach.SIGN_IN)).all().last()).isEqualTo("Open Wi-Fi settings")
        assertWithMessage("the internet works, so it is the site").that(trouble(Why.NO_CONNECTION, site).all()).isEqualTo(listOf("The site doesn’t answer", "Your internet works. Yomu keeps trying by itself.", "Try again"))
        assertThat(trouble(Why.NEEDS_WIFI, site, load = Load(10, 120_000_000)).all()).isEqualTo(listOf("Waiting for Wi-Fi", "10 chapters, about 120 MB. They start by themselves.", "Use mobile data once"))
        assertWithMessage("mobile data wouldn’t help").that(trouble(Why.NEEDS_WIFI, home, load = Load(9)).all()).isEqualTo(listOf("Waiting for your home Wi-Fi", "9 chapters from Home server."))
        assertWithMessage("with a tunnel it may").that(trouble(Why.NEEDS_WIFI, Route("Home server", isHome = true, hasTunnel = true), load = Load(9)).all()).isEqualTo(listOf("Waiting for your home Wi-Fi", "9 chapters from Home server.", "Use mobile data once"))
        assertThat(trouble(Why.SERVER_NOT_REACHABLE, home).all().first()).isEqualTo("Home server doesn’t answer")
        assertThat(trouble(Why.SIGN_IN, home).all()).isEqualTo(listOf("Home server wants you to sign in again", "Sign in"))
        assertThat(trouble(Why.SOURCE_MISSING, home).all()).isEqualTo(listOf("Home server isn’t connected anymore", "Connect it"))
        assertThat(trouble(Why.NOT_ALLOWED, site).all()).isEqualTo(listOf("The site won’t open this chapter", "It may be locked there, or only for members.", "Try again"))
        assertThat(trouble(Why.NOT_ALLOWED, home).all()).isEqualTo(listOf("Home server won’t open this chapter", "Your account there may not be allowed to download it.", "Try again"))
        assertThat(trouble(Why.LINE_TOO_BAD, site, load = Load(pages = "5 of 8 pages")).words).isEqualTo("5 of 8 pages are safe. Yomu keeps trying by itself.")
        assertThat(trouble(Why.DISK_FULL, site, load = Load(10, 500_000_000, missing = 340_000_000)).all()).isEqualTo(listOf("Not enough space", "Free 340 MB and the 10 waiting chapters fit.", "Open Storage"))
        assertThat(trouble(Why.DISK_FULL, site, load = Load(1, 5_000_000, missing = 10_000_000)).words).isEqualTo("Free 10 MB and the waiting chapter fits.")
        assertThat(trouble(Why.DISK_ERROR, site).title).isEqualTo("Yomu couldn’t save a page")
        val at = System.currentTimeMillis() + 3_600_000
        assertThat(trouble(Why.SERVER_BUSY, home, at).words).isEqualTo("It carries on ${whenWords(at)}.")
        assertThat(trouble(Why.SERVER_BUSY, home, at).line).isEqualTo("Home server needs a break, next try ${whenWords(at)}")
    }

    @Test
    fun `what is only tried again after days says on which`() {
        val now = Instant.parse("2026-12-25T18:00:00Z").toEpochMilli()
        fun after(hours: Int) = (now + hours * 3_600_000L).let { it to whenWords(it, now, ZoneOffset.UTC) }
        assertThat(after(3).second).isEqualTo("at ${clockWords(after(3).first)}")
        assertWithMessage("after midnight").that(after(7).second).isEqualTo("tomorrow at ${clockWords(after(7).first)}")
        assertThat(after(72).second).isEqualTo("on Monday")
        assertThat(after(7 * 24).second).isEqualTo("on 1 January")
    }

    @Test
    fun `a wrong date is only named when a site on the internet can’t be reached`() {
        val then = 1_551_600_000_000L
        val away = Route(THE_SITE, reach = Reach.PROVEN, wrongDate = then)
        assertThat(trouble(Why.LINE_TOO_BAD, away).title).isEqualTo("Your phone’s date is wrong")
        assertThat(trouble(Why.NO_CONNECTION, away).help).isEqualTo(Help.DATE)
        assertThat(trouble(Why.NO_CONNECTION, Route(THE_SITE, reach = Reach.NONE, wrongDate = then)).title).isEqualTo("No internet right now")
        assertThat(trouble(Why.DISK_FULL, away).title).isEqualTo("Not enough space")
        // Where Android has it from, two sites say more than one.
        var today = Instant.parse("2027-02-01T12:00:00Z").toEpochMilli()
        val dates = Dates { today }
        fun says(host: String) = runCatching { dates.intercept(Refusing(host)) }
        assertThat(dates.wrong).isNull()
        says("one.example")
        assertWithMessage("one site alone may be to blame itself").that(dates.wrong).isNull()
        says("two.example")
        assertThat(dates.wrong).isEqualTo(today)
        today = Instant.parse("2019-03-03T12:00:00Z").toEpochMilli()
        assertWithMessage("Yomu is younger than that").that(Dates { today }.wrong).isEqualTo(today)
    }

    @Test
    fun `a chapter that is stuck says what is missing`() {
        fun stuck(why: Why, count: Int = 1, name: String = THE_SITE, missing: Int = 0, state: yomu.engine.State = yomu.engine.State.WANTED) =
            List(count) { Status(Label("site", "fox", "${it + 21}", number = "${it + 21}"), state, 6, 8, toFix = missing, why = why) }.let { Queue(it).stuck.single() }.stuckWords(40, name)
        assertThat(stuck(Why.PAGE_REFUSED)).isEqualTo("Chapter 21, 2 pages didn’t come")
        assertThat(stuck(Why.PAGE_REFUSED, count = 3)).isEqualTo("Chapters 21 to 23 didn’t come")
        assertThat(stuck(Why.PAGES_GONE)).isEqualTo("Chapter 21, the site doesn’t have 2 of its pages anymore")
        assertThat(stuck(Why.PAGES_GONE, count = 3, name = "Home server")).isEqualTo("Chapters 21 to 23, Home server doesn’t have them anymore")
        assertThat(stuck(Why.FILE_DAMAGED)).isEqualTo("Chapter 21, the file is broken at the site")
        assertThat(stuck(Why.NOT_A_CBZ, name = "Home server")).isEqualTo("Chapter 21, the file at Home server isn’t a CBZ, or it’s locked. Convert it there, then try again")
        assertThat(stuck(Why.NOT_ALLOWED, name = "Home server")).isEqualTo("Chapter 21, Home server won’t open it")
        assertThat(stuck(Why.NOT_ALLOWED, count = 3)).isEqualTo("Chapters 21 to 23, the site won’t open them")
        assertThat(stuck(Why.SIGN_IN, name = "Home server")).isEqualTo("Chapter 21, Home server wants you to sign in again")
    }

    @Test
    fun `only a phone that is measured to be full is called full`() {
        assertThat(unsavedWords(20_000_000)).isEqualTo("Your phone is full. Your place may not be saved.")
        assertThat(unsavedWords(38_000_000_000)).isEqualTo("Yomu couldn’t save that. Try again.")
    }

    @Test
    fun `what a new status does to the downloads is said in the same line`() {
        assertThat(Aim.PAUSED.changeWords("Salt Tower")).isEqualTo("Salt Tower is paused")
        assertThat(Aim.PAUSED.changeWords("Salt Tower", gone = 1)).isEqualTo("Salt Tower is paused. 1 chapter waits")
        assertThat(Aim.LATER.changeWords("Salt Tower", gone = 12)).isEqualTo("Salt Tower is kept for later. 12 chapters wait")
        assertThat(Aim.READING.changeWords("Salt Tower", came = 3)).isEqualTo("Salt Tower goes on, with 3 chapters on the way")
        assertThat(Aim.READING.changeWords("Salt Tower")).isEqualTo("Salt Tower goes on")
        assertThat(Aim.GATHERS.changeWords("Salt Tower")).isEqualTo("New chapters of Salt Tower come 10 at once")
        assertThat(Aim.GATHERS.changeWords("Salt Tower", came = 1)).isEqualTo("New chapters of Salt Tower come 10 at once. 1 chapter is on the way")
        val origin = Origin(1, "s", "x", "Open Shelf", newToo = true)
        assertThat(Aim.entries.map { origin.comesWords(it, canTell = true) }).containsExactly("The next one downloads by itself", "New ones come when there are 10", null, null, null).inOrder()
        assertThat(origin.copy(finished = true).comesWords(Aim.READING, canTell = true)).isNull()
        val told = origin.copy(newToo = false, tellNew = true)
        assertThat(told.copy(tellNew = false).comesWords(Aim.READING, canTell = true)).isNull()
        assertThat(Aim.entries.map { told.comesWords(it, canTell = true) }).containsExactly("Yomu tells you when the next one is out", "Yomu tells you when the next one is out", null, null, null).inOrder()
        assertWithMessage("without a note nobody hears of it").that(told.comesWords(Aim.READING, canTell = false)).isNull()
    }

    @Test
    fun `a comic that stands still only promises what would come otherwise`() {
        val origin = Origin(1, "s", "x", "Open Shelf", keep = Keep.PICKED, newToo = true)
        assertThat(Aim.PAUSED.stillWords(origin, wait = false)).isEqualTo("Paused. New chapters wait until you go on.")
        assertThat(Aim.DROPPED.stillWords(origin, wait = false)).isEqualTo("Dropped. New chapters don’t come.")
        // Only what somebody picked, or all of it is out.
        for (one in listOf(origin.copy(newToo = false), origin.copy(finished = true))) {
            assertThat(Aim.PAUSED.stillWords(one, wait = false)).isEqualTo("Paused")
            assertThat(Aim.DROPPED.stillWords(one, wait = false)).isEqualTo("Dropped")
            assertThat(Aim.PAUSED.stillWords(one, wait = true)).isEqualTo("Paused. Nothing comes by itself until you go on.")
            assertThat(Aim.PAUSED.stillWords(one.copy(keep = Keep.NEXT), wait = false)).isEqualTo("Paused. Nothing comes by itself until you go on.")
        }
        assertThat(Aim.PAUSED.stillWords(null, wait = false)).isEqualTo("Paused")
        assertThat(listOf(Aim.READING, Aim.GATHERS, Aim.LATER).mapNotNull { it.stillWords(origin, wait = true) }).isEmpty()
        assertThat(Aim.GATHERS.factWords(4)).isEqualTo("4 of 10 new ones are out.")
        assertThat(Aim.GATHERS.factWords(14)).isEqualTo("14 new ones come over Wi-Fi.")
    }

    @Test
    fun `small sizes are told so that they add up`() {
        assertThat(listOf(1L, 50_000, 999_400, 999_600, 1_240_000, 9_960_000, 21_000_000, 1_000_000_000, 5_940_000_000, 38_000_000_000).map(::sizeWords))
            .isEqualTo(listOf("1 KB", "50 KB", "999 KB", "1 MB", "1.2 MB", "10 MB", "21 MB", "1 GB", "5.9 GB", "38 GB"))
        assertThat(line(row(3, bytes = 210_000), plain = true)).isEqualTo("210 KB to download")
    }

    @Test
    fun `the size of new chapters is a sum of what is known, and a guess says so`() {
        val usual = Usual.of(listOf(row(1, bytes = 8_000_000), row(2, bytes = 8_400_000)))
        fun size(vararg some: ChapterRow, by: Usual = Usual.NONE) = sizeWords(some.map { it.chapter }, by)
        assertThat(size(row(3, bytes = 8_100_000), row(4, bytes = 12_000_000))).isEqualTo("20 MB")
        assertThat(size(row(3, bytes = 8_100_000), row(4), by = usual)).isEqualTo("about 16 MB")
        assertWithMessage("too little would be a lie").that(size(row(3, bytes = 8_100_000), row(4))).isEqualTo("24 pages")
    }

    @Test
    fun `a title with an accent stands where somebody looks for it`() {
        val titles = listOf("Zorro", "Élan", "Ødland", "eden", "Łódź", "Orbit", "Lodge", "Straße 2", "Strasse 10", "가람", "Æon")
        val rows = titles.mapIndexed { i, title -> SeriesRow(Series(id = i.toLong(), key = title, title = title, addedAt = 0), 1, 0, 0, 0, 0, 0) }
        assertThat(rows.sortedWith(Sort.TITLE.order()).map { it.series.title }).containsExactly("Æon", "eden", "Élan", "Lodge", "Łódź", "Ødland", "Orbit", "Straße 2", "Strasse 10", "Zorro", "가람").inOrder()
    }

    @Test
    fun `what Yomu did by itself is told with its day`() {
        fun at(day: String) = Instant.parse("${day}T12:00:00Z").toEpochMilli()
        val made = MadeRoom(at("2026-12-03"), 12, 140_000_000)
        assertThat(made.words(at("2026-12-25"))).isEqualTo("Yomu removed 12 chapters you’d read, 140 MB, on 3 December.")
        assertThat(made.words(at("2027-01-05"))).isEqualTo("Yomu removed 12 chapters you’d read, 140 MB, on 3 December 2026.")
        assertThat(MadeRoom.of("${made.and(MadeRoom(made.at + 1000, 1, 10_000_000))}")!!.words(made.at)).isEqualTo("Yomu removed 13 chapters you’d read, 150 MB, on 3 December.")
        assertThat(made.and(MadeRoom(at("2026-12-05"), 1, 10_000_000)).words(made.at)).isEqualTo("Yomu removed 1 chapter you’d read, 10 MB, on 5 December.")
        assertThat(MadeRoom.of("nonsense")).isNull()

        fun damaged(from: String) = Damage(0, at(from), false).words(at("2026-12-25"))
        assertThat(damaged("2026-12-22")).isEqualTo("Yomu’s list was damaged. This is how it was on Tuesday.")
        assertThat(damaged("2026-12-25")).isEqualTo("Yomu’s list was damaged. This is how it was earlier today.")
        assertThat(damaged("2026-12-03")).isEqualTo("Yomu’s list was damaged. This is how it was on 3 December.")
        assertThat(Waiting(setOf(1), Waiting.FROM_FILE).words()).isEqualTo("1 comic is back, its chapters aren’t yet")
        assertThat(Waiting(setOf(1, 2), Waiting.MOVED_TOLD).words()).isEqualTo("Your comics are here, their chapters aren’t yet")
    }

    @Test
    fun `a number finds its chapter, or the first one after it`() {
        val rows = listOf("1", "2", "2.5", "10", "12").mapIndexed { i, number -> row(i + 1).let { it.copy(chapter = it.chapter.copy(number = number)) } }
        fun found(typed: String) = rows.numbered(typed)?.chapter?.number
        assertThat(found("2")).isEqualTo("2")
        assertThat(found("2,5")).isEqualTo("2.5")
        assertThat(found("002")).isEqualTo("2")
        assertThat(found("3")).isEqualTo("10")
        assertThat(found("13")).isNull()
        assertThat(found("")).isEqualTo("1")
        assertThat(found("abc")).isNull()
        // Names without numbers are counted.
        val named = rows.map { it.copy(chapter = it.chapter.copy(number = null)) }
        assertThat(named.numbered("3")).isEqualTo(named[2])
        assertThat(named.numbered("9")).isNull()
    }
}
