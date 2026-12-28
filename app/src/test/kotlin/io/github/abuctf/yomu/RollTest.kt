package io.github.abuctf.yomu

import android.view.KeyEvent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Velocity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowSystemClock
import yomu.comic.Place
import yomu.engine.Why

/** A strip that moves by itself, from its start to the chapters after the one where it began. */
@RunWith(AndroidJUnit4::class)
class RollTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private lateinit var phone: Phone
    private val source = TestSource()
    private val courier = "The Lantern Courier"

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), source)
        phone.size(360, 800)
        // As fast as it gets, so that no test has to wait for long.
        phone.graph.settings.change { it.copy(rollSpeed = 4) }
    }

    @After
    fun tearDown() {
        TestStorage.notYet = null
        phone.close()
        source.close()
    }

    /** Close to the end of the first chapter, with the controls on the screen. */
    private fun startAtEnd(chapter: Int = 0) {
        samples.copyRecursively(phone.card)
        phone.addComics()
        runBlocking { phone.graph.library.rest() }
        phone.read(courier, chapter, 5, 0.97)
        phone.start()
        phone.tap("Continue")
        phone.waitFor(" percent")
        touch()
        phone.waitFor("Auto-scroll")
    }

    /** Beside the buttons, and where a tap neither moves on nor back. */
    private fun touch() {
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.5f, height * 0.4f))
            up()
        }
        phone.settle(3)
    }

    /** It never comes to rest while it moves, so nobody waits for that. */
    private fun rolls(from: String = "Auto-scroll") {
        compose.mainClock.autoAdvance = false
        phone.tap(from)
    }

    private fun until(what: () -> Boolean) = runBlocking {
        withTimeout(60_000) {
            while (!what()) {
                phone.settle(1)
                delay(1)
            }
        }
    }

    private fun counts() = phone.sees("Chapter 2 in ")

    @Test
    fun `at its end a strip asks what comes, waits for the answer, and goes on where there is more`() = with(Strip()) {
        val answer = CompletableDeferred<Boolean>()
        var asked = 0
        state.onRollEnd = {
            asked++
            answer.await()
        }
        state.goTo(first, 0.95)
        state.roll(120f)
        wait(600)
        assertThat(asked to state.isAtRollEnd).isEqualTo(1 to true)
        assertThat(state.isRolling).isTrue()
        val end = state.offset
        show(first, chapter(2))
        wait(60)
        assertThat(state.offset).isEqualTo(end)
        answer.complete(true)
        wait(60)
        assertThat(state.offset).isGreaterThan(end + 60)
        assertThat(state.isRolling to state.isAtRollEnd).isEqualTo(true to false)
    }

    @Test
    fun `a strip ends where nothing comes, and also while it waits once nobody is there`() {
        with(Strip()) {
            state.onRollEnd = { false }
            state.goTo(first, 0.99)
            state.roll(120f)
            wait(300)
            assertThat(state.isRolling).isFalse()
        }
        with(Strip()) {
            var isOver = false
            state.onRollEnd = { CompletableDeferred<Boolean>().await() }
            state.goTo(first, 0.99)
            state.roll(120f)
            wait(300)
            assertThat(state.isRolling).isTrue()
            state.endRoll { isOver = true }
            Snapshot.sendApplyNotifications()
            wait(10)
            assertThat(state.isRolling to isOver).isEqualTo(false to true)
        }
    }

    @Test
    fun `it never runs past what is here of a page, and goes on once there is something to read`() = with(Strip()) {
        val coming = chapter(2, pages = 2, total = 5)
        begin(coming, high = 3000, rows = 1000)
        show(coming)
        state.goTo(coming, Place.Start)
        state.roll(1200f)
        fun here(rows: Int) {
            coming.pages[2].rows = rows
            Snapshot.sendApplyNotifications()
            wait(300)
        }
        here(1000)
        val first = state.offset
        assertWithMessage("the lower edge of the screen is where the picture ends").that(first).isWithin(40.0).of(2000.0)
        assertThat(state.isRolling).isTrue()
        here(1300)
        assertWithMessage("a little more is no reason to begin").that(state.offset).isEqualTo(first)
        here(1700)
        assertThat(state.offset).isWithin(40.0).of(2700.0)
        // All of it is here, and only the next one is still coming.
        arrive(coming, pages = 3, high = 3000, total = 5)
        show(coming)
        Snapshot.sendApplyNotifications()
        wait(300)
        assertThat(state.offset).isEqualTo(4300.0)
        assertThat(state.isRolling).isTrue()

        // Nobody brings the rest of it any more, so there is nothing to wait for.
        begin(coming, high = 3000, rows = 200)
        show(coming)
        coming.isStopped = true
        Snapshot.sendApplyNotifications()
        wait(300)
        assertThat(state.offset).isEqualTo(7300.0)
    }

    @Test
    fun `it doesn't wait for the rest of a page that can't come now, or that somebody has got past`() = with(Strip()) {
        fun soon() {
            Snapshot.sendApplyNotifications()
            wait(300)
        }
        val coming = chapter(2, pages = 1, total = 9)
        begin(coming, high = 3000, rows = 1000)
        val rest = coming.pages[1]
        show(coming)
        state.goTo(coming, Place.Start)
        state.roll(1200f)
        coming.isHeldUp = true
        soon()
        assertWithMessage("there is nothing to read below").that(state.offset).isWithin(40.0).of(1000.0)
        assertThat(state.heldBy).isSameInstanceAs(rest)
        coming.isHeldUp = false
        arrive(coming, pages = 4, high = 1000, total = 9, late = setOf(1))
        show(coming)
        soon()
        assertWithMessage("it will be here soon").that(state.offset).isWithin(40.0).of(1000.0)
        assertThat(coming.pages[1]).isSameInstanceAs(rest)

        // A finger takes it on to the next page, and only the end of this one is still at the top.
        state.touch()
        state.drag(Offset(0f, -2700f))
        state.letGo(Velocity.Zero)
        assertThat(state.offset).isWithin(100.0).of(3700.0)
        runBlocking { delay(700) }
        soon()
        assertThat(state.offset).isEqualTo(5300.0)

        // Without internet it goes over what is missing.
        state.goTo(coming, Place.Start)
        coming.isHeldUp = true
        state.roll(1200f)
        soon()
        soon()
        assertThat(state.offset).isEqualTo(5300.0)
        assertThat(state.heldBy).isNull()
    }

    @Test
    fun `a finger at the end only holds it, and the count begins anew after that`() = with(Strip()) {
        var asked = 0
        state.onRollEnd = {
            asked++
            CompletableDeferred<Boolean>().await()
        }
        state.goTo(first, 0.99)
        state.roll(120f)
        wait(300)
        state.touch()
        state.drag(Offset(0f, 200f))
        assertThat(state.isAtRollEnd).isFalse()
        assertThat(asked).isEqualTo(1)
        state.letGo(Velocity.Zero)
        runBlocking { delay(700) }
        wait(300)
        assertThat(state.isRolling).isTrue()
        assertThat(asked).isEqualTo(2)
    }

    @Test
    fun `it starts from the controls, counts at the end of a chapter, and goes on in the next one`() {
        startAtEnd()
        phone.shoot("roll-start")
        rolls()
        until(::counts)
        compose.onNodeWithText("Chapter 2 in 5 seconds").assertIsDisplayed()
        assertThat(phone.sees("Reading settings")).isFalse()
        phone.shoot("roll-counts")
        until { !counts() }
        phone.settle(20)
        touch()
        assertThat(phone.sees(", chapter 2")).isTrue()
        compose.mainClock.autoAdvance = true
        phone.waitFor("Go on")
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
        assertThat(phone.progress(courier, 1)!!.part).isGreaterThan(0.0)
    }

    @Test
    fun `a tap while it counts stays at the end, and the button there goes on at once`() {
        startAtEnd()
        rolls()
        until(::counts)
        touch()
        assertThat(counts()).isFalse()
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(10_000)
        phone.settle()
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        phone.tap("Go on")
        until(::counts)
        phone.tap("Chapter 2 in 5 seconds")
        phone.settle(12)
        touch()
        assertThat(phone.sees(", chapter 2")).isTrue()
        assertWithMessage("it still moved by itself").that(phone.sees("Go on")).isTrue()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `one endless strip moves on into the next chapter without a word`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAtEnd()
        val before = phone.above()
        rolls()
        var hasCounted = false
        until {
            hasCounted = hasCounted || counts()
            phone.above() > before + 3 * 800 * 2
        }
        assertThat(hasCounted).isFalse()
        touch()
        assertThat(phone.sees(", chapter 2")).isTrue()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `after the last chapter it ends, and nothing offers to start it there`() {
        startAtEnd(chapter = 2)
        rolls()
        until { phone.below() < 1f }
        phone.settle(20)
        compose.mainClock.autoAdvance = true
        phone.settle()
        touch()
        phone.waitFor("Reading settings")
        assertThat(phone.sees("Auto-scroll")).isFalse()
        assertThat(phone.sees("Go on with")).isFalse()
    }

    @Test
    fun `beside the way back there is only its sign`() {
        startAtEnd()
        phone.key(KeyEvent.KEYCODE_MOVE_HOME)
        until { phone.wayBack() != null }
        phone.shoot("roll-beside-back")
        compose.onNodeWithText("Auto-scroll").assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        phone.press("Auto-scroll")
        phone.settle(12)
        assertThat(phone.sees("Reading settings")).isFalse()
        touch()
        compose.mainClock.autoAdvance = true
        phone.waitFor("Reading settings")
    }

    private fun fill() {
        val strip = samplePages("The last letter")
        source.put(courier, *listOf("The last letter", "The bridge is out", "The wrong address").mapIndexed { i, name -> "${i + 1}. $name" to strip.map { it.named("$i") } }.toTypedArray())
    }

    private fun state(number: Int) = phone.chapters(courier)[number - 1].state
    private fun here(number: Int) = phone.graph.downloads.status.value[phone.chapters(courier)[number - 1].download!!]?.done ?: 0

    /** At the end of the first chapter, while nothing of the second one is here. */
    private suspend fun waitsAtEnd() {
        fill()
        source.letThrough(courier, 1, pages = 6)
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(source.search(courier).items.single()), Keep.ALL, newToo = true)
        until { state(1) == State.READY }
        phone.read(courier, 0, 5, 0.97)
        phone.tap(courier, first = true)
        phone.tap("Continue chapter 1")
        phone.waitFor(" percent")
        touch()
        rolls()
        until { phone.sees("It goes on by itself once there is something to read") }
    }

    @Test
    fun `at the end it waits for a chapter that is on its way, and goes on with its first pages`() = test {
        waitsAtEnd()
        phone.settle(60)
        assertWithMessage("there is nothing to count for yet").that(counts()).isFalse()
        phone.shoot("roll-waits")
        source.letThrough(courier, 2, pages = 3)
        until { here(2) >= 3 }
        until(::counts)
        until { !counts() }
        phone.settle(20)
        touch()
        assertThat(phone.sees(", chapter 2")).isTrue()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `the button that counts for a chapter that is on its way goes there at once too`() = test {
        waitsAtEnd()
        source.letThrough(courier, 2, pages = 3)
        until { here(2) >= 3 }
        until(::counts)
        val at = compose.onNodeWithText("Chapter 2 in ", substring = true).fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(at) }
        // As long as a finger is down, and the count is over by then.
        phone.settle(3)
        assertThat(counts()).isFalse()
        compose.onRoot().performTouchInput { up() }
        phone.settle(20)
        touch()
        assertThat(phone.sees(", chapter 2")).isTrue()
        compose.mainClock.autoAdvance = true
    }

    /** Only the first chapter is here, and nobody has asked for the others. */
    private suspend fun startWithOne() {
        fill()
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(source.search(courier).items.single()), Keep.PICKED, newToo = false)
        phone.graph.downloads.get(phone.series(courier).id, phone.chapters(courier).take(1))
        until { state(1) == State.READY }
        // Otherwise the next two come as soon as somebody reads the first one.
        phone.graph.downloads.remove(phone.chapters(courier).drop(1))
    }

    @Test
    fun `it doesn't wait for a chapter that has no room on the phone`() = test {
        phone.hardware.spare = 200_000_000
        startWithOne()
        phone.hardware.room = 50_000_000
        phone.graph.downloads.get(phone.series(courier).id, phone.chapters(courier).slice(1..1))
        until { phone.graph.downloads.status.value[phone.chapters(courier)[1].download!!]?.why == Why.DISK_FULL }
        phone.read(courier, 0, 5, 0.97)
        phone.tap(courier, first = true)
        phone.tap("Continue chapter 1")
        phone.waitFor(" percent")
        touch()
        rolls()
        until { phone.below() < 1f }
        phone.settle(80)
        phone.shoot("roll-no-room")
        assertThat(phone.sees("Not enough space")).isTrue()
        assertThat(phone.sees("It goes on by itself")).isFalse()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun `a chapter that nobody has asked for isn't downloaded by itself`() = test {
        startWithOne()
        phone.read(courier, 0, 5, 0.97)
        phone.tap(courier, first = true)
        phone.tap("Continue chapter 1")
        phone.waitFor(" percent")
        touch()
        rolls()
        until { phone.below() < 1f }
        phone.settle(80)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        compose.onNodeWithText("Download and read it").assertIsDisplayed()
        assertThat(counts()).isFalse()
        assertThat(state(2)).isEqualTo(State.AWAY)
        assertThat(source.lookedUp.none { "bridge" in it }).isTrue()
        compose.mainClock.autoAdvance = true
    }
}
