package io.github.abuctf.yomu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Added
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.FullPhoneException
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.Root
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.data.Spot
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.check
import io.github.abuctf.yomu.data.lightOf
import io.github.abuctf.yomu.data.measure
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.library.order
import io.github.abuctf.yomu.library.troubles
import io.github.abuctf.yomu.library.words
import io.github.abuctf.yomu.look.ComicLight
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.StorageVolumeBuilder
import yomu.comic.Shape
import yomu.comic.Slot

@RunWith(AndroidJUnit4::class)
class LibraryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = Db.inMemory(context)
    private val graph = Graph(context, db, scope, graphicsMemory = false)
    private val library = graph.library
    private lateinit var card: File
    private lateinit var tree: Uri
    private val strip = samplePages("The last letter")

    @Before
    fun putCardIn() {
        card = temporary.newFolder("Comics")
        tree = TestStorage.show(card)
    }

    @After
    fun close() {
        scope.stop()
        db.close()
    }

    private suspend fun checked(): List<SeriesRow> = withTimeout(60_000) {
        library.unchecked.first { it == 0 }
        // Windows moves and deletes no file that is open, and pictures are still being made out of it.
        library.rest()
        library.shelf.first { shelf -> shelf.none { it.unchecked > 0 } }
    }

    private suspend fun chapters(title: String): List<ChapterRow> = library.chapters(library.shelf.first().first { it.series.title == title }.series.id).first()

    @Test
    fun `a folder becomes a shelf, every page is checked, and the covers are made`() = test {
        samples.copyRecursively(card)
        val added = library.addFolder(tree) as Added.Done
        assertThat(added.series).containsExactly("Kite Season", "Salt Tower", "The Lantern Courier")
        assertThat(added.newChapters).isEqualTo(7)

        val shelf = checked().associateBy { it.series.title }
        assertThat(shelf.getValue("The Lantern Courier").ready).isEqualTo(3)
        assertThat(shelf.getValue("The Lantern Courier").series.shape).isEqualTo(Shape.STRIP)
        assertThat(shelf.getValue("Kite Season").series.shape).isEqualTo(Shape.PAGES)
        assertThat(shelf.getValue("Kite Season").series.rightToLeft).isTrue()
        for (row in shelf.values) {
            assertThat(library.covers.cover(row.series.id).length()).isGreaterThan(1000)
            assertThat(row.series.coverOf).isEqualTo(library.chaptersNow(row.series.id).first().id)
        }

        val rows = chapters("The Lantern Courier")
        assertThat(rows.map { it.chapter.number }).containsExactly("1", "2", "3").inOrder()
        assertThat(rows[1].chapter.title).isEqualTo("The bridge is out")
        assertThat(rows.map { it.chapter.pages }).containsExactly(6, 6, 6)
        assertThat(rows.map { it.chapter.state }.distinct()).containsExactly(State.READY)
    }

    @Test
    fun `the library finds the same chapter to go on with as the page of a series`() = test {
        val dice = java.util.Random(7)
        repeat(60) { i ->
            val id = db.library().insert(Series(key = "series $i", title = "Series $i", addedAt = i.toLong(), hidden = i % 20 == 19))
            val count = dice.nextInt(7)
            db.library().insert(List(count) { Chapter(seriesId = id, key = "$it", position = it, number = "$it", fileName = "$it.cbz", kind = Kind.ZIP, place = "content://$i/$it", addedAt = 0) })
            // Some are read, some are begun, and the times are in no order.
            db.library().save(List(count) { it }.filter { dice.nextInt(3) > 0 }.map { Progress("series $i", "$it", part = dice.nextInt(3) / 2.0, finished = dice.nextBoolean(), at = 1L + dice.nextInt(5)) })
        }
        val nexts = library.nexts.first()
        val shelf = library.shelf.first()
        assertThat(shelf).hasSize(57)
        for (row in shelf) assertWithMessage(row.series.title).that(nexts[row.series.id]).isEqualTo(library.chapters(row.series.id).first().next())
        assertThat(nexts.keys - shelf.map { it.series.id }.toSet()).isEmpty()
        assertThat(nexts.size).isIn(30..56)
    }

    private fun sizeOf(picture: File) = BitmapFactory.decodeFile(picture.path)?.let { it.width to it.height }

    @Test
    fun `every chapter gets a picture of its art, and the series a large one`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        // Nothing but one color.
        card.putCbz("Salt Tower/2.cbz", "1.jpg" to blank(800, 1200))
        library.addFolder(tree)
        val row = checked().single()
        withTimeout(60_000) { library.chapters(row.series.id).first { rows -> rows.all { it.chapter.picture != 0 } } }
        val (first, second) = chapters("Salt Tower").map { it.chapter }
        assertThat(first.picture to second.picture).isEqualTo(1 to -1)
        assertThat(sizeOf(library.covers.chapter(first.id))).isEqualTo(396 to 264)
        assertThat(library.covers.chapter(second.id).exists()).isFalse()
        assertThat(db.library().series(row.series.id)!!.scene).isEqualTo(1)
        val (wide, high) = sizeOf(library.covers.scene(row.series.id))!!
        assertThat(high / wide.toFloat()).isWithin(0.02f).of(1.5f)
    }

    @Test
    fun `chapters from before there were pictures get theirs, and the ones of lost chapters go`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val chapter = drawn("Salt Tower").single()
        library.covers.chapter(chapter.id).delete()
        db.library().allPictures(chapter.seriesId, 0)
        val lost = library.covers.chapter(chapter.id + 90).apply { writeText("of a chapter that is gone") }
        // Another app may have to get its files from the internet, and nobody has asked for that.
        library.check()
        withTimeout(60_000) { while (lost.exists()) delay(20) }
        delay(300)
        assertThat(chapters("Salt Tower").single().chapter.picture).isEqualTo(0)

        library.files.near += tree.authority!!
        library.check()
        drawn("Salt Tower")
        assertThat(sizeOf(library.covers.chapter(chapter.id))).isEqualTo(396 to 264)
    }

    @Test
    fun `the reader gets a small copy of each chapter, and those of lost chapters go`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.files.near += tree.authority!!
        library.addFolder(tree)
        checked()
        val id = chapters("Salt Tower").single().chapter.id
        library.check()
        val copy = File(context.filesDir, "copies/$id.soft")
        withTimeout(60_000) { while (!copy.exists()) delay(20) }
        assertThat(copy.length()).isLessThan(100_000)
        library.rest()
        val lost = File(copy.parentFile, "${id + 90}.soft").apply { writeText("of a chapter that is gone") }
        library.check()
        withTimeout(60_000) { while (lost.exists()) delay(20) }
        assertThat(copy.exists()).isTrue()
    }

    @Test
    fun `no chapter is opened for its small copy while the phone has hardly any room, and it gets one once there is some`() = test {
        library.files.near += tree.authority!!
        library.files.free = { 900_000_000 }
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val copy = File(context.filesDir, "copies/${chapters("Salt Tower").single().chapter.id}.soft")
        // Whoever opens it next takes this away.
        TestStorage.endsEarly += "1.cbz"
        library.check()
        library.rest()
        assertThat(copy.exists()).isFalse()
        assertWithMessage("nobody has opened it").that(TestStorage.endsEarly).containsExactly("1.cbz")

        TestStorage.endsEarly.clear()
        library.files.free = { 38_000_000_000 }
        library.check()
        library.rest()
        assertThat(copy.exists()).isTrue()
    }

    @Test
    fun `where the file of a chapter is gets asked only once while the small copies are made`() = test {
        library.files.free = { 38_000_000_000 }
        // Yomu keeps a copy of what is opened from elsewhere, so these three are on this phone.
        for (i in 1..3) {
            val file = card.putCbz("Deep Line - Chapter $i.cbz", *numbered(strip.take(2).map { it.named("deep line $i") }))
            assertThat(library.openFile(TestStorage.file(tree, file.name))).isNotNull()
            assertThat(file.delete()).isTrue()
        }
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.take(2).map { it.named("salt tower $i") }))
        library.addFolder(tree)
        // The ones that can't have a copy come first.
        library.opened(checked().first { it.series.title == "Salt Tower" }.series.id)
        fun made() = File(context.filesDir, "copies").listFiles().orEmpty().filter { it.extension == "soft" }
        made().forEach { it.delete() }
        var asked = 0
        library.files.near = object : Set<String> by emptySet() {
            override fun contains(element: String): Boolean = false.also { asked++ }
        }
        library.check()
        library.rest()
        assertThat(made()).hasSize(3)
        assertThat(asked).isEqualTo(3)
    }

    /** The chapters once each of them was looked at for its picture. */
    private suspend fun drawn(title: String): List<Chapter> {
        val id = chapters(title).first().chapter.seriesId
        return withTimeout(60_000) { library.chapters(id).first { rows -> rows.all { it.chapter.picture != 0 } } }.map { it.chapter }
    }

    @Test
    fun `the large picture is not from a banner`() = test {
        // Art from edge to edge, but wider than high, as webtoons often begin.
        val banner = strip[0].let { page -> BitmapFactory.decodeByteArray(page, 0, page.size).let { Bitmap.createBitmap(it, 0, 0, it.width, it.width / 2) } }.jpeg()
        card.putCbz("Salt Tower/1.cbz", *numbered(listOf(banner) + strip))
        library.addFolder(tree)
        checked()
        val chapter = drawn("Salt Tower").single()
        val (wide, high) = sizeOf(library.covers.scene(chapter.seriesId))!!
        assertThat(high / wide.toFloat()).isWithin(0.02f).of(1.5f)
    }

    @Test
    fun `a picture that didn't work out leaves the chapter readable`() = test {
        // No picture can be written where a file has the name of the folder.
        File(context.filesDir, "covers/chapters").apply { parentFile!!.mkdirs() }.writeText("in the way")
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        withTimeout(60_000) { library.series(chapter.seriesId).first { it!!.scene > 0 } }
        assertThat(chapter.state).isEqualTo(State.READY)
        delay(300)
        assertThat(chapters("Salt Tower").single().chapter.run { picture to tries }).isEqualTo(0 to 0)
    }

    @Test
    fun `a series has the colors of its large picture, or else of its cover, or else of its name`() = test {
        // The banner has no room for a large picture, so the cover and that one come from different pages.
        card.putCbz("Salt Tower/1.cbz", *numbered(listOf(plain(0xFF2060C0.toInt(), 900, 300)) + strip))
        card.putCbz("Winter Line/1.cbz", *numbered(listOf(plain(0xFF2060C0.toInt(), 900, 300))))
        library.addFolder(tree)
        checked()
        for (title in listOf("Salt Tower", "Winter Line")) drawn(title)
        val (tower, line) = library.shelf.first().map { it.series }.sortedBy { it.title }
        assertThat(listOf(tower, line).map { it.scene }).isEqualTo(listOf(1, -1))
        assertThat(listOf(tower, line).map { it.tones!!.rule }.distinct()).containsExactly(ComicLight.RULE)
        assertThat(tower.light).isEqualTo(lightOf(library.covers.scene(tower.id)))
        assertThat(tower.light).isNotEqualTo(lightOf(library.covers.cover(tower.id)))
        assertThat(line.light).isEqualTo(lightOf(library.covers.cover(line.id)))
        assertThat(line.copy(tones = null).light).isEqualTo(ComicLight.ofName("Winter Line"))

        // Another cover has a say only where there is no large picture.
        for (series in listOf(tower, line)) library.saveCover(series.id, plain(0xFFC02020.toInt(), 480, 720), of = 0)
        assertThat(library.seriesNow(tower.id)!!.light).isEqualTo(tower.light)
        assertThat(library.seriesNow(line.id)!!.light.page).isWithin(20f).of(27f)

        // From before there were any, or from another rule.
        db.library().tones(tower.id, 1f, 0f, 2f, 0f, rule = 0)
        db.openHelper.writableDatabase.execSQL("UPDATE Series SET cover = 0")
        library.check()
        withTimeout(60_000) { library.series(tower.id).first { it!!.light == tower.light } }
    }

    /** A page in one color. */
    private fun plain(color: Int, width: Int, height: Int): ByteArray = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.jpeg()

    @Test
    fun `the picture of a place begins where the screen did, and says where that was`() = test {
        // Four colors, one below the other, and each as high as half a picture.
        val colors = listOf(0xFFC02020, 0xFF20A040, 0xFF2060C0, 0xFFE0C020).map { it.toInt() }
        val page = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888).apply { for ((i, color) in colors.withIndex()) setPixels(IntArray(1080 * 600) { color }, 0, 1080, 0, i * 600, 1080, 600) }.jpeg()
        card.putCbz("Salt Tower/1.cbz", "1.jpg" to strip[0], "2.jpg" to page)
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        assertThat(library.seriesNow(chapter.seriesId)!!.spot).isNull()
        library.files.open(chapter).use { library.savePlace(chapter.seriesId, (it.slots[1] as Slot.File).file, Spot(chapter.id, 1, 0.25)) }
        assertThat(library.seriesNow(chapter.seriesId)!!.spot).isEqualTo(Spot(chapter.id, 1, 0.25))
        val picture = BitmapFactory.decodeFile(library.covers.place(chapter.seriesId).path)
        assertThat(picture.width to picture.height).isEqualTo(1080 to 1200)
        fun hue(y: Int) = FloatArray(3).also { android.graphics.Color.colorToHSV(picture.getPixel(540, y), it) }[0]
        assertThat(hue(20)).isWithin(12f).of(135f)
        assertThat(hue(1180)).isWithin(12f).of(216f)
    }

    @Test
    fun `the picture of a place is in memory before anybody hears of it, and no other comic has to read its own again`() = test {
        for (title in listOf("Salt Tower", "Deep Line")) card.putCbz("$title/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        val covers = library.covers
        fun picture() = covers.inMemory(covers.place(chapter.seriesId), covers.places.value[chapter.seriesId] ?: 0)
        assertThat(picture()).isNull()
        val pictures = List(2) { i ->
            library.files.open(chapter).use { library.savePlace(chapter.seriesId, (it.slots[i] as Slot.File).file, Spot(chapter.id, i, 0.25)) }
            assertWithMessage("only of this comic").that(covers.places.value.keys).containsExactly(chapter.seriesId)
            picture()
        }
        assertThat(pictures).doesNotContain(null)
        assertThat(pictures[0]).isNotSameInstanceAs(pictures[1])
        assertWithMessage("a page that is no picture changes nothing").that(covers.savePlace(chapter.seriesId, ByteArray(9), 0.5)).isFalse()
        assertThat(picture()).isSameInstanceAs(pictures[1])
    }

    @Test
    fun `nothing is cut out of a comic that may not be changed`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        db.downloads().save(Origin(chapter.seriesId, "shelf", "salt", "Open Shelf", licenseUrl = "https://creativecommons.org/licenses/by-nd/4.0/"))
        library.covers.savePlace(chapter.seriesId, strip[0], 0.5)
        library.keepWhole(chapter.seriesId)
        fun cuts() = library.covers.run { listOf(chapter(chapter.id), scene(chapter.seriesId), place(chapter.seriesId)) }.count { it.exists() }
        assertThat(cuts()).isEqualTo(0)

        // It is looked at again, and read.
        library.lookAt(chapter.id)
        checked()
        library.files.open(chapter).use { library.savePlace(chapter.seriesId, (it.slots[0] as Slot.File).file, Spot(chapter.id, 0, 0.5)) }
        assertThat(library.seriesNow(chapter.seriesId)!!.spot).isNull()
        withTimeout(60_000) { while (!library.covers.cover(chapter.seriesId).exists()) delay(20) }
        assertThat(drawn("Salt Tower").single().picture to db.library().series(chapter.seriesId)!!.scene).isEqualTo(-1 to -1)
        assertThat(cuts()).isEqualTo(0)

        // Without that source it is somebody's own file again.
        library.files.near += tree.authority!!
        db.downloads().forget(chapter.seriesId)
        library.mayCut(chapter.seriesId)
        assertThat(drawn("Salt Tower").single().picture).isEqualTo(1)
        assertThat(cuts()).isEqualTo(2)
    }

    @Test
    fun `missing and damaged pages are found and named`() = test {
        val half = strip[1].copyOf(strip[1].size / 2)
        card.putCbz("Salt Tower/1.cbz", *numbered(strip + strip).filterIndexed { i, _ -> i != 4 }.toTypedArray())
        card.putCbz("Salt Tower/2.cbz", "1.jpg" to strip[0], "2.jpg" to half, "3.jpg" to "<html>Too many requests</html>".toByteArray(), "4.jpg" to ByteArray(0))
        val whole = card.putCbz("Salt Tower/3.cbz", *numbered(strip))
        whole.writeBytes(whole.readBytes().let { it.copyOf(it.size * 2 / 3) })
        File(card, "Salt Tower/4.cbz").writeText("Rar!")
        library.addFolder(tree)
        checked()

        val rows = chapters("Salt Tower")
        assertThat(rows.map { it.chapter.state }).containsExactly(State.FLAWED, State.FLAWED, State.FLAWED, State.BROKEN).inOrder()
        assertThat(rows[0].chapter.troubles()).containsExactly("Page 5 is missing")
        assertThat(PageNotes.read(rows[1].chapter.notes)!!.map { it.trouble }).containsExactly(null, PageTrouble.CUT, PageTrouble.NOT_A_PICTURE, PageTrouble.DAMAGED).inOrder()
        assertThat(rows[1].chapter.troubles()).containsExactly("Pages 2, 3, 4 are damaged")
        assertThat(rows[2].chapter.troubles().first()).startsWith("The file is cut off after page")
        val row = library.shelf.first().single()
        assertThat(listOf(row.ready, row.flawed, row.broken)).containsExactly(0, 3, 1).inOrder()
        assertThat(row.words()).isEqualTo("Pages missing")
    }

    @Test
    fun `comics that come together stand in the order of their names, and one that comes later before them`() = test {
        val names = listOf("Clay", "Dune Post", "Ember", "Ferry", "Glass Hill", "Harbour")
        for (name in names) card.putCbz("$name/1.cbz", *numbered(strip.take(1).map { it.named(name) }))
        library.addFolder(tree)
        assertThat(checked().sortedWith(Sort.ADDED.order()).map { it.series.title }).containsExactlyElementsIn(names).inOrder()
        card.putCbz("Night Bus/1.cbz", *numbered(strip.take(1).map { it.named("Night Bus") }))
        library.lookAgain()
        assertThat(checked().sortedWith(Sort.ADDED.order()).map { it.series.title }).containsExactlyElementsIn(listOf("Night Bus") + names).inOrder()
    }

    @Test
    fun `new chapters show up by themselves, and what is gone is marked, not forgotten`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        card.putCbz("Salt Tower/3.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        card.putCbz("Salt Tower/2.cbz", *numbered(strip))
        File(card, "Salt Tower/1.cbz").delete()
        library.lookAgain()
        checked()
        val rows = chapters("Salt Tower")
        assertThat(rows.map { it.chapter.number }).containsExactly("1", "2", "3").inOrder()
        assertThat(rows.map { it.chapter.state }).containsExactly(State.GONE, State.READY, State.READY).inOrder()

        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").first().chapter.state).isEqualTo(State.READY)
    }

    @Test
    fun `a memory card that is out takes nothing away`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        card.renameTo(File(temporary.root, "elsewhere"))
        library.lookAgain()
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.READY)
    }

    @Test
    fun `the place is kept when the series leaves the library and comes back`() = test {
        samples.copyRecursively(card)
        library.addFolder(tree)
        val row = checked().first { it.series.title == "The Lantern Courier" }
        val rows = chapters("The Lantern Courier")
        library.keepPlace(row.series, rows[0].chapter, 5, 1.0, 1.0, finished = true)
        library.keepPlace(row.series, rows[1].chapter, 2, 0.25, 0.4, finished = false)
        library.remove(row.series.id)
        assertThat(library.shelf.first().map { it.series.title }).doesNotContain("The Lantern Courier")
        library.lookAgain()
        assertThat(library.shelf.first().map { it.series.title }).doesNotContain("The Lantern Courier")

        library.addFolder(tree)
        val back = chapters("The Lantern Courier")
        assertThat(back[0].isRead).isTrue()
        assertThat(back[1].page to back[1].inPage).isEqualTo(2 to 0.25)
        assertThat(back.next()?.chapter?.number).isEqualTo("2")
    }

    @Test
    fun `a finished chapter stays finished when someone looks into it again`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        val series = checked().single().series
        val chapter = chapters("Salt Tower").single().chapter
        library.keepPlace(series, chapter, 5, 1.0, 1.0, finished = true)
        library.keepPlace(series, chapter, 0, 0.1, 0.02, finished = false)
        assertThat(chapters("Salt Tower").single().isRead).isTrue()
        library.setRead(series, listOf(chapter), false)
        assertThat(chapters("Salt Tower").single().isRead).isFalse()
    }

    @Test
    fun `adding the same things twice changes nothing`() = test {
        samples.copyRecursively(card)
        library.addFolder(tree)
        checked()
        val before = library.shelf.first()
        assertThat((library.addFolder(tree) as Added.Done).newChapters).isEqualTo(0)
        checked()
        assertThat(library.shelf.first()).isEqualTo(before)
    }

    @Test
    fun `single files find their series by name`() = test {
        card.putCbz("Deep Line - Chapter 2.cbz", *numbered(strip))
        card.putCbz("deep line - chapter 1.cbz", *numbered(strip))
        File(card, "notes.txt").writeText("x")
        File(card, "old.cbr").writeText("Rar!")
        val files = listOf("Deep Line - Chapter 2.cbz", "deep line - chapter 1.cbz", "notes.txt").map { TestStorage.file(tree, it) }
        assertThat((library.addFiles(files) as Added.Done).newChapters).isEqualTo(2)
        assertThat(library.shelf.first().single().total).isEqualTo(2)
        assertThat(library.addFiles(listOf(TestStorage.file(tree, "old.cbr")))).isEqualTo(Added.Nothing(1))
        assertThat(library.addFolder(TestStorage.show(temporary.newFolder("Holiday")))).isEqualTo(Added.Nothing(0))
    }

    @Test
    fun `a file from another app is copied and opens`() = test {
        card.putCbz("Deep Line - Chapter 2.cbz", *numbered(strip))
        val id = library.openFile(TestStorage.file(tree, "Deep Line - Chapter 2.cbz"))
        assertThat(library.chapterNow(id!!)!!.number).isEqualTo("2")
        File(card, "Deep Line - Chapter 2.cbz").delete()
        library.files.open(library.chapterNow(id)!!).use { assertThat(it.slots).hasSize(6) }
        File(card, "bad.cbz").writeText("no")
        assertThat(library.openFile(TestStorage.file(tree, "bad.cbz"))).isNull()
    }

    @Test
    fun `a file that doesn't fit on the phone says so, and leaves nothing behind`() = test {
        val noise = java.util.Random(7)
        card.putCbz("Deep Line - Chapter 2.cbz", *List(3) { i -> "$i.jpg" to ByteArray(4_000_000).also(noise::nextBytes) }.toTypedArray())
        library.files.free = { 10_000_000 }
        val why = runCatching { library.openFile(TestStorage.file(tree, "Deep Line - Chapter 2.cbz")) {} }.exceptionOrNull()
        assertThat(why).isInstanceOf(FullPhoneException::class.java)
        assertThat(File(context.filesDir, "opened").list().orEmpty().toList()).isEmpty()
        assertThat(library.shelf.first()).isEmpty()
    }

    @Test
    fun `the comic that is opened now is the last one, also if the clock was ahead before`() = test {
        val (one, other) = listOf("one", "other").map { db.library().insert(Series(key = it, title = it, addedAt = 5)) }
        db.library().opened(one, System.currentTimeMillis() + 40 * 24 * 3_600_000L)
        library.opened(other)
        assertThat(library.shelf.first().maxBy { it.series.openedAt }.series.id).isEqualTo(other)
        library.opened(one)
        assertThat(library.shelf.first().maxBy { it.series.openedAt }.series.id).isEqualTo(one)
        library.opened(one)
        assertWithMessage("it doesn't run ahead by itself").that(library.seriesNow(one)!!.openedAt).isAtMost(System.currentTimeMillis())
    }

    @Test
    fun `once another comic is opened, no time from when the clock was ahead hides the new chapters`() = test {
        val day = 86_400_000L
        val (one, other) = listOf("one", "other").map { db.library().insert(Series(key = it, title = it, addedAt = day)) }
        db.library().opened(one, day * 40)
        db.library().opened(other, day * 3)
        for (id in listOf(one, other)) db.library().insert(listOf(Chapter(seriesId = id, key = "1", position = 0, number = "1", fileName = "1.cbz", kind = Kind.ZIP, place = "file:$id", state = State.READY, addedAt = day * 4)))
        assertThat(library.shelf.first().map { it.series.title to it.fresh }).containsExactly("one" to 1, "other" to 1)
        // Before anything was added: now it is this time that is wrong.
        db.library().opened(other, day / 2)
        assertWithMessage("the true time stays").that(library.seriesNow(one)!!.openedAt).isEqualTo(day * 3 - 1)
        assertThat(library.shelf.first().maxBy { it.series.openedAt }.series.id).isEqualTo(other)
        // One that was added while the clock was ahead says nothing about the clock of this moment.
        val third = db.library().insert(Series(key = "third", title = "third", addedAt = day * 40))
        db.library().opened(third, day * 40)
        db.library().opened(other, day * 5)
        assertThat(library.seriesNow(other)!!.openedAt).isEqualTo(day * 5)
        assertThat(library.seriesNow(third)!!.openedAt).isLessThan(day * 5)
    }

    @Test
    fun `a comic without a cover is looked at first, and then the ones that were opened last`() = test {
        suspend fun comic(name: String, cover: Int, openedAt: Long, addedAt: Long): Long = db.library().insert(Series(key = name, title = name, cover = cover, openedAt = openedAt, addedAt = addedAt)).also { id ->
            db.library().insert(List(2) { Chapter(seriesId = id, key = "$it", position = it, fileName = "$name $it", kind = Kind.ZIP, place = "content://$name/$it", addedAt = 0) })
        }
        val read = comic("read", cover = 1, openedAt = 90, addedAt = 1)
        comic("old", cover = 0, openedAt = 0, addedAt = 2)
        comic("new", cover = 0, openedAt = 0, addedAt = 3)
        db.library().hide(comic("gone", cover = 0, openedAt = 99, addedAt = 4), true)
        val order = ArrayList<String>()
        while (true) {
            val next = db.library().nextUnchecked(emptyList()) ?: break
            order += next.fileName
            db.library().mark(next.id, next.place, State.READY)
            if (next.seriesId != read && next.position == 0) db.library().coverChanged(next.seriesId, next.id)
        }
        assertThat(order).containsExactly("new 0", "old 0", "read 0", "read 1", "new 1", "old 1").inOrder()
    }

    @Test
    fun `another look writes nothing about a comic that is the same, and still finds a new chapter`() = test {
        for (title in listOf("Salt Tower", "Deep Line")) card.putCbz("$title/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val sql = db.openHelper.writableDatabase
        for (table in listOf("Series", "Chapter")) sql.execSQL("CREATE TRIGGER same$table BEFORE UPDATE ON $table BEGIN SELECT RAISE(ABORT, 'written'); END")
        library.lookAgain()
        for (table in listOf("Series", "Chapter")) sql.execSQL("DROP TRIGGER same$table")
        card.putCbz("Salt Tower/2.cbz", *numbered(strip))
        library.lookNow()
        assertWithMessage("it has looked a moment ago").that(library.shelf.first().sumOf { it.total }).isEqualTo(2)
        library.lookAgain()
        assertThat(checked().associate { it.series.title to it.total }).isEqualTo(mapOf("Salt Tower" to 2, "Deep Line" to 1))
    }

    @Test
    fun `a comic that was read to its end says how many of its chapters are still here`() = test {
        val id = db.library().insert(Series(key = "salt tower", title = "Salt Tower", addedAt = 5))
        db.library().insert(listOf(State.READY, State.FLAWED, State.AWAY, State.GONE).mapIndexed { i, state -> Chapter(seriesId = id, key = "$i", position = i, fileName = "$i", kind = Kind.DOWNLOAD, place = "$i", state = state, addedAt = 0) })
        db.library().save(List(4) { Progress("salt tower", "$it", part = 1.0, finished = true, at = 5) })
        assertThat(library.shelf.first().single().words()).isEqualTo("2 on this phone")
    }

    @Test
    fun `the next chapter is the one that was started, or the first one after the last that was read`() = test {
        samples.copyRecursively(card)
        library.addFolder(tree)
        val series = checked().first { it.series.title == "The Lantern Courier" }.series
        suspend fun rows() = chapters("The Lantern Courier")
        suspend fun next() = rows().next()?.chapter?.number
        assertThat(next()).isEqualTo("1")
        library.setRead(series, listOf(rows()[0].chapter), true)
        assertThat(next()).isEqualTo("2")
        library.keepPlace(series, rows()[2].chapter, 1, 0.0, 0.2, finished = false)
        assertThat(next()).isEqualTo("3")
        library.keepPlace(series, rows()[2].chapter, 5, 1.0, 1.0, finished = true)
        assertThat(next()).isEqualTo("2")
        library.setRead(series, rows().map { it.chapter }, true)
        assertThat(next()).isNull()
    }

    @Test
    fun `only chapters that came after the last visit are new, and not those the series began with`() = test {
        val (hour, day) = 3_600_000L to 86_400_000L
        val id = db.library().insert(Series(key = "salt", title = "Salt", addedAt = day, openedAt = day * 2))
        suspend fun add(number: Int, at: Long) = db.library().insert(listOf(Chapter(seriesId = id, key = "$number", position = number, number = "$number", fileName = "$number.cbz", kind = Kind.ZIP, place = "file:$number", state = State.READY, addedAt = at)))
        suspend fun new() = library.shelf.first().single().fresh
        add(1, day)
        add(2, day + hour / 2)
        add(3, day + hour * 5)
        assertThat(new()).isEqualTo(0)
        assertThat(library.shelf.first().single().freshAt).isEqualTo(0)
        add(4, day * 2 + 1)
        add(5, day * 3)
        assertThat(new()).isEqualTo(2)
        assertThat(library.shelf.first().single().freshAt).isEqualTo(day * 3)
        library.setRead(db.library().series(id)!!, listOf(library.chaptersNow(id).last()), read = true)
        assertThat(new()).isEqualTo(1)
        assertWithMessage("the one that was read doesn't count").that(library.shelf.first().single().freshAt).isEqualTo(day * 2 + 1)
        library.opened(id)
        assertThat(new()).isEqualTo(0)
    }

    @Test
    fun `a chapter that came while the clock was ahead is new only until somebody opens the comic`() = test {
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        val (id, other) = listOf("salt", "moss").map { db.library().insert(Series(key = it, title = it, addedAt = now - day * 9, openedAt = now - day * 5)) }
        for (one in listOf(id, other)) db.library().insert(listOf(-8, -2, 10).mapIndexed { i, days ->
            Chapter(seriesId = one, key = "$i", position = i, number = "$i", fileName = "$i.cbz", kind = Kind.ZIP, place = "file:$one-$i", state = State.READY, addedAt = now + day * days)
        })
        suspend fun new() = library.shelf.first().associate { it.series.title to it.fresh }
        assertThat(new()).containsExactly("salt", 2, "moss", 2)
        library.opened(id)
        assertThat(new()).containsExactly("salt", 0, "moss", 2)
        assertWithMessage("a true time stays").that(library.chaptersNow(id).map { it.addedAt }.take(2)).containsExactly(now - day * 8, now - day * 2).inOrder()
    }

    @Test
    fun `page notes survive being written down`() {
        val line = "800x1200 -MISSING 800x1300!CUT -FILE_ENDS"
        assertThat(PageNotes.write(PageNotes.read(line)!!)).isEqualTo(line)
        val unseen = "800x1200 - -"
        assertThat(PageNotes.write(PageNotes.read(unseen)!!)).isEqualTo(unseen)
        assertThat(PageNotes.read("")).isNull()
        assertThat(PageNotes.read("800x -WHAT")).isNull()
    }

    /** Reads a bit of the first chapter, so that there is something to lose. */
    private suspend fun readSome(title: String) {
        val row = checked().first { it.series.title == title }
        library.keepPlace(row.series, chapters(title).first().chapter, 3, 0.5, 0.6, finished = false)
    }

    @Test
    fun `renamed and moved chapters keep their place and don't come in twice`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        card.putCbz("Salt Tower/2.cbz", *numbered(strip.drop(1)))
        library.addFolder(tree)
        readSome("Salt Tower")
        File(card, "Salt Tower/1.cbz").renameTo(File(card, "Salt Tower/Chapter 001 - The bridge.cbz"))
        library.lookAgain()
        checked()
        val rows = chapters("Salt Tower")
        assertThat(rows.map { it.chapter.fileName }).containsExactly("Chapter 001 - The bridge.cbz", "2.cbz").inOrder()
        assertThat(rows.map { it.chapter.state }.distinct()).containsExactly(State.READY)
        assertThat(rows[0].page).isEqualTo(3)

        // The folder of the whole series gets another name.
        File(card, "Salt Tower").renameTo(File(card, "The Salt Tower"))
        library.lookAgain()
        assertThat(checked().map { it.series.title }).containsExactly("The Salt Tower")
        assertThat(chapters("The Salt Tower")[0].page).isEqualTo(3)
        assertThat(chapters("The Salt Tower").map { it.chapter.state }.distinct()).containsExactly(State.READY)
    }

    @Test
    fun `the folder above one that was picked before brings nothing in twice`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        val inner = android.provider.DocumentsContract.buildTreeDocumentUri(tree.authority, "root/Salt Tower")
        library.addFolder(inner)
        readSome("Salt Tower")
        card.putCbz("Moss Kingdom/1.cbz", *numbered(strip))
        assertThat((library.addFolder(tree) as Added.Done).newChapters).isEqualTo(1)
        assertThat(chapters("Salt Tower").single().page).isEqualTo(3)

        // Without the first folder its chapters are still there, because the second one has them too.
        forget(library.roots.first().first { it.uri == inner.toString() })
        assertThat(chapters("Salt Tower").single().let { it.page to it.chapter.state }).isEqualTo(3 to State.READY)
        library.files.open(chapters("Salt Tower").single().chapter).close()
    }

    @Test
    fun `files with the same number are all kept`() = test {
        for (name in listOf("Ch 1.cbz", "Chapter 1.cbz", "Chapter 01 v.2.cbz", "Episode 1.cbz")) card.putCbz("Salt Tower/$name", *numbered(strip))
        for (title in listOf("Moss Kingdom", "Deep Line", "Kite Season")) card.putCbz("$title/Volume 1/001.cbz", *numbered(strip))
        library.addFolder(tree)
        assertThat(checked().associate { it.series.title to it.total }).isEqualTo(mapOf("Salt Tower" to 4, "Moss Kingdom" to 1, "Deep Line" to 1, "Kite Season" to 1))
        val before = library.shelf.first()
        library.lookAgain()
        checked()
        assertThat(library.shelf.first()).isEqualTo(before)
    }

    @Test
    fun `on a new phone nothing says ready until the folder is picked again`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        readSome("Salt Tower")
        // Android moves the database to the new phone, but not the permission and not the covers.
        context.contentResolver.releasePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val cover = library.covers.cover(library.shelf.first().single().series.id)
        java.nio.file.Files.delete(cover.toPath())
        library.lookAgain()
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.GONE)
        assertThat(library.lost.first().single().name).isEqualTo(card.name)
        library.addFolder(tree)
        checked()
        assertThat(library.lost.first()).isEmpty()
        assertThat(chapters("Salt Tower").single().let { it.page to it.chapter.state }).isEqualTo(3 to State.READY)
        assertThat(cover.exists()).isTrue()
    }

    @Test
    fun `an emptied folder, a deleted single file and a list that isn't complete`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        File(card, "Salt Tower/1.cbz").renameTo(File(temporary.root, "kept.cbz"))
        TestStorage.loading = true
        library.lookAgain()
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.READY)
        TestStorage.loading = false
        library.lookAgain()
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.GONE)

        val single = card.putCbz("Deep Line - Chapter 2.cbz", *numbered(strip))
        library.addFiles(listOf(TestStorage.file(tree, single.name)))
        checked()
        val away = File(temporary.root, "away.cbz")
        single.renameTo(away)
        library.lookAgain()
        assertThat(chapters("Deep Line").single().chapter.state).isEqualTo(State.GONE)
        away.renameTo(single)
        library.lookAgain()
        checked()
        assertThat(chapters("Deep Line").single().chapter.state).isEqualTo(State.READY)
    }

    @Test
    fun `a chapter whose file was deleted can be taken out of the list, and goes on where it was if the file comes back`() = test {
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        library.addFolder(tree)
        readSome("Salt Tower")
        val file = File(card, "Salt Tower/1.cbz")
        val kept = File(temporary.root, "kept.cbz")
        file.renameTo(kept)
        library.lookAgain()
        checked()
        val before = chapters("Salt Tower")
        assertThat(before.map { it.chapter.state }).containsExactly(State.GONE, State.READY, State.READY).inOrder()
        assertThat(library.forget(before.map { it.chapter })).containsExactly(before[0].chapter)
        assertThat(chapters("Salt Tower")).isEqualTo(before.drop(1))
        library.bringBack(listOf(before[0].chapter))
        assertThat(chapters("Salt Tower")).isEqualTo(before)

        library.forget(listOf(before[0].chapter))
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").map { it.chapter.number }).containsExactly("2", "3").inOrder()
        kept.renameTo(file)
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").map { Triple(it.chapter.number, it.chapter.state, it.page) })
            .containsExactly(Triple("1", State.READY, 3), Triple("2", State.READY, null), Triple("3", State.READY, null)).inOrder()
        // Too late for "Undo", and nothing comes in twice.
        library.bringBack(listOf(before[0].chapter))
        assertThat(chapters("Salt Tower")).hasSize(3)
    }

    @Test
    fun `a chapter that may only be away for now can't be taken out of the list`() = test {
        for (i in 1..2) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        library.addFolder(tree)
        checked()
        suspend fun stays(why: String) {
            val all = chapters("Salt Tower").map { it.chapter }
            assertWithMessage(why).that(all.first().state).isEqualTo(State.GONE)
            assertWithMessage(why).that(library.forget(all.take(1))).isEmpty()
            assertWithMessage(why).that(chapters("Salt Tower").map { it.chapter }).isEqualTo(all)
        }
        // Somebody has asked for another look at it while the memory card was out.
        val elsewhere = File(temporary.root, "elsewhere")
        assertThat(card.renameTo(elsewhere)).isTrue()
        library.lookAt(chapters("Salt Tower").first().chapter.id)
        checked()
        stays("the memory card is out")
        assertThat(elsewhere.renameTo(card)).isTrue()
        stays("the file is there again")

        assertThat(File(card, "Salt Tower/1.cbz").delete()).isTrue()
        TestStorage.failing = true
        stays("the server doesn't answer")
        TestStorage.failing = false
        TestStorage.loading = true
        stays("the list isn't complete")
        TestStorage.loading = false
        context.contentResolver.releasePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        stays("Android has taken the folder away")
        library.addFolder(tree)
        checked()
        val origin = Origin(library.shelf.first().single().series.id, "shelf", "salt-tower", "Open Shelf")
        db.downloads().save(origin)
        stays("a source can bring it again")
        db.downloads().forget(origin.seriesId)
        // A comic without a chapter is none.
        assertThat(File(card, "Salt Tower/2.cbz").delete()).isTrue()
        library.lookAgain()
        checked()
        assertThat(library.forget(chapters("Salt Tower").map { it.chapter })).isEmpty()
        assertThat(library.forget(chapters("Salt Tower").map { it.chapter }.take(1))).hasSize(1)
        assertThat(chapters("Salt Tower").single().chapter.number).isEqualTo("2")
    }

    @Test
    fun `a single file is only taken out of the list if its storage must have it, or if Yomu may not look at it any more`() = test {
        val files = (1..2).map { card.putCbz("Salt Tower $it.cbz", *numbered(strip.drop(it))) }
        library.addFiles(files.map { TestStorage.file(tree, it.name) })
        checked()
        assertThat(files[0].delete()).isTrue()
        library.lookAgain()
        checked()
        val gone = chapters("Salt Tower").first().chapter
        assertThat(gone.state).isEqualTo(State.GONE)
        // Any storage app says no more than that it can't find it.
        assertThat(library.forget(listOf(gone))).isEmpty()
        context.contentResolver.releasePersistableUriPermission(Uri.parse(gone.place), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertThat(library.forget(listOf(gone))).containsExactly(gone)

        // Android's own one says which card it is on.
        val volumes = shadowOf(context.getSystemService(StorageManager::class.java))
        volumes.addStorageVolume(StorageVolumeBuilder("phone", card, "Phone", android.os.Process.myUserHandle(), Environment.MEDIA_MOUNTED).setIsPrimary(true).build())
        volumes.addStorageVolume(StorageVolumeBuilder("card", card, "Card", android.os.Process.myUserHandle(), Environment.MEDIA_UNMOUNTED).setFsUuid("12AB-34CD").build())
        fun on(volume: String) = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "$volume:Comics/1.cbz")
        assertThat(library.files.wouldHave(on("primary"))).isTrue()
        assertWithMessage("a card that is out").that(library.files.wouldHave(on("12AB-34CD"))).isFalse()
        assertWithMessage("a card that Android doesn't know").that(library.files.wouldHave(on("56EF-78AB"))).isFalse()
    }

    @Test
    fun `a comic that was taken out can be put back as long as its files are there, and a lost folder doesn't do that by itself`() = test {
        for (name in listOf("Salt Tower", "Kite Season")) card.putCbz("$name/1.cbz", *numbered(strip.map { it.named(name) }))
        library.addFolder(tree)
        val out = checked().first { it.series.title == "Salt Tower" }.series
        assertThat(library.takenOut.first()).isEmpty()
        library.remove(out.id)
        assertThat(library.takenOut.first().map { it.title }).containsExactly("Salt Tower")

        context.contentResolver.releasePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        library.lookAgain()
        assertThat(library.takenOut.first()).isEmpty()
        assertWithMessage("it says what is back").that((library.addFolder(tree, shows = false) as Added.Done).series).containsExactly("Kite Season")
        checked()
        assertThat(titles()).containsExactly("Kite Season")
        assertThat(chapters("Kite Season").single().chapter.state).isEqualTo(State.READY)
        assertThat(library.takenOut.first().map { it.title }).containsExactly("Salt Tower")

        library.putBack(out.id)
        checked()
        assertThat(titles()).containsExactly("Kite Season", "Salt Tower")
        assertThat(library.takenOut.first()).isEmpty()
        // Whoever adds a folder adds all that is in it, also if it was lost.
        library.remove(out.id)
        library.addFolder(tree)
        assertThat(titles()).containsExactly("Kite Season", "Salt Tower")
        library.remove(out.id)
        context.contentResolver.releasePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        library.lookAgain()
        library.addFolder(tree)
        assertThat(titles()).containsExactly("Kite Season", "Salt Tower")
    }

    @Test
    fun `two comics with the same file name stay two, and a repaired file takes the place of the damaged one`() = test {
        // The app ended while it made a copy.
        File(context.filesDir, "opened").apply { mkdirs() }.resolve("copy1.part").writeBytes(ByteArray(5000))
        card.putCbz("a/Chapter 1.cbz", *numbered(strip))
        card.putCbz("b/Chapter 1.cbz", *numbered(strip.reversed()))
        val one = library.openFile(TestStorage.file(tree, "a/Chapter 1.cbz"))!!
        val two = library.openFile(TestStorage.file(tree, "b/Chapter 1.cbz"))!!
        assertThat(library.chapterNow(one)!!.seriesId).isNotEqualTo(library.chapterNow(two)!!.seriesId)
        assertThat(library.openFile(TestStorage.file(tree, "a/Chapter 1.cbz"))).isEqualTo(one)
        library.files.open(library.chapterNow(one)!!).use { assertThat((it.slots[0] as yomu.comic.Slot.File).file.read()).isEqualTo(strip[0]) }

        card.putCbz("Kite 12.cbz", *numbered(strip).filterIndexed { i, _ -> i != 2 }.toTypedArray())
        val kite = library.openFile(TestStorage.file(tree, "Kite 12.cbz"))!!
        checked()
        assertThat(library.chapterNow(kite)!!.state).isEqualTo(State.FLAWED)
        card.putCbz("Kite 12.cbz", *numbered(strip))
        assertThat(library.openFile(TestStorage.file(tree, "Kite 12.cbz"))).isEqualTo(kite)
        checked()
        assertThat(library.chapterNow(kite)!!.state).isEqualTo(State.READY)
        // Nothing half done is left behind, and a very long name fits.
        val long = "가".repeat(80) + " 1.cbz"
        card.putCbz(long, *numbered(strip))
        assertThat(library.openFile(TestStorage.file(tree, long))).isNotNull()
        assertThat(File(context.filesDir, "opened").list()!!.filter { it.endsWith(".part") }).isEmpty()
    }

    @Test
    fun `pages that lie about themselves are found, and the check goes on`() = test {
        val webp = java.io.ByteArrayOutputStream().also { out ->
            val noise = java.util.Random(1)
            val picture = android.graphics.Bitmap.createBitmap(IntArray(300 * 400) { noise.nextInt() or (0xFF shl 24) }, 300, 400, android.graphics.Bitmap.Config.ARGB_8888)
            @Suppress("DEPRECATION") picture.compress(android.graphics.Bitmap.CompressFormat.WEBP, 60, out)
        }.toByteArray()
        // All marks and lengths are right, and what is between them is rubbish. In a folder there is no checksum either.
        val picture = String(webp, Charsets.ISO_8859_1).indexOf("VP8 ") + 8
        val rubbish = webp.clone().also { it.fill(0x55, picture + 10, it.size) }
        for ((i, page) in listOf(webp, rubbish, webp).withIndex()) File(card, "Salt Tower/Chapter 1/$i.webp").apply { parentFile!!.mkdirs() }.writeBytes(page)
        // 100 MB of nothing, packed into 100 KB.
        card.putCbz("Salt Tower/2.cbz", "1.jpg" to strip[0], "2.jpg" to ByteArray(100_000_000))
        card.putCbz("Salt Tower/3.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val rows = chapters("Salt Tower")
        assertThat(rows.map { it.chapter.state }).containsExactly(State.FLAWED, State.FLAWED, State.READY).inOrder()
        assertThat(PageNotes.read(rows[0].chapter.notes)!!.map { it.trouble }).containsExactly(null, PageTrouble.DAMAGED, null).inOrder()
        assertThat(PageNotes.read(rows[1].chapter.notes)!!.map { it.trouble }).containsExactly(null, PageTrouble.TOO_LARGE).inOrder()
        assertThat(rows[1].chapter.troubles()).containsExactly("Page 2 is too large for this phone")
    }

    @Test
    fun `a folder that goes away while it is read is an error and no crash`() = test {
        for ((i, page) in strip.withIndex()) File(card, "Salt Tower/Chapter 1/$i.jpg").apply { parentFile!!.mkdirs() }.writeBytes(page)
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        library.files.open(chapter).use { opened ->
            File(card, "Salt Tower/Chapter 1/2.jpg").writeText("no picture")
            assertThat(opened.check().map { it.trouble }).containsExactly(null, null, PageTrouble.NOT_A_PICTURE, null, null, null).inOrder()
            File(card, "Salt Tower/Chapter 1/2.jpg").delete()
            assertThat(opened.check()[2].trouble).isEqualTo(PageTrouble.DAMAGED)
            File(card, "Salt Tower").deleteRecursively()
            assertThat(runCatching { opened.check() }.exceptionOrNull()).isInstanceOf(java.io.IOException::class.java)
            assertThat(opened.measure().all { it.trouble == PageTrouble.DAMAGED }).isTrue()
        }
        library.lookAt(chapter.id)
        checked()
        assertThat(library.chapterNow(chapter.id)!!.state).isEqualTo(State.GONE)
    }

    @Test
    fun `the direction in the file counts, also when the reader is faster than the check`() = test {
        val id = db.library().insert(io.github.abuctf.yomu.data.Series(key = "x", title = "X", addedAt = 1))
        val notes = PageNotes.read("800x1200 800x1200")!!
        library.shapeSeen(id, notes, yomu.comic.ComicInfo(rightToLeft = true))
        library.shapeSeen(id, notes, null)
        assertThat(library.seriesNow(id)!!.let { it.shape to it.rightToLeft }).isEqualTo(Shape.PAGES to true)
    }

    private fun treeOf(folder: String): Uri = android.provider.DocumentsContract.buildTreeDocumentUri(tree.authority, "root/$folder")
    private suspend fun titles() = library.shelf.first().map { it.series.title }

    @Test
    fun `a picked folder with a new name, picked again, is the same series`() = test {
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        library.addFolder(treeOf("Salt Tower"))
        readSome("Salt Tower")
        File(card, "Salt Tower").renameTo(File(card, "The Salt Tower"))
        assertThat((library.addFolder(treeOf("The Salt Tower")) as Added.Done).newChapters).isEqualTo(0)
        checked()
        assertThat(titles()).containsExactly("The Salt Tower")
        assertThat(chapters("The Salt Tower").map { it.chapter.number to it.chapter.state }).containsExactly("1" to State.READY, "2" to State.READY, "3" to State.READY).inOrder()
        assertThat(chapters("The Salt Tower")[0].page).isEqualTo(3)
    }

    @Test
    fun `a copy on another card brings nothing in twice, and takes over when the first one is gone`() = test {
        for (i in 1..2) card.putCbz("old/Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        library.addFolder(treeOf("old"))
        readSome("Salt Tower")
        File(card, "old").copyRecursively(File(card, "new"))
        assertThat((library.addFolder(treeOf("new")) as Added.Done).newChapters).isEqualTo(0)
        assertThat(checked().single().total).isEqualTo(2)
        File(card, "old").deleteRecursively()
        File(card, "old").mkdirs()
        library.lookAgain()
        assertThat(checked().single().total).isEqualTo(2)
        assertThat(chapters("Salt Tower").map { it.chapter.state }.distinct()).containsExactly(State.READY)
        assertThat(chapters("Salt Tower").first().page).isEqualTo(3)
        library.files.open(chapters("Salt Tower").first().chapter).close()
    }

    @Test
    fun `a chapter that is moved to another series takes along what was read of it`() = test {
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        card.putCbz("Moss Kingdom/7.cbz", *numbered(strip))
        library.addFolder(tree)
        readSome("Salt Tower")
        File(card, "Salt Tower/1.cbz").renameTo(File(card, "Moss Kingdom/1.cbz"))
        library.lookAgain()
        checked()
        assertThat(chapters("Moss Kingdom").map { it.chapter.number to it.page }).containsExactly("1" to 3, "7" to null).inOrder()
        assertThat(chapters("Salt Tower").map { it.chapter.number }).containsExactly("2", "3").inOrder()
        assertThat((chapters("Moss Kingdom") + chapters("Salt Tower")).map { it.chapter.state }.distinct()).containsExactly(State.READY)

        // Two series into one folder, with the same numbers.
        File(card, "Moss Kingdom/1.cbz").renameTo(File(card, "Moss Kingdom/01.cbz"))
        File(card, "Salt Tower/2.cbz").renameTo(File(card, "Moss Kingdom/2.cbz"))
        File(card, "Salt Tower/3.cbz").renameTo(File(card, "Moss Kingdom/3.cbz"))
        File(card, "Salt Tower").delete()
        library.lookAgain()
        assertThat(checked().map { it.series.title }).containsExactly("Moss Kingdom")
        assertThat(chapters("Moss Kingdom").map { Triple(it.chapter.number, it.chapter.fileName, it.page) })
            .containsExactly(Triple("1", "01.cbz", 3), Triple("2", "2.cbz", null), Triple("3", "3.cbz", null), Triple("7", "7.cbz", null)).inOrder()
    }

    @Test
    fun `the history of a chapter moves with it, also if nothing else is known of it, and a day under both names keeps both times`() = test {
        for (i in 1..2) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        card.putCbz("Moss Kingdom/7.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val (salt, moss) = library.shelf.first().map { it.series }.let { all -> all.first { it.title == "Salt Tower" } to all.first { it.title == "Moss Kingdom" } }
        val one = chapters("Salt Tower").first().chapter
        fun sat(day: Long, series: Series, time: Long) = Sitting(day, series.key, one.key, series.title, "Chapter 1", time, day * 86_400_000)
        library.remember(listOf(sat(20_000, salt, 60_000), sat(20_001, salt, 5_000), sat(20_001, moss, 30_000)))
        File(card, "Salt Tower/1.cbz").renameTo(File(card, "Moss Kingdom/1.cbz"))
        library.lookAgain()
        checked()
        assertThat(library.history(9).first().map { day -> day.comics.map { it.title to it.time } }).containsExactly(listOf("Moss Kingdom" to 35_000L), listOf("Moss Kingdom" to 60_000L)).inOrder()
        assertThat(library.timeIn(moss.id).first()).isEqualTo(95_000)
        assertThat(library.timeIn(salt.id).first()).isEqualTo(0)
    }

    @Test
    fun `the history still knows where a comic came from that has left the library`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val salt = library.shelf.first().single().series
        db.downloads().save(Origin(salt.id, "shelf", "salt", "Open Shelf", licenseUrl = "https://creativecommons.org/licenses/by-nd/4.0/"))
        library.sat(salt, chapters("Salt Tower").single().chapter, 60_000)
        library.remove(salt.id)
        val comic = library.history(9).first().single().comics.single()
        assertThat(comic.series!!.hidden).isTrue()
        assertThat(comic.origin!!.series).isEqualTo("salt")
        assertWithMessage("nobody may crop its cover").that(comic.origin!!.mayCrop).isFalse()
    }

    @Test
    fun `a cover that nobody may cut is kept whole, with nothing around it`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        val salt = checked().single().series
        db.downloads().save(Origin(salt.id, "shelf", "salt", "Open Shelf", licenseUrl = "https://creativecommons.org/licenses/by-nd/4.0/"))
        library.saveCover(salt.id, plain(0xFFC02020.toInt(), 900, 300), of = 0)
        val cover = BitmapFactory.decodeFile(library.covers.cover(salt.id).path)
        assertThat(cover.width to cover.height).isEqualTo(480 to 160)
    }

    @Test
    fun `a series whose folder is renamed after half of it was deleted keeps its place`() = test {
        for (i in 1..6) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i % 5)))
        library.addFolder(tree)
        val row = checked().single()
        library.keepPlace(row.series, chapters("Salt Tower")[4].chapter, 1, 0.5, 0.6, finished = false)
        for (i in 1..4) File(card, "Salt Tower/$i.cbz").delete()
        library.lookAgain()
        File(card, "Salt Tower").renameTo(File(card, "Tower of Salt"))
        library.lookAgain()
        checked()
        assertThat(titles()).containsExactly("Tower of Salt")
        val rows = chapters("Tower of Salt")
        assertThat(rows.filter { it.chapter.state == State.READY }.map { it.chapter.number to it.page }).containsExactly("5" to 1, "6" to null).inOrder()
        assertThat(rows.count { it.chapter.state == State.GONE }).isEqualTo(4)
    }

    @Test
    fun `a chapter whose file gets another name shows the new one`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        card.putCbz("Salt Tower/2.cbz", *numbered(strip.drop(1)))
        library.addFolder(tree)
        readSome("Salt Tower")
        File(card, "Salt Tower/1.cbz").renameTo(File(card, "Salt Tower/Chapter 1 - The gate.cbz"))
        library.lookAgain()
        checked()
        chapters("Salt Tower")[0].let { assertThat(listOf(it.chapter.fileName, it.chapter.title, it.page, it.chapter.state)).containsExactly("Chapter 1 - The gate.cbz", "The gate", 3, State.READY).inOrder() }

        // The same name with other pages is another file: looked at again, and still the same chapter.
        card.putCbz("Salt Tower/2.cbz", *numbered(strip.drop(1)).filterIndexed { i, _ -> i != 1 }.toTypedArray())
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower")[1].chapter.state).isEqualTo(State.FLAWED)
    }

    @Test
    fun `a series that had the name of the picked folder may get its own`() = test {
        for (i in 1..2) card.putCbz("Solo Climb $i.cbz", *numbered(strip.drop(i)))
        library.addFolder(tree)
        val before = checked().single().series.title
        readSome(before)
        for (i in 1..2) card.putCbz("Moss Kingdom $i.cbz", *numbered(strip.drop(i + 2)))
        library.lookAgain()
        checked()
        assertThat(titles()).containsExactly("Solo Climb", "Moss Kingdom")
        assertThat(chapters("Solo Climb").map { it.chapter.number to it.page }).containsExactly("1" to 3, "2" to null).inOrder()
    }

    @Test
    fun `another comic with the same file name doesn't take the place of one with a missing page`() = test {
        card.putCbz("a/Kite 12.cbz", *numbered(strip).filterIndexed { i, _ -> i != 2 }.toTypedArray())
        card.putCbz("b/Kite 12.cbz", *numbered(samplePages("First wind")))
        val one = library.openFile(TestStorage.file(tree, "a/Kite 12.cbz"))!!
        checked()
        assertThat(library.chapterNow(one)!!.state).isEqualTo(State.FLAWED)
        val two = library.openFile(TestStorage.file(tree, "b/Kite 12.cbz"))!!
        checked()
        assertThat(two).isNotEqualTo(one)
        library.files.open(library.chapterNow(one)!!).use { assertThat((it.slots[0] as yomu.comic.Slot.File).file.read()).isEqualTo(strip[0]) }
        assertThat(library.chapterNow(one)!!.state).isEqualTo(State.FLAWED)
        assertThat(library.chapterNow(two)!!.state).isEqualTo(State.READY)
    }

    @Test
    fun `names that no file can have are changed until one can`() = test {
        for (name in listOf("..hidden 1.cbz", "\uD83D\uDE00".repeat(60) + " 2.cbz", ". 3.cbz")) {
            card.putCbz(name, *numbered(strip))
            val chapter = library.chapterNow(library.openFile(TestStorage.file(tree, name))!!)!!
            val file = File(Uri.parse(chapter.place).path!!)
            assertThat(file.exists()).isTrue()
            assertThat(file.name).doesNotContainMatch("^[. ]")
            assertThat(file.name).doesNotContain("\uFFFD")
            assertThat(file.name.toByteArray().size).isLessThan(256)
        }
    }

    @Test
    fun `a folder that is renamed during the look takes nothing away`() = test {
        for (title in listOf("Salt Tower", "Moss Kingdom")) card.putCbz("$title/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        TestStorage.vanished = "root/Salt Tower"
        card.putCbz("Moss Kingdom/2.cbz", *numbered(strip.drop(1)))
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.READY)
        assertThat(chapters("Moss Kingdom")).hasSize(2)
        TestStorage.vanished = null
        // A list with an error isn't an empty folder.
        TestStorage.failing = true
        library.lookAgain()
        assertThat(library.shelf.first().sumOf { it.total }).isEqualTo(3)
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.READY)
        assertThat(library.addFolder(tree)).isEqualTo(Added.NoAccess)
    }

    @Test
    fun `a connection that is lost for a moment doesn't make a chapter damaged`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        for ((i, page) in strip.withIndex()) File(card, "Salt Tower/Chapter 2/$i.jpg").apply { parentFile!!.mkdirs() }.writeBytes(page)
        TestStorage.endsEarly += listOf("1.cbz", "2.jpg", "4.jpg")
        library.addFolder(tree)
        checked()
        assertThat(TestStorage.endsEarly).isEmpty()
        // The pictures were read a second time. Half a ZIP is looked at again the next time.
        assertThat(chapters("Salt Tower").map { it.chapter.state }).containsExactly(State.GONE, State.READY).inOrder()
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").map { it.chapter.state }).containsExactly(State.READY, State.READY).inOrder()
    }

    @Test
    fun `what was found out about an old file doesn't count for the new one`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        val dao = db.library()
        dao.checkAgain(chapter.id)
        dao.checked(chapter.id, chapter.place, chapter.bytes + 1, State.BROKEN, 0, "")
        assertThat(library.chapterNow(chapter.id)!!.state).isEqualTo(State.NEW)
        dao.lost(chapter.id, chapter.place, chapter.bytes + 1)
        assertThat(library.chapterNow(chapter.id)!!.state).isEqualTo(State.NEW)
        dao.checked(chapter.id, chapter.place, chapter.bytes, State.READY, 6, chapter.notes)
        dao.checked(chapter.id, chapter.place, chapter.bytes, State.BROKEN, 0, "")
        assertThat(library.chapterNow(chapter.id)!!.state).isEqualTo(State.READY)
    }

    @Test
    fun `a chapter that is fine has nothing to say, and one that is taken back is looked at`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        val series = checked().single().series
        assertThat(chapters("Salt Tower").single().chapter.troubles()).isEmpty()
        library.remove(series.id)
        db.library().checkAgain(library.chaptersNow(series.id).single().id)
        library.putBack(series.id)
        checked()
        assertThat(chapters("Salt Tower").single().chapter.state).isEqualTo(State.READY)
    }

    @Test
    fun `a chapter that ended the app three times is looked at without Android's help`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        library.addFolder(tree)
        checked()
        val id = chapters("Salt Tower").single().chapter.id
        db.library().checkAgain(id)
        repeat(3) { db.library().trying(id) }
        library.check()
        withTimeout(60_000) { while (library.chapterNow(id)!!.state == State.NEW) kotlinx.coroutines.delay(20) }
        library.chapterNow(id)!!.let { assertThat(it.state to it.tries).isEqualTo(State.READY to 0) }
    }

    @Test
    fun `a file from another app that is in the library already opens there`() = test {
        for (i in 1..2) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        card.putCbz("Downloads/Something else.cbz", *numbered(strip.drop(1)))
        library.addFolder(treeOf("Salt Tower"))
        readSome("Salt Tower")
        val known = chapters("Salt Tower")[0].chapter
        library.remove(known.seriesId)
        assertThat(library.openFile(TestStorage.file(tree, "Downloads/Something else.cbz"))).isEqualTo(known.id)
        checked()
        assertThat(chapters("Salt Tower").map { it.page }).containsExactly(3, null).inOrder()
        assertThat(File(context.filesDir, "opened").list().orEmpty()).isEmpty()
    }

    @Test
    fun `a file from another app opens while a folder is looked through, and that goes on after it`() = test {
        card.putCbz("Large/Salt Tower/1.cbz", *numbered(strip))
        card.putCbz("Moss 1.cbz", *numbered(strip.drop(1)))
        val file = TestStorage.file(tree, "Moss 1.cbz")
        TestStorage.held = "root/Large"
        try {
            val folder = async(Dispatchers.Default) { library.addFolder(treeOf("Large")) }
            library.picked.first { it == listOf("Large") }
            val id = withTimeout(20_000) { library.openFile(file) }
            assertThat(library.seriesNow(library.chapterNow(id!!)!!.seriesId)!!.title).isEqualTo("Moss")
            assertWithMessage("the folder is still being looked through").that(library.picked.value to library.looking.value).isEqualTo(listOf("Large") to 0)
            TestStorage.held = null
            assertThat((folder.await() as Added.Done).series).containsExactly("Salt Tower")
            assertThat(library.picked.value to library.looking.value).isEqualTo(emptyList<String>() to null)
        } finally {
            TestStorage.held = null
        }
    }

    @Test
    fun `a file out of the folder that is looked through right now becomes no second comic`() = test {
        for (i in 1..2) card.putCbz("Large/Salt Tower/Chapter $i.cbz", *numbered(strip.drop(i)))
        val file = TestStorage.file(tree, "Large/Salt Tower/Chapter 1.cbz")
        TestStorage.held = "root/Large"
        try {
            val folder = async(Dispatchers.Default) { library.addFolder(treeOf("Large")) }
            library.picked.first { it == listOf("Large") }
            val id = withTimeout(20_000) { library.openFile(file) }!!
            readSome("Chapter 1")
            TestStorage.held = null
            folder.await()
            assertThat(checked().map { it.series.title to it.total }).containsExactly("Salt Tower" to 2)
            assertThat(chapters("Salt Tower").map { it.chapter.id == id }).containsExactly(true, false).inOrder()
            assertThat(chapters("Salt Tower").map { it.page }).containsExactly(3, null).inOrder()
            assertThat(File(context.filesDir, "opened").list().orEmpty()).isEmpty()
            library.files.open(library.chapterNow(id)!!).use { assertThat(it.slots).hasSize(5) }
        } finally {
            TestStorage.held = null
        }
    }

    private fun move(from: String, to: String) {
        File(card, to).parentFile!!.mkdirs()
        assertThat(File(card, from).renameTo(File(card, to))).isTrue()
    }

    @Test
    fun `the folder of a chapter that was picked before gets its own name, and takes the chapter in`() = test {
        for (i in 10..13) card.putCbz("Salt Tower/Chapter $i.cbz", *numbered(strip.drop(i - 10)))
        library.addFiles(listOf(TestStorage.file(tree, "Salt Tower/Chapter 12.cbz")))
        readSome("Chapter 12")
        library.addFolder(treeOf("Salt Tower"))
        assertThat(checked().map { it.series.title to it.total }).containsExactly("Salt Tower" to 4)
        assertThat(chapters("Salt Tower").map { it.page }).containsExactly(null, null, 3, null).inOrder()
        library.lookAgain()
        assertThat(checked().map { it.series.title }).containsExactly("Salt Tower")

        // The same with the volumes of a series, and then both folders are looked into each time.
        for (volume in 1..2) for (i in 1..2) card.putCbz("Moss Kingdom/Volume $volume/$i.cbz", *numbered(strip.drop(volume + i)))
        library.addFolder(treeOf("Moss Kingdom/Volume 1"))
        checked()
        library.addFolder(treeOf("Moss Kingdom"))
        repeat(2) {
            assertThat(checked().map { it.series.title to it.total }).containsExactly("Salt Tower" to 4, "Moss Kingdom" to 4)
            library.lookAgain()
        }
    }

    @Test
    fun `single chapters that were taken out come back as one series with the folder`() = test {
        for (i in 1..3) card.putCbz("Salt Tower/Chapter $i.cbz", *numbered(strip.drop(i)))
        library.addFiles((1..3).map { TestStorage.file(tree, "Salt Tower/Chapter $it.cbz") })
        readSome("Chapter 2")
        checked().forEach { library.remove(it.series.id) }
        library.lookAgain()
        assertThat(library.shelf.first()).isEmpty()
        library.addFolder(treeOf("Salt Tower"))
        assertThat(checked().map { it.series.title to it.total }).containsExactly("Salt Tower" to 3)
        assertThat(chapters("Salt Tower").map { it.page to it.chapter.state }).containsExactly(null to State.READY, 3 to State.READY, null to State.READY).inOrder()
        assertThat(library.shelf.first().single().series.shape).isEqualTo(Shape.STRIP)
        assertThat(library.covers.cover(library.shelf.first().single().series.id).exists()).isTrue()
    }

    @Test
    fun `what was read goes along both ways and doesn't stay behind`() = test {
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i - 1)))
        card.putCbz("Moss Kingdom/7.cbz", *numbered(strip.drop(4)))
        library.addFolder(tree)
        readSome("Salt Tower")
        move("Salt Tower/1.cbz", "Moss Kingdom/1.cbz")
        library.lookAgain()
        checked()
        library.keepPlace(library.shelf.first().first { it.series.title == "Moss Kingdom" }.series, chapters("Moss Kingdom")[0].chapter, 5, 0.9, 1.0, finished = true)
        // Another first chapter at the old place is not read yet.
        card.putCbz("Salt Tower/Chapter 1.cbz", *numbered(samplePages("First wind")))
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower")[0].page).isNull()
        File(card, "Salt Tower/Chapter 1.cbz").delete()
        library.lookAgain()
        move("Moss Kingdom/1.cbz", "Salt Tower/1.cbz")
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").map { it.chapter.fileName to it.isRead }).containsExactly("1.cbz" to true, "2.cbz" to false, "3.cbz" to false).inOrder()
        assertThat(chapters("Moss Kingdom").single().page).isNull()
    }

    @Test
    fun `other comics under the old name of a folder don't count as read`() = test {
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i - 1)))
        library.addFolder(tree)
        val series = checked().single().series
        library.setRead(series, library.chaptersNow(series.id), true)
        move("Salt Tower", "Salt Tower First")
        for (i in 1..3) card.putCbz("Salt Tower/$i.cbz", *numbered(samplePages("First wind").drop(i - 1)))
        library.lookAgain()
        assertThat(checked().map { Triple(it.series.title, it.total, it.read) }).containsExactly(Triple("Salt Tower", 3, 0), Triple("Salt Tower First", 3, 3))
        assertThat(checked().first { it.series.title == "Salt Tower First" }.series.id).isEqualTo(series.id)
        assertThat(chapters("Salt Tower").map { it.chapter.key }).containsExactly("1", "2", "3").inOrder()

        // Two folders that swap their names.
        move("Salt Tower", "aside")
        move("Salt Tower First", "Salt Tower")
        move("aside", "Salt Tower First")
        library.lookAgain()
        assertThat(checked().map { Triple(it.series.title, it.total, it.read) }).containsExactly(Triple("Salt Tower", 3, 3), Triple("Salt Tower First", 3, 0))
        library.lookAgain()
        assertThat(checked().map { Triple(it.series.title, it.total, it.read) }).containsExactly(Triple("Salt Tower", 3, 3), Triple("Salt Tower First", 3, 0))
        for (row in library.shelf.first()) for (chapter in library.chaptersNow(row.series.id)) library.files.open(chapter).close()
    }

    @Test
    fun `one chapter that is kept somewhere else isn't the series`() = test {
        for (i in 1..5) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i - 1)))
        library.addFolder(tree)
        val series = checked().single().series
        library.setRead(series, library.chaptersNow(series.id), true)
        move("Salt Tower/5.cbz", "Favourites/5.cbz")
        File(card, "Salt Tower").deleteRecursively()
        library.lookAgain()
        assertThat(checked().map { Triple(it.series.title, it.total, it.read) }).containsExactly(Triple("Salt Tower", 4, 4), Triple("Favourites", 1, 1))
    }

    @Test
    fun `a chapter that was picked by itself still opens when the folder around it is forgotten`() = test {
        for (i in 1..2) card.putCbz("Salt Tower/Salt Tower $i.cbz", *numbered(strip.drop(i)))
        // Not by way of the folder, as when someone picks a file.
        val single = android.provider.DocumentsContract.buildDocumentUri(tree.authority, "root/Salt Tower/Salt Tower 1.cbz")
        library.addFiles(listOf(single))
        checked()
        library.addFolder(tree)
        assertThat(checked().single().total).isEqualTo(2)
        forget(library.roots.first().single())
        // The other one is no damage that would stay for good.
        assertThat(chapters("Salt Tower").map { it.chapter.number to it.chapter.state }).containsExactly("1" to State.READY)
        library.files.open(chapters("Salt Tower").single().chapter).close()
        library.addFolder(tree)
        checked()
        assertThat(chapters("Salt Tower").map { it.chapter.number to it.chapter.state }).containsExactly("1" to State.READY, "2" to State.READY).inOrder()
    }

    @Test
    fun `what somebody takes out while a folder is being forgotten stays out`() = test {
        for (folder in listOf("First", "Second")) card.putCbz("$folder/Salt Tower/1.cbz", *numbered(strip))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val root = library.roots.first().first { it.name == "First" }
        TestStorage.held = "root/Second"
        library.letGo(root)
        val forgetting = scope.async { library.forgetFolder(root) }
        delay(200)
        library.remove(library.shelf.first().single().series.id)
        TestStorage.held = null
        forgetting.await()
        assertThat(library.shelf.first()).isEmpty()
        assertThat(library.takenOut.first().map { it.title }).containsExactly("Salt Tower")
    }

    @Test
    fun `a folder that was sent away goes the next time if the app ended before that`() = test {
        for (folder in listOf("First/Salt Tower", "Second/Moss Kingdom")) card.putCbz("$folder/1.cbz", *numbered(strip.map { it.named(folder) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val root = library.roots.first().first { it.name == "First" }
        TestStorage.held = "root/Second"
        library.letGo(root)
        val forgetting = scope.async { library.forgetFolder(root) }
        delay(200)
        forgetting.cancel()
        TestStorage.held = null
        forgetting.join()

        val next = Graph(context, db, scope, graphicsMemory = false).library
        assertThat(next.roots.first().map { it.name }).containsExactly("First", "Second")
        next.lookNow()
        assertThat(next.roots.first().map { it.name }).containsExactly("Second")
        assertThat(next.shelf.first().map { it.series.title }).containsExactly("Moss Kingdom")
        assertThat(context.contentResolver.persistedUriPermissions.map { it.uri }).containsExactly(TestStorage.tree("Second"))
        // And one that was picked again since then stays.
        next.addFolder(TestStorage.tree("First"))
        next.lookNow()
        assertThat(next.roots.first().map { it.name }).containsExactly("First", "Second")
        next.rest()
    }

    @Test
    fun `a folder that was off the list when the app ended is still forgotten to the end`() = test {
        for (i in 1..2) card.putCbz("${if (i == 1) "First" else "Second"}/Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val first = TestStorage.tree("First")
        db.library().forgetRoot("$first")
        withContext(Dispatchers.IO) { db.downloads().change(mapOf("folders that leave" to "$first")) }
        val next = Graph(context, db, scope, graphicsMemory = false).library
        next.lookNow()
        assertThat(chapters("Salt Tower").map { it.chapter.number }).containsExactly("2")
        assertThat(context.contentResolver.persistedUriPermissions.map { it.uri }).containsExactly(TestStorage.tree("Second"))
        next.rest()
    }

    @Test
    fun `a folder that is sent away a second time can still be taken back when the first time comes to its end`() = test {
        for (folder in listOf("First/Salt Tower", "Second/Moss Kingdom")) card.putCbz("$folder/1.cbz", *numbered(strip.map { it.named(folder) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val root = library.roots.first().first { it.name == "First" }
        TestStorage.held = "root/Second"
        library.letGo(root)
        val forgetting = scope.async { library.forgetFolder(root) }
        delay(200)
        library.addFolder(TestStorage.tree("First"))
        library.letGo(root)
        TestStorage.held = null
        forgetting.await()
        library.keepFolder(root)
        assertThat(library.roots.first().map { it.name }).containsExactly("First", "Second")
        assertThat(library.lost.first()).isEmpty()
        assertThat(checked().map { it.series.title to it.ready }).containsExactly("Salt Tower" to 1, "Moss Kingdom" to 1)
    }

    @Test
    fun `a lost folder that is back in the library for a moment leaves it with all that it brought`() = test {
        for (folder in listOf("First/Salt Tower", "Second/Moss Kingdom")) card.putCbz("$folder/1.cbz", *numbered(strip.map { it.named(folder) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val root = library.roots.first().first { it.name == "First" }
        context.contentResolver.releasePersistableUriPermission(TestStorage.tree("First"), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        library.lookAgain()
        checked()
        TestStorage.held = "root/First"
        val adding = scope.async { library.addFolder(TestStorage.tree("First"), shows = false) }
        delay(200)
        TestStorage.heldToo = "root/Second"
        library.letGo(root)
        val forgetting = scope.async { library.forgetFolder(root) }
        delay(200)
        TestStorage.held = null
        adding.await()
        TestStorage.heldToo = null
        forgetting.await()
        assertThat(checked().map { Triple(it.series.title, it.ready, it.gone) }).containsExactly(Triple("Moss Kingdom", 1, 0))
        assertThat(library.roots.first().map { it.name }).containsExactly("Second")
    }

    @Test
    fun `two files with the same number keep their own places, also when their folders leave one after the other`() = test {
        card.putCbz("First/Salt Tower/5.cbz", *numbered(strip))
        card.putCbz("Second/Salt Tower/Ch 5.cbz", *numbered(strip.drop(1)))
        card.putCbz("Third/Salt Tower/6.cbz", *numbered(strip.drop(2)))
        for (folder in listOf("First", "Second", "Third")) library.addFolder(TestStorage.tree(folder))
        checked()
        val series = library.shelf.first().single().series
        val both = chapters("Salt Tower").map { it.chapter }.filter { it.number == "5" }.associateBy { it.fileName }
        library.keepPlace(series, both.getValue("5.cbz"), 2, 0.5, 0.6, finished = false)
        library.keepPlace(series, both.getValue("Ch 5.cbz"), 1, 0.5, 0.4, finished = false)
        for (name in listOf("First", "Second")) forget(library.roots.first().first { it.name == name })
        assertThat(chapters("Salt Tower").map { it.chapter.number }).containsExactly("6")
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        assertThat(chapters("Salt Tower").filter { it.chapter.number == "5" }.associate { it.chapter.fileName to it.page }).containsExactly("5.cbz", 2, "Ch 5.cbz", 1)
    }

    @Test
    fun `what was read of a file with a new name is still known when its folder comes back`() = test {
        for (i in 1..2) card.putCbz("${if (i == 1) "First" else "Second"}/Salt Tower/${i + 4}.cbz", *numbered(strip.drop(i)))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val series = library.shelf.first().single().series
        library.keepPlace(series, chapters("Salt Tower").first().chapter, 1, 0.5, 0.4, finished = false)
        File(card, "First/Salt Tower/5.cbz").renameTo(File(card, "First/Salt Tower/Vol. 2 Ch. 5.cbz"))
        library.lookAgain()
        checked()
        assertThat(chapters("Salt Tower").first { it.chapter.number == "5" }.page).isEqualTo(1)
        forget(library.roots.first().first { it.name == "First" })
        assertThat(chapters("Salt Tower").map { it.chapter.number }).containsExactly("6")
        library.addFolder(TestStorage.tree("First"))
        checked()
        assertThat(chapters("Salt Tower").first { it.chapter.number == "5" }.page).isEqualTo(1)
    }

    @Test
    fun `a folder that is sent away while it is looked through doesn't come back by half`() = test {
        for (folder in listOf("First/Salt Tower", "Second/Moss Kingdom")) card.putCbz("$folder/1.cbz", *numbered(strip.map { it.named(folder) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val root = library.roots.first().first { it.name == "First" }
        context.contentResolver.releasePersistableUriPermission(TestStorage.tree("First"), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        TestStorage.held = "root/First"
        val adding = scope.async { library.addFolder(TestStorage.tree("First"), shows = false) }
        delay(200)
        db.library().forgetRoot(root.uri)
        library.letGo(root)
        TestStorage.held = null
        assertThat(adding.await()).isEqualTo(Added.Forgotten)
        assertThat(library.roots.first().map { it.name }).containsExactly("Second")
        assertThat(library.lost.first()).isEmpty()
    }

    /** What the cross beside a folder does, once "Undo" is gone. */
    private suspend fun forget(root: Root) {
        library.letGo(root)
        library.forgetFolder(root)
        checked()
    }

    @Test
    fun `a folder that is forgotten takes its comics out of the library, and brings them back with their places`() = test {
        for (i in 1..2) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        card.putCbz("Moss Kingdom/1.cbz", *numbered(strip))
        library.addFolder(tree)
        readSome("Salt Tower")
        // The other one can still get chapters from somewhere else.
        val moss = library.shelf.first().first { it.series.title == "Moss Kingdom" }.series.id
        db.downloads().save(Origin(moss, "shelf", "moss", "Shelf"))
        forget(library.roots.first().single())
        assertThat(library.roots.first()).isEmpty()
        assertThat(library.lost.first()).isEmpty()
        assertThat(context.contentResolver.persistedUriPermissions).isEmpty()
        assertThat(checked().map { it.series.title }).containsExactly("Moss Kingdom")

        library.addFolder(tree)
        assertThat(checked().map { it.series.title to it.ready }).containsExactly("Salt Tower" to 2, "Moss Kingdom" to 1)
        assertThat(chapters("Salt Tower").first().page).isEqualTo(3)
    }

    @Test
    fun `a comic that is in another folder as well stays when one of them is forgotten, and one that was taken out stays out`() = test {
        for (title in listOf("Salt Tower", "Moss Kingdom", "Deep Line")) for (folder in listOf("First", "Second")) if (title != "Deep Line" || folder == "First") card.putCbz("$folder/$title/1.cbz", *numbered(strip.map { it.named(title) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        readSome("Salt Tower")
        library.remove(library.shelf.first().first { it.series.title == "Moss Kingdom" }.series.id)
        forget(library.roots.first().first { it.name == "First" })
        assertThat(checked().map { Triple(it.series.title, it.ready, it.gone) }).containsExactly(Triple("Salt Tower", 1, 0))
        assertThat(chapters("Salt Tower").single().page).isEqualTo(3)
        library.files.open(chapters("Salt Tower").single().chapter).close()
    }

    @Test
    fun `a comic that left with its folder is back once somebody puts it into another one`() = test {
        for (folder in listOf("First/Salt Tower", "First/Deep Line", "Second/Moss Kingdom")) card.putCbz("$folder/1.cbz", *numbered(strip.map { it.named(folder) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        readSome("Salt Tower")
        forget(library.roots.first().first { it.name == "First" })
        assertThat(checked().map { it.series.title }).containsExactly("Moss Kingdom")
        File(card, "First/Salt Tower").copyRecursively(File(card, "Second/Salt Tower"))
        library.lookAgain()
        assertThat(checked().map { it.series.title to it.ready }).containsExactly("Moss Kingdom" to 1, "Salt Tower" to 1)
        assertThat(chapters("Salt Tower").single().page).isEqualTo(3)

        // Whatever somebody has taken out stays out there.
        library.remove(library.shelf.first().first { it.series.title == "Moss Kingdom" }.series.id)
        library.lookAgain()
        assertThat(checked().map { it.series.title }).containsExactly("Salt Tower")
    }

    @Test
    fun `a folder that is picked again before it is forgotten stays, also while the others are looked through for that`() = test {
        for (folder in listOf("First/Salt Tower", "Second/Moss Kingdom")) card.putCbz("$folder/1.cbz", *numbered(strip.map { it.named(folder) }))
        for (folder in listOf("First", "Second")) library.addFolder(TestStorage.tree(folder))
        checked()
        val root = library.roots.first().first { it.name == "First" }
        suspend fun isThere() {
            assertThat(library.roots.first().map { it.name }).containsExactly("First", "Second")
            assertThat(library.lost.first()).isEmpty()
            assertThat(checked().map { it.series.title to it.ready }).containsExactly("Salt Tower" to 1, "Moss Kingdom" to 1)
        }
        assertThat(library.letGo(root)).isTrue()
        assertWithMessage("a second tap").that(library.letGo(root)).isFalse()
        assertThat(library.roots.first().map { it.name }).containsExactly("Second")
        library.addFolder(TestStorage.tree("First"))
        library.forgetFolder(root)
        isThere()

        library.letGo(root)
        TestStorage.held = "root/Second"
        val forgetting = scope.async { library.forgetFolder(root) }
        delay(200)
        val adding = scope.async { library.addFolder(TestStorage.tree("First")) }
        delay(200)
        TestStorage.held = null
        forgetting.await()
        adding.await()
        isThere()
    }

    @Test
    fun `whoever adds comics hears how many files Yomu can't read`() = test {
        for (i in 1..2) card.putCbz("Salt Tower/$i.cbz", *numbered(strip.drop(i)))
        File(card, "Salt Tower/3.cbr").writeBytes(ByteArray(100))
        assertThat((library.addFolder(tree) as Added.Done).words()).isEqualTo("Salt Tower, 2 new chapters. Yomu can’t read 1 other, a CBR or the like. Save it as CBZ first.")
        File(card, "Moss Kingdom").mkdirs()
        File(card, "Moss Kingdom/1.cb7").writeBytes(ByteArray(100))
        assertThat((library.addFolder(tree) as Added.Done).words()).isEqualTo("Salt Tower was already in your library. Yomu can’t read 2 others, CBR or the like. Save them as CBZ first.")
        val files = listOf("Salt Tower/1.cbz", "Salt Tower/3.cbr", "Moss Kingdom/1.cb7").map { TestStorage.file(tree, it) }
        assertThat((library.addFiles(files) as Added.Done).other).isEqualTo(2)
        assertThat((library.addFiles(files.take(1)) as Added.Done).other).isEqualTo(0)
        checked()
    }

    @Test
    fun `a list without sizes, or with half of the pages, changes nothing that is known`() = test {
        card.putCbz("Salt Tower/1.cbz", *numbered(strip))
        for ((i, page) in strip.withIndex()) File(card, "Salt Tower/Chapter 2/$i.jpg").apply { parentFile!!.mkdirs() }.writeBytes(page)
        library.addFolder(tree)
        checked()
        val before = chapters("Salt Tower")
        TestStorage.sizeless = true
        TestStorage.loading = true
        library.lookAgain()
        assertThat(chapters("Salt Tower")).isEqualTo(before)
        assertThat(library.unchecked.first()).isEqualTo(0)
    }

    @Test
    fun `a chapter whose list is still loading is waited for`() = test {
        for ((i, page) in strip.withIndex()) File(card, "Salt Tower/Chapter 1/$i.jpg").apply { parentFile!!.mkdirs() }.writeBytes(page)
        library.addFolder(tree)
        checked()
        val chapter = chapters("Salt Tower").single().chapter
        for (files in listOf(0, 2)) {
            TestStorage.slowFiles = files
            TestStorage.slow = 2
            library.openWhole(chapter).use { assertThat(it.slots).hasSize(strip.size) }
        }
        TestStorage.slowFiles = 0
        TestStorage.slow = 2
        library.lookAt(chapter.id)
        checked()
        library.chapterNow(chapter.id)!!.let { assertThat(it.state to it.pages).isEqualTo(State.READY to strip.size) }
        // It never ends, so it isn't there for now.
        TestStorage.slow = 100
        assertThat(runCatching { library.openWhole(chapter) }.exceptionOrNull()).isInstanceOf(java.io.IOException::class.java)
    }

    @Test
    fun `a phone with an older Yomu keeps its library`() = test {
        val file = context.getDatabasePath("yomu.db").apply { parentFile!!.mkdirs() }
        fun make(version: Int, more: (android.database.sqlite.SQLiteDatabase) -> Unit = {}) {
            context.deleteDatabase("yomu.db")
            val schema = org.json.JSONObject(File("schemas/io.github.abuctf.yomu.data.Db/$version.json").readText()).getJSONObject("database")
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                val tables = schema.getJSONArray("entities")
                for (i in 0 until tables.length()) tables.getJSONObject(i).let { table ->
                    val name = table.getString("tableName")
                    old.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", name))
                    table.optJSONArray("indices")?.let { all -> for (j in 0 until all.length()) old.execSQL(all.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", name)) }
                }
                for (query in listOf("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)", "INSERT INTO room_master_table VALUES(42, '${schema.getString("identityHash")}')")) old.execSQL(query)
                old.execSQL("INSERT INTO Root (uri, name, addedAt) VALUES ('content://card', 'Comics', 5)")
                old.execSQL("INSERT INTO Progress (seriesKey, chapterKey, page, inPage, part, finished, at) VALUES ('salt tower', '1', 3, 0.5, 0.6, 0, 7)")
                old.version = version
                more(old)
            }
        }
        suspend fun look() {
            val now = Db.open(context)
            assertThat(now.library().progress("salt tower", "1")!!.page).isEqualTo(3)
            assertThat(now.library().roots().single().name).isEqualTo("Comics")
            assertThat(now.library().allFiles()).isEmpty()
            assertThat(now.downloads().origins()).isEmpty()
            now.close()
        }
        make(1)
        look()
        look()
        // v0.1.4 had the new column under the old number.
        make(1) { old -> old.execSQL("ALTER TABLE Chapter ADD COLUMN tries INTEGER NOT NULL DEFAULT 0") }
        look()
        make(2)
        look()
    }
}
