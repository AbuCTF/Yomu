package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.downloads.Stand
import io.github.abuctf.yomu.downloads.Heard
import io.github.abuctf.yomu.downloads.Moment
import io.github.abuctf.yomu.downloads.calm
import io.github.abuctf.yomu.downloads.steady
import org.junit.Test
import yomu.engine.Label
import yomu.engine.Lane
import yomu.engine.Net
import yomu.engine.State
import yomu.engine.Status
import yomu.engine.Why

/** What somebody sees of a bad line, told as a list of times and of what the downloader said then. */
class CalmTest {
    private val home = Net(online = true)
    private val mobile = Net(online = true, metered = true, wifi = false)
    private val offline = Net(online = false, wifi = false)

    /** Goes on from where the last one was. Whatever isn't said stays as it was, and it looks again when it wanted to, as the app does. */
    private class Line(var net: Net) {
        var moment: Moment? = null
        var chapters = listOf<Status>()
        var lastByteAt = 0L
        var tappedAt = 0L
        var speed = 0L
        var bytesLeft = 0L
        var seconds = 0.0

        /** Everything that was shown on the way. */
        val shown = ArrayList<Pair<Double, String>>()

        fun at(second: Number, vararg now: Status, net: Net = this.net, byte: Boolean = false, tap: Boolean = false) {
            val time = second.toDouble()
            while (true) {
                val again = moment?.again?.takeIf { it < time * 1000 } ?: break
                look(again / 1000.0)
            }
            this.net = net
            if (now.isNotEmpty()) chapters = now.toList()
            if (byte) lastByteAt = (time * 1000).toLong()
            if (tap) tappedAt = (time * 1000).toLong()
            look(time)
        }

        private fun look(time: Double) {
            seconds = time
            moment = calm(moment, Heard(chapters.associateBy { it.label.key }, net, lastByteAt, tappedAt, (time * 1000).toLong(), WALL + (time * 1000).toLong(), speed, bytesLeft))
            if (shown.lastOrNull()?.second != words) shown += time to words
        }

        val now get() = moment!!.shown
        fun of(chapter: String) = now.all.values.single { it.label.chapter == chapter }

        val words get() = now.now?.let { "${now.going} ${it.label.chapter} ${it.done}/${it.total}${it.why?.let { why -> " $why" }.orEmpty()}" } ?: "${now.going}"
    }

    private fun one(
        chapter: String = "1", done: Int = 0, total: Int = 8, active: Boolean = false, why: Why? = null, until: Double? = null, source: String = "shelf", inMegabytes: Boolean = false, state: State = State.WANTED, lane: Lane = Lane.BULK,
    ) = Status(
        Label(source, "salt", chapter), state, done, total, inMegabytes = inMegabytes, active = active, why = why, until = until?.let { WALL + (it * 1000).toLong() }, bytes = done * 100_000L, lane = lane, place = chapter.toLong(),
    )

    @Test
    fun `a gap of three seconds isn't seen`() {
        val line = Line(home)
        line.at(1, one(done = 4, active = true), one("2"), byte = true)
        line.at(2, one(done = 5, active = true), one("2"), byte = true)
        line.at(5, one(done = 5, why = Why.NO_CONNECTION), one("2", why = Why.NO_CONNECTION), net = offline)
        line.at(8, one(done = 5, active = true), one("2"), net = home)
        line.at(9, one(done = 6, active = true), one("2"), byte = true)
        assertThat(line.shown.map { it.second }).containsExactly("GOING 1 4/8", "GOING 1 5/8", "GOING 1 6/8").inOrder()
        assertThat(line.of("2").why).isNull()
    }

    @Test
    fun `after four seconds it says what it waits for, and keeps to it until a page has come`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), one("2"), byte = true)
        line.at(5, one(done = 5, why = Why.NO_CONNECTION), one("2", why = Why.NO_CONNECTION), net = offline)
        line.at(12)
        assertThat(line.shown.last()).isEqualTo(9.0 to "WAITING 1 5/8 NO_CONNECTION")
        assertThat(line.of("2").why).isEqualTo(Why.NO_CONNECTION)
        // Back for one second is not back.
        line.at(20, one(done = 5, active = true), one("2"), net = home)
        line.at(21, one(done = 5, why = Why.NO_CONNECTION), one("2", why = Why.NO_CONNECTION), net = offline)
        line.at(30)
        assertThat(line.shown).hasSize(2)
        line.at(40, one(done = 5, active = true), one("2"), net = home)
        line.at(43)
        assertThat(line.shown.last()).isEqualTo(42.0 to "AGAIN 1 5/8")
        assertThat(line.of("2").why).isNull()
        line.at(45, one(done = 6, active = true), one("2"), byte = true)
        assertThat(line.shown.last()).isEqualTo(45.0 to "GOING 1 6/8")
    }

    @Test
    fun `what the downloader tries by itself every half minute changes nothing`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), one("2"), byte = true)
        line.at(5, one(done = 5, why = Why.NO_CONNECTION, until = 35.0), one("2", why = Why.NO_CONNECTION, until = 35.0))
        for (i in 1..5) {
            line.at(5 + 30 * i, one(done = 5, active = true), one("2"))
            line.at(15 + 30 * i, one(done = 5, why = Why.NO_CONNECTION, until = 35.0 + 30 * i), one("2", why = Why.NO_CONNECTION, until = 35.0 + 30 * i))
            assertThat(line.of("2").why).isEqualTo(Why.NO_CONNECTION)
        }
        assertThat(line.shown.map { it.second }).containsExactly("GOING 1 5/8", "WAITING 1 5/8 NO_CONNECTION").inOrder()
    }

    @Test
    fun `a line that says nothing is slow after ten seconds, and nobody calls that waiting`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), byte = true)
        line.at(6, byte = true)
        line.at(30)
        assertThat(line.shown.last()).isEqualTo(16.0 to "SLOW 1 5/8")
        // A few bytes are no page yet.
        line.at(31, byte = true)
        assertThat(line.now.going).isEqualTo(Stand.SLOW)
        line.at(32, one(done = 6, active = true), byte = true)
        assertThat(line.now.going).isEqualTo(Stand.GOING)
    }

    @Test
    fun `a chapter that is all here and only looked at is neither slow nor waiting`() {
        val line = Line(home)
        line.at(1, one(done = 47, total = 48, active = true, inMegabytes = true), byte = true)
        line.at(2, one(done = 48, total = 48, active = true, inMegabytes = true), byte = true)
        line.at(60)
        assertThat(line.words).isEqualTo("GOING 1 48/48")
    }

    @Test
    fun `a phone that is offline keeps nobody from the chapters that need no internet`() {
        val line = Line(offline)
        line.at(1, one(why = Why.NO_CONNECTION), one("2", active = true, source = "app"), one("3", source = "app"))
        assertThat(line.words).isEqualTo("GOING 2 0/8")
        assertThat(line.of("1").why).isEqualTo(Why.NO_CONNECTION)
        line.at(2, one(why = Why.NO_CONNECTION), one("2", done = 1, active = true, source = "app"), one("3", source = "app"), byte = true)
        assertThat(line.words).isEqualTo("GOING 2 1/8")
    }

    @Test
    fun `whoever stands in the line without internet reads that at once, because nothing was going`() {
        val line = Line(offline)
        line.at(1, one())
        line.at(1.1, one(why = Why.NO_CONNECTION))
        assertThat(line.words).isEqualTo("WAITING 1 0/8 NO_CONNECTION")
    }

    @Test
    fun `pause, go on, a full phone and a sign in show at once`() {
        for (why in listOf(Why.PAUSED, Why.DISK_FULL, Why.SIGN_IN)) {
            val line = Line(home)
            line.at(1, one(done = 5, active = true), one("2"), byte = true)
            line.at(2, one(done = 5, why = why), one("2", why = why))
            assertThat(line.words).isEqualTo("WAITING 1 5/8 $why")
        }
        val line = Line(home)
        line.at(1, one(done = 5, why = Why.PAUSED), one("2", why = Why.PAUSED))
        line.at(2, one(done = 5, active = true), one("2"))
        assertThat(line.words).isEqualTo("GOING 1 5/8")
    }

    @Test
    fun `only the first chapter names the full phone, and the ones behind it don't look as if they went on`() {
        val line = Line(home)
        line.at(1, one(done = 5, why = Why.DISK_FULL), one("2"))
        assertThat(line.words).isEqualTo("WAITING 1 5/8 DISK_FULL")
        line.at(30)
        assertThat(line.words).isEqualTo("WAITING 1 5/8 DISK_FULL")
    }

    @Test
    fun `from Wi-Fi to mobile data nothing changes for four seconds`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), byte = true)
        line.at(2, one(done = 5, why = Why.NEEDS_WIFI), net = mobile)
        line.at(5)
        assertThat(line.words).isEqualTo("GOING 1 5/8")
        line.at(7)
        assertThat(line.shown.last()).isEqualTo(6.0 to "WAITING 1 5/8 NEEDS_WIFI")
        // "Use mobile data once" is somebody's own word.
        line.at(8, one(done = 5, active = true), net = mobile.copy(metered = false), tap = true)
        assertThat(line.words).isEqualTo("AGAIN 1 5/8")
    }

    @Test
    fun `a break that the site asked for is over when its time has come`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), one("2"), byte = true)
        line.at(2, one(done = 5, why = Why.SERVER_BUSY, until = 60.0), one("2", why = Why.SERVER_BUSY, until = 60.0))
        line.at(59)
        assertThat(line.words).isEqualTo("WAITING 1 5/8 SERVER_BUSY")
        line.at(60.5, one(done = 5, active = true), one("2"))
        assertThat(line.words).isEqualTo("AGAIN 1 5/8")
        // And if it asks for another one, that is said with its new time.
        line.at(61, one(done = 5, why = Why.SERVER_BUSY, until = 300.0), one("2", why = Why.SERVER_BUSY, until = 300.0))
        assertThat(line.words).isEqualTo("AGAIN 1 5/8")
        line.at(66)
        assertThat(line.words).isEqualTo("WAITING 1 5/8 SERVER_BUSY")
        assertThat(line.now.now!!.until).isEqualTo(WALL + 300_000)
    }

    @Test
    fun `whoever taps Try again sees that it does`() {
        val line = Line(home)
        line.at(1, one(done = 5, why = Why.LINE_TOO_BAD, until = 600.0), one("2", why = Why.LINE_TOO_BAD, until = 600.0))
        line.at(5, tap = true)
        assertThat(line.words).isEqualTo("AGAIN 1 5/8")
        line.at(5.1, one(done = 5, active = true), one("2"))
        assertThat(line.words).isEqualTo("AGAIN 1 5/8")
        assertThat(line.of("2").why).isNull()
    }

    @Test
    fun `one site has trouble and the chapters of another one go on`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), one("2", source = "other"), byte = true)
        line.at(2, one(done = 5, why = Why.SERVER_BUSY, until = 600.0), one("2", active = true, source = "other"))
        assertThat(line.words).isEqualTo("GOING 1 5/8")
        line.at(3, one(done = 5, why = Why.SERVER_BUSY, until = 600.0), one("2", done = 1, active = true, source = "other"), byte = true)
        assertThat(line.words).isEqualTo("GOING 2 1/8")
        line.at(8, one(done = 5, why = Why.SERVER_BUSY, until = 600.0), one("2", done = 2, active = true, source = "other"), byte = true)
        assertThat(line.of("1").why).isEqualTo(Why.SERVER_BUSY)
        assertThat(line.words).isEqualTo("GOING 2 2/8")
    }

    @Test
    fun `one chapter hands over to the next, and one that is opened goes first`() {
        val line = Line(home)
        line.at(1, one(done = 7, active = true), one("2"), one("3"), byte = true)
        line.at(2, one(done = 8, state = State.READY), one("2", active = true), one("3"), byte = true)
        assertThat(line.words).isEqualTo("GOING 2 0/8")
        line.at(3, one(done = 8, state = State.READY), one("2"), one("3", active = true, lane = Lane.OPENED))
        assertThat(line.words).isEqualTo("GOING 3 0/8")
        // Never two at a time.
        assertThat(line.now.all.values.count { it.active }).isEqualTo(1)
        line.at(4, one(done = 8, state = State.READY), one("2", done = 8, state = State.READY), one("3", done = 8, state = State.READY))
        assertThat(line.words).isEqualTo("DONE")
    }

    @Test
    fun `a chapter that somebody takes out of the line is gone at once`() {
        val line = Line(home)
        line.at(1, one(done = 5, active = true), one("2"), byte = true)
        line.at(2, one("2", active = true))
        assertThat(line.words).isEqualTo("GOING 2 0/8")
        assertThat(line.now.all).hasSize(1)
    }

    @Test
    fun `the time that is left comes after two pages, and goes when nothing comes`() {
        val line = Line(home)
        line.speed = 10_000
        line.bytesLeft = 9_000_000
        line.at(1, one(done = 0, total = 40, active = true), byte = true)
        assertThat(line.now.left).isNull()
        line.at(2, one(done = 1, total = 40, active = true), byte = true)
        assertThat(line.now.left).isNull()
        line.at(3, one(done = 2, total = 40, active = true), byte = true)
        // 38 pages of 100 kB at 10 kB in a second.
        assertThat(line.now.left).isEqualTo(7 * 60_000L)
        assertThat(line.now.allLeft).isEqualTo(15 * 60_000L)
        line.at(14)
        assertThat(line.now.going).isEqualTo(Stand.SLOW)
        assertThat(line.now.left).isNull()
    }

    @Test
    fun `the time that is left doesn't jump`() {
        fun minutes(vararg ms: Double): List<Long> = buildList { for (now in ms) add(steady(lastOrNull()?.times(60_000), (now * 60_000).toLong()) / 60_000) }
        assertThat(minutes(3.4, 3.1, 3.3, 3.0, 3.1, 2.9)).isEqualTo(listOf(4L, 4L, 4L, 3L, 3L, 3L))
        assertThat(minutes(41.0, 43.0, 46.0, 39.0)).isEqualTo(listOf(45L, 45L, 45L, 40L))
        assertThat(minutes(0.2)).isEqualTo(listOf(1L))
    }

    private companion object {
        const val WALL = 1_700_000_000_000L
    }
}
