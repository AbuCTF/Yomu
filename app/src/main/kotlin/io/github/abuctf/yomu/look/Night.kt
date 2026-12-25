package io.github.abuctf.yomu.look

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/** How somebody reads in the dark. A [light] of 1 is the phone's own brightness, and a [warmth] of 0 is none. */
@Stable
class Night(light: Float = 1f, warmth: Float = 0f) {
    var light by mutableFloatStateOf(light)
    var warmth by mutableFloatStateOf(warmth)
}

/** Lies over everything that is drawn so far, and takes at most [most] of its brightness. [part] is how much of that is there yet. */
fun DrawScope.night(night: Night, most: Float = 1f, part: Float = 1f) {
    val warm = night.warmth * part
    if (warm > 0f) drawRect(Color(1f, 1f - 0.34f * warm, 1f - 0.72f * warm), blendMode = BlendMode.Multiply)
    val dark = minOf((1 - night.light) * 0.85f, most) * part
    if (dark > 0f) drawRect(Color.Black.copy(alpha = dark))
}

/** The same over all of this. What has round corners is cut to them first, or it would be darker around them. */
fun Modifier.night(night: Night, most: Float = 1f, part: () -> Float = { 1f }): Modifier = drawWithContent {
    drawContent()
    night(night, most, part())
}
