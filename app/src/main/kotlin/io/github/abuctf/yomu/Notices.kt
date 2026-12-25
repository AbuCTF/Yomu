package io.github.abuctf.yomu

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.LocalLowerEdge
import io.github.abuctf.yomu.look.Toast
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A line at the bottom of the screen that says what was done. [onGone] comes once, when it has left without its action. [other] is a second thing that can be done.
 * With [removed] its action is to take that back, and another removal while it is there joins it.
 */
class Notice(val text: String, val action: String? = null, val onGone: () -> Unit = {}, val other: Pair<String, () -> Unit>? = null, val removed: Removed? = null, val onAction: () -> Unit = {}) {
    /** One line for both, or null if one of them removes nothing. */
    fun with(next: Notice): Notice? {
        val (first, second) = (removed ?: return null) to (next.removed ?: return null)
        val both = Removed(first.chapters + second.chapters, first.bytes + second.bytes, first.coming + second.coming, if (first.what == second.what) first.what else "chapter") {
            // The later one first, because it began where the other had ended.
            second.undo()
            first.undo()
        }
        return Notice(both.words(), next.action, onGone = { onGone(); next.onGone() }, removed = both)
    }
}

/** So many chapters that were on this phone, with so many [bytes], and so many that were still [coming]. [what] they are called where they were removed. */
class Removed(val chapters: Int, val bytes: Long, val coming: Int = 0, val what: String = "chapter", val undo: suspend () -> Unit) {
    fun words(): String = when {
        chapters == 0 -> "${countWords(coming, "chapter")} won’t come"
        coming == 0 -> "${countWords(chapters, what)} removed, ${sizeWords(bytes)}"
        else -> "${countWords(chapters, "chapter")} removed, and $coming won’t come"
    }
}

/** The one line of the whole app. A new one takes the place of the one before. [isOver] comes after each that has left without its action. */
@Stable
class Notices(private val scope: CoroutineScope, private val isOver: () -> Unit = {}) {
    var now by mutableStateOf<Notice?>(null)
        private set

    /** Whoever has pressed its button sees it go faster, because they look for what comes of that. */
    internal var wasUsed = false
        private set

    // From any thread, because much of what it tells of is done on another one.
    fun show(new: Notice) {
        val old = synchronized(this) {
            val old = now
            val both = old?.with(new)
            now = both ?: new
            old.takeIf { both == null }
        }
        old?.onGone?.invoke()
    }

    /** True for the first one who says so. After that it is too late to do anything about it. */
    private fun take(old: Notice, used: Boolean): Boolean = synchronized(this) {
        if (now !== old) return false
        now = null
        wasUsed = used
        true
    }

    /** Its time is over, or somebody has sent it away. */
    fun end(old: Notice) {
        if (!take(old, used = false)) return
        old.onGone()
        isOver()
    }

    fun act(on: Notice) {
        if (!take(on, used = true)) return
        if (on.removed != null) scope.launch { on.removed.undo() } else on.onAction()
    }

    fun other(on: Notice) {
        if (take(on, used = true)) on.other?.second?.invoke()
    }
}

/** Shows it above whatever is lowest: the tabs, of this [barHeight], the buttons that a screen keeps at its edge, or the keyboard. */
@Composable
fun BoxScope.NoticeHost(notices: Notices, barHeight: Dp) {
    val now = notices.now
    val edge = LocalLowerEdge.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // The phone's own bar can be hidden, and then a message doesn't jump down.
    val lowest by animateDpAsState(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + maxOf(barHeight, edge.height), spring(0.9f, 700f), label = "lowest")
    val keyboard = WindowInsets.ime
    var leaving by remember { mutableStateOf<Notice?>(null) }
    val height = remember { Animatable(BELOW) }
    val alpha = remember { Animatable(0f) }
    val pulled = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    var isHeld by remember { mutableStateOf(false) }

    LaunchedEffect(now) {
        if (now != null) {
            leaving = now
            if (alpha.value == 0f) {
                height.snapTo(BELOW)
                pulled.snapTo(Offset.Zero)
            }
            launch { alpha.animateTo(1f, tween(120)) }
            launch { pulled.animateTo(Offset.Zero, spring(0.9f, 700f)) }
            height.animateTo(0f, spring(0.9f, 700f))
        } else if (leaving != null) {
            val time = if (notices.wasUsed) 100 else 150
            launch { height.animateTo(OUT, tween(time)) }
            alpha.animateTo(0f, tween(time))
            leaving = null
        }
    }
    val shown = now ?: leaving ?: return
    if (now != null) Ends(notices, now, isHeld)
    DisposableEffect(edge) { onDispose { edge.notice = 0.dp } }
    val latest by rememberUpdatedState(shown)
    Box(
        Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .offset { IntOffset(0, -maxOf(lowest.roundToPx(), keyboard.getBottom(this)) - ABOVE.roundToPx()) }.padding(horizontal = 16.dp)
            .graphicsLayer {
                this.alpha = alpha.value
                translationX = pulled.value.x
                translationY = pulled.value.y + height.value.dp.toPx()
            }
            .onSizeChanged { edge.notice = with(density) { it.height.toDp() } + ABOVE }
            .pointerInput(notices) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
                    isHeld = true
                    try {
                        do { val event = awaitPointerEvent(PointerEventPass.Final) } while (event.changes.any { it.pressed })
                    } finally {
                        isHeld = false
                    }
                }
            }
            .pointerInput(notices) { pullAway(pulled, scope) { notices.end(latest) } }
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) { Toast(shown.text, listOfNotNull(shown.other?.let { (label) -> label to { notices.other(shown) } }, shown.action?.let { it to { notices.act(shown) } })) }
}

/** Its time stands still while a finger is on it, and while a sheet or a dialog covers it. */
@Composable
private fun Ends(notices: Notices, now: Notice, isHeld: Boolean) {
    val patience = LocalAccessibilityManager.current
    val context = LocalContext.current
    val window = LocalWindowInfo.current
    val life = LocalLifecycleOwner.current.lifecycle
    val held by rememberUpdatedState(isHeld)
    LaunchedEffect(now) {
        // Nobody reads three sentences in five seconds.
        val usual = if (now.action == null && now.text.length < 80) 5000L else 10_000L
        // Who hears what is on the screen has to find the button first. Others may have told Android that they need longer.
        val isHeard = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        var left = if (isHeard && now.action != null) LONGEST else patience?.calculateRecommendedTimeoutMillis(usual, containsText = true, containsControls = now.action != null)?.coerceAtMost(LONGEST) ?: usual
        // What it could take back isn't kept for any longer than that.
        var most = Downloads.UNDO_MS - 10_000
        while (left > 0 && most > 0) {
            delay(STEP)
            most -= STEP
            val isCovered = !window.isWindowFocused && life.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (!held && !isCovered) left -= STEP
        }
        notices.end(now)
    }
}

/** A pull down or to a side sends it away. Any other lets go of it. */
private suspend fun PointerInputScope.pullAway(at: Animatable<Offset, AnimationVector2D>, scope: CoroutineScope, onAway: () -> Unit) {
    val (far, fast) = FAR.toPx() to FAST.toPx()
    val tracker = VelocityTracker()
    var way = Offset.Zero
    fun back() = scope.launch { at.animateTo(Offset.Zero, spring(0.9f, 700f)) }
    detectDragGestures(
        onDragStart = {
            tracker.resetTracking()
            way = at.value
        },
        onDragEnd = {
            val speed = tracker.calculateVelocity()
            val isFar = way.y > far || abs(way.x) > far
            val isFast = speed.y > fast || abs(speed.x) > fast && speed.x * way.x > 0
            if (isFar || isFast) onAway() else back()
        },
        onDragCancel = { back() },
    ) { change, by ->
        change.consume()
        way = Offset(way.x + by.x, (way.y + by.y).coerceAtLeast(0f))
        tracker.addPosition(change.uptimeMillis, way)
        scope.launch { at.snapTo(way) }
    }
}

/** Where it comes from and where it goes to, further down than its place. */
private const val BELOW = 24f
private const val OUT = 12f

/** How far it stands above the tabs or the keyboard. */
private val ABOVE = 12.dp

/** So far, or so fast in a second, and it is sent away. */
private val FAR = 56.dp
private val FAST = 125.dp

private const val STEP = 100L
private const val LONGEST = 120_000L
