package io.github.abuctf.yomu.reader

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/** What a key asks for: a little further, a screen, the page at one side, another chapter, or one of the ends. */
enum class Move { LITTLE, SCREEN, SIDE, CHAPTER, EDGE }

/** [forward] is down or to the right. A key that [isHeld] comes again and again, and [at] says when. */
class Press(val move: Move, val forward: Boolean, val isHeld: Boolean, val at: Long)

/** Things that the screen does and a key can ask for. */
class Keys {
    /** The reader on the screen. For a moment there can be two, while one makes room for the next, and only this one counts. */
    var owner: Any? = null

    /** False if there is nothing for this key to do. */
    var onMove: ((Press) -> Boolean)? = null
    var onLift: (() -> Unit)? = null

    /** Shows or hides the controls. */
    var onControls: (() -> Unit)? = null

    /** Somebody is there. */
    var onKey: (() -> Unit)? = null

    /** The controls are on the screen, and what moves from button to button belongs to them. */
    var hasControls = false

    /** Something on the screen is chosen, so Enter presses that. */
    var isOnButton = false

    /** True if the reader took the key. */
    fun press(event: KeyEvent, volumeKeys: Boolean): Boolean {
        onKey?.invoke()
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_MENU) {
            val controls = onControls ?: return false
            if (isOnButton && event.keyCode != KeyEvent.KEYCODE_MENU) return false
            if (event.action == KeyEvent.ACTION_UP) controls()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && hasControls) {
            if (event.action == KeyEvent.ACTION_UP) onControls?.invoke()
            return true
        }
        val (what, forward) = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> if (volumeKeys) Move.SCREEN to true else return false
            KeyEvent.KEYCODE_VOLUME_UP -> if (volumeKeys) Move.SCREEN to false else return false
            KeyEvent.KEYCODE_SPACE -> Move.SCREEN to !event.isShiftPressed
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_BUTTON_R2 -> Move.SCREEN to true
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_BUTTON_L2 -> Move.SCREEN to false
            KeyEvent.KEYCODE_BUTTON_R1 -> Move.CHAPTER to true
            KeyEvent.KEYCODE_BUTTON_L1 -> Move.CHAPTER to false
            KeyEvent.KEYCODE_MOVE_END -> Move.EDGE to true
            KeyEvent.KEYCODE_MOVE_HOME -> Move.EDGE to false
            KeyEvent.KEYCODE_DPAD_DOWN -> Move.LITTLE to true
            KeyEvent.KEYCODE_DPAD_UP -> Move.LITTLE to false
            KeyEvent.KEYCODE_DPAD_RIGHT -> Move.SIDE to true
            KeyEvent.KEYCODE_DPAD_LEFT -> Move.SIDE to false
            else -> return false
        }
        if (hasControls && (what == Move.LITTLE || what == Move.SIDE)) return false
        val move = onMove ?: return false
        // The release belongs to the press, or the phone would change the volume after all.
        if (event.action != KeyEvent.ACTION_DOWN) return true.also { onLift?.invoke() }
        return move(Press(what, forward, event.repeatCount > 0, event.eventTime))
    }
}

/** While this is on the screen, the keys that move something belong to it. [onLift] is for one that was held. */
@Composable
internal fun MoveWithKeys(keys: Keys, of: Any, onLift: () -> Unit = {}, move: (Press) -> Boolean) {
    val go by rememberUpdatedState(move)
    DisposableEffect(of) {
        val mine = { press: Press -> go(press) }
        keys.onMove = mine
        keys.onLift = onLift
        onDispose {
            if (keys.onMove === mine) {
                keys.onMove = null
                keys.onLift = null
            }
        }
    }
}
