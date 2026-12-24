package yomu.comic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class NamesTest {
    @Test
    fun `chapter 2 comes before chapter 10`() {
        val names = listOf("Chapter 10", "chapter 2", "Chapter 1", "Chapter 02b", "Chapter 10.5", "Chapter 9")
        assertThat(names.sortedWith(NaturalOrder)).containsExactly(
            "Chapter 1", "chapter 2", "Chapter 02b", "Chapter 9", "Chapter 10", "Chapter 10.5",
        ).inOrder()
    }

    @Test
    fun `numbers longer than any number type still sort`() {
        val names = listOf("p99999999999999999999999", "p100000000000000000000000", "p5")
        assertThat(names.sortedWith(NaturalOrder)).containsExactly(names[2], names[0], names[1]).inOrder()
    }

    @Test
    fun `names that only differ in zeros or capitals always sort the same way`() {
        assertThat(NaturalOrder.compare("01", "1")).isNotEqualTo(0)
        assertThat(NaturalOrder.compare("01", "1")).isEqualTo(-NaturalOrder.compare("1", "01"))
        assertThat(NaturalOrder.compare("a", "a")).isEqualTo(0)
    }

    @Test
    fun `reads the ways people name chapter files`() {
        val cases = mapOf(
            "The Lantern Courier - Chapter 044.cbz" to ChapterName("The Lantern Courier", null, "44", null),
            "The Lantern Courier Ch.44.5 - The wrong address.cbz" to ChapterName("The Lantern Courier", null, "44.5", "The wrong address"),
            "Lantern_Courier_v02_c012.cbz" to ChapterName("Lantern Courier", "2", "12", null),
            "[Lamp Post] Salt Tower - c007 (v02) [Digital].cbz" to ChapterName("Salt Tower", "2", "7", null),
            "044.cbz" to ChapterName(number = "44"),
            "44 - The wrong address.cbz" to ChapterName(number = "44", title = "The wrong address"),
            "44. The wrong address" to ChapterName(number = "44", title = "The wrong address"),
            "Chapter 44" to ChapterName(number = "44"),
            "Episode 12 Rain" to ChapterName(number = "12", title = "Rain"),
            "Ep. 7" to ChapterName(number = "7"),
            "Salt Tower #12" to ChapterName("Salt Tower", null, "12", null),
            "Salt Tower 012 (2021) (Digital).cbz" to ChapterName("Salt Tower", null, "12", null),
            "2001 Nights - Chapter 3.cbz" to ChapterName("2001 Nights", null, "3", null),
            "Volume 3.cbz" to ChapterName(volume = "3"),
            "Moss Kingdom Vol. 4.zip" to ChapterName("Moss Kingdom", "4", null, null),
            "Deep Line S2 Ep10" to ChapterName("Deep Line", "2", "10", null),
            "第44話" to ChapterName(number = "44"),
            "제 7화" to ChapterName(number = "7"),
            "Moss Kingdom.cbz" to ChapterName(title = "Moss Kingdom"),
            "Paper Crane Academy" to ChapterName(title = "Paper Crane Academy"),
        )
        for ((name, expected) in cases) assertWithMessage(name).that(readChapterName(name)).isEqualTo(expected)
    }

    @Test
    fun `no name makes the reader of names fail`() {
        for (name in listOf("", ".", ".cbz", "()", "[", "|", "#", "ch", "v", "- - -", "chapter", "\u0000", "99999999999")) readChapterName(name)
    }

    @Test
    fun `a series is the same one under small differences in writing`() {
        assertThat(seriesKey("The Lantern  Courier")).isEqualTo(seriesKey("the lantern-courier"))
        assertThat(seriesKey("???")).isEqualTo("???")
        assertThat(readSeriesName("[Lamp Post] Salt_Tower (2021)")).isEqualTo("Salt Tower")
    }

    @Test
    fun `chapter numbers lose their zeros in front and nothing else`() {
        assertThat(listOf("044", "44.5", "0", "000", "00.5", "10.10").map(::numberLabel)).containsExactly("44", "44.5", "0", "0", "0.5", "10.10").inOrder()
        assertThat(listOf("11", null, "10.5", "9", "10.10", "10", "10.1", "x").sortedWith(NumberOrder).take(6))
            .containsExactly("9", "10", "10.1", "10.10", "10.5", "11").inOrder()
    }

    @Test
    fun `leftovers of a computer are not pages`() {
        assertThat(isImageFile("__MACOSX/._001.jpg")).isFalse()
        assertThat(isImageFile("a/._001.jpg")).isFalse()
        assertThat(isImageFile("Thumbs.db")).isFalse()
        assertThat(isImageFile("a/001.JPG")).isTrue()
    }
}
