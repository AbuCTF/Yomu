package io.github.abuctf.yomu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.abuctf.yomu.background.Beat
import io.github.abuctf.yomu.background.Trial
import io.github.abuctf.yomu.look.Look
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowBuild
import yomu.engine.Net

/** The library, the downloads, the storage, the settings and the three steps as pictures in app/build/shots, with the real comics. Nothing is compared: a person looks at them. */
@RunWith(AndroidJUnit4::class)
class LibraryShotsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val source = TestSource()
    private val free = RealShelf(source)
    private lateinit var phone: Phone
    private val working = CoroutineScope(Dispatchers.Default)

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), source, free = free)
        val pages = painted()
        free.fill(source) { count -> List(count) { i -> "${i + 1}. ${NAMES[i % NAMES.size]}" to List(3) { pages[(i * 3 + it) % pages.size].named("$i $it") } } }
        source.put("The Ninth Sword", *Array(57) { i -> "Chapter ${i + 1}" to listOf(pages[i % pages.size].named("sword $i")) })
        working.launch { phone.graph.downloads.work() }
    }

    @After
    fun tearDown() {
        working.stop()
        phone.close()
        source.close()
    }

    /** Pages of the comics inside the app, so that the pictures of chapters look like some. */
    private fun painted() = listOf("ep01_Potion-of-Flight" to 1..3, "ep02_Rainbow-potions" to 1..7, "ep03_The-secret-ingredients" to 1..6).flatMap { (at, numbers) ->
        numbers.mapNotNull { n -> javaClass.getResourceAsStream("/yomu/shelf/inside/peppercarrot/en/$at/${"%03d".format(n)}.webp")?.use { it.readBytes() }?.let(::jpeg) }
    }.ifEmpty { samplePages("First wind") }

    /** Only a JPEG can be given another name, see [named]. */
    private fun jpeg(page: ByteArray) = ByteArrayOutputStream().also { BitmapFactory.decodeByteArray(page, 0, page.size).compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()

    private fun ready(title: String, count: Int) = runBlocking { withTimeout(60_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.read >= count } } } }

    private fun download(title: String, count: Int) = runBlocking {
        val downloads = phone.graph.downloads
        // As it is in the list. Nothing of its pictures may be cut off or faded.
        source.licenseUrl = "https://creativecommons.org/licenses/by-nc-nd/3.0/".takeIf { title == "Gaia" }
        val offer = downloads.look(source.search(title).items.first { it.title == title })
        downloads.begin(offer, offer.list.chapters.take(count).mapTo(HashSet()) { it.key }, null)
        ready(title, count)
    }

    /** The page where somebody stopped, as the reader keeps it. */
    private fun stopAt(title: String, chapter: Int, part: Double, picture: String?) {
        repeat(chapter) { phone.read(title, it, 2, 1.0, finished = true) }
        phone.read(title, chapter, 1, part)
        val file = picture?.let { name -> System.getenv("YOMU_PICTURES")?.let { File(it, "covers").listFiles()?.firstOrNull { one -> one.name.startsWith(name) } } } ?: return
        phone.graph.library.covers.savePlace(phone.series(title).id, file.readBytes(), 0.4)
    }

    private fun few() {
        for (title in listOf("Rice Boy", "Vattu", "Pepper&Carrot")) download(title, 4)
        stopAt("Pepper&Carrot", 2, 0.38, "peppercarrot-scene")
    }

    private fun shelf() {
        for (title in listOf("Bonkers World", "Theft! A History of Music", "Gaia", "MiniFantasyTheater", "Pepper&Carrot", "The Ninth Sword", "Rice Boy", "Vattu", "3rd Voice")) download(title, 4)
        repeat(4) { phone.read("Rice Boy", it, 2, 1.0, finished = true) }
        stopAt("Gaia", 1, 0.7, null)
        stopAt("The Ninth Sword", 2, 0.85, null)
        stopAt("MiniFantasyTheater", 0, 0.12, null)
        stopAt("3rd Voice", 3, 0.4, null)
        stopAt("Pepper&Carrot", 2, 0.38, "peppercarrot-scene")
        phone.grow("Vattu")
        phone.grow("The Ninth Sword")
    }

    /** The app downloads by itself, and there must be only one that does. */
    private fun start() {
        working.stop()
        phone.start()
    }

    /** With the names of the drawings. */
    private fun shoot(name: String) {
        phone.size(360, 800)
        phone.shoot(name)
        phone.size(360, 800, look = Look.DIMMED)
        phone.shoot("$name-dimmed")
        phone.size(320, 640)
        phone.shoot("small-$name")
        phone.size(360, 800, text = 1.5f)
        phone.shoot("large-text-$name")
        phone.size(360, 800, text = 2f)
        phone.shoot("huge-text-$name")
        phone.size(600, 960)
        phone.shoot("wide-$name-600")
        phone.size(1280, 800)
        phone.shoot("wide-$name-1280")
        phone.size(800, 360)
        phone.shoot("lying-$name")
        phone.size(360, 800)
    }

    @Test
    fun `the library`() {
        shelf()
        start()
        shoot("library")
        phone.size(800, 480)
        phone.shoot("lying-library-480")
        phone.size(360, 800)
        phone.press("Sort")
        phone.shoot("library-sort")
        phone.tap("Last added")
        phone.scrollTo("Theft! A History of Music")
        phone.shoot("library-below")
        phone.size(360, 800, text = 1.5f)
        phone.shoot("library-below-large-text")
    }

    @Test
    fun `a small library`() {
        few()
        start()
        shoot("library-few")
    }

    @Test
    fun `a library with nothing in it`() {
        phone.startInLibrary()
        shoot("library-empty")
        phone.tap("Add your own comics")
        phone.shoot("library-empty-add")
    }

    @Test
    fun `a library whose comic may not be changed, and one on a white page`() {
        shelf()
        stopAt("Order of Tales".also { download(it, 2) }, 1, 0.6, "order-of-tales-scene")
        start()
        phone.size(360, 800)
        phone.shoot("library-white-page")
        phone.read("Gaia", 1, 1, 0.7)
        // It only decides what is at the top when somebody comes back.
        phone.tap("Discover")
        phone.tap("Library")
        phone.settle(12)
        phone.shoot("library-whole")
        phone.size(320, 640)
        phone.shoot("small-library-whole")
    }

    /** Ten chapters on their way. The first of them has five of its eight pages, and the sixth comes slowly. */
    private fun arriving() {
        val pages = painted()
        source.put("Pepper&Carrot", *Array(39) { i -> "${i + 1}. ${NAMES[i % NAMES.size]}" to List(8) { pages[(i * 3 + it) % pages.size].named("$i $it") } })
        few()
        source.letThrough("Pepper&Carrot", 5, pages = 5)
        runBlocking {
            val downloads = phone.graph.downloads
            val offer = downloads.look(source.search("Pepper&Carrot").items.first())
            downloads.begin(offer, offer.list.chapters.subList(4, 14).mapTo(HashSet()) { it.key }, null)
            withTimeout(60_000) { downloads.status.first { all -> all.values.any { it.total == 8 && it.done == 5 } } }
            source.speed = 3000
            source.most = Int.MAX_VALUE
            withTimeout(60_000) { downloads.status.first { all -> all.values.any { it.active } } }
        }
    }

    private fun openDownloads() {
        start()
        phone.size(360, 800)
        phone.tap("Downloads")
    }

    /** A row of the settings, wherever it is. */
    private fun open(row: String) {
        compose.onNodeWithText(row).performScrollTo().performClick()
        phone.settle()
    }

    @Test
    fun `the downloads`() {
        arriving()
        openDownloads()
        shoot("downloads")
        phone.press("Pause")
        phone.shoot("downloads-paused")
        phone.press("Go on")
        phone.graph.background.beat.stopped.value = Beat.Stop(System.currentTimeMillis(), byUser = false)
        ShadowBuild.setManufacturer("INFINIX")
        shoot("downloads-stopped")
        phone.graph.background.beat.stopped.value = null
        // What is on its way would still arrive.
        phone.press("Pause")
        phone.hardware.net.value = Net(online = false)
        phone.press("Go on")
        phone.waitFor("No internet right now")
        shoot("downloads-offline")
    }

    @Test
    fun `no downloads yet`() {
        openDownloads()
        shoot("downloads-empty")
    }

    @Test
    fun `all downloads here`() {
        shelf()
        openDownloads()
        shoot("downloads-done")
    }

    @Test
    fun `the storage, the settings and the credits`() {
        shelf()
        start()
        phone.size(360, 800)
        phone.press("Settings")
        shoot("settings")
        compose.onNodeWithText("Credits and licenses").performScrollTo()
        phone.shoot("settings-below")
        open("Storage")
        shoot("storage")
        phone.press("Back")
        runBlocking { phone.graph.keeper.saveTo(Uri.fromFile(temporary.newFile("yomu.json"))) }
        open("Backup file")
        phone.shoot("settings-backup-kept")
        // The sheet is a window of its own, so this leaves the settings with it.
        phone.back()
        phone.press("Settings")
        open("Credits and licenses")
        shoot("credits")
        phone.scrollTo("From our partners")
        phone.shoot("credits-partners")
        phone.scrollTo("Its code is free to use", part = true)
        phone.shoot("credits-end")
    }

    @Test
    fun `the three steps`() {
        ShadowBuild.setManufacturer("INFINIX")
        few()
        start()
        phone.size(360, 800)
        phone.press("Settings")
        open("When Yomu is closed")
        shoot("three-steps")
        val trial = phone.graph.background.beat.trial
        trial.outcome.value = Trial.Outcome(Trial.End.KEPT, 30)
        shoot("three-steps-passed")
        trial.outcome.value = Trial.Outcome(Trial.End.STOPPED, 5)
        shoot("three-steps-failed")
    }

    private companion object {
        val NAMES = listOf("The Potion of Flight", "The Rainbow Potions", "The Secret Ingredients", "Stroke of Genius", "Rain on the Roof", "The Second Key")
    }
}
