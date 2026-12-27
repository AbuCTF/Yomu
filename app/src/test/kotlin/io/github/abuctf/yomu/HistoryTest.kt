package io.github.abuctf.yomu

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.Slept
import io.github.abuctf.yomu.data.dayOf
import io.github.abuctf.yomu.library.chapterWords
import io.github.abuctf.yomu.library.dateWords
import io.github.abuctf.yomu.library.dayTitle
import io.github.abuctf.yomu.reader.Reader
import io.github.abuctf.yomu.reader.Watch
import io.github.abuctf.yomu.reader.WayBack
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.comic.Place

/** What was read on which day, and for how long. */
@RunWith(AndroidJUnit4::class)
class HistoryTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private lateinit var phone: Phone
    private val library get() = phone.graph.library
    private val today = dayOf(System.currentTimeMillis())

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics").also { samples.copyRecursively(it) })
        phone.addComics()
        phone.size(360, 800)
    }

    @After
    fun tearDown() = phone.close()

    private suspend fun days() = library.history(1000).first()
    private suspend fun all() = days().flatMap { it.comics }.flatMap { it.chapters }

    /** Until so much time is written down. */
    private suspend fun until(what: (Long) -> Boolean) = withTimeout(60_000) { while (!what(all().sumOf { it.time })) delay(10) }

    /** Somebody has read [minutes] in it so many [days] ago. */
    private suspend fun sat(title: String, chapter: Int, days: Long, minutes: Int) {
        val (series, row) = phone.series(title).let { it to phone.chapters(title)[chapter] }
        library.remember(listOf(Sitting(today - days, series.key, row.key, title, "Chapter ${row.number}", minutes * 60_000L, System.currentTimeMillis() - days * 86_400_000 + chapter)))
    }

    /** A reader without a screen, with a clock that only goes on when a test wants it to. */
    private suspend fun reads(title: String, hasHistory: Boolean = true, block: suspend (Reader, (Int) -> Unit) -> Unit) {
        val (job, writing) = SupervisorJob() to SupervisorJob()
        val here = currentCoroutineContext()
        var now = 1_000_000L
        try {
            val reader = Reader(library, { phone.graph.downloads }, phone.series(title).id, CoroutineScope(here + job), CoroutineScope(here + writing), clock = { now }, hasHistory = { hasHistory })
            block(reader) { now += it * 1000L }
            writing.children.forEach { it.join() }
        } finally {
            job.cancelAndJoin()
            writing.cancelAndJoin()
        }
    }

    private suspend fun Reader.opens(title: String, chapter: Int) {
        val row = phone.chapters(title)[chapter]
        read(row.id)
        withTimeout(60_000) { while (current?.chapter?.id != row.id) delay(10) }
    }

    /** The one before it as well. */
    private suspend fun Reader.opensAbove() = withTimeout(60_000) {
        while (open.size < 2) {
            prepareBefore(goesUp = true)
            delay(10)
        }
        open
    }

    private fun Reader.at(part: Double, end: Boolean = false) = isAt(current!!, Place(0, part), part, end, part * 10)

    @Test
    fun `the time between two movements counts, and a page that was left open doesn't`() {
        var now = 0L
        val watch = Watch { now }
        watch.moves()
        now = 30_000
        watch.moves()
        now = 45_000
        assertThat(watch.take()).isEqualTo(45_000)
        assertThat(watch.take()).isEqualTo(0)
        // Somebody fell asleep over it.
        now += 3_600_000
        watch.moves()
        assertThat(watch.take()).isEqualTo(120_000)
        // There is nothing to read until something moves again.
        now += 10_000
        watch.rests()
        now += 60_000
        watch.moves()
        now += 5_000
        assertThat(watch.take()).isEqualTo(15_000)
        now += 400
        assertWithMessage("less than a second waits").that(watch.take()).isEqualTo(0)
        now += 700
        assertThat(watch.take()).isEqualTo(1_100)
        now += 20_000
        watch.begins()
        now += 2_000
        assertThat(watch.take()).isEqualTo(2_000)
        // The app is off the screen, and what moves there moves by itself.
        watch.leaves()
        now += 30_000
        watch.moves()
        now += 30_000
        watch.begins()
        now += 30_000
        assertThat(watch.take()).isEqualTo(0)
        watch.comesBack()
        now += 3_000
        assertThat(watch.take()).isEqualTo(3_000)
    }

    @Test
    fun `reading is written down with its chapter and its time, and a look into another chapter isn't`() = test {
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 0)
            wait(20)
            reader.at(0.3)
            reader.save()
            wait(25)
            reader.at(0.6)
            wait(5)
            reader.save()
            // For a moment.
            reader.opens("The Lantern Courier", 2)
            wait(1)
            reader.at(0.1)
            reader.save()
        }
        val one = days().single()
        assertThat(one.day).isEqualTo(today)
        assertThat(one.comics.single().title).isEqualTo("The Lantern Courier")
        assertThat(all().map { it.chapter to it.time }).containsExactly("Chapter 1" to 50_000L)
        assertThat(library.timeIn(phone.series("The Lantern Courier").id).first()).isEqualTo(50_000)
        assertThat(library.dayTimes.first().map { it.day to it.time }).containsExactly(today to 50_000L)
    }

    @Test
    fun `nothing is written down while the app is in the background, or for somebody who wants no history`() = test {
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 0)
            wait(30)
            reader.at(0.3)
            wait(10)
            reader.leaves()
            wait(100)
            reader.at(0.4)
            wait(100)
            reader.comesBack()
            wait(3)
            reader.save()
        }
        assertThat(all().single().time).isEqualTo(43_000)
        reads("The Lantern Courier", hasHistory = false) { reader, wait ->
            reader.opens("The Lantern Courier", 1)
            wait(60)
            reader.at(0.5)
            reader.save()
        }
        assertThat(all()).hasSize(1)
        assertWithMessage("the place is kept all the same").that(phone.progress("The Lantern Courier", 1)!!.part).isGreaterThan(0.0)
    }

    @Test
    fun `what ran through while somebody slept leaves the history with a way back, and what they had read before stays`() = test {
        val row = phone.chapters("The Lantern Courier")[0]
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 0)
            wait(30)
            reader.at(0.2)
            reader.runsAlone()
            val from = WayBack(row.id, Place(0, 0.2), 0.2f, "20%")
            for (i in 1..5) {
                wait(60)
                reader.at(0.2 + i * 0.1)
                reader.save()
            }
            reader.ranAlone(7.0, from)
            assertThat(reader.wayBack!!.slept.sumOf { it.time }).isEqualTo(300_000)
            until { it == 330_000L }
            // Nobody has touched it yet.
            wait(90)
            reader.at(0.7)
            wait(60)
            reader.goBack()
            until { it == 30_000L }
            wait(10)
            reader.at(0.2)
            reader.save()
            until { it == 40_000L }
        }
        assertThat(phone.progress("The Lantern Courier", 0)!!.part).isWithin(0.01).of(0.2)
    }

    @Test
    fun `a look at the chapter above is in no history, and the one that somebody reads goes on counting after it`() = test {
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 1)
            wait(30)
            reader.at(0.2)
            val (above, second) = reader.opensAbove()
            fun looksUp() = reader.isAt(above, Place(0, 0.9), 0.95, hasSeenEnd = true, way = 9.5)
            wait(10)
            looksUp()
            wait(8)
            reader.isAt(second, Place.Start, 0.0, hasSeenEnd = false, way = 0.0)
            wait(5)
            reader.save()
            until { it == 45_000L }
            // This time they go on up there, and then all of it was reading.
            looksUp()
            wait(15)
            reader.isAt(above, Place(0, 0.5), 0.5, hasSeenEnd = false, way = 5.0)
            wait(5)
            reader.save()
            until { it == 65_000L }
        }
        assertThat(all().map { it.chapter to it.time }).containsExactly("Chapter 1" to 20_000L, "Chapter 2" to 45_000L)
    }

    @Test
    fun `a chapter that somebody raced through leaves the history with the way back`() = test {
        val rows = phone.chapters("The Lantern Courier")
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 0)
            wait(30)
            reader.at(0.2)
            reader.save()
            withTimeout(60_000) { while (reader.open.size < 3) {
                if (reader.goOn() == null) reader.prepareNext()
                delay(10)
            } }
            val (one, two, three) = reader.open
            val stroke = reader.touched(WayBack(rows[0].id, Place(0, 0.2), 0.2f, "20%"))
            // It moved by itself, and the finger on it begins that anew.
            reader.runsAlone()
            wait(2)
            reader.isAt(one, Place(0, 0.9), 0.95, hasSeenEnd = true, way = 9.5)
            reader.isAt(two, Place.Start, 0.0, hasSeenEnd = false, way = 0.0)
            wait(25)
            reader.isAt(two, Place(0, 0.9), 0.95, hasSeenEnd = true, way = 9.5)
            reader.isAt(three, Place.Start, 0.0, hasSeenEnd = false, way = 0.0)
            reader.raced(0.0, stroke)
            assertThat(reader.wayBack!!.unread).containsExactly(rows[0].id, rows[1].id)
            // Nobody was asleep, so the time where they have landed counts.
            wait(25)
            reader.isAt(three, Place(0, 0.1), 0.1, hasSeenEnd = false, way = 1.0)
            reader.save()
            until { it == 82_000L }
            reader.goBack()
            until { it == 57_000L }
        }
        assertThat(all().map { it.chapter to it.time }).containsExactly("Chapter 1" to 32_000L, "Chapter 3" to 25_000L)
        assertThat(phone.progress("The Lantern Courier", 1)).isNull()
    }

    @Test
    fun `what somebody has read for a few seconds before a look up counts once they read on`() = test {
        reads("The Lantern Courier") { reader, wait ->
            // Neither begun nor the next one.
            reader.opens("The Lantern Courier", 2)
            val (above, third) = reader.opensAbove()
            wait(8)
            reader.at(0.1)
            reader.isAt(above, Place(0, 0.9), 0.95, hasSeenEnd = true, way = 9.5)
            wait(3)
            reader.isAt(third, Place.Start, 0.0, hasSeenEnd = false, way = 0.0)
            wait(6)
            reader.save()
        }
        assertThat(all().map { it.chapter to it.time }).containsExactly("Chapter 3" to 14_000L)
    }

    @Test
    fun `whoever goes on from where they were carried to reads again from there`() = test {
        val row = phone.chapters("The Lantern Courier")[0]
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 0)
            wait(30)
            reader.at(0.2)
            reader.runsAlone()
            reader.ranAlone(2.0, WayBack(row.id, Place(0, 0.2), 0.2f, "20%"))
            // Nothing has gone by, so this is like any other place.
            assertThat(reader.wayBack!!.ranAlone).isFalse()
            reader.at(0.2)
            reader.runsAlone()
            wait(60)
            reader.at(0.4)
            reader.ranAlone(4.0, WayBack(row.id, Place(0, 0.2), 0.2f, "20%"))
            wait(600)
            reader.at(0.9)
            assertThat(reader.wayBack).isNull()
            reader.at(0.9)
            wait(15)
            reader.save()
        }
        assertThat(all().single().time).isEqualTo(105_000)
    }

    @Test
    fun `a chapter that ran through on its own is nobody's time, also if it had been read before`() = test {
        val (series, rows) = phone.series("The Lantern Courier").let { it to phone.chapters("The Lantern Courier") }
        library.setRead(series, rows, read = true)
        reads("The Lantern Courier") { reader, wait ->
            reader.opens("The Lantern Courier", 0)
            reader.runsAlone()
            for (part in listOf(0.1, 0.3, 0.5)) {
                reader.at(part)
                wait(60)
            }
            reader.at(0.6)
            reader.ranAlone(6.0, WayBack(rows[0].id, Place(0, 0.1), 0.1f, "10%"))
            assertThat(reader.wayBack!!.ranAlone).isTrue()
            wait(30)
            reader.save()
            until { it == 180_000L }
            reader.goBack()
            until { it == 0L }
        }
        assertThat(all()).isEmpty()
    }

    @Test
    fun `nobody reads before they have seen the page, or before they go on from where they were carried to`() = test {
        val row = phone.chapters("The Lantern Courier")[0]
        reads("The Lantern Courier") { reader, wait ->
            // The page isn't here yet, and they look for it twice.
            reader.opens("The Lantern Courier", 0)
            reader.leaves()
            wait(60)
            reader.comesBack()
            wait(90)
            reader.at(0.1)
            reader.save()
        }
        assertThat(all()).isEmpty()
        reads("The Lantern Courier") { reader, wait ->
            // Android has ended the app in the night.
            reader.read(row.id, comesBack = true)
            reader.had(WayBack(row.id, Place(0, 0.05), 0.05f, "5%", slept = listOf(Slept(today, row.id, 60_000)), ranAlone = true))
            withTimeout(60_000) { while (reader.current?.chapter?.id != row.id) delay(10) }
            wait(90)
            reader.at(0.6)
            reader.leaves()
        }
        assertThat(all()).isEmpty()
    }

    @Test
    fun `the history outlives the comic, and what was taken out of it can come back`() = test {
        sat("Kite Season", 0, days = 1, minutes = 12)
        sat("Salt Tower", 0, days = 0, minutes = 3)
        library.remove(phone.series("Kite Season").id)
        val (salt, kite) = days().map { it.comics.single() }
        assertThat(kite.title).isEqualTo("Kite Season")
        assertThat(kite.series!!.hidden).isTrue()
        val gone = library.forget(kite)
        assertThat(days().map { it.comics.single().title }).containsExactly("Salt Tower")
        library.remember(gone)
        assertThat(days().map { it.comics.single().title }).containsExactly("Salt Tower", "Kite Season").inOrder()
        val all = library.forgetHistory()
        assertThat(days()).isEmpty()
        // Somebody reads on before they take that back.
        library.sat(phone.series("Salt Tower"), phone.chapters("Salt Tower")[0], 60_000)
        library.remember(all)
        assertThat(all().map { it.title to it.time }).containsExactly("Salt Tower" to 240_000L, "Kite Season" to 720_000L)
        assertThat(salt.time).isEqualTo(180_000)
    }

    @Test
    fun `the last days on which somebody has read come first, however long ago the others are`() = test {
        for (ago in listOf(0L, 3L, 40L, 400L, 900L)) sat("Salt Tower", 0, ago, 1)
        assertThat(library.history(3).first().map { today - it.day }).containsExactly(0L, 3L, 40L).inOrder()
        assertThat(library.history(30).first()).hasSize(5)
    }

    @Test
    fun `the screen shows each day with its comics, and leads to them`() = test {
        for (chapter in 0..2) sat("The Lantern Courier", chapter, days = 0, minutes = 9 + chapter)
        sat("Kite Season", 0, days = 0, minutes = 4)
        sat("Salt Tower", 0, days = 1, minutes = 48)
        sat("The Lantern Courier", 0, days = 3, minutes = 26)
        sat("Kite Season", 0, days = 5, minutes = 70)
        sat("Salt Tower", 0, days = 9, minutes = 0)
        phone.startInLibrary()
        phone.press("History")
        phone.waitFor("Today")
        phone.waitFor("2 h 58 min")
        phone.waitFor("read in the last 7 days.")
        phone.waitFor("Chapters 1 to 3")
        phone.shootAll("history")
        phone.press("${LocalDate.ofEpochDay(today - 5).dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }}, 1 h 10 min")
        phone.settle(12)
        phone.scrollTo(dateWords(today - 9, today))
        phone.shoot("history-below")
        phone.scrollTo("Today")
        compose.onNodeWithText("Chapters 1 to 3").performTouchInput { longClick() }
        phone.waitFor("Take it out of the history")
        phone.shoot("history-comic")
        phone.tap("Take it out of the history")
        phone.wasSaid("The Lantern Courier is out of the history")
        compose.waitUntil(60_000) { !phone.sees("Chapters 1 to 3") }
        phone.tap("Undo")
        phone.waitFor("Chapters 1 to 3")
        phone.tap("Chapters 1 to 3")
        phone.waitFor("You’ve read it for 56 min.")
        phone.back()
        phone.press("More")
        phone.waitFor("Keep a history")
        phone.shoot("history-more")
        phone.tap("Delete the history")
        phone.waitFor("Nothing read yet")
        phone.shoot("history-empty")
        phone.tap("Undo")
        phone.waitFor("Today")
    }

    @Test
    fun `a day and its chapters are said as somebody would say them`() {
        val day = LocalDate.of(2026, 12, 27).toEpochDay()
        assertThat(listOf(0, 1, 2, 6, 7, 400).map { dayTitle(day - it, day) }).containsExactly("Today", "Yesterday", "Friday", "Monday", "20 December", "22 November 2025").inOrder()
        fun words(vararg chapters: String) = chapters.map { Sitting(day, "s", it, "S", it, 0, 0) }.chapterWords()
        assertThat(words("Chapter 12")).isEqualTo("Chapter 12")
        assertThat(words("Chapter 13", "Chapter 12")).isEqualTo("Chapters 12 and 13")
        assertThat(words("Chapter 13", "Chapter 12", "Chapter 14")).isEqualTo("Chapters 12 to 14")
        assertThat(words("Chapter 1", "Chapter 12", "Chapter 14")).isEqualTo("3 chapters")
        assertThat(words("Epilogue", "Chapter 12")).isEqualTo("2 chapters")
        // Of two volumes.
        assertThat(words("Chapter 1", "Chapter 1")).isEqualTo("2 chapters")
        assertThat(words("Chapter 1", "Chapter 2", "Chapter 2")).isEqualTo("3 chapters")
    }
}
