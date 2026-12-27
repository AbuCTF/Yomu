package io.github.abuctf.yomu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Part
import org.junit.Test
import org.junit.runner.RunWith
import yomu.comic.Place

/** Chapters come and go above and below the one on the screen. Nobody sees anything of that. */
@RunWith(AndroidJUnit4::class)
class SeamsTest {
    /** The same strip twice. In one of them other chapters are open after the fourth picture. Both have to look the same all the time. */
    private fun looksTheSame(what: String, begins: Strip.() -> Unit, then: Strip.() -> Unit) {
        fun way(isOther: Boolean) = with(Strip()) {
            begins()
            List(150) { picture ->
                if (isOther && picture == 4) then()
                wait(1)
                shown(first)
            }
        }
        way(true).zip(way(false)).forEachIndexed { i, (other, alone) -> assertWithMessage("$what, picture $i").that(other).isWithin(0.01).of(alone) }
    }

    @Test
    fun `nothing on the screen moves when the chapter before comes in above, whatever the strip does at that moment`() {
        val doing = mapOf<String, Strip.() -> Unit>(
            "it was only just opened" to {},
            "it rests" to { state.scrollNow(450f) },
            "it glides down" to { stroke(100f, speed = 3000f) },
            "it glides up" to {
                state.scrollNow(5000f)
                stroke(-100f, speed = -3000f)
            },
            "a key moves it" to { state.step(0.8f) },
            "a finger holds it" to {
                state.touch()
                state.drag(Offset(0f, -300f))
            },
            "it is larger" to {
                state.scrollNow(2000f)
                state.zoomBy(2f, Offset(50f, 500f))
            },
            "it moves by itself" to { state.roll(60f) },
        )
        for ((what, begins) in doing) looksTheSame(what, begins) { show(chapter(0), first) }
    }

    @Test
    fun `nothing moves either when chapters go again, above and below`() {
        looksTheSame(
            "it glides",
            begins = {
                show(chapter(0), first, chapter(2))
                state.goTo(first, Place(5, 0.0))
                stroke(100f, speed = 3000f)
            },
        ) { show(first) }
    }

    @Test
    fun `whoever pulls at the top while the chapter before comes in keeps it under the finger`() = with(Strip()) {
        state.touch()
        state.drag(Offset(0f, 200f))
        val there = shown(first)
        assertThat(there).isGreaterThan(20.0)
        show(chapter(0), first)
        assertThat(shown(first)).isWithin(0.01).of(there)
        state.drag(Offset(0f, 100f))
        assertThat(shown(first)).isWithin(0.01).of(there + 100)
        state.letGo(Velocity.Zero)
        wait(100)
        assertThat(shown(first)).isWithin(0.01).of(there + 100)
    }

    @Test
    fun `a strip that springs back at an end stands still once there is a chapter behind that end`() {
        with(Strip()) {
            stroke(-200f)
            wait(2)
            val there = shown(first)
            assertThat(there).isGreaterThan(5.0)
            show(chapter(0), first)
            repeat(60) {
                wait(1)
                assertThat(shown(first)).isWithin(0.01).of(there)
            }
        }
        with(Strip()) {
            state.goTo(first, 1.0)
            state.scrollNow(300f)
            stroke(200f)
            wait(2)
            val there = shown(first)
            assertThat(state.pull).isGreaterThan(5f)
            show(first, chapter(2))
            assertThat(state.pull).isEqualTo(0f)
            repeat(60) {
                wait(1)
                assertThat(shown(first)).isWithin(0.01).of(there)
            }
        }
    }

    @Test
    fun `whoever has just opened a chapter still sees its beginning when the one before comes in, also below a camera and when the phone turns`() = with(Strip(head = 32)) {
        show(chapter(0), first)
        assertThat(shown(first)).isEqualTo(32.0)
        // The line between them turns out lower than it was taken for.
        state.measured(state.parts.first { it is Part.Divider }, 120)
        assertThat(shown(first)).isEqualTo(32.0)
        assertThat(state.chapterInView()).isSameInstanceAs(first)
        state.resize(IntSize(300, 600), 300, 0)
        assertThat(shown(first)).isEqualTo(0.0)
    }

    @Test
    fun `a phone that turns at the beginning of a short chapter still shows its beginning with a chapter above it`() = with(Strip()) {
        val short = chapter(2, pages = 1, high = 700)
        show(short)
        state.goTo(short, Place.Start)
        show(first, short)
        assertThat(shown(short)).isEqualTo(0.0)
        state.resize(IntSize(300, 600), 300, 0)
        assertThat(shown(short)).isEqualTo(0.0)
    }

    @Test
    fun `the end that somebody looks at stays as it is when the next chapter comes in below, and is only a line once it is out of sight`() = with(Strip()) {
        val (second, third) = chapter(2) to chapter(3)
        val end = state.parts.last()
        state.measured(end, 800)
        state.goTo(first, 1.0)
        state.scrollNow(500f)
        val before = shown(first)
        show(first, second)
        assertThat(state.parts.any { it === end }).isTrue()
        assertThat(shown(first)).isEqualTo(before)
        state.scrollNow(3000f)
        val there = shown(second)
        show(first, second, third)
        assertThat(state.parts.none { it === end }).isTrue()
        assertThat(state.parts.filterIsInstance<Part.Divider>().map { it.next }).containsExactly(second, third).inOrder()
        assertThat(shown(second)).isEqualTo(there)
    }

    @Test
    fun `turning the setting on or off changes nothing on the screen`() {
        for (flow in listOf(true, false)) with(Strip()) {
            val second = chapter(2)
            show(first, second, flow = !flow)
            state.goTo(second, Place.Start)
            state.scrollNow(-400f)
            val between = state.parts[10]
            val before = shown(second)
            show(first, second, flow = flow)
            assertThat(state.parts[10]).isSameInstanceAs(between)
            assertThat(shown(second)).isEqualTo(before)
            state.scrollNow(1500f)
            show(first, second, flow = flow)
            assertThat(state.parts[10] is Part.Divider).isEqualTo(flow)
            assertThat(shown(second)).isEqualTo(before - 1500)
        }
    }

    @Test
    fun `an end that gets lower or higher stays where it is under the eyes of somebody`() = with(Strip()) {
        val end = state.parts.last()
        state.measured(end, 870)
        state.goTo(first, 1.0)
        state.scrollNow(500f)
        show(first, chapter(2))
        state.scrollNow(400f)
        assertThat(state.endsInView()).containsExactly(end)
        assertThat(state.top(10)).isEqualTo(100f)
        for (high in listOf(620, 900)) {
            state.measured(end, high)
            assertThat(state.top(10)).isEqualTo(100f)
        }
    }

    @Test
    fun `a high page that turns out to be broken leaves whoever is in it at its card`() = with(Strip()) {
        state.scrollNow(3400f)
        val page = first.pages[3]
        assertThat(state.pageInView()).isSameInstanceAs(page)
        page.note = PageNote(null, PageTrouble.DAMAGED)
        state.pageChanged()
        assertThat(state.layout.heightOf(3)).isEqualTo(300)
        assertThat(state.pageInView()).isSameInstanceAs(page)
    }

    @Test
    fun `how far somebody is doesn't change when they make the page larger`() = with(Strip()) {
        val second = chapter(2)
        show(first, second)
        state.goTo(second, Place(3, 0.0))
        fun ways(): List<Double> = listOf<LoadedChapter>(first, second).flatMap { listOf(state.screensInto(it), state.screensLeft(it), state.screensTo(it)!!) }
        val before = ways()
        assertThat(before[0]).isWithin(0.001).of(-before[2])
        state.zoomBy(3f, Offset(50f, 500f))
        ways().zip(before).forEach { (now, was) -> assertThat(now).isWithin(0.001).of(was) }
    }
}
