package io.github.abuctf.yomu.look

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.isActive

/** What lies over a sheet at night. A sheet is a window of its own, so what darkens the reader doesn't reach it. */
val LocalNight = staticCompositionLocalOf<Modifier> { Modifier }

/** A sheet comes up and glides away again. It is the only thing here that takes its movement from Material. */
internal object Movement : MotionScheme by MotionScheme.standard() {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = spring(0.9f, 700f)
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = spring(1f, 1100f)

    /** How the screen behind it gets dark. */
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = tween(200)
}

/** What a sheet is about, in the middle at its top, and with [more] one sentence about that. */
@Composable
fun SheetTitle(title: String, more: String? = null) = Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Heading(title, align = TextAlign.Center)
    if (more != null) Text(more, Type.small, light.soft, Modifier.padding(top = 4.dp, bottom = 4.dp), align = TextAlign.Center)
}

private val LocalLeaving = staticCompositionLocalOf { false }

/** The same for as long as the sheet is open, and what it was at last while it leaves. Otherwise its number would change on the way down. */
@Composable
fun <T> held(value: T): T {
    val last = remember { arrayOf<Any?>(value) }
    if (!LocalLeaving.current) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return last[0] as T
}

/** Nothing in it can be touched any more. A second tap on a button that is leaving would do its work twice. */
private fun Modifier.deaf() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

/** What stays free above a high sheet. Its title never stands below the clock, and somebody sees that there is a page behind it. */
@Composable
internal fun aboveSheet(): Dp {
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    return if (isLying()) bar + 8.dp else maxOf(48.dp, bar + 16.dp)
}

/**
 * A sheet for as long as [now] is something, and it leaves in its own time after that: it glides down with what it showed last.
 * [onGone] is for a pull or a tap beside it. If it shows another [page] of itself, the sheet stays and only its content changes.
 * [ground] is how much of what lies behind its content is to be seen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T : Any> Sheet(now: T?, onGone: () -> Unit, scrim: Float = 0.5f, page: (T) -> Any = { it::class }, ground: () -> Float = { 1f }, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(now) }
    val shown = now ?: last ?: return
    val window = LocalWindowInfo.current.containerSize.height
    val most = LocalWindowInfo.current.containerDpSize.height - aboveSheet()
    var high by remember { mutableIntStateOf(0) }
    val state = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    var isGoing by remember { mutableStateOf(false) }
    LaunchedEffect(now) {
        if (now != null) {
            last = now
            // It is wanted again before it was gone.
            if (isGoing) {
                isGoing = false
                state.show()
            }
        } else {
            isGoing = true
            // A second tap while it closes ends this early. Without the last line its window would stay over the app, with nothing in it to see.
            try { state.hide() } finally { if (isActive) last = null }
        }
    }
    // The dark ground goes with the finger that pulls the sheet down.
    val part by remember(state, window) {
        derivedStateOf {
            val at = try { state.requireOffset() } catch (_: IllegalStateException) { window.toFloat() }
            if (high == 0) 0f else (((window - at) / high).coerceIn(0f, 1f) * 20).roundToInt() / 20f
        }
    }
    ModalBottomSheet(
        onDismissRequest = onGone, sheetState = state, containerColor = Color.Transparent, contentColor = light.text, shape = Shapes.sheet, scrimColor = Color.Black.copy(alpha = scrim * part), dragHandle = null,
        // It has a ground of its own, and that also has to be behind the bar of the phone.
        contentWindowInsets = { WindowInsets(0) },
        properties = ModalBottomSheetProperties(isAppearanceLightStatusBars = false, isAppearanceLightNavigationBars = false),
    ) {
        val light = light
        Column(Modifier.fillMaxWidth().heightIn(max = most).onSizeChanged { high = it.height }.clip(Shapes.sheet).drawBehind { drawRect(light.page, alpha = ground()) }.then(LocalNight.current).then(if (now == null) Modifier.deaf() else Modifier).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
            Box(Modifier.fillMaxWidth().height(26.dp).semantics { dismiss("Close") { true.also { onGone() } } }, Alignment.Center) { Box(Modifier.padding(bottom = 2.dp).size(32.dp, 4.dp).clip(Shapes.round).drawBehind { drawRect(light.line, alpha = ground()) }) }
            AnimatedContent(
                shown, contentKey = page, contentAlignment = Alignment.TopCenter, label = "sheet",
                transitionSpec = { fadeIn(tween(150, 60)) togetherWith fadeOut(tween(90)) using SizeTransform { _, _ -> spring(0.9f, 700f, IntSize(1, 1)) } },
            ) {
                // It is a window of its own. So a card in it can't grow into a page, and nobody may ask where on the screen below it lies.
                CompositionLocalProvider(LocalLeaving provides (now == null), LocalGrowth provides null) { content(it) }
            }
        }
    }
}
