package io.github.abuctf.yomu

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.library.Usual
import io.github.abuctf.yomu.library.factWords
import io.github.abuctf.yomu.library.licenseName
import io.github.abuctf.yomu.library.lineWords
import io.github.abuctf.yomu.library.numbered
import io.github.abuctf.yomu.library.peopleWords
import io.github.abuctf.yomu.library.withLicenseInOnePiece
import io.github.abuctf.yomu.look.LookAt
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
        assertThat(factWords(some(39, 1..3, 8..9), null, null)).isEqualTo("39 chapters. 5 are ready to read.")
        assertThat(factWords(some(8, 1..8), null, "Home")).isEqualTo("8 chapters, from Home. All are ready to read.")
        assertThat(factWords(some(1, 1..1), true, null)).isEqualTo("1 chapter, finished.")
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

    @Test
    fun `the line of a chapter says which one it is and what is with it`() {
        fun line(row: ChapterRow, waits: Status? = null, next: Boolean = false, usual: Usual = Usual.NONE, plain: Boolean = false) = lineWords(row, waits, "Komga", next, usual, plain)
        fun waits(done: Int, why: Why? = null, active: Boolean = false) = Status(Label("", "", ""), yomu.engine.State.WANTED, done, 8, active = active, why = why)
        assertThat(line(row(14, State.READY, "The Dragon’s Tooth"))).isEqualTo("Chapter 14, on this phone")
        // Its name is "Chapter 14" already.
        assertThat(line(row(14, State.READY))).isEqualTo("On this phone")
        assertThat(line(row(13, State.READY, "The Pyjama Party", part = 0.4))).isEqualTo("Chapter 13, 5 of 12 pages read")
        assertThat(line(row(12, State.READY, "Autumn Clearout", part = 1.0, finished = true))).isEqualTo("Chapter 12, read")
        assertThat(line(row(12, title = "Autumn Clearout", bytes = 12_000_000, part = 1.0, finished = true))).isEqualTo("Chapter 12, read, 12 MB")
        assertThat(line(row(17, title = "A Fresh Start", bytes = 12_000_000))).isEqualTo("Chapter 17, 12 MB")
        assertThat(line(row(17, title = "A Fresh Start"))).isEqualTo("Chapter 17, 12 pages")
        assertThat(line(row(17, title = "A Fresh Start"), usual = Usual(9_000_000, 1_000_000))).isEqualTo("Chapter 17, about 12 MB")
        assertThat(line(row(22, title = "The Voting System", bytes = 13_000_000), waits(0), next = true)).isEqualTo("Chapter 22, next")
        assertThat(line(row(23, title = "Take a Chance", bytes = 15_000_000), waits(0))).isEqualTo("Chapter 23, 15 MB")
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, active = true))).isEqualTo("Chapter 21, 5 of 8 pages")
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, Why.NO_CONNECTION))).isEqualTo("Chapter 21, 5 of 8 pages, waiting for internet")
        // A name keeps its large letter.
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, Why.SERVER_BUSY))).isEqualTo("Chapter 21, 5 of 8 pages, Komga asked for a break")
        assertThat(line(row(21), waits(0, Why.PAGES_GONE))).isEqualTo("Komga has lost some pages")
        assertThat(line(row(9, State.GONE, "The Remedy"))).isEqualTo("Chapter 9, the file isn’t there anymore")
        // The number stands beside it.
        assertThat(line(row(3, bytes = 21_000_000), plain = true)).isEqualTo("21 MB to download")
        assertThat(line(row(3, State.READY, "Salt"), plain = true)).isEqualTo("On this phone")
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
