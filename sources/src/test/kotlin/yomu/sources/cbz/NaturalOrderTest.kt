package yomu.sources.cbz

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NaturalOrderTest {
    private fun ordered(vararg names: String) = assertEquals(names.toList(), names.toList().shuffled(Random(7)).sortedWith(naturalOrder))

    @Test fun `numbers count as numbers`() = ordered("page 1.jpg", "page 2.jpg", "page 10.jpg", "page 100.jpg")

    @Test fun `folders are compared before the files in them`() =
        ordered("Ch 2/9.jpg", "Ch 2/10.jpg", "Ch 10/1.jpg", "Ch 10.5/1.jpg", "Ch 11/1.jpg")

    @Test fun `a longer name goes after the shorter one it starts with`() = ordered("1.jpg", "1-2.jpg", "1a.jpg", "2.jpg")

    @Test fun `capitals do not matter`() = ordered("Page 1.jpg", "page 2.jpg", "PAGE 3.jpg")

    @Test fun `leading zeros do not matter`() = ordered("001.jpg", "2.jpg", "03.jpg", "0010.jpg")

    @Test fun `folders that differ only in zeros or capitals stay apart`() {
        ordered("Ch 01/1.jpg", "Ch 01/2.jpg", "Ch 1/1.jpg", "Ch 1/2.jpg", "Ch 2/1.jpg")
        ordered("Extra/1.jpg", "Extra/2.jpg", "extra/1.jpg", "extra/2.jpg")
    }

    @Test fun `numbers too long for any number type`() =
        ordered("99999999999999999999999998.jpg", "99999999999999999999999999.jpg", "100000000000000000000000000.jpg")

    @Test fun `full-width digits are digits`() = ordered("第１話/1.jpg", "第2話/1.jpg", "第１０話/1.jpg")

    @Test fun `only equal names are equal`() {
        assertEquals(0, naturalOrder.compare("a/1.jpg", "a/1.jpg"))
        assertTrue(naturalOrder.compare("a/1.jpg", "a/01.jpg") != 0)
        assertTrue(naturalOrder.compare("a/1.jpg", "A/1.jpg") != 0)
    }

    @Test fun `the order never contradicts itself`() {
        val random = Random(42)
        val names = List(160) { List(random.nextInt(1, 7)) { "01２aB/.- é~".random(random) }.joinToString("") }
        for (a in names) for (b in names) {
            val ab = naturalOrder.compare(a, b)
            assertEquals(-ab.coerceIn(-1, 1), naturalOrder.compare(b, a).coerceIn(-1, 1), "$a | $b")
            if (ab <= 0) for (c in names) if (naturalOrder.compare(b, c) <= 0) assertTrue(naturalOrder.compare(a, c) <= 0, "$a | $b | $c")
        }
    }
}
