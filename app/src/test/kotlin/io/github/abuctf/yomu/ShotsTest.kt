package io.github.abuctf.yomu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.abuctf.yomu.look.Look
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Every screen as a picture, in app/build/shots. Nothing is compared: a person looks at them. */
@RunWith(AndroidJUnit4::class)
class ShotsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        phone = Phone(compose, temporary.newFolder("Comics"))
        samples.copyRecursively(phone.card)
        val strip = samplePages("The last letter")
        phone.card.putCbz("Moss Kingdom/Moss Kingdom - Chapter 1 - Rain.cbz", *numbered(strip + strip).filterIndexed { i, _ -> i != 2 }.toTypedArray())
        phone.card.putCbz("Moss Kingdom/Moss Kingdom - Chapter 2 - Roots.cbz", "1.jpg" to strip[0], "2.jpg" to strip[1].copyOf(strip[1].size / 2), "3.jpg" to strip[2])
    }

    @After
    fun tearDown() = phone.close()

    private fun up(by: Float) = compose.onRoot().performTouchInput { swipe(Offset(centerX, height * 0.8f), Offset(centerX, height * 0.8f - by), 200) }

    private fun shelf() {
        phone.addComics()
        phone.read("Salt Tower", 0, 2, 0.6)
        phone.read("Kite Season", 0, 7, 1.0, finished = true)
        phone.read("The Lantern Courier", 0, 5, 1.0, finished = true)
        phone.read("The Lantern Courier", 1, 2, 0.38)
    }

    @Test
    fun `an empty library`() {
        phone.start()
        phone.tap("Library")
        for ((name, width, height) in SIZES) {
            phone.size(width, height)
            phone.shoot("empty-$name")
        }
        phone.size(360, 800, look = Look.DAY)
        phone.shoot("empty-day")
        phone.size(360, 800, text = 2f)
        phone.shoot("empty-large")
    }

    @Test
    fun `the library`() {
        shelf()
        phone.start()
        for ((name, width, height) in SIZES) {
            phone.size(width, height)
            phone.shoot("library-$name")
        }
        phone.size(360, 800, look = Look.DAY)
        phone.shoot("library-day")
        for (text in listOf(1.5f, 2f)) {
            phone.size(360, 800, text)
            phone.shoot("library-text-$text")
        }
        phone.size(360, 800)
        phone.press("Sort")
        phone.shoot("library-sort")
    }

    @Test
    fun `a series`() {
        shelf()
        phone.size(360, 800)
        phone.start()
        phone.tap("Moss Kingdom")
        phone.shoot("series-trouble")
        phone.press("Back")
        phone.size(320, 640)
        phone.shoot("library-again")
        phone.size(360, 800)
        phone.tap("Chapter 2, ", first = true)
        for ((name, width, height) in SIZES) {
            phone.size(width, height)
            phone.shoot("series-$name")
        }
        phone.size(360, 800, look = Look.DAY)
        phone.shoot("series-day")
        phone.size(915, 412, text = 1.3f)
        phone.shoot("series-sideways")
        phone.size(320, 640, text = 2f)
        phone.shoot("series-large")
        phone.size(360, 800)
        phone.press("More")
        phone.shoot("series-more")
    }

    @Test
    fun `settings`() {
        shelf()
        phone.start()
        phone.press("Settings")
        for ((name, width, height) in SIZES.take(3)) {
            phone.size(width, height)
            phone.shoot("settings-$name")
        }
        phone.size(360, 800, look = Look.DAY)
        phone.shoot("settings-day")
        phone.size(360, 800, text = 2f)
        phone.shoot("settings-large")
        phone.size(360, 800)
        compose.onNodeWithText("End of a chapter").performScrollTo()
        phone.shoot("settings-middle")
        phone.tap("End of a chapter")
        phone.shoot("settings-end")
    }

    @Test
    fun `a webtoon`() {
        shelf()
        phone.start()
        phone.size(360, 800)
        phone.tap("Continue")
        phone.shoot("strip-360")
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.waitFor("Chapters")
        for ((name, width, height) in SIZES) {
            phone.size(width, height)
            phone.shoot("controls-$name")
        }
        phone.size(800, 360)
        phone.shoot("controls-lying")
        phone.size(360, 800, text = 2f)
        phone.shoot("controls-large")
        phone.size(360, 800)
        phone.tap("Reading")
        phone.shoot("reading")
    }

    @Test
    fun `the light`() {
        shelf()
        phone.start()
        phone.size(360, 800)
        phone.tap("Continue")
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.tap("Light")
        phone.shoot("light")
    }

    @Test
    fun `the end of a chapter`() {
        shelf()
        phone.read("The Lantern Courier", 1, 5, 0.998)
        phone.start()
        phone.size(360, 800)
        phone.tap("Continue")
        up(500f)
        phone.shoot("end")
        phone.size(320, 640, text = 1.5f)
        phone.shoot("end-large")
    }

    @Test
    fun `broken pages`() {
        shelf()
        phone.read("Moss Kingdom", 0, 2, 0.2)
        phone.start()
        phone.size(360, 800)
        phone.tap("Continue")
        phone.shoot("missing")
        phone.size(360, 800, text = 2f)
        phone.shoot("missing-large")
    }

    @Test
    fun `a book`() {
        shelf()
        phone.start()
        phone.size(360, 800)
        phone.tap("Kite Season")
        phone.tap("Read chapter 2")
        phone.shoot("pages-360")
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.waitFor("Chapters")
        phone.shoot("pages-controls")
        phone.tap("Reading")
        phone.shoot("pages-reading")
    }

    /** docs/pictures has copies of these. */
    @Test
    fun `the pictures in the README`() {
        // A shelf as somebody has it who reads a lot. scripts/DrawCovers.java draws the covers.
        phone.card.listFiles()!!.filter { it.name == "Moss Kingdom" }.forEach { it.deleteRecursively() }
        val pages = samplePages("Salt Tower 001")
        for (cover in java.io.File("src/test/covers").listFiles()!!.sorted()) {
            val title = cover.nameWithoutExtension
            if (!java.io.File(phone.card, title).exists()) repeat(3) { phone.card.putCbz("$title/$title - Chapter ${it + 1}.cbz", *numbered(pages.map { page -> page.named("$title $it") })) }
            cover.copyTo(java.io.File(phone.card, "$title/cover.jpg"))
        }
        phone.addComics()
        for ((title, read) in listOf("Orbit Club" to 3, "Glass Harbor" to 1, "Winter Line" to 2, "Paper Tigers" to 1)) repeat(read) { phone.read(title, it, 3, 1.0, finished = true) }
        phone.read("Salt Tower", 0, 2, 0.6)
        phone.read("Kite Season", 0, 7, 1.0, finished = true)
        phone.read("The Lantern Courier", 0, 5, 1.0, finished = true)
        phone.read("The Lantern Courier", 1, 2, 0.38)
        phone.start()
        phone.size(360, 780)
        phone.tap("Continue")
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.shoot("readme-reader")
        phone.press("Back to the series")
        phone.shoot("readme-library")
        phone.tap("The Lantern Courier", first = true)
        phone.shoot("readme-series")
        phone.size(1180, 760)
        phone.shoot("readme-tablet")
    }

    private companion object {
        val SIZES = listOf(Triple("320", 320, 640), Triple("360", 360, 800), Triple("411", 411, 891), Triple("600", 600, 960), Triple("840", 1100, 840))
    }
}
