package io.github.abuctf.yomu

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.look.FIRST
import io.github.abuctf.yomu.look.Lights
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.LowerEdge
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.YomuTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The one line at the bottom that says what was done, and for how long somebody can take it back. */
@RunWith(AndroidJUnit4::class)
class NoticesTest {
    @get:Rule val compose = createComposeRule()
    private var over = 0
    private val gone = ArrayList<String>()
    private val undone = ArrayList<String>()
    private val notices = Notices(CoroutineScope(Dispatchers.Unconfined)) { over++ }
    private val edge = LowerEdge()
    private var isFocused by mutableStateOf(true)

    private fun removal(name: String, chapters: Int, coming: Int = 0, what: String = "chapter"): Notice {
        val removed = Removed(chapters, chapters * 10_000_000L, coming, what) { undone += name }
        return Notice(removed.words(), "Undo", onGone = { gone += name }, removed = removed)
    }

    private fun begin() {
        val lights = Lights(FIRST)
        compose.setContent {
            val real = LocalWindowInfo.current
            val window = remember(real) {
                object : WindowInfo by real {
                    override val isWindowFocused get() = isFocused
                }
            }
            CompositionLocalProvider(LocalLowerEdge provides edge, LocalWindowInfo provides window) {
                YomuTheme(Look.FULL, lights) { Box(Modifier.fillMaxSize()) { NoticeHost(notices, 64.dp) } }
            }
        }
        compose.mainClock.autoAdvance = false
    }

    /** In small steps, because Compose only hears of a change between two of them. Without the last word each would become whole frames, and ten seconds eleven. */
    private fun pass(ms: Long) = repeat((ms / STEP).toInt()) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(STEP, ignoreFrameDuration = true)
    }

    private fun sees(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `two removals are one line, and Undo takes back both, the later one first`() {
        begin()
        notices.show(removal("a", 3))
        pass(500)
        assertThat(sees("3 chapters removed, 30 MB")).isTrue()
        notices.show(removal("b", 1, coming = 2))
        pass(500)
        assertThat(sees("4 chapters removed, and 2 won’t come")).isTrue()
        compose.onNodeWithText("Undo").performClick()
        pass(500)
        assertThat(undone).isEqualTo(listOf("b", "a"))
        assertThat(gone).isEmpty()
        assertThat(over).isEqualTo(0)
        assertThat(sees("chapters")).isFalse()
    }

    @Test
    fun `files are called files, until chapters go with them`() {
        begin()
        notices.show(removal("a", 1, what = "file"))
        notices.show(removal("b", 1, what = "file"))
        pass(500)
        assertThat(sees("2 files removed, 20 MB")).isTrue()
        assertThat(gone).isEmpty()
        notices.show(removal("c", 3))
        pass(500)
        assertThat(sees("5 chapters removed, 50 MB")).isTrue()
    }

    @Test
    fun `it goes after ten seconds, or five if there is nothing to press, and says so once`() {
        begin()
        notices.show(Notice("Saved", onGone = { gone += "saved" }))
        pass(4500)
        assertThat(sees("Saved")).isTrue()
        pass(1500)
        assertThat(sees("Saved")).isFalse()
        notices.show(removal("a", 3))
        pass(9500)
        assertThat(sees("Undo")).isTrue()
        pass(1500)
        assertThat(sees("Undo")).isFalse()
        assertThat(gone).isEqualTo(listOf("saved", "a"))
        assertThat(over).isEqualTo(2)
        // Whoever was a moment too late takes nothing back, and nothing ends twice.
        val late = removal("late", 1)
        notices.show(late)
        notices.end(late)
        notices.end(late)
        notices.act(late)
        assertThat(gone).isEqualTo(listOf("saved", "a", "late"))
        assertThat(undone).isEmpty()
    }

    @Test
    fun `another message ends the one before, and has all of its own time`() {
        begin()
        notices.show(removal("a", 3))
        pass(8000)
        notices.show(Notice("Saved", "Show", onGone = { gone += "saved" }))
        assertThat(gone).isEqualTo(listOf("a"))
        pass(8000)
        assertThat(sees("Saved")).isTrue()
        pass(3000)
        assertThat(gone).isEqualTo(listOf("a", "saved"))
    }

    @Test
    fun `its time stands still while a finger is on it, and while a sheet covers it`() {
        begin()
        notices.show(removal("a", 3))
        pass(1000)
        compose.onNodeWithText("3 chapters removed, 30 MB").performTouchInput { down(center) }
        pass(20_000)
        assertThat(sees("Undo")).isTrue()
        compose.onNodeWithText("3 chapters removed, 30 MB").performTouchInput { up() }
        isFocused = false
        pass(20_000)
        assertThat(sees("Undo")).isTrue()
        isFocused = true
        pass(8000)
        assertThat(sees("Undo")).isTrue()
        pass(2500)
        assertThat(sees("Undo")).isFalse()
        assertThat(gone).isEqualTo(listOf("a"))
    }

    @Test
    fun `a second tap while a sheet closes leaves nothing over the app`() {
        var now by mutableStateOf<String?>("Choose one")
        compose.setContent {
            YomuTheme(Look.FULL, Lights(FIRST)) { Box(Modifier.fillMaxSize()) { Sheet(now, onGone = { now = null }) { Text(it) } } }
        }
        compose.waitUntil(60_000) { sees("Choose one") }
        compose.mainClock.autoAdvance = false
        // Something in it was chosen, and while it leaves somebody taps beside it.
        compose.runOnUiThread { now = null }
        repeat(8) { compose.mainClock.advanceTimeByFrame() }
        assertThat(sees("Choose one")).isTrue()
        // The window of the sheet is the second one.
        compose.onAllNodes(isRoot())[1].performTouchInput { click(Offset(width / 2f, 20f)) }
        compose.mainClock.advanceTimeBy(3000)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertWithMessage("its window is gone").that(compose.onAllNodes(isRoot()).fetchSemanticsNodes()).hasSize(1)
        assertThat(sees("Choose one")).isFalse()
    }

    @Test
    fun `what it could take back is never kept for longer than the downloads keep it`() {
        begin()
        notices.show(removal("a", 3))
        isFocused = false
        pass(145_000)
        assertThat(gone).isEqualTo(listOf("a"))
    }

    @Test
    fun `a pull down or to a side sends it away, and what it said happens`() {
        begin()
        for ((name, way) in listOf("down" to Offset(0f, 200f), "left" to Offset(-300f, 0f), "right" to Offset(300f, 0f))) {
            notices.show(removal(name, 3))
            pass(1000)
            compose.onNodeWithText("3 chapters removed, 30 MB").performTouchInput {
                down(center)
                repeat(10) { moveBy(way / 10f, 30) }
                up()
            }
            pass(500)
            assertThat(gone.last()).isEqualTo(name)
            assertThat(sees("Undo")).isFalse()
        }
        // Up is no way out, and neither is a finger that only trembles.
        for (way in listOf(Offset(0f, -300f), Offset(30f, 0f))) {
            notices.show(removal("stays", 3))
            pass(1000)
            compose.onNodeWithText("3 chapters removed, 30 MB").performTouchInput {
                down(center)
                repeat(10) { moveBy(way / 10f, 200) }
                advanceEventTime(400)
                up()
            }
            pass(1000)
            assertThat(sees("Undo")).isTrue()
            notices.end(notices.now!!)
            pass(500)
        }
    }

    @Test
    fun `it stands above the tabs, and above the buttons that a screen keeps at its edge`() {
        begin()
        notices.show(removal("a", 3))
        pass(1000)
        fun bottom() = compose.onNodeWithText("Undo").fetchSemanticsNode().boundsInRoot.bottom
        val above = bottom()
        val room = edge.notice
        assertThat(room.value).isGreaterThan(56f)
        edge.height = 200.dp
        pass(1000)
        assertThat(above - bottom()).isWithin(2f).of(with(compose.density) { (200 - 64).dp.toPx() })
        notices.end(notices.now!!)
        pass(500)
        assertThat(edge.notice).isEqualTo(0.dp)
    }

    private companion object {
        const val STEP = 100L
    }
}
