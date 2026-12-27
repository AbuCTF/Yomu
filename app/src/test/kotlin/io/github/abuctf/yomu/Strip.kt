package io.github.abuctf.yomu

import androidx.compose.animation.core.exponentialDecay
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Part
import io.github.abuctf.yomu.reader.StripState
import io.github.abuctf.yomu.reader.partsOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import yomu.comic.ImageSize
import yomu.comic.Place
import yomu.comic.Slot

/** A strip without a screen, on a phone of 100 by 1000 that shows 60 pictures in a second. It has ten pages of 1000 and an end of 300. */
internal class Strip(scale: Float = 1f, head: Int = 0) {
    private val clock = BroadcastFrameClock()
    private var time = 0L
    private val speed = object : MotionDurationScale { override val scaleFactor = scale }
    private val file = object : PageFile {
        override val name = "1.jpg"
        override fun read() = ByteArray(0)
        override fun head(count: Int) = ByteArray(0)
    }

    fun chapter(id: Long, pages: Int = 10, high: Int = 1000) = LoadedChapter(Chapter(id = id, seriesId = 1, position = 0, kind = Kind.DOWNLOAD, place = "yomu:a/b/$id", fileName = "c", key = "$id", addedAt = 0)).also { chapter ->
        val now = Arriving(List(pages) { Slot.File(it + 1, file) }, emptySet(), pages)
        chapter.arrived(now, chapter.newIn(now).associateWith { PageNote(ImageSize(100, high)) })
    }

    val first = chapter(1)
    val state = StripState(CoroutineScope(Dispatchers.Unconfined + clock + speed), exponentialDecay(), panelHeight = 300, dp = 1f)

    init {
        state.resize(IntSize(100, 1000), 100, head)
        state.show(first.pages.map { Part.OfPage(it) } + Part.End(first))
        state.goTo(first, Place.Start)
    }

    /** These chapters are [open], as the reader shows them. */
    fun show(vararg open: LoadedChapter, flow: Boolean = true) = state.show(partsOf(open.toList(), flow, state.endsInView()))

    /** Where the first page of [chapter] is on the screen, to a part of a pixel. */
    fun shown(chapter: LoadedChapter): Double = state.parts.indexOfFirst { it is Part.OfPage && it.page.chapter === chapter }.let { (state.layout.top(it) - state.offset) * state.zoom - state.pull }

    /** So many pictures later. */
    fun wait(frames: Int) = repeat(frames) {
        time += 16_666_667
        clock.sendFrame(time)
    }

    fun stroke(by: Float, speed: Float = 0f) {
        state.touch()
        state.drag(Offset(0f, -by))
        state.letGo(Velocity(0f, -speed))
    }
}
