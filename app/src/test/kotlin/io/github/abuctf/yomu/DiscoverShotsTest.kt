package io.github.abuctf.yomu

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.abuctf.yomu.look.Look
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.engine.Net

/** Discover, the lists behind it and the search as pictures in app/build/shots, with the real comics. Nothing is compared: a person looks at them. */
@RunWith(AndroidJUnit4::class)
class DiscoverShotsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private val server = TestSource("home", "Home server")
    private val free = RealShelf(shelf)
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, server, free = free)
        free.fill(shelf) { count -> List(count) { i -> "Chapter ${i + 1}" to samplePages("First wind").map { it.named("$i") } } }
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
        server.close()
    }

    /** With a finger from one side of the button in front to the other. */
    private fun swipe(steps: Int = 1) = repeat(steps) {
        compose.onNodeWithText("Read chapter 1").performTouchInput { swipeLeft(right, left - 200f, 150) }
        phone.settle()
    }

    @Test
    fun `what is there to begin with`() {
        phone.start()
        phone.waitFor("Pepper&Carrot")
        phone.shootAll("discover")
        swipe()
        phone.shoot("discover-swiped")
        swipe(2)
        phone.shoot("discover-swiped-far")
        swipe()
        phone.shoot("discover-swiped-last")
    }

    @Test
    fun `the lists behind it`() {
        phone.start()
        phone.scrollTo("See all 17 comics")
        phone.tap("See all 17 comics")
        phone.waitFor("All 17 comics")
        phone.shootAll("comics-all")
        phone.tap("Dark")
        phone.shoot("comics-dark")
        phone.back()
        phone.scrollTo("See all 113 titles")
        phone.tap("See all 113 titles")
        phone.waitFor("Solo Leveling")
        phone.shootAll("popular-all")
        phone.tap("Omniscient Reader")
        phone.waitFor("Read on WEBTOON")
        phone.shootAll("popular-one")
        phone.back()
        phone.scrollTo("One Piece")
        phone.tap("One Piece")
        phone.waitFor("Read on VIZ")
        phone.shoot("popular-one-light")
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.waitFor("You’re offline")
        phone.shoot("popular-one-offline")
        // As somebody sees them who has chosen "Dimmed" before.
        phone.hardware.net.value = Net(online = true)
        phone.back()
        phone.back()
        phone.size(360, 800, look = Look.DIMMED)
        phone.scrollTo("See all 113 titles")
        phone.tap("See all 113 titles")
        phone.waitFor("Solo Leveling")
        phone.shoot("popular-all-dimmed")
        phone.back()
        phone.scrollTo("See all 17 comics")
        phone.tap("See all 17 comics")
        phone.waitFor("All 17 comics")
        phone.shoot("comics-all-dimmed")
    }

    @Test
    fun `looking for something`() {
        server.put("Salt Tower", *Array(8) { "${it + 1}. Night ${it + 1}" to samplePages("First wind") })
        phone.connect(server)
        phone.start()
        phone.search()
        phone.shoot("search")
        phone.type("salt tow")
        phone.waitFor("Salt Tower")
        phone.shoot("search-server")
        phone.type("towr")
        phone.waitFor("Tower of God")
        phone.shootAll("search-results")
        phone.type("pepper")
        phone.waitFor("Pepper&Carrot")
        phone.shoot("search-free")
        phone.type("zzebra moon")
        phone.waitFor("No match for")
        phone.shootAll("search-nothing")
        server.trouble = java.io.IOException("off")
        phone.type("order of")
        phone.waitFor("Home server didn’t answer.")
        phone.shoot("search-failed")
        phone.type("zzebra")
        phone.waitFor("Nothing so far")
        phone.shoot("search-nothing-yet")
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.type("order")
        phone.waitFor("No internet.")
        phone.shoot("search-offline")
        phone.graph.settings.change { it.copy(searches = listOf("towr", "paper tigers"), titles = phone.graph.shelf.elsewhere.value.take(2).map { title -> title.id }) }
        phone.press("Clear")
        phone.waitFor("Recent")
        phone.shootAll("search-recent")
    }

    /** On a screen that is as high as all of it. */
    @Test
    fun `everything below it`() {
        phone.start()
        phone.waitFor("Pepper&Carrot")
        for ((width, height) in listOf(360 to 2760, 800 to 3000, 320 to 2700)) {
            phone.size(width, height)
            phone.shoot("discover-whole" + if (width == 360) "" else "-$width")
        }
        phone.size(360, 2760, text = 1.5f)
        phone.shoot("discover-whole-large")
    }
}
