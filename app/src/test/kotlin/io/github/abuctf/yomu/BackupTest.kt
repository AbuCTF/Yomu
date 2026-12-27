package io.github.abuctf.yomu

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Backup
import io.github.abuctf.yomu.data.Copies
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Keeper
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Parting
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.dayWords
import io.github.abuctf.yomu.library.words
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.settings.savedWords
import io.github.abuctf.yomu.settings.words
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.util.ReflectionHelpers
import yomu.engine.State as Stage

/** The file that somebody takes along to another phone. */
@RunWith(AndroidJUnit4::class)
class BackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val source = TestSource()
    private val opened = ArrayList<Db>()
    private val card: File by lazy { temporary.newFolder("Comics").also { samples.copyRecursively(it) } }

    /** Each has a library of its own. Only the settings are in one place, as Robolectric has one phone. */
    private suspend fun phone(): Graph {
        val db = Db.inMemory(context).also { opened += it }
        val graph = Graph(context, db, scope, graphicsMemory = false)
        graph.library.addFolder(TestStorage.show(card))
        withTimeout(60_000) { graph.library.shelf.first { shelf -> shelf.isNotEmpty() && shelf.none { it.unchecked > 0 } } }
        return graph
    }

    @After
    fun close() {
        scope.stop()
        opened.forEach { it.close() }
        source.close()
    }

    private suspend fun Graph.series(title: String): Series = library.shelf.first().first { it.series.title == title }.series
    private suspend fun Graph.read(title: String, chapter: Int, page: Int, finished: Boolean = false) = series(title).let { library.keepPlace(it, library.chaptersNow(it.id)[chapter], page, 0.25, 0.5, finished) }
    private suspend fun Graph.place(title: String, chapter: Int) = series(title).let { library.progress(it, library.chaptersNow(it.id)[chapter]) }
    private suspend fun Graph.file(): ByteArray = backup.make().bytes

    @Test
    fun `the places and the settings come back on another phone`() = test {
        val old = phone()
        old.read("The Lantern Courier", 0, 5, finished = true)
        old.read("The Lantern Courier", 1, 2)
        old.settings.change { it.copy(look = Look.DIMMED, stayAhead = 50, searches = listOf("something private")) }
        val file = old.file()
        assertThat(file.decodeToString()).doesNotContain("private")

        val new = phone()
        new.settings.change { it.copy(look = Look.FULL, stayAhead = 20, searches = listOf("kite"), savedAt = 7) }
        assertThat(new.place("The Lantern Courier", 1)).isNull()
        val result = new.backup.bringBack(file.inputStream())
        assertThat(result.words()).isEqualTo("Your settings are back, and your place in 2 chapters")
        assertThat(new.place("The Lantern Courier", 0)!!.finished).isTrue()
        assertThat(new.place("The Lantern Courier", 1)).isEqualTo(old.place("The Lantern Courier", 1))
        new.settings.prefs.value.let {
            assertThat(it.look).isEqualTo(Look.DIMMED)
            assertThat(it.stayAhead).isEqualTo(50)
            assertThat(it.searches).containsExactly("kite")
            assertThat(it.savedAt).isEqualTo(7)
        }
        assertThat(new.backup.bringBack(file.inputStream()).words()).isEqualTo("Your settings are back. This phone knew every place already")
    }

    @Test
    fun `no file brings back the question for new versions on a phone where somebody has turned it off`() = test {
        val phone = phone()
        val file = phone.file().decodeToString()
        assertThat(file).contains("\"tellsNewer\":true")
        // One from before Yomu had that switch.
        val older = file.replace(Regex(""""tellsNewer":true,|,"tellsNewer":true"""), "").also { assertThat(it).doesNotContain("tellsNewer") }
        phone.settings.change { it.copy(tellsNewer = false) }
        val off = phone.file()
        for (one in listOf(older, file)) {
            assertThat(phone.backup.bringBack(one.byteInputStream()).words()).contains("Your settings are back")
            assertThat(phone.settings.prefs.value.tellsNewer).isFalse()
        }
        phone.settings.change { it.copy(tellsNewer = true) }
        phone.backup.bringBack(older.byteInputStream())
        assertThat(phone.settings.prefs.value.tellsNewer).isTrue()
        phone.backup.bringBack(off.inputStream())
        assertThat(phone.settings.prefs.value.tellsNewer).isFalse()
    }

    @Test
    fun `places whose comics aren't on this phone say what they wait for`() = test {
        val old = phone()
        old.read("The Lantern Courier", 1, 2)
        old.read("Kite Season", 0, 3)
        val file = old.file()

        val empty = Graph(context, Db.inMemory(context).also { opened += it }, scope, graphicsMemory = false)
        assertThat(empty.library.placesWait.first()).isFalse()
        // The library itself says it there, for as long as it is empty.
        assertThat(empty.backup.bringBack(file.inputStream()).words()).isEqualTo("Your settings are back, and your place in 2 chapters")
        assertThat(empty.library.placesWait.first()).isTrue()
        empty.library.addFolder(TestStorage.tree("Salt Tower"))
        withTimeout(60_000) { empty.library.placesWait.first { !it } }

        val other = Graph(context, Db.inMemory(context).also { opened += it }, scope, graphicsMemory = false)
        other.library.addFolder(TestStorage.tree("Salt Tower"))
        assertThat(other.backup.bringBack(file.inputStream()).words()).isEqualTo("Your settings are back, and your place in 2 chapters. Add your own comics too, and they go on where you stopped")
        // Who takes something out has it no longer in the library, but nothing waits for it.
        other.library.remove(other.library.shelf.first().single().series.id)
        old.library.shelf.first().forEach { old.library.remove(it.series.id) }
        assertThat(old.library.placesWait.first()).isFalse()
        // A comic can leave its place behind without any backup, such as after "Undo".
        opened.first().library().save(Progress("never here", "1", 1, 0.0, 0.2, false, 5))
        assertThat(old.library.placesWait.first()).isFalse()
        listOf(empty, other).forEach { it.library.rest() }
    }

    @Test
    fun `what was read later on this phone stays`() = test {
        val phone = phone()
        phone.read("Kite Season", 0, 2)
        phone.read("Salt Tower", 0, 1)
        val file = phone.file()
        delay(5)
        phone.read("Kite Season", 0, 6)
        phone.library.setRead(phone.series("Salt Tower"), phone.library.chaptersNow(phone.series("Salt Tower").id), read = false)
        phone.backup.bringBack(file.inputStream())
        assertThat(phone.place("Kite Season", 0)!!.page).isEqualTo(6)
        assertThat(phone.place("Salt Tower", 0)!!.page).isEqualTo(1)
    }

    @Test
    fun `another file changes nothing, and says why`() = test {
        val phone = phone()
        val before = phone.settings.prefs.value
        for (other in listOf("", "[]", "{}", "<html>", "{\"yomu\":\"no\"}", sample("Salt Tower 001").decodeToString())) assertThat(phone.backup.bringBack(other.byteInputStream())).isEqualTo(Backup.Result.NotOurs)
        assertThat(phone.backup.bringBack("""{"yomu":2,"savedAt":1,"places":[],"rooms":3}""".byteInputStream())).isEqualTo(Backup.Result.TooNew)
        assertThat(phone.settings.prefs.value).isEqualTo(before)
    }

    @Test
    fun `a file that somebody has changed can't bring settings that nothing works with`() = test {
        val phone = phone()
        phone.backup.bringBack("""{"yomu":1,"savedAt":1,"places":[{"series":"kite season","chapter":"1","page":-4,"at":9}],"settings":{"look":"PINK","stayAhead":-3,"light":7.5,"unknown":true}}""".byteInputStream())
        phone.settings.prefs.value.let {
            assertThat(it.look).isEqualTo(Prefs().look)
            assertThat(it.stayAhead).isEqualTo(1)
            assertThat(it.light).isEqualTo(1f)
        }
        assertThat(phone.place("Kite Season", 0)!!.page).isEqualTo(0)
    }

    @Test
    fun `a large file that was picked by mistake isn't read as a whole`() = test {
        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int = '['.code.also { read++ }
        }
        assertThat(phone().backup.bringBack(endless)).isEqualTo(Backup.Result.NotOurs)
        assertThat(read).isLessThan(100_000)
    }

    /** An empty phone that can download from [source]. */
    private fun other(name: String): Graph = testGraph(context, Db.inMemory(context).also { opened += it }, scope, TestHardware(temporary.newFolder(name)), source).also { graph -> scope.launch { graph.downloads.work() } }

    private suspend fun Graph.take(title: String, keep: Keep, ahead: Int = 2, newToo: Boolean = true) = downloads.take(downloads.look(source.search(title).items.single()), keep, newToo = newToo, ahead = ahead)
    private suspend fun Graph.here(title: String) = library.chaptersNow(series(title).id).map { it.state == State.READY }

    @Test
    fun `the comics come back too, and none of their chapters before somebody asks`() = test {
        for (title in listOf("Salt Tower", "Orbit Club")) source.put(title, *List(4) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(2).map { it.named("$title $i") } }.toTypedArray())
        val old = other("old")
        old.take("Salt Tower", Keep.NEXT)
        old.take("Orbit Club", Keep.ALL).let { old.downloads.tellNew(it, true) }
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 6 } }
        // Somebody's own server is nobody else's business, and Yomu couldn't find it again.
        val own = opened.last().library().insert(Series(key = "night porter", title = "The Night Porter", addedAt = 5))
        opened.last().downloads().save(Origin(own, "home", "S1", "Home"))
        val file = old.file()
        assertThat(file.decodeToString()).contains("Orbit Club")
        assertThat(file.decodeToString()).doesNotContain("Night Porter")

        val asked = source.asked.size
        source.put("Salt Tower", *List(5) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(2).map { it.named("Salt Tower $i") } }.toTypedArray())
        val new = other("new")
        val result = new.backup.bringBack(file.inputStream()) as Backup.Result.Done
        assertThat(result.comics).hasSize(2)
        new.downloads.dress(result.comics)
        assertThat(new.library.shelf.first().map { it.series.title to it.total }).containsExactly("Salt Tower" to 4, "Orbit Club" to 4)
        assertThat(new.library.origin(new.series("Salt Tower").id).first()!!.let { Triple(it.keep, it.ahead, it.newToo) }).isEqualTo(Triple(Keep.NEXT, 2, true))
        assertThat(listOf("Salt Tower", "Orbit Club").map { new.library.origin(new.series(it).id).first()!!.tellNew }).containsExactly(false, true).inOrder()
        assertThat(new.library.waiting.first { it != null }!!.words()).isEqualTo("2 comics are back, their chapters aren’t yet")
        assertWithMessage("the new one is found").that(new.downloads.lookForNew(rightNow = true)).isEqualTo(1)
        delay(500)
        assertThat(source.asked.size).isEqualTo(asked)

        new.downloads.getNext()
        withTimeout(60_000) { new.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 6 } }
        assertThat(new.here("Salt Tower")).containsExactly(true, true, false, false, false).inOrder()
        withTimeout(60_000) { new.library.waiting.first { it == null } }
        assertWithMessage("a second time changes nothing").that((new.backup.bringBack(file.inputStream()) as Backup.Result.Done).comics).isEmpty()
    }

    @Test
    fun `nobody is asked for files of comics that are only on their way back`() = test {
        source.put("Salt Tower", *List(2) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(2).map { it.named("Salt Tower $i") } }.toTypedArray())
        val old = other("old")
        old.take("Salt Tower", Keep.ALL)
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 2 } }
        old.library.setRead(old.series("Salt Tower"), old.library.chapters(old.series("Salt Tower").id).first().take(1).map { it.chapter }, read = true)
        val file = old.file()

        val new = other("new")
        val said = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val listening = scope.launch { new.library.placesWait.collect { said += it } }
        withTimeout(60_000) { while (said.isEmpty()) delay(10) }
        val result = new.backup.bringBack(file.inputStream()) as Backup.Result.Done
        assertThat(result.newer to result.wait).isEqualTo(1 to false)
        delay(1000)
        listening.cancel()
        assertThat(said).doesNotContain(true)
    }

    @Test
    fun `a comic that was read to its end gets its new chapters again once somebody has asked for the next ones`() = test {
        fun put(count: Int) = source.put("Salt Tower", *List(count) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(2).map { it.named("Salt Tower $i") } }.toTypedArray())
        put(2)
        val old = other("old")
        old.take("Salt Tower", Keep.ALL)
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 2 } }
        for (chapter in 0..1) old.read("Salt Tower", chapter, 1, finished = true)

        val new = other("new")
        new.backup.bringBack(old.file().inputStream())
        new.downloads.getNext()
        assertThat(new.here("Salt Tower")).containsExactly(false, false)
        put(3)
        assertThat(new.downloads.lookForNew(rightNow = true)).isEqualTo(1)
        withTimeout(60_000) { new.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 1 } }
        assertThat(new.here("Salt Tower")).containsExactly(false, false, true).inOrder()
    }

    @Test
    fun `a chapter that was read on the old phone and has more pages by now has those still to read on the new one`() = test {
        fun put(pages: Int) = source.put("Salt Tower", *List(2) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(pages).map { it.named("Salt Tower $i") } }.toTypedArray())
        put(2)
        val old = other("old")
        old.take("Salt Tower", Keep.ALL)
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 2 } }
        old.read("Salt Tower", 0, 1, finished = true)

        put(3)
        val new = other("new")
        new.backup.bringBack(old.file().inputStream())
        val id = new.series("Salt Tower").id
        assertThat(new.place("Salt Tower", 0)!!.finished).isTrue()
        new.downloads.get(id, new.library.chaptersNow(id))
        withTimeout(60_000) { new.library.shelf.first { shelf -> shelf.single().unchecked == 0 && shelf.single().here == 2 } }
        assertThat(new.place("Salt Tower", 0)!!.let { it.page to it.finished }).isEqualTo(2 to false)
        assertThat(new.place("Salt Tower", 1)).isNull()
    }

    @Test
    fun `what somebody means to do with each comic comes back too, also for one that the new phone doesn't have yet`() = test {
        for (title in listOf("Moss Kingdom", "Orbit Club")) source.put(title, *List(2) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(1).map { it.named("$title $i") } }.toTypedArray())
        val old = other("old")
        old.take("Moss Kingdom", Keep.ALL)
        old.take("Orbit Club", Keep.ALL)
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 4 } }
        old.downloads.aim(old.series("Moss Kingdom").id, Aim.GATHERS)
        old.downloads.aim(old.series("Orbit Club").id, Aim.DROPPED)
        TestStorage.show(card)
        old.library.addFolder(TestStorage.tree("Salt Tower"))
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.any { it.series.title == "Salt Tower" } } }
        old.library.aim(old.series("Salt Tower").id, Aim.PAUSED)
        val file = old.file()

        val new = other("new")
        new.backup.bringBack(file.inputStream())
        suspend fun aims() = new.library.shelf.first().associate { it.series.title to it.aim }
        assertThat(aims()).containsExactly("Moss Kingdom", Aim.GATHERS, "Orbit Club", Aim.DROPPED)
        assertThat(new.downloads.origin(new.series("Moss Kingdom").id).first()!!.newToo).isTrue()
        new.library.addFolder(TestStorage.tree("Salt Tower"))
        withTimeout(60_000) { new.library.shelf.first { shelf -> shelf.any { it.series.title == "Salt Tower" } } }
        assertThat(aims()["Salt Tower"]).isEqualTo(Aim.PAUSED)
        // What was chosen later on this phone stays.
        new.library.aim(new.series("Salt Tower").id, Aim.READING)
        new.backup.bringBack(file.inputStream())
        assertThat(aims()).containsExactly("Moss Kingdom", Aim.GATHERS, "Orbit Club", Aim.DROPPED, "Salt Tower", Aim.READING)
    }

    @Test
    fun `the history comes back on another phone, and a day that both know is counted once`() = test {
        val old = phone()
        suspend fun Graph.sits(title: String, chapter: Int, time: Long) = series(title).let { library.sat(it, library.chaptersNow(it.id)[chapter], time) }
        suspend fun Graph.days() = library.history(30).first().flatMap { it.comics }.flatMap { comic -> comic.chapters.map { Triple(comic.title, it.chapter, it.time) } }
        old.sits("The Lantern Courier", 0, 90_000)
        old.sits("The Lantern Courier", 1, 30_000)
        old.sits("Kite Season", 0, 40_000)
        val file = old.file()
        val new = phone()
        new.sits("Kite Season", 0, 70_000)
        new.sits("The Lantern Courier", 1, 10_000)
        repeat(2) { new.backup.bringBack(file.inputStream()) }
        assertThat(new.days()).containsExactlyElementsIn(old.days().map { if (it.first == "Kite Season") it.copy(third = 70_000) else it })
        // A comic that this phone doesn't have is in it by its name.
        val empty = other("new")
        empty.backup.bringBack(file.inputStream())
        assertThat(empty.days()).containsExactlyElementsIn(old.days())
        // Somebody may have changed the file.
        val odd = """{"yomu":1,"savedAt":1,"places":[],"history":[{"day":99999999999,"series":"a","chapter":"1"},{"day":-5,"series":"b","chapter":"1"},{"day":20000,"series":"c","chapter":"1","time":99999999999,"at":99999999999999}]}"""
        empty.backup.bringBack(odd.byteInputStream())
        val last = empty.library.history(30).first().last().comics.single()
        assertThat(Triple(last.day, last.title, last.time)).isEqualTo(Triple(20_000L, "c", DAY))
        assertThat(last.at).isAtMost(System.currentTimeMillis())
    }

    @Test
    fun `a status from the file does what it would do if somebody chose it here`() = test {
        fun days(title: String, count: Int) = source.put(title, *List(count) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(1).map { it.named("$title $i") } }.toTypedArray())
        val titles = listOf("Moss Kingdom", "Orbit Club", "Kite Season")
        titles.forEach { days(it, 1) }
        val phone = other("new")
        titles.forEach { phone.take(it, Keep.ALL, newToo = it != "Kite Season") }
        withTimeout(60_000) { phone.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 3 } }
        // One waits here and goes on there, and with the other two it is the other way round.
        phone.downloads.aim(phone.series("Moss Kingdom").id, Aim.PAUSED)
        days("Moss Kingdom", 3)
        source.most = 0
        days("Orbit Club", 3)
        phone.downloads.lookForNew(rightNow = true)
        withTimeout(60_000) { phone.downloads.status.first { all -> all.values.count { it.state == Stage.WANTED } == 2 } }
        val later = System.currentTimeMillis() + 1
        val file = titles.zip(listOf("READING", "PAUSED", "GATHERS")).joinToString(",", """{"yomu":1,"savedAt":1,"places":[],"statuses":[""", "]}") { (title, status) -> """{"series":"${title.lowercase()}","status":"$status","at":$later}""" }
        delay(5)
        phone.backup.bringBack(file.byteInputStream())
        assertThat(phone.library.shelf.first().associate { it.series.title to it.aim }).containsExactly("Moss Kingdom", Aim.READING, "Orbit Club", Aim.PAUSED, "Kite Season", Aim.GATHERS)
        assertWithMessage("whoever waits for new chapters gets them").that(phone.downloads.origin(phone.series("Kite Season").id).first()!!.newToo).isTrue()
        source.most = Int.MAX_VALUE
        withTimeout(60_000) { phone.library.shelf.first { shelf -> shelf.single { it.series.title == "Moss Kingdom" }.ready == 3 } }
        delay(300)
        assertThat(phone.library.shelf.first().single { it.series.title == "Orbit Club" }.ready).isEqualTo(1)
    }

    @Test
    fun `a comic that only waits here hears of new chapters once somebody goes on, if the file says that it gathers them`() = test {
        source.put("Kite Season", *List(2) { i -> "${i + 1}. Day ${i + 1}" to samplePages("The last letter").take(1).map { it.named("kite $i") } }.toTypedArray())
        val old = other("old")
        old.take("Kite Season", Keep.ALL, newToo = false)
        withTimeout(60_000) { old.library.shelf.first { shelf -> shelf.sumOf { it.ready } == 2 } }
        val new = other("new")
        new.backup.bringBack(old.file().inputStream())
        val id = new.series("Kite Season").id
        assertThat(new.downloads.origin(id).first()!!.newToo).isFalse()
        // Once while it waits, and once after somebody has taken it out again.
        for (isOut in listOf(false, true)) {
            if (isOut) {
                new.downloads.followNew(id, false)
                new.library.remove(id)
                old.downloads.aim(old.series("Kite Season").id, Aim.READING)
            }
            delay(5)
            old.downloads.aim(old.series("Kite Season").id, Aim.GATHERS)
            new.backup.bringBack(old.file().inputStream())
            assertThat(new.library.shelf.first().single().aim).isEqualTo(Aim.GATHERS)
            assertThat(new.downloads.origin(id).first()!!.newToo).isTrue()
            assertWithMessage("nothing comes because of it").that(new.downloads.status.value).isEmpty()
        }
    }

    @Test
    fun `a status that this version doesn't know, or from a time that hasn't come, does no harm`() = test {
        val phone = other("new")
        val ahead = System.currentTimeMillis() + 40 * DAY
        val file = """{"yomu":1,"savedAt":1,"places":[],"statuses":[{"series":"salt tower","status":"SOMEDAY","at":5},{"series":"kite season","status":"LATER","at":$ahead}]}"""
        assertThat(phone.backup.bringBack(file.byteInputStream())).isInstanceOf(Backup.Result.Done::class.java)
        val purposes = opened.last().library().purposes().associateBy { it.seriesKey }
        assertThat(purposes.getValue("salt tower").aim).isEqualTo(Aim.READING)
        assertThat(purposes.getValue("kite season").run { aim to (at <= System.currentTimeMillis()) }).isEqualTo(Aim.LATER to true)
    }

    @Test
    fun `somebody's own lists come back, and one that this phone has too takes in what is on it`() = test {
        val old = other("old")
        val train = old.library.newList("For the train")!!
        old.library.putOn(train, listOf("salt tower", "kite season"))
        old.library.newList("Empty")
        old.library.putFirst(old.library.newList("Weekend")!!)
        val file = old.file()

        val new = other("new")
        new.library.putOn(new.library.newList("for the Train")!!, listOf("orbit club", "salt tower"))
        repeat(2) { new.backup.bringBack(file.inputStream()) }
        assertThat(new.library.lists.first().map { it.name to it.keys }).containsExactly("for the Train" to setOf("orbit club", "salt tower", "kite season"), "Weekend" to emptySet<String>(), "Empty" to emptySet<String>()).inOrder()

        val odd = """{"yomu":1,"savedAt":1,"places":[],"lists":[{"name":"  "},{"name":" two\nlines ","series":["a",""]}]}"""
        val empty = other("empty")
        assertThat(empty.backup.bringBack(odd.byteInputStream())).isInstanceOf(Backup.Result.Done::class.java)
        assertThat(empty.library.lists.first().map { it.name to it.keys }).containsExactly("two lines" to setOf("a"))
    }

    @Test
    fun `a comic from a phone whose clock was ahead comes back with a time that has come`() = test {
        val ahead = System.currentTimeMillis() + 40 * DAY
        val phone = other("new")
        val file = """{"yomu":1,"savedAt":1,"places":[],"library":[{"source":"open-shelf","id":"Salt Tower","series":"salt tower","title":"Salt Tower","sourceName":"Open Shelf","addedAt":$ahead,"openedAt":$ahead,"chapters":[{"id":"1","key":"1","name":"1"}]}]}"""
        assertThat((phone.backup.bringBack(file.byteInputStream()) as Backup.Result.Done).comics).hasSize(1)
        val now = System.currentTimeMillis()
        phone.series("Salt Tower").let { series -> for (time in listOf(series.addedAt, series.openedAt, phone.library.chaptersNow(series.id).single().addedAt)) assertThat(time).isAtMost(now) }
    }

    private fun keeper(phone: Graph, copies: Copies = Copies(context), now: () -> Long) = Keeper(context, opened.last(), phone.settings, phone.backup, { 38_000_000_000 }, copies, now)
    private val Graph.kept get() = settings.prefs.value

    @Test
    fun `after the first save the file is written again by itself, once a day and only if something is different`() = test {
        val phone = phone()
        val file = temporary.newFile("yomu.json")
        var now = System.currentTimeMillis() - 5 * DAY
        val keeper = keeper(phone) { now }
        phone.read("Kite Season", 0, 2)
        keeper.leave()
        assertWithMessage("nobody has asked for it").that(file.length()).isEqualTo(0)
        assertThat(keeper.saveTo(Uri.fromFile(file))).isTrue()
        val first = file.readText()
        assertThat(savedWords(phone.kept)).isEqualTo("Saved ${dayWords(now)}")

        phone.read("Salt Tower", 0, 1)
        keeper.leave()
        assertWithMessage("the same day").that(file.readText()).isEqualTo(first)
        now += DAY
        keeper.leave()
        val second = file.readText()
        assertThat(second).contains("salt tower")
        assertThat(second).doesNotContain("yomu.json")
        assertThat(savedWords(phone.kept)).isEqualTo("Saved ${dayWords(now)}, by itself")
        now += DAY
        keeper.leave()
        assertWithMessage("nothing is different").that(file.readText()).isEqualTo(second)

        phone.read("Kite Season", 0, 4)
        assertThat(file.delete() && file.mkdir()).isTrue()
        keeper.leave()
        assertThat(savedWords(phone.kept)).isEqualTo("Couldn’t be saved since ${dayWords(now)}")
        assertThat(file.delete()).isTrue()
        now += DAY
        keeper.leave()
        assertThat(file.readText()).contains("kite season")
        assertThat(savedWords(phone.kept)).isEqualTo("Saved ${dayWords(now)}, by itself")
    }

    @Test
    fun `the backup file stays as it is while somebody looks for it, and still brings back what was forgotten by mistake`() = test {
        val phone = phone()
        val file = temporary.newFile("yomu.json")
        var now = System.currentTimeMillis() - 5 * DAY
        val keeper = keeper(phone) { now }
        phone.read("Kite Season", 0, 2)
        assertThat(keeper.saveTo(Uri.fromFile(file))).isTrue()
        val good = file.readText()
        now += DAY
        val kite = phone.series("Kite Season")
        phone.library.setRead(kite, phone.library.chaptersNow(kite.id), read = false)

        // Android's picker covers the app, and behind it the app can end.
        keeper.seek()
        keeper.leave()
        assertThat(file.readText()).isEqualTo(good)
        Keeper(context, opened.last(), Settings(context), phone.backup, { 38_000_000_000 }, Copies(context), { now }).leave()
        assertThat(file.readText()).isEqualTo(good)
        assertThat(keeper.bringBack(Uri.fromFile(file)).words()).isEqualTo("Your settings are back, and your place in 1 chapter")
        assertThat(phone.place("Kite Season", 0)!!.page).isEqualTo(2)

        now += DAY
        phone.read("Salt Tower", 0, 1)
        keeper.leave()
        assertWithMessage("a day later it goes on").that(file.readText()).contains("salt tower")
    }

    @Test
    fun `an empty library never takes the place of a good backup file`() = test {
        val phone = phone()
        val file = temporary.newFile("yomu.json")
        phone.read("Kite Season", 0, 2)
        keeper(phone) { 5 * DAY }.saveTo(Uri.fromFile(file))
        val good = file.readText()
        val empty = Graph(context, Db.inMemory(context).also { opened += it }, scope, graphicsMemory = false)
        assertThat(empty.kept.kept.to).isNotNull()
        keeper(empty) { 9 * DAY }.leave()
        assertThat(file.readText()).isEqualTo(good)
    }

    @Test
    fun `after a damage the backup file waits until somebody has read again, and keeps what only it knows`() = test {
        val old = phone()
        val file = temporary.newFile("yomu.json")
        old.read("Kite Season", 0, 2)
        keeper(old) { 5 * DAY }.saveTo(Uri.fromFile(file))
        val good = file.readText()
        val phone = phone()
        val copies = Copies(context, "none.db").apply { bringBack() }
        val keeper = keeper(phone, copies) { 9 * DAY }
        assertThat(keeper.damage.value!!.words()).startsWith("Yomu’s list was damaged, and there was no copy of it yet.")
        keeper.leave()
        assertThat(file.readText()).isEqualTo(good)
        delay(5)
        phone.read("Salt Tower", 0, 1)
        keeper.leave()
        assertThat(file.readText()).contains("salt tower")
        assertThat(file.readText()).contains("kite season")
        assertThat(phone.place("Kite Season", 0)!!.page).isEqualTo(2)
    }

    @Test
    fun `after a damage the backup file is read once, and what is taken out later stays out`() = test {
        val old = phone()
        val file = temporary.newFile("yomu.json")
        old.read("Kite Season", 0, 2)
        keeper(old) { 5 * DAY }.saveTo(Uri.fromFile(file))
        val phone = phone()
        val copies = Copies(context, "none.db").apply { bringBack() }
        var now = 9 * DAY
        val keeper = keeper(phone, copies) { now }
        delay(5)
        phone.read("Salt Tower", 0, 1)
        keeper.leave()
        assertThat(phone.place("Kite Season", 0)!!.page).isEqualTo(2)
        assertWithMessage("nobody has read about it yet").that(keeper.damage.value).isNotNull()

        val kite = phone.series("Kite Season")
        phone.library.setRead(kite, phone.library.chaptersNow(kite.id), read = false)
        now += DAY
        keeper.leave()
        assertThat(phone.place("Kite Season", 0)).isNull()
        assertThat(file.readText()).doesNotContain("kite season")
        keeper.damageSeen()
        assertWithMessage("it is over").that(copies.damage()).isNull()
    }

    @Test
    fun `whoever opens the library while a damaged one is replaced waits for the copy`() = test {
        val name = "between.db"
        val before = Db.open(context, name)
        before.add("Salt Tower")
        before.copy(name)
        val version = before.openHelper.readableDatabase.version
        before.close()
        lateinit var library: SupportSQLiteOpenHelper
        lateinit var second: Thread
        library = Copies(context, name).Opener().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) = db.execSQL("CREATE TABLE Series (title TEXT)")
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                override fun onCorruption(db: SupportSQLiteDatabase) {
                    super.onCorruption(db)
                    second = thread { library.writableDatabase }
                    second.join(500)
                }
            }).build(),
        )
        ReflectionHelpers.callInstanceMethod<Any?>(ReflectionHelpers.getField<SQLiteDatabase>(library.writableDatabase, "delegate"), "onCorruption")
        second.join()
        library.close()
        val after = Db.open(context, name).also { opened += it }
        assertThat(after.titles()).containsExactly("Salt Tower")
    }

    @Test
    fun `a damaged library is as it was when its last copy was made`() = test {
        val name = "damaged.db"
        val yesterday = System.currentTimeMillis() - DAY
        val before = Db.open(context, name)
        before.library().insert(Series(key = "salt tower", title = "Salt Tower", addedAt = 5))
        before.downloads().part(listOf(Parting(1, false)))
        Copies(context, name).make(before, yesterday, free = 100_000_000)
        assertWithMessage("no room for a copy").that(File(context.noBackupFilesDir, "copies of $name/one").exists()).isFalse()
        Copies(context, name).make(before, yesterday, free = 38_000_000_000)
        before.library().insert(Series(key = "later", title = "Later", addedAt = 6))
        before.close()
        RandomAccessFile(context.getDatabasePath(name), "rw").use { it.write(ByteArray(8192) { 7 }) }

        val after = Db.open(context, name).also { opened += it }
        assertThat(after.library().shelf().first().map { it.series.title }).containsExactly("Salt Tower")
        assertWithMessage("somebody may have taken that back").that(after.downloads().partings()).isEmpty()
        after.library().insert(Series(key = "new", title = "New", addedAt = 7))
        assertThat(after.library().shelf().first()).hasSize(2)
        val copies = Copies(context, name)
        assertThat(copies.damage()!!.words()).isEqualTo("Yomu’s list was damaged. This is how it was on ${LocalDate.now().minusDays(1).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}.")
        copies.seen()
        assertThat(copies.damage()!!.isSeen).isTrue()
    }

    private suspend fun Db.add(title: String) = library().insert(Series(key = title.lowercase(), title = title, addedAt = 5))
    private suspend fun Db.titles() = library().shelf().first().map { it.series.title }
    private suspend fun Db.copy(name: String, at: Long = System.currentTimeMillis() - DAY) = Copies(context, name).make(this, at, free = 38_000_000_000)
    private fun folder(name: String) = File(context.noBackupFilesDir, "copies of $name")
    private fun damage(name: String) = RandomAccessFile(context.getDatabasePath(name), "rw").use { it.write(ByteArray(8192) { 7 }) }

    @Test
    fun `a library is back at the next start if the app ended while a copy was taking its place`() = test {
        val name = "ended.db"
        val place = context.getDatabasePath(name)
        val before = Db.open(context, name)
        before.add("Salt Tower")
        before.copy(name)
        before.close()
        val copies = Copies(context, name)
        val end = runCatching {
            copies.bringBack {
                assertWithMessage("the damaged one stays until the other is ready").that(File(folder(name), "back").length()).isGreaterThan(0)
                assertWithMessage("the backup file is left alone from here on").that(copies.damage()).isNotNull()
                SQLiteDatabase.deleteDatabase(place)
                throw IOException("the app ends here")
            }
        }
        assertThat(end.exceptionOrNull()).hasMessageThat().isEqualTo("the app ends here")
        assertThat(place.exists()).isFalse()

        val after = Db.open(context, name).also { opened += it }
        assertThat(after.titles()).containsExactly("Salt Tower")
        assertThat(copies.damage()!!.from).isNotNull()
        // What a power cut can leave of the note.
        File(folder(name), "damaged").writeText("")
        assertThat(copies.damage()).isNotNull()
    }

    @Test
    fun `a damaged library comes back also where there is no room for one more copy`() = test {
        val name = "full.db"
        val before = Db.open(context, name)
        before.add("Salt Tower")
        before.copy(name)
        before.close()
        // Nothing can be written where a folder has the name.
        File(folder(name), "back/in the way").mkdirs()
        damage(name)
        val after = Db.open(context, name).also { opened += it }
        assertThat(after.titles()).containsExactly("Salt Tower")
    }

    @Test
    fun `a damage that two queries find at the same time takes nothing away a second time`() = test {
        val name = "twice.db"
        val before = Db.open(context, name)
        before.add("Salt Tower")
        before.copy(name)
        val asked = ReflectionHelpers.getField<SQLiteDatabase>(before.openHelper.writableDatabase, "delegate")
        fun find() = ReflectionHelpers.callInstanceMethod<Any?>(asked, "onCorruption")
        find()
        before.openHelper.writableDatabase.execSQL("UPDATE Series SET title = 'Written after it'")
        find()
        before.close()
        val after = Db.open(context, name).also { opened += it }
        assertThat(after.titles()).containsExactly("Written after it")
    }

    @Test
    fun `a copy from an evening when the clock was ahead doesn't come back before a newer one, and doesn't stay for good`() = test {
        val name = "clock.db"
        val today = System.currentTimeMillis()
        val before = Db.open(context, name)
        before.add("Salt Tower")
        before.copy(name, today + 300 * DAY)
        before.add("Kite Season")
        before.copy(name, today - 2 * DAY)
        before.close()
        damage(name)
        val after = Db.open(context, name).also { opened += it }
        assertThat(after.titles()).containsExactly("Salt Tower", "Kite Season")
        after.copy(name, today - DAY)
        assertThat(listOf("one", "other").map { File(folder(name), it).lastModified() }.filter { it > today }).isEmpty()
    }

    @Test
    fun `a damage is told in the same run in which it was found`() = test {
        val name = "yomu.db"
        val before = Db.open(context, name)
        before.add("Salt Tower")
        before.copy(name)
        before.close()
        damage(name)
        val phone = Graph(context, Db.open(context, name).also { opened += it }, scope, graphicsMemory = false)
        assertThat(withTimeout(60_000) { phone.keeper.damage.first { it != null } }!!.from).isNotNull()
        assertThat(phone.library.shelf.first().map { it.series.title }).containsExactly("Salt Tower")
    }

    private companion object {
        const val DAY = 24 * 3_600_000L
    }
}
