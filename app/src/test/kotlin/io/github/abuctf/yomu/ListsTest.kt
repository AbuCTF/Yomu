package io.github.abuctf.yomu

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.ReadingList
import io.github.abuctf.yomu.data.listName
import io.github.abuctf.yomu.library.keepForLists
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Reading lists of somebody's own. They have nothing to do with what is downloaded. */
@RunWith(AndroidJUnit4::class)
class ListsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val source = TestSource()
    private lateinit var card: File
    private lateinit var phone: Phone
    private val graph get() = phone.graph
    private val library get() = graph.library

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        card = temporary.newFolder("Comics").also { samples.resolve("Kite Season").copyRecursively(it.resolve("Kite Season")) }
        phone = Phone(compose, card, source)
        for (title in TITLES) source.put(title, *List(2) { i -> "Chapter ${i + 1}" to samplePages("The last letter").take(2).map { it.named("$title $i") } }.toTypedArray())
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun take(title: String) {
        val id = graph.downloads.take(graph.downloads.look(source.search(title).items.single { it.title == title }), Keep.ALL, newToo = true)
        withTimeout(60_000) { library.shelf.first { all -> all.any { it.series.id == id && it.ready == 2 } } }
    }

    private suspend fun lists(what: (List<ReadingList>) -> Boolean = { true }) = withTimeout(60_000) { library.lists.first(what) }
    /** In the list to choose from. Below it the library has the same titles. */
    private fun tick(title: String) {
        compose.onNode(hasText(title, substring = true) and isToggleable()).performScrollTo().performClick()
        phone.settle()
    }

    private suspend fun names() = lists().map { it.name }
    private suspend fun key(title: String) = phone.series(title).key

    @Test
    fun `a list has a name of its own, and no two have the same`() = test {
        assertThat(listOf("  For   the\ntrain ", " ", "", "a".repeat(60)).map { it.listName() }).containsExactly("For the train", null, null, "a".repeat(40)).inOrder()
        val train = library.newList("For the train")!!
        val weekend = library.newList("Weekend")!!
        assertThat(library.newList(" for the  TRAIN")).isEqualTo(train)
        assertThat(library.newList("  ")).isNull()
        assertThat(names()).containsExactly("For the train", "Weekend").inOrder()
        assertThat(library.renameList(weekend, "For the Train")).isFalse()
        assertThat(library.renameList(weekend, " ")).isFalse()
        assertWithMessage("its own name in other letters").that(library.renameList(train, "For The Train")).isTrue()
        assertThat(library.renameList(weekend, "Sunday")).isTrue()
        library.putFirst(weekend)
        assertThat(names()).containsExactly("Sunday", "For The Train").inOrder()
        assertThat(library.newList("Last")).isNotNull()
        assertThat(names()).containsExactly("Sunday", "For The Train", "Last").inOrder()
    }

    @Test
    fun `a comic is on its lists again when it comes back, also under a new name`() = test {
        phone.addComics()
        val list = library.newList("Weekend")!!
        library.putOn(list, listOf(key("Kite Season")))
        library.putOn(list, listOf(key("Kite Season")))
        assertThat(lists().single().keys).containsExactly(key("Kite Season"))
        val id = phone.series("Kite Season").id
        library.remove(id)
        library.putBack(id)
        assertThat(lists().single().keys).containsExactly(key("Kite Season"))
        File(card, "Kite Season").renameTo(File(card, "Kites"))
        library.lookNow()
        withTimeout(60_000) { library.shelf.first { all -> all.any { it.series.title == "Kites" } } }
        assertThat(lists().single().keys).containsExactly(key("Kites"))
    }

    @Test
    fun `a list that was deleted comes back with everything on it, and one that is gone takes nothing`() = test {
        val list = library.newList("Weekend")!!
        val other = library.newList("Sunday")!!
        library.putOn(list, List(1200) { "comic $it" })
        library.putOn(other, listOf("comic 1"))
        val gone = library.deleteList(list)!!
        assertThat(library.deleteList(list)).isNull()
        library.putOn(list, listOf("comic 1"))
        assertThat(lists { it.size == 1 }.single().keys).containsExactly("comic 1")
        library.bringBack(gone)
        assertThat(lists { it.size == 2 }.first { it.name == "Weekend" }.keys).hasSize(1200)
        assertThat(names()).containsExactly("Weekend", "Sunday").inOrder()
        // Somebody makes another one with that name before they take it back.
        library.deleteList(list)
        library.putOn(library.newList("weekend")!!, listOf("another"))
        library.bringBack(gone)
        assertThat(lists().single { it.name == "weekend" }.keys).hasSize(1201)
    }

    @Test
    fun `somebody makes a list on the page of a comic, and the library shows only that`() = test {
        phone.start()
        for (title in TITLES) take(title)
        phone.tap("Library")
        phone.waitFor("New list")
        phone.scrollTo("Salt Tower")
        phone.tap("Salt Tower", first = true)
        phone.press("More")
        phone.waitFor("Make one of your own")
        phone.tap("Lists")
        phone.type("For the train", into = "Name of the list")
        phone.shoot("lists-first")
        phone.tap("Make the list")
        lists { it.singleOrNull()?.keys?.size == 1 }
        phone.waitFor("New list")
        library.newList("Weekend")
        phone.waitFor("Weekend")
        phone.tap("Weekend")
        lists { all -> all.all { it.keys.size == 1 } }
        phone.shootAll("lists-comic", wide = false)
        phone.tap("Weekend")
        lists { all -> all.last().keys.isEmpty() }
        phone.closeSheet()
        phone.back()
        phone.filter("For the train")
        phone.waitFor("1 comic")
        phone.scrollTo("Salt Tower")
        assertThat(phone.sees("Glass Harbor")).isFalse()
        // The empty one says how something gets on it.
        phone.filter("Weekend")
        phone.waitFor("Nothing is on this list yet")
        phone.tap("Choose its comics")
        phone.waitFor("Comics on “Weekend”")
        tick("Glass Harbor")
        lists { all -> all.last().keys.size == 1 }
        tick("Moss Kingdom")
        lists { all -> all.last().keys.size == 2 }
        phone.shootAll("list-choose", wide = false)
        phone.tap("Done")
        phone.waitFor("2 comics")
        phone.shootAll("library-list")
        // Its comics leave the library, and nobody says that they were never on it.
        for (title in listOf("Glass Harbor", "Moss Kingdom")) library.remove(phone.series(title).id)
        phone.waitFor("2 of its comics aren’t in your library right now. When they come back, they’re on this list again.")
        phone.shoot("library-list-away")
        phone.tap("Change the list")
        phone.waitFor("2 of its comics aren’t in your library right now")
        phone.closeSheet()
        library.remove(phone.series("Salt Tower").id)
        phone.filter("For the train")
        phone.waitFor("1 of its comics isn’t in your library right now. When it comes back, it’s on this list again.")
    }

    @Test
    fun `the chosen list stays in sight when the phone is turned, and only its row moves for that`() = test {
        for (name in listOf("For the train", "Long ones", "Weekend", "Once more")) library.newList(name)
        phone.size(360, 1400)
        phone.start()
        for (title in TITLES) {
            take(title)
            library.setRead(phone.series(title), phone.chapters(title).take(1), read = true)
        }
        for (title in listOf("Orbit Club", "Glass Harbor")) library.opened(phone.series(title).id)
        library.putOn(lists().last().id, TITLES.map { key(it) })
        phone.tap("Library")
        phone.waitFor("Also reading")
        fun chip() = compose.onNode(hasText("Once more") and isSelectable())
        fun isClear() {
            val (word, sort) = chip().assertIsSelected().getUnclippedBoundsInRoot() to compose.onNodeWithContentDescription("Sort").getUnclippedBoundsInRoot()
            assertThat(word.left.value).isAtLeast(0f)
            assertThat(word.right.value).isAtMost(sort.left.value - 23f)
        }
        chip().performScrollTo().performClick()
        phone.settle()
        isClear()
        // Whoever comes back from a comic finds it there, also when they turn the phone after that.
        phone.scrollTo("Salt Tower")
        phone.tap("Salt Tower", first = true)
        phone.waitFor("Chapter 2")
        phone.back()
        phone.waitFor("Also reading")
        isClear()
        phone.size(800, 360)
        phone.settle()
        assertWithMessage("the page stays at its top").that(compose.onNodeWithContentDescription("History").getUnclippedBoundsInRoot().top.value).isGreaterThan(0f)
        phone.size(360, 1400)
        phone.settle()
        isClear()
    }

    @Test
    fun `nobody hears that a name is taken by the list that has just got it`() = test {
        phone.start()
        for (title in TITLES) take(title)
        phone.tap("Library")
        compose.onNodeWithText("New list").performScrollTo().performClick()
        phone.settle()
        phone.type("For the train", into = "Name of the list")
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText("Make the list").performClick()
            lists { it.isNotEmpty() }
            repeat(40) {
                Thread.sleep(5)
                compose.mainClock.advanceTimeByFrame()
                assertThat(phone.sees("You have a list with this name")).isFalse()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        phone.waitFor("Comics on “For the train”")
    }

    @Test
    fun `a list is made, renamed, put first and deleted in the library, and its comics stay`() = test {
        phone.start()
        for (title in TITLES) take(title)
        library.newList("Weekend")
        phone.tap("Library")
        compose.onNodeWithText("New list").performScrollTo().performClick()
        phone.settle()
        phone.waitFor("Name of the list")
        phone.type("weekend", into = "Name of the list")
        phone.waitFor("You have a list with this name")
        phone.type("For the train", into = "Name of the list")
        phone.shoot("list-new")
        phone.tap("Make the list")
        phone.waitFor("Comics on “For the train”")
        tick("Orbit Club")
        lists { all -> all.last().keys.size == 1 }
        phone.tap("Done")
        // Behind the other list and all the words, and still in sight.
        compose.onNode(hasText("For the train") and isSelectable()).assertIsDisplayed().assertIsSelected()
        phone.tap("Change the list")
        phone.waitFor("Put it first")
        phone.shoot("list-change")
        phone.tap("Put it first")
        lists { it.first().name == "For the train" }
        phone.settle()
        compose.onNode(hasText("For the train") and isSelectable()).assertIsDisplayed()
        phone.tap("Change the list")
        phone.tap("Rename the list")
        phone.type("On the bus", into = "Name of the list")
        phone.tap("Rename it")
        lists { it.first().name == "On the bus" }
        phone.waitFor("On the bus")
        phone.tap("Change the list")
        assertThat(phone.sees("Put it first")).isFalse()
        phone.tap("Delete the list")
        phone.wasSaid("The list “On the bus” is deleted")
        lists { it.size == 1 }
        phone.scrollTo("Glass Harbor")
        assertThat(library.shelf.first()).hasSize(TITLES.size)
        phone.tap("Undo")
        assertThat(lists { it.size == 2 }.first().let { it.name to it.keys }).isEqualTo("On the bus" to setOf(key("Orbit Club")))
        assertThat(library.shelf.first().map { it.ready }.toSet()).containsExactly(2)
    }

    @Test
    fun `a comic that isn't in the library yet can go onto a list, and nothing of it is downloaded`() = test {
        library.newList("Weekend")
        phone.start()
        phone.search()
        phone.type("Salt")
        phone.tap("Salt Tower", first = true)
        phone.waitFor("Read chapter 1")
        phone.press("More")
        phone.tap("Put it on a list")
        phone.waitFor("A list never downloads or removes anything.")
        phone.tap("Weekend")
        lists { it.single().keys.size == 1 }
        val row = library.shelf.first().single()
        assertThat(lists().single().keys).containsExactly(row.series.key)
        assertThat(row.aim to row.here).isEqualTo(Aim.LATER to 0)
        assertThat(graph.downloads.status.value).isEmpty()
        assertThat(source.asked).isEmpty()
    }

    @Test
    fun `who didn't mean to put a comic on a list has it neither there nor in the library`() = test {
        val list = library.newList("Weekend")!!
        val said = ArrayList<Notice>()
        suspend fun keep() {
            var kept: Long? = null
            keepForLists(graph, graph.downloads.look(source.search("Salt").items.single()), { said += it }) { kept = it }.join()
            assertThat(library.shelf.first().single().series.id).isEqualTo(kept)
        }
        keep()
        val key = key("Salt Tower")
        library.putOn(list, listOf(key))
        said.last().onAction()
        lists { it.single().keys.isEmpty() }
        assertThat(library.shelf.first()).isEmpty()
        // It had been on it before somebody took it out of the library, so there it stays.
        keep()
        library.putOn(list, listOf(key))
        library.remove(phone.series("Salt Tower").id)
        keep()
        said.last().onAction()
        withTimeout(60_000) { library.shelf.first { it.isEmpty() } }
        assertThat(lists().single().keys).containsExactly(key)
    }

    @Test
    fun `a comic that somebody has files of goes onto a list, and is no less being read for that`() = test {
        library.newList("Weekend")
        phone.addComics()
        source.put("Kite Season", "Chapter 1" to samplePages("The last letter").take(2).map { it.named("kite") })
        val offer = graph.downloads.look(source.search("Kite").items.single())
        assertThat(offer.home).isEqualTo(phone.series("Kite Season").id)
        val begun = graph.downloads.begin(offer, emptySet(), null, aim = Aim.LATER, onlyNew = true)
        assertThat(begun.isNew).isFalse()
        assertThat(library.shelf.first().single().let { it.aim to it.series.id }).isEqualTo(Aim.READING to begun.series)
        assertThat(graph.downloads.status.value).isEmpty()
        // Somebody who says so themselves gets that.
        val kept = graph.downloads.begin(graph.downloads.look(source.search("Kite").items.single()), emptySet(), null, aim = Aim.LATER)
        assertThat(library.shelf.first().single().aim).isEqualTo(Aim.LATER)
        graph.downloads.takeBack(kept)
        assertThat(library.shelf.first().single().aim).isEqualTo(Aim.READING)
    }

    @Test
    fun `whose files all go to another comic leaves its lists to that`() = test {
        phone.addComics()
        val list = library.newList("Weekend")!!
        library.putOn(list, listOf(key("Kite Season")))
        // The files go one after the other, and Yomu looks in between.
        val files = File(card, "Kite Season").listFiles()!!.sortedBy { it.name }
        assertThat(files.size).isAtLeast(2)
        File(card, "Autumn Wind").mkdirs()
        files.first().renameTo(File(card, "Autumn Wind/${files.first().name}"))
        library.lookAgain()
        withTimeout(60_000) { library.shelf.first { it.size == 2 } }
        assertThat(lists().single().keys).containsExactly(key("Kite Season"))
        for (file in files.drop(1)) file.renameTo(File(card, "Autumn Wind/${file.name}"))
        File(card, "Kite Season").delete()
        library.lookAgain()
        withTimeout(60_000) { library.shelf.first { all -> all.singleOrNull()?.series?.title == "Autumn Wind" } }
        assertThat(lists().single().keys).containsExactly(key("Autumn Wind"))
    }

    @Test
    fun `a comic that somebody divides into two leaves its lists to both`() = test {
        phone.addComics()
        val list = library.newList("Weekend")!!
        library.putOn(list, listOf(key("Kite Season")))
        val files = File(card, "Kite Season").listFiles()!!.sortedBy { it.name }
        assertThat(files).hasSize(2)
        for ((file, title) in files zip listOf("Autumn Wind", "Winter Sea")) {
            File(card, title).mkdirs()
            file.renameTo(File(card, "$title/${file.name}"))
        }
        File(card, "Kite Season").delete()
        library.lookAgain()
        withTimeout(60_000) { library.shelf.first { all -> all.mapTo(HashSet()) { it.series.title } == setOf("Autumn Wind", "Winter Sea") } }
        assertThat(lists().single().keys).containsExactly(key("Autumn Wind"), key("Winter Sea"))
    }

    private companion object {
        val TITLES = listOf("Orbit Club", "Glass Harbor", "Salt Tower", "The Ember Road", "Moss Kingdom")
    }
}
