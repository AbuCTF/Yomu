package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.library.factWords
import io.github.abuctf.yomu.library.licenseName
import io.github.abuctf.yomu.library.lineWords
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
        assertThat(factWords(some(39), null, null)).isEqualTo("39 chapters.")
        assertThat(factWords(some(39, 13..20), false, null)).isEqualTo("39 chapters. 13 to 20 are on this phone.")
        assertThat(factWords(some(39, 13..13), true, null)).isEqualTo("39 chapters, finished. Chapter 13 is on this phone.")
        assertThat(factWords(some(39, 1..3, 8..9), null, null)).isEqualTo("39 chapters. 5 are on this phone.")
        assertThat(factWords(some(8, 1..8), null, "Home")).isEqualTo("8 chapters, from Home. All are on this phone.")
        assertThat(factWords(some(1, 1..1), true, null)).isEqualTo("1 chapter, finished. It is on this phone.")
        assertThat(factWords(listOf(row(1, State.READY, kind = Kind.ZIP), row(2, State.READY, kind = Kind.ZIP)), null, null)).isEqualTo("2 chapters.")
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
        fun line(row: ChapterRow, waits: Status? = null) = lineWords(row, waits, "Komga")
        fun waits(done: Int, why: Why? = null, active: Boolean = false) = Status(Label("", "", ""), yomu.engine.State.WANTED, done, 8, active = active, why = why)
        assertThat(line(row(14, State.READY, "The Dragon’s Tooth"))).isEqualTo("Chapter 14, on this phone" to false)
        assertThat(line(row(14, State.READY))).isEqualTo("On this phone" to false)
        assertThat(line(row(13, State.READY, "The Pyjama Party", part = 0.4))).isEqualTo("Chapter 13, 5 of 12 pages read" to false)
        assertThat(line(row(12, State.READY, "Autumn Clearout", part = 1.0, finished = true))).isEqualTo("Chapter 12, read" to false)
        assertThat(line(row(17, title = "A Fresh Start", bytes = 12_000_000))).isEqualTo("Chapter 17, 12 MB to download" to false)
        assertThat(line(row(17, title = "A Fresh Start"))).isEqualTo("Chapter 17, 12 pages" to false)
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, active = true))).isEqualTo("Chapter 21, 5 of 8 pages" to false)
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, Why.NO_CONNECTION))).isEqualTo("Chapter 21, 5 of 8 pages, waiting for internet" to false)
        // A name keeps its large letter.
        assertThat(line(row(21, title = "The Magic Contest"), waits(5, Why.SERVER_BUSY)).first).isEqualTo("Chapter 21, 5 of 8 pages, Komga asked for a break")
        assertThat(line(row(21), waits(0, Why.PAGES_GONE))).isEqualTo("Komga has lost some pages" to true)
    }
}
