package io.github.abuctf.yomu.look

import android.os.Vibrator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * What a hand can feel, and nothing else can be felt in this app. Never for a button, a tab, a page, or anything that happens by itself.
 */
@Stable
class Touch(private val hand: HapticFeedback, private val isFine: Boolean) {
    private var count = 0

    /** One step of a number, a chapter that was chosen, a place that a dragged row has passed. */
    fun step() = hand.performHapticFeedback(HapticFeedbackType.SegmentTick)

    /** One of many quick steps. A motor that only knows on and off would hum. */
    fun steps() {
        if (isFine || count++ % 4 == 0) hand.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    fun on() = hand.performHapticFeedback(HapticFeedbackType.ToggleOn)
    fun off() = hand.performHapticFeedback(HapticFeedbackType.ToggleOff)

    /** Something can be let go now, or was picked up. */
    fun pickedUp() = hand.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    fun putDown() = hand.performHapticFeedback(HapticFeedbackType.GestureEnd)
    fun done() = hand.performHapticFeedback(HapticFeedbackType.Confirm)
    fun failed() = hand.performHapticFeedback(HapticFeedbackType.Reject)
}

@Composable
fun rememberTouch(): Touch {
    val hand = LocalHapticFeedback.current
    val context = LocalContext.current
    return remember(hand, context) {
        val motor = context.getSystemService(Vibrator::class.java)
        Touch(hand, motor?.hasAmplitudeControl() != false)
    }
}
