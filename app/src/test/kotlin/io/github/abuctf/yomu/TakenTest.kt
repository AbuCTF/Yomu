package io.github.abuctf.yomu

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.reader.Ink
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Page
import io.github.abuctf.yomu.reader.PageReader
import io.github.abuctf.yomu.reader.Picked
import io.github.abuctf.yomu.reader.Said
import io.github.abuctf.yomu.reader.fileNameOf
import io.github.abuctf.yomu.reader.seenOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import yomu.comic.Credit
import yomu.comic.ImageSize
import yomu.comic.ImageType
import yomu.comic.Shape
import yomu.comic.Slot
import yomu.comic.imageType
import yomu.comic.withCredit

/** A page that somebody holds, and takes out of Yomu. */
@RunWith(AndroidJUnit4::class)
class TakenTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private lateinit var phone: Phone
    private lateinit var photos: TestPhotos
    private val courier = "The Lantern Courier"
    private val kites = "Kite Season"
    private val pages = samplePages("The last letter")

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        phone = Phone(compose, temporary.newFolder("Comics"), source)
        source.put(courier, "1. The last letter" to pages)
        phone.size(360, 800)
        photos = TestPhotos.show(temporary.newFolder("Photos"))
        // It keeps where the files are for as long as a program runs, and every test has another place for them.
        (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) {
        while (!what()) {
            phone.settle(1)
            delay(10)
        }
    }

    /** One of somebody's own comics, [page] pages into its chapter. */
    private fun startOwn(title: String = courier, chapter: Int = 0, page: Int = 2, part: Double = 0.3) {
        samples.copyRecursively(phone.card)
        phone.addComics()
        phone.read(title, chapter, page, part)
        phone.start()
        phone.tap("Continue")
        phone.settle(12)
    }

    /** The same comic from a site. */
    private suspend fun startFromSite() {
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(source.search("lantern").items.single()), Keep.ALL, newToo = false)
        until { phone.chapters(courier).all { it.state == State.READY } }
        phone.read(courier, 0, 2, 0.3)
        phone.tap(courier, first = true)
        phone.tap("Continue chapter 1")
        phone.settle(12)
    }

    /** A finger rests there, and then moves by [then] before it is gone. */
    private fun hold(x: Float = 0.5f, y: Float = 0.5f, long: Long = 900, then: Offset? = null) {
        compose.onRoot().performTouchInput {
            down(Offset(width * x, height * y))
            advanceEventTime(long)
            then?.let { moveBy(it, 100) }
            up()
        }
        phone.settle(12)
    }

    private fun touch() = hold(y = 0.4f, long = 40)

    private fun saved(): Bytes {
        phone.tap("Save")
        phone.wasSaid("Saved to your photos")
        return photos.files.values.single { !it.isPending }
    }

    private suspend fun shared(): Intent {
        // On Windows FileProvider finds none of its own files, because it takes paths apart at each "/".
        assumeTrue(File.separatorChar == '/')
        while (shadowOf(context).nextStartedActivity != null) Unit
        phone.tap("Share")
        var chooser: Intent? = null
        until { shadowOf(context).nextStartedActivity?.also { chooser = it } != null }
        assertThat(chooser!!.action).isEqualTo(Intent.ACTION_CHOOSER)
        @Suppress("DEPRECATION")
        return chooser!!.getParcelableExtra(Intent.EXTRA_INTENT)!!
    }

    private fun read(place: Uri): ByteArray = context.contentResolver.openInputStream(place)!!.use { it.readBytes() }
    private fun picture(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    private fun ByteArray.says(words: String) = words in String(this, Charsets.UTF_8)

    @Test
    fun `a finger that rests on a page asks what to do with it, and nothing moves meanwhile`() {
        startOwn()
        val before = phone.above()
        hold(then = Offset(0f, -300f))
        phone.waitFor("Share")
        phone.waitFor("Chapter 1, page")
        phone.shoot("page-own")
        phone.closeSheet()
        assertThat(phone.sees("Share")).isFalse()
        assertThat(phone.above()).isEqualTo(before)
        assertThat(phone.sees("Reading settings")).isFalse()
        // A tap is still a tap, also right after that.
        touch()
        phone.waitFor("Reading settings")
    }

    @Test
    fun `a page that somebody saves is the same file, and one from a site has its credit inside`() = test {
        source.licenseUrl = "https://creativecommons.org/licenses/by/4.0/"
        startFromSite()
        hold()
        phone.waitFor("The credit goes with it: $courier by Hana Seo, CC")
        phone.shoot("page-site")
        phone.tap("Whole page")
        val file = saved()
        assertThat(file.folder).isEqualTo("Pictures/Yomu/")
        assertThat(file.name).matches("The Lantern Courier, chapter 1, page \\d+\\.jpg")
        assertThat(file.kind).isEqualTo("image/jpeg")
        val number = Regex("page (\\d+)").find(file.name)!!.groupValues[1].toInt()
        val (before, after) = picture(pages[number - 1]) to picture(file.bytes())
        assertThat(after.sameAs(before)).isTrue()
        assertThat(file.bytes().says("Hana Seo")).isTrue()
        assertThat(file.bytes().says("https://creativecommons.org/licenses/by/4.0/")).isTrue()
    }

    @Test
    fun `what is on the screen comes as sharp as the pages are, with whom to thank below it`() = test {
        source.licenseUrl = "https://creativecommons.org/licenses/by/4.0/"
        startFromSite()
        hold()
        phone.waitFor("On the screen")
        val file = saved()
        phone.shoot("page-saved")
        assertWithMessage("a license wants to hear that it was cut").that(file.bytes().says("cut to shape")).isTrue()
        val picture = picture(file.bytes())
        val page = picture(pages[2])
        assertThat(picture.width).isEqualTo(page.width)
        // The screen is 720 to 1600, and below that is something more.
        val high = page.width * 1600 / 720
        assertThat(picture.height).isGreaterThan(high + 20)
        assertThat(picture.height).isLessThan(high + high / 5)
        assertThat(file.bytes().says("Hana Seo")).isTrue()
        // Nothing is drawn at the very end of it but the ground, and it isn't what is drawn of the page there.
        val edge = (0 until picture.width).map { picture.getPixel(it, picture.height - 1) }
        assertThat(edge.maxOf { android.graphics.Color.green(it) } - edge.minOf { android.graphics.Color.green(it) }).isLessThan(8)
        File("build/shots").mkdirs()
        File("build/shots/page-cut.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `whoever gets a page gets the words with it, and may read that one file`() = test {
        startFromSite()
        hold()
        phone.waitFor("Share")
        val send = shared()
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("image/jpeg")
        assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).contains("Hana Seo")
        @Suppress("DEPRECATION")
        val place = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertThat(place.authority).isEqualTo("${context.packageName}.shared")
        assertThat(send.clipData!!.getItemAt(0).uri).isEqualTo(place)
        assertThat(imageType(read(place))).isEqualTo(ImageType.JPEG)
        assertThat(phone.sees("Share")).isFalse()
    }

    @Test
    fun `a comic of your own goes out as it is, and with no words`() = test {
        startOwn()
        hold()
        phone.waitFor("Whole page")
        assertThat(phone.sees("The credit goes with it")).isFalse()
        phone.tap("Whole page")
        val file = saved()
        assertThat(pages.any { it.contentEquals(file.bytes()) }).isTrue()
        hold()
        phone.waitFor("Share")
        assertThat(shared().hasExtra(Intent.EXTRA_TEXT)).isFalse()
    }

    @Test
    fun `nothing is cut out of a comic whose license allows no changes`() = test {
        source.licenseUrl = "https://creativecommons.org/licenses/by-nd/4.0/"
        startFromSite()
        hold()
        phone.waitFor("Share")
        assertThat(phone.sees("On the screen")).isFalse()
        assertThat(phone.sees("Whole page")).isFalse()
        val file = saved()
        assertThat(pages.map { picture(it) }.any { it.sameAs(picture(file.bytes())) }).isTrue()
    }

    @Test
    fun `two pages side by side go out together or alone`() {
        phone.graph.settings.change { it.copy(twoPages = true) }
        phone.size(800, 480)
        startOwn(kites, 1, 3, 0.4)
        phone.waitFor("Pages 4 and 5 of")
        // It is read from right to left, so the first one is on the right.
        hold(x = 0.6f)
        phone.waitFor("Chapter 2, page 4")
        phone.shoot("page-two")
        phone.tap("Both pages")
        phone.waitFor("Chapter 2, pages 4 and 5")
        val both = saved()
        phone.shoot("page-two-saved")
        assertThat(both.name).isEqualTo("Kite Season, chapter 2, pages 4 and 5.jpg")
        val picture = picture(both.bytes())
        val one = picture(samplePages("No wind")[3])
        assertThat(abs(picture.width - 2 * one.width)).isAtMost(2)
        assertThat(abs(picture.height - one.height)).isAtMost(2)
    }

    @Test
    fun `whoever turns the direction around holds the page that they see`() {
        phone.graph.settings.change { it.copy(twoPages = true) }
        phone.size(800, 480)
        startOwn(kites, 1, 3, 0.4)
        phone.waitFor("Pages 4 and 5 of")
        touch()
        phone.press("Reading settings")
        phone.tap("Left to right")
        phone.closeSheet()
        hold(x = 0.6f)
        phone.waitFor("Chapter 2, page 5")
    }

    @Test
    fun `a file of your own in a comic from a site says nothing about that site`() = test {
        source.put(courier, "1. The last letter" to pages, "2. The bridge is out" to samplePages("The bridge is out"))
        phone.card.putCbz("$courier/$courier 001.cbz", *numbered(pages))
        phone.addComics()
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(source.search("lantern").items.single()), Keep.ALL, newToo = false)
        until { phone.chapters(courier).run { size == 2 && all { it.state == State.READY } } }
        assertThat(phone.chapters(courier).map { it.kind }).containsExactly(Kind.ZIP, Kind.DOWNLOAD).inOrder()
        phone.read(courier, 0, 2, 0.3)
        phone.tap(courier, first = true)
        phone.tap("Continue chapter 1")
        phone.settle(12)
        hold()
        phone.waitFor("Whole page")
        phone.settle(12)
        assertThat(phone.sees("Hana Seo")).isFalse()
        phone.tap("Whole page")
        val file = saved()
        assertThat(pages.any { it.contentEquals(file.bytes()) }).isTrue()
    }

    /** What somebody who has the screen read aloud can do with what is on it. The pages beside that are already there too. */
    private fun acts() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().filter { !it.boundsInRoot.isEmpty }.flatMap { it.config[SemanticsActions.CustomActions] }

    @Test
    fun `whoever listens gets the page too, also while it moves by itself`() {
        startOwn()
        touch()
        compose.mainClock.autoAdvance = false
        phone.tap("Auto-scroll")
        phone.settle()
        phone.ask { acts().single { it.label == "Save or share this page" }.action() }
        compose.mainClock.autoAdvance = true
        phone.waitFor("Share")
        phone.waitFor("Chapter 1, page")
    }

    @Test
    fun `whoever listens hears that there is no picture to save`() = test {
        phone.card.putCbz("Moss/Moss 1.cbz", "1.jpg" to "no".toByteArray(), "2.jpg" to "picture".toByteArray())
        phone.addComics()
        phone.graph.library.chooseShape(phone.series("Moss").id, Shape.STRIP)
        phone.start()
        phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Moss/Moss 1.cbz"))
        phone.waitFor("Page 1 isn’t a picture")
        phone.ask { acts().single { it.label == "Save or share this page" }.action() }
        phone.settle()
        phone.wasSaid("There is no page here to save")
        assertThat(phone.sees("Share")).isFalse()
    }

    @Test
    fun `behind the last page of a book there is nothing to save`() {
        startOwn(kites, 0, 3, 0.4)
        assertThat(acts().map { it.label }).contains("Save or share this page")
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.key(KeyEvent.KEYCODE_PAGE_DOWN)
        phone.waitFor("Read chapter 2")
        phone.settle(12)
        assertThat(acts().map { it.label }).doesNotContain("Save or share this page")
        assertThat(acts().map { it.label }).contains("Chapters")
    }

    @Test
    fun `the reading settings lead to the page in the middle, for whoever can't hold a finger still`() {
        startOwn()
        touch()
        phone.press("Reading settings")
        phone.shoot("page-row")
        phone.tap("Save or share this page")
        phone.waitFor("Share")
        phone.waitFor("Chapter 1, page")
    }

    @Test
    fun `a finger that stops a strip only stops it`() {
        startOwn(page = 1)
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.5f, height * 0.7f))
            repeat(6) { moveBy(Offset(0f, -90f), 10) }
            up()
        }
        compose.mainClock.advanceTimeBy(60)
        compose.onRoot().performTouchInput {
            down(center)
            advanceEventTime(900)
            up()
        }
        compose.mainClock.autoAdvance = true
        phone.settle(12)
        assertThat(phone.sees("Share")).isFalse()
    }

    @Test
    fun `a phone that has no room says so, and leaves nothing behind`() {
        photos.isFull = true
        startOwn()
        hold()
        phone.tap("Save")
        phone.wasSaid("The page couldn’t be saved")
        assertThat(photos.files).isEmpty()
    }

    /** Before Android 10: from the page to where Android asks for a place. */
    private suspend fun asksForPlace(): Intent {
        hold()
        phone.waitFor("Whole page")
        while (shadowOf(context).nextStartedActivity != null) Unit
        phone.tap("Whole page")
        phone.tap("Save")
        var asked: Intent? = null
        until { phone.ask { shadowOf(it).nextStartedActivity }?.also { asked = it } != null }
        assertThat(asked!!.action).isEqualTo(Intent.ACTION_CREATE_DOCUMENT)
        return asked!!
    }

    @Test
    @Config(sdk = [28])
    fun `before Android 10 somebody picks the place for it`() = test {
        startOwn()
        val asked = asksForPlace()
        assertThat(asked.type).isEqualTo("image/jpeg")
        assertThat(asked.getStringExtra(Intent.EXTRA_TITLE)).matches("The Lantern Courier, chapter 1, page \\d+\\.jpg")
        // Android may close the app while somebody looks for a place.
        phone.restart()
        val place = temporary.newFile()
        phone.ask { shadowOf(it).receiveResult(asked, Activity.RESULT_OK, Intent().setData(Uri.fromFile(place))) }
        phone.wasSaid("Saved")
        assertThat(pages.any { it.contentEquals(place.readBytes()) }).isTrue()
    }

    @Test
    @Config(sdk = [28])
    fun `an older picture in that place stays if the new one can't be written, and an empty file doesn't`() = test {
        val places = TestPlaces.show(temporary.newFile().apply { writeText("An older picture") })
        startOwn()
        suspend fun fails() {
            val asked = asksForPlace()
            phone.ask { shadowOf(it).receiveResult(asked, Activity.RESULT_OK, Intent().setData(places.address)) }
            phone.settle()
            phone.wasSaid("The page couldn’t be saved")
        }
        fails()
        assertThat(places.file.readText()).isEqualTo("An older picture")
        places.file.writeText("")
        fails()
        assertThat(places.file.exists()).isFalse()
    }

    @Test
    fun `a phone that has too many pictures of the same name gets one of another name`() {
        photos.isFullOfNames = true
        startOwn()
        hold()
        phone.tap("Whole page")
        val file = saved()
        assertThat(file.name).matches("The Lantern Courier, chapter 1, page \\d+ \\d{13}\\.jpg")
        assertThat(pages.any { it.contentEquals(file.bytes()) }).isTrue()
    }

    @Test
    fun `the newer kinds of pictures are saved as they are, and shared as one that every app knows`() = test {
        val new = pages.map { page -> ByteArrayOutputStream().also { @Suppress("DEPRECATION") picture(page).compress(Bitmap.CompressFormat.WEBP, 80, it) }.toByteArray() }
        source.put(courier, "1. The last letter" to new)
        startFromSite()
        hold()
        phone.tap("Whole page")
        assertThat(saved().run { imageType(bytes()) to name.substringAfterLast('.') }).isEqualTo(ImageType.WEBP to "webp")
        hold()
        phone.tap("Whole page")
        @Suppress("DEPRECATION")
        assertThat(imageType(read(shared().getParcelableExtra(Intent.EXTRA_STREAM)!!))).isEqualTo(ImageType.JPEG)
    }

    private fun page(width: Int, height: Int, bytes: ByteArray = ByteArray(0)): Page {
        val file = object : PageFile {
            override val name = "1.jpg"
            override fun read() = bytes
            override fun head(count: Int) = ByteArray(0)
        }
        val chapter = LoadedChapter(Chapter(id = 1, seriesId = 1, position = 0, kind = Kind.DOWNLOAD, place = "yomu:a/b/c", fileName = "c", key = "1", addedAt = 0))
        chapter.arrived(Arriving(listOf(Slot.File(1, file)), emptySet(), 1), mapOf(0 to PageNote(ImageSize(width, height))))
        return chapter.pages.single()
    }

    @Test
    fun `it is only said that the credit goes with a page if there is a place for it in the file`() {
        fun hasCredit(bytes: ByteArray) = PageReader(Picked(page(8, 8, bytes), emptyList()), { Said("Page", Credit("Page", listOf("Hana Seo"))) }, Ink(0, 0, 0)) { Typeface.DEFAULT }.hasCredit()
        assertThat(hasCredit(pages[0])).isTrue()
        // An AVIF of 8 by 8, and a page that never came to its end.
        val avif = "00000010 66747970 61766966 00000000 00000030 6d657461 00000000 00000024 69707270 0000001c 6970636f 00000014 69737065 00000000 00000008 00000008 0000000c 6d646174 07070707"
        assertThat(hasCredit(avif.replace(" ", "").chunked(2) { it.toString().toInt(16).toByte() }.toByteArray())).isFalse()
        assertThat(hasCredit(pages[0].copyOf(pages[0].size / 2))).isFalse()
        // What is said in it already stays, and may be something else.
        assertThat(hasCredit(withCredit(pages[0], Credit("Page", listOf("Somebody")))!!)).isFalse()
    }

    @Test
    fun `what is seen of a page are whole pixels of it, also where it is made larger`() {
        val page = page(800, 2400)
        val view = IntSize(400, 800)
        val whole = seenOf(page, 0f, 0f, 200f, 600f, view)!!
        assertThat(whole.isWhole).isTrue()
        assertThat(Picked(page, listOf(whole)).hasMore).isFalse()
        val low = seenOf(page, 0f, -200f, 400f, 1000f, view)!!
        assertThat(low.from.run { listOf(left, top, right, bottom) }).containsExactly(0, 400, 800, 2000).inOrder()
        assertThat(low.to.run { listOf(left, top, right, bottom) }).containsExactly(0f, 0f, 400f, 800f).inOrder()
        assertThat(Picked(page, listOf(low)).run { hasMore to isCut }).isEqualTo(true to true)
        val large = seenOf(page, -400f, -100f, 800f, 3500f, view)!!
        assertThat(large.from.run { listOf(left, top, right, bottom) }).containsExactly(266, 66, 534, 600).inOrder()
        assertThat(seenOf(page, 0f, 800f, 400f, 2000f, view)).isNull()
        assertThat(seenOf(page, 0f, -1200f, 400f, 0f, view)).isNull()
    }

    @Test
    fun `the name of a file has nothing in it that a computer can't have there`() {
        assertThat(fileNameOf("Who? Me: a/b \"c\"\n, page 1")).isEqualTo("Who Me a b c , page 1")
        assertThat(fileNameOf("...")).isEqualTo("Page")
        val long = fileNameOf("A".repeat(200) + ", chapter 3, page 12")
        assertThat(long.length).isAtMost(120)
        assertThat(long).endsWith(", chapter 3, page 12")
        // 255 bytes are all that a phone has for a name.
        for (sign in listOf("\u6f2b", "\uD83D\uDE80", "a\uD83D\uDE80")) for (tail in listOf(", chapter 3, page 12", ", chapter 13, page 12", sign.repeat(60))) {
            val other = fileNameOf(sign.repeat(100) + tail)
            assertThat(other.toByteArray().size).isAtMost(200)
            assertThat(other).endsWith(tail.takeLast(20))
            assertWithMessage("no sign is cut through").that(String(other.toByteArray())).isEqualTo(other)
        }
    }
}

/** What Android keeps about one picture among the photos. */
class Bytes(private val file: File, @Volatile var name: String, val kind: String, val folder: String, @Volatile var isPending: Boolean) {
    fun bytes(): ByteArray = file.readBytes()
}

/** Stands in for an app that keeps files, with one [file] that can be read and deleted, and not written. */
class TestPlaces : ContentProvider() {
    lateinit var file: File
    val address: Uri = Uri.parse("content://places/document/1")

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == "android:deleteDocument") file.delete()
        return Bundle()
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if ("w" in mode) throw FileNotFoundException("It is far away, and there is no internet")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        fun show(file: File): TestPlaces = Robolectric.buildContentProvider(TestPlaces::class.java).create(ProviderInfo().apply {
            authority = "places"
            exported = true
            grantUriPermissions = true
        }).get().also { it.file = file }
    }
}

/** Stands in for the photos of a phone. */
class TestPhotos : ContentProvider() {
    val files = ConcurrentHashMap<Long, Bytes>()
    lateinit var place: File
    @Volatile var isFull = false

    /** A name can only be there so many times. Android says so where a picture is to be seen by others. */
    @Volatile var isFullOfNames = false

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val id = files.size + 1L
        files[id] = Bytes(File(place, "$id"), values!!.getAsString(MediaStore.MediaColumns.DISPLAY_NAME), values.getAsString(MediaStore.MediaColumns.MIME_TYPE), values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH).trimEnd('/') + "/", values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1)
        return uri.buildUpon().appendPath("$id").build()
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
        val file = files.getValue(uri.lastPathSegment!!.toLong())
        val name = values!!.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        if (isFullOfNames && name == null) throw IllegalStateException("Failed to build unique file")
        if (name != null) file.name = name
        file.isPending = values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1
        return 1
    }

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = if (files.remove(uri.lastPathSegment!!.toLong()) != null) 1 else 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (isFull) throw FileNotFoundException("No space left on device")
        return ParcelFileDescriptor.open(File(place, uri.lastPathSegment!!), ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
    }

    companion object {
        fun show(folder: File): TestPhotos = Robolectric.buildContentProvider(TestPhotos::class.java).create(ProviderInfo().apply {
            authority = MediaStore.AUTHORITY
            exported = true
            grantUriPermissions = true
        }).get().apply { place = folder }
    }
}
