package io.github.abuctf.yomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.data.Backup
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.settings.words
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The file that somebody takes along to another phone. */
@RunWith(AndroidJUnit4::class)
class BackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val opened = ArrayList<Db>()
    private val card: File by lazy { temporary.newFolder("Comics").also { samples.copyRecursively(it) } }

    /** Each has a library of its own. Only the settings are in one place, as Robolectric has one phone. */
    private suspend fun phone(): Graph {
        val db = Db.inMemory(context).also { opened += it }
        val graph = Graph(context, db, scope, graphicsMemory = false)
        graph.library.addFolder(TestStorage.show(card))
        withTimeout(20_000) { graph.library.shelf.first { shelf -> shelf.isNotEmpty() && shelf.none { it.unchecked > 0 } } }
        return graph
    }

    @After
    fun close() {
        scope.stop()
        opened.forEach { it.close() }
    }

    private suspend fun Graph.series(title: String): Series = library.shelf.first().first { it.series.title == title }.series
    private suspend fun Graph.read(title: String, chapter: Int, page: Int, finished: Boolean = false) = series(title).let { library.keepPlace(it, library.chaptersNow(it.id)[chapter], page, 0.25, 0.5, finished) }
    private suspend fun Graph.place(title: String, chapter: Int) = series(title).let { library.progress(it, library.chaptersNow(it.id)[chapter]) }
    private suspend fun Graph.file(): ByteArray = ByteArrayOutputStream().also { backup.save(it) }.toByteArray()

    @Test
    fun `the places and the settings come back on another phone`() = test {
        val old = phone()
        old.read("The Lantern Courier", 0, 5, finished = true)
        old.read("The Lantern Courier", 1, 2)
        old.settings.change { it.copy(look = Look.DAY, keep = Keep.NEXT, ahead = 50, searches = listOf("something private")) }
        val file = old.file()
        assertThat(old.settings.prefs.value.savedAt).isGreaterThan(0)
        assertThat(file.decodeToString()).doesNotContain("private")

        val new = phone()
        new.settings.change { it.copy(look = Look.NIGHT, keep = Keep.ALL, ahead = 20, searches = listOf("kite"), savedAt = 7) }
        assertThat(new.place("The Lantern Courier", 1)).isNull()
        val result = new.backup.bringBack(file.inputStream())
        assertThat(result.words()).isEqualTo("Your settings are back, and your place in 2 chapters")
        assertThat(new.place("The Lantern Courier", 0)!!.finished).isTrue()
        assertThat(new.place("The Lantern Courier", 1)).isEqualTo(old.place("The Lantern Courier", 1))
        new.settings.prefs.value.let {
            assertThat(it.look).isEqualTo(Look.DAY)
            assertThat(it.keep to it.ahead).isEqualTo(Keep.NEXT to 50)
            assertThat(it.searches).containsExactly("kite")
            assertThat(it.savedAt).isEqualTo(7)
        }
        assertThat(new.backup.bringBack(file.inputStream()).words()).isEqualTo("Your settings are back. This phone knew every place already")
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
        phone.backup.bringBack("""{"yomu":1,"savedAt":1,"places":[{"series":"kite season","chapter":"1","page":-4,"at":9}],"settings":{"look":"PINK","ahead":-3,"light":7.5,"unknown":true}}""".byteInputStream())
        phone.settings.prefs.value.let {
            assertThat(it.look).isEqualTo(Prefs().look)
            assertThat(it.ahead).isEqualTo(1)
            assertThat(it.light).isEqualTo(1f)
        }
        assertThat(phone.place("Kite Season", 0)!!.page).isEqualTo(0)
    }
}
