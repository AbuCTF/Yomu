package io.github.abuctf.yomu.look

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.findNearestAncestor
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import androidx.core.graphics.blue
import androidx.core.graphics.get
import androidx.core.graphics.green
import androidx.core.graphics.red
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/*
 * A card or a cover grows into the page of its comic, and the page goes back into it, also under a finger that swipes. While it does, the
 * page is drawn by hand: a shape that grows, in it the picture of the card and the one of the page exactly on each other, and then the words.
 * Nothing is measured again and nothing is blurred, and each frame only moves a few layers, so that a cheap phone keeps up too. All of them
 * are drawn in each frame, also those that can't be seen: Android throws away what one frame leaves out, and it can't be recorded again there.
 */

/** How far a card and its page are apart in what follows: 0 is the card, and 1 the page. The old words are gone after 90 ms and the new ones there after 240. */
private const val WORDS_GONE = 0.56f

/** A cover is gone after 120 ms, when another picture takes its place. */
private const val OTHER_PICTURE = 0.72f

/** Where a finger that swipes back leaves the old screen behind. */
private const val HALF = 0.35f

/** The card that a page was opened with: its [name], and where it was on the screen [under] the page. */
internal class Opened(val name: String, val at: Rect, val under: Any, val shade: Shade?)

/** One large movement: the [page] comes out of its card on the screen [under] it, or goes away from it. [edge] is -1 or 1 for a finger that swipes from the left or the right, and 0 without one. */
@Stable
internal class Move(val page: Any, val under: Any, val edge: Int, val opened: Opened?, card: CardNode?) {
    var card by mutableStateOf(card)

    /** Null until the page is there. */
    var part by mutableStateOf<State<Float>?>(null)
    val start = if (card != null) 0f else 1f
    var isBack = card == null

    /** How far open the page still was when it was clear that there is no card for it. 0 for as long as nobody knows. */
    var lostAt by mutableFloatStateOf(if (opened == null) 1f else 0f)

    /** The last place of the card, should it go away meanwhile. */
    var at = opened?.at ?: Rect.Zero
}

/** Knows the cards on the screen, and with which of them a page was opened. [mayGrow] is false on a phone that can't keep up. */
@Stable
class Growth(private val mayGrow: () -> Boolean = { true }) {
    internal val cards = ArrayList<CardNode>()
    internal val pages = HashMap<Any, PageNode>()
    private val opened = HashMap<Any, Opened>()
    internal var now by mutableStateOf<Move?>(null)

    /** Where a finger was last, and when. */
    internal var touch = Offset.Unspecified
    internal var touchedAt = 0L

    val isMoving get() = now != null

    /** How far the page is open that moves. */
    internal val part: Float get() = now?.run { part?.value ?: start } ?: 1f

    internal fun moves(screen: Any) = now?.let { it.page == screen || it.under == screen } == true
    fun isBetween(one: Any, other: Any) = one != other && moves(one) && moves(other)

    // With animations off nothing may move, and a first frame of it would only be a flash.
    private fun can() = ValueAnimator.areAnimatorsEnabled()

    /** The [page] of a comic is about to open. It grows if somebody has just touched its card. */
    fun open(page: Any, under: Any) {
        end()
        opened -= page
        val place = pages[under]?.coordinates ?: return
        if (!can() || !mayGrow() || SystemClock.uptimeMillis() - touchedAt > 700) return
        val card = cards.firstOrNull { it.screen == under && it.isAt(touch, place) } ?: return
        val from = Opened(card.name, card.placeIn(place) ?: return, under, card.shade())
        opened[page] = from
        now = Move(page, under, 0, from, card)
        card.lift()
    }

    /** The [page] is about to go away, and [under] it is what comes. Halfway open it turns round where it is. */
    fun close(page: Any, under: Any, edge: Int = 0) {
        now?.takeIf { it.page == page && it.under == under }?.let {
            it.isBack = true
            return
        }
        end()
        // Two steps back can come before the page between them is there.
        if (pages[page] == null) return
        val from = opened[page]?.takeIf { it.under == under && mayGrow() }
        if (!can() || from == null && edge == 0) return
        now = Move(page, under, edge, from, null).also { it.part = pages[page]?.part }
    }

    fun end() {
        val move = now ?: return
        now = null
        move.card?.lower()
        pages[move.page]?.lower()
        pages[move.under]?.lower()
    }

    /** A [screen] is there again, or gone for good. */
    internal fun end(screen: Any) {
        if (now?.page == screen) end()
    }

    fun forget(screen: Any) {
        opened -= screen
    }

    /** The screen below has to be laid out before its cards can be found. If there's none after a few frames, it was scrolled away or has another place now. */
    internal suspend fun find(move: Move) {
        val from = move.opened ?: return
        repeat(4) {
            withFrameNanos {}
            if (now !== move) return
            val place = pages[move.under]?.coordinates ?: return@repeat
            val here = Rect(Offset.Zero, place.size.toSize())
            // The same comic can be on it twice.
            val card = cards.filter { it.name == from.name && it.screen == move.under && it.placeIn(place)?.overlaps(here) == true }.minByOrNull { (it.placeIn(place)!!.center - from.at.center).getDistanceSquared() }
            if (card != null) {
                move.card = card
                card.lift()
                pages[move.page]?.lift()
                return
            }
        }
        move.lostAt = part.coerceAtLeast(0.01f)
    }

    /** Both screens are there for as long as it takes. With a finger it goes along with that. */
    internal fun pace(screen: Any): FiniteAnimationSpec<Float> = if (!moves(screen)) snap() else if (now?.edge != 0) tween(300, easing = LinearEasing) else spring(0.9f, 380f, if (now?.isBack == true) 0.01f else 0.001f)
}

internal val LocalGrowth = staticCompositionLocalOf<Growth?> { null }

/** The ground of a whole page. While it grows, that is drawn behind its picture, and the page itself leaves it out. */
internal class Ground {
    var isApart by mutableStateOf(false)
    var size = Size.Zero

    fun isDrawnFor(it: Size) = isApart && it.width >= 0.8f * size.width && it.height >= 0.9f * size.height
}

internal val LocalGround = staticCompositionLocalOf { Ground() }

/** Around each screen of the app, so that it can grow out of the one below and go back into it. */
@Composable
fun Growing(growth: Growth, screen: Any, content: @Composable () -> Unit) {
    val lights = LocalLights.current
    val there = LocalNavAnimatedContentScope.current.transition
    val part = there.animateFloat({ growth.pace(screen) }, "open") { if (it == EnterExitState.Visible) 1f else 0f }
    val ground = remember { Ground() }
    // A page has its own colors as soon as it comes, while everything around it still crosses over to them.
    val light = remember(growth, lights, screen) { Light(FIRST) { growth.now?.takeIf { it.page == screen }?.let(lights::above) ?: lights.light.shade } }
    // When a finger takes its swipe back, the transition never says that it has come to an end.
    LaunchedEffect(there) { snapshotFlow { there.targetState == EnterExitState.Visible && part.value == 1f }.collect { if (it) growth.end(screen) } }
    DisposableEffect(growth, screen) { onDispose { growth.end(screen) } }
    val lost = growth.now?.takeIf { it.page == screen && it.card == null && it.lostAt == 0f }
    LaunchedEffect(lost) { if (lost != null) growth.find(lost) }
    CompositionLocalProvider(LocalScreen provides screen, LocalLight provides light, LocalGrowth provides growth, LocalGround provides ground) {
        // Whoever goes back sees the next cover long before this page has gone. So a tap beside it reaches what is there.
        val beside = Modifier.graphicsLayer {
            val left = growth.pages[screen]?.left() ?: return@graphicsLayer
            shape = left
            clip = true
        }
        Box(Modifier.fillMaxSize().then(beside).then(PageElement(growth, screen, part, ground, light)), propagateMinConstraints = true) {
            // So that a frame in which it only moves doesn't draw it again.
            Box(Modifier.graphicsLayer(), propagateMinConstraints = true) { content() }
        }
    }
}

/**
 * For a card about a comic, or its cover: this is what grows into the page of that comic. [name] tells it from the others on this screen.
 * What stands around it, such as its edge, belongs before this. [ground] is its color, if that isn't the one of its light. A [cover] is
 * all picture, and a tap on the words around it counts too. Then [comic] is its light.
 */
fun Modifier.grows(name: String, corner: Dp = 20.dp, ground: Color? = null, cover: Boolean = false, comic: ComicLight? = null): Modifier = this then CardElement(name, corner, ground, cover, comic)

/** The picture in something that [grows], or on a page, with all that lies on it. [above] is for one that nothing else is on. */
fun Modifier.growsAlong(above: Boolean = false): Modifier = this then PictureElement(above)

/** Where all of a [picture] would be that is cut. So the one of a card and the one of its page lie exactly on each other. It is the last one for an image, with the same values. */
fun Modifier.whole(picture: ImageBitmap, alignment: Alignment = Alignment.Center, scale: ContentScale = ContentScale.Fit): Modifier = this then WholeElement(picture, alignment, scale)

private const val OWNER = "grows"
private const val PICTURE = "grows along"

/** A card or a page, with the pictures in it. While it [isAway], those aren't drawn in their place but by the page that grows. */
internal abstract class OwnerNode : Modifier.Node(), TraversableNode, DrawModifierNode, CompositionLocalConsumerModifierNode {
    override val traverseKey: Any get() = OWNER
    val pictures = ArrayList<PictureNode>()
    var isUp by mutableStateOf(false)
        private set
    open val isAway get() = isUp
    private val layers = ArrayList<GraphicsLayer>()

    protected fun layer(): GraphicsLayer = requireGraphicsContext().createGraphicsLayer().also { layers += it }

    open fun lift() {
        if (isUp || !isAttached) return
        for (it in pictures) it.lift()
        isUp = true
    }

    open fun lower() {
        isUp = false
        for (it in pictures) it.lower()
        if (isAttached) for (it in layers) requireGraphicsContext().releaseGraphicsLayer(it)
        layers.clear()
    }

    override fun onDetach() = lower()

    /** The one that is in sight, or nothing. Beside the first comic of Discover there are the next two. */
    fun picture(place: LayoutCoordinates, here: Rect): PictureNode? = pictures.filter { it.placeIn(place)?.overlaps(here) == true }.minByOrNull { abs(it.placeIn(place)!!.center.x - here.center.x) }
}

internal class CardNode(var name: String, var corner: Dp, var ground: Color?, var cover: Boolean, var comic: ComicLight?) : OwnerNode() {
    private var growth: Growth? = null
    val screen: Any get() = currentValueOf(LocalScreen)
    var words: GraphicsLayer? = null
        private set

    /** It stays where it is until the page is there, which is a frame later. */
    override val isAway get() = isUp && growth?.now?.part != null

    override fun onAttach() {
        growth = currentValueOf(LocalGrowth)?.also { it.cards += this }
    }

    override fun onDetach() {
        growth?.cards?.remove(this)
        super.onDetach()
    }

    fun shade(): Shade? = if (ground != null) null else comic?.shade(currentValueOf(LocalDim), currentValueOf(LocalStrong)) ?: currentValueOf(LocalLight).shade

    /** A cover that isn't cut can be smaller than the room for it. */
    fun placeIn(place: LayoutCoordinates): Rect? {
        val room = if (isAttached && place.isAttached) place.localBoundingBoxOf(requireLayoutCoordinates(), clipBounds = false) else return null
        return pictures.firstOrNull()?.takeIf { cover }?.whole?.placeIn(place)?.intersect(room) ?: room
    }

    fun isAt(touch: Offset, place: LayoutCoordinates): Boolean {
        if (!isAttached || !place.isAttached) return false
        val self = requireLayoutCoordinates()
        return place.localBoundingBoxOf(self).contains(touch) || cover && self.parentLayoutCoordinates?.let { place.localBoundingBoxOf(it).contains(touch) } == true
    }

    override fun lift() {
        if (!isUp) words = layer()
        super.lift()
    }

    override fun lower() {
        words = null
        super.lower()
    }

    override fun ContentDrawScope.draw() {
        val words = words
        if (isAway && words != null) words.keep(this) else drawContent()
    }
}

/** Keeps what is drawn, instead of showing it here. Only the way to record that belongs to a scope takes the content along. */
private fun GraphicsLayer.keep(scope: ContentDrawScope) = with(scope) { this@keep.record { scope.drawContent() } }

internal class PictureNode(var above: Boolean) : Modifier.Node(), TraversableNode, DrawModifierNode {
    override val traverseKey: Any get() = PICTURE
    private var owner: OwnerNode? = null
    var layer: GraphicsLayer? = null
        private set
    var whole: WholeNode? = null

    /** A picture that comes while the page already grows isn't there all at once. */
    val comes = Animatable(1f)

    override fun onAttach() {
        val owner = findNearestAncestor(OWNER) as? OwnerNode ?: return
        this.owner = owner
        owner.pictures += this
        if (!owner.isUp) return
        lift()
        if (owner is PageNode && owner.part.value > 0f) coroutineScope.launch {
            comes.snapTo(0f)
            comes.animateTo(1f, tween(120))
        }
    }

    override fun onDetach() {
        owner?.pictures?.remove(this)
        owner = null
        lower()
    }

    fun lift() {
        if (layer == null) layer = requireGraphicsContext().createGraphicsLayer()
    }

    fun lower() {
        layer?.let { if (isAttached) requireGraphicsContext().releaseGraphicsLayer(it) }
        layer = null
    }

    fun placeIn(place: LayoutCoordinates): Rect? = if (isAttached && place.isAttached) place.localBoundingBoxOf(requireLayoutCoordinates(), clipBounds = false) else null

    override fun ContentDrawScope.draw() {
        val layer = layer
        if (owner?.isAway == true && layer != null) layer.keep(this) else drawContent()
    }
}

internal class WholeNode(var picture: ImageBitmap, var alignment: Alignment, var scale: ContentScale) : Modifier.Node(), CompositionLocalConsumerModifierNode {
    private var owner: PictureNode? = null
    private var compared: Pair<ImageBitmap, ImageBitmap>? = null
    private var isLike = false

    /** Whether it is the same picture, maybe in another size. It is asked in every frame, and both are only looked at once. */
    fun isLike(other: WholeNode): Boolean {
        if (compared?.first !== picture || compared?.second !== other.picture) {
            compared = picture to other.picture
            isLike = areAlike(picture, other.picture)
        }
        return isLike
    }

    override fun onAttach() {
        owner = (findNearestAncestor(PICTURE) as? PictureNode)?.also { it.whole = this }
    }

    override fun onDetach() {
        if (owner?.whole === this) owner?.whole = null
        owner = null
    }

    fun placeIn(place: LayoutCoordinates): Rect? {
        if (!isAttached || !place.isAttached) return null
        val self = requireLayoutCoordinates()
        val factor = scale.computeScaleFactor(Size(picture.width.toFloat(), picture.height.toFloat()), self.size.toSize())
        val all = Size(picture.width * factor.scaleX, picture.height * factor.scaleY)
        val from = alignment.align(IntSize(all.width.roundToInt(), all.height.roundToInt()), self.size, androidx.compose.ui.unit.LayoutDirection.Ltr)
        return Rect(place.localPositionOf(self, Offset(from.x.toFloat(), from.y.toFloat())), all)
    }
}

/** Many covers have the shape of a page, so that alone says nothing. Two copies also have nearly the same colors in the same places. */
private fun areAlike(one: ImageBitmap, other: ImageBitmap): Boolean {
    if (one === other) return true
    if (abs(one.width * other.height / (one.height.toFloat() * other.width) - 1) > 0.02f) return false
    val (first, second) = one.asAndroidBitmap() to other.asAndroidBitmap()
    // Nobody can look into one that only the graphics chip has.
    if (first.config == Bitmap.Config.HARDWARE || second.config == Bitmap.Config.HARDWARE) return false
    fun Bitmap.at(x: Int, y: Int) = this[width * x / 7, height * y / 9]
    val apart = (1..6).sumOf { x ->
        (1..8).sumOf { y ->
            val (a, b) = first.at(x, y) to second.at(x, y)
            abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
        }
    }
    return apart < 6 * 8 * 3 * 30
}

/** What is left of a page that goes back into its card. */
private data class Left(val at: Rect) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rectangle(at)
}

internal class PageNode(var growth: Growth, var screen: Any, var part: State<Float>, var ground: Ground, var light: Light) : OwnerNode(), PointerInputModifierNode {
    private var frame: GraphicsLayer? = null
    private var content: GraphicsLayer? = null
    val coordinates: LayoutCoordinates? get() = if (isAttached) requireLayoutCoordinates() else null

    override fun onAttach() {
        growth.pages[screen] = this
        growth.now?.takeIf { it.page == screen }?.let {
            it.part = part
            if (it.card != null) lift()
        }
    }

    override fun onDetach() {
        if (growth.pages[screen] === this) growth.pages -= screen
        super.onDetach()
        frame = null
        content = null
    }

    override fun lift() {
        super.lift()
        ground.isApart = isUp
    }

    override fun lower() {
        super.lower()
        ground.isApart = false
        frame = null
        content = null
    }

    private fun leaves() = growth.now?.takeIf { it.page == screen && it.isBack && growth.part < 1f }

    /** Null as long as all of it is there. */
    fun left(): Shape? {
        val place = coordinates ?: return null
        val move = leaves()?.takeIf { isUp } ?: return null
        val from = move.card?.let { it.placeIn(place) ?: move.at } ?: return null
        // The edge around it is drawn half outside.
        return Left(lerp(from, Rect(Offset.Zero, place.size.toSize()), growth.part.coerceIn(0f, 1f)).inflate(2f))
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass != PointerEventPass.Initial) return
        // It is drawn smaller, but its buttons are where they were.
        if (leaves() != null) return pointerEvent.changes.forEach { it.consume() }
        growth.touch = pointerEvent.changes.firstOrNull()?.position ?: return
        growth.touchedAt = SystemClock.uptimeMillis()
    }

    override fun onCancelPointerInput() = Unit

    override fun ContentDrawScope.draw() {
        ground.size = size
        val move = growth.now?.takeIf { it.page == screen || it.under == screen } ?: return drawContent()
        val card = move.card
        val open = growth.part.coerceIn(0f, 1f)
        val lost = move.lostAt
        if (card != null) return if (move.page == screen && isUp) grow(move, card, open) else drawContent()
        // The new screen isn't there yet, or its card has to be found first.
        if (lost == 0f) return drawContent()
        val gone = 1 - (open / lost).coerceAtMost(1f)
        val turn = if (move.edge == 0) 0.5f else HALF
        if (move.under == screen) return dimmed((gone - turn) / (1 - turn))
        if (move.edge == 0) dimmed(1 - gone / turn) else shrink(gone, move.edge)
    }

    private fun Size.toInt() = IntSize(width.roundToInt(), height.roundToInt())

    private fun ContentDrawScope.kept() = (content ?: layer().also { content = it }).also { it.keep(this) }

    private fun ContentDrawScope.dimmed(alpha: Float) {
        if (alpha >= 1f) return drawContent()
        if (alpha <= 0f) return
        val content = kept()
        content.alpha = alpha
        drawLayer(content)
    }

    /** Away from the finger, with the edge of a card. */
    private fun ContentDrawScope.shrink(gone: Float, edge: Int) {
        if (gone >= HALF) return
        if (gone <= 0f) return drawContent()
        val near = gone / HALF
        val corner = 28.dp.toPx() * near
        val content = kept()
        val frame = frame ?: layer().also { frame = it }
        frame.record(Density(density, fontScale), layoutDirection, size.toInt()) {
            drawLayer(content)
            edge(Rect(Offset.Zero, size), corner, near)
        }
        frame.setRoundRectOutline(Offset.Zero, size, corner)
        frame.clip = true
        frame.alpha = 1 - near
        val small = 1 - 0.1f * gone
        withTransform({ scale(small, small, Offset(if (edge < 0) size.width else 0f, size.height / 2)) }) { drawLayer(frame) }
    }

    private fun DrawScope.edge(at: Rect, corner: Float, part: Float) {
        val line = 1.dp.toPx()
        drawRoundRect(Color.White, at.topLeft + Offset(line / 2, line / 2), Size(at.width - line, at.height - line), CornerRadius((corner - line / 2).coerceAtLeast(0f)), Stroke(line), alpha = edgeOf(light.shade.strong) * part)
    }

    private fun ContentDrawScope.grow(move: Move, card: CardNode, open: Float) {
        val place = requireLayoutCoordinates()
        val page = Rect(Offset.Zero, size)
        val from = card.placeIn(place)?.also { move.at = it } ?: move.at
        val now = lerp(from, page, open)
        val corner = lerp(card.corner.toPx(), 0f, open)
        val old = card.picture(place, from)
        val new = picture(place, page)
        val content = kept()
        val frame = frame ?: layer().also { frame = it }
        frame.record(Density(density, fontScale), layoutDirection, size.toInt()) {
            val own = card.ground ?: if (card.cover) null else move.opened?.shade?.page
            val ground = if (own == null) light.page else lerp(own, light.page, open)
            drawRect(ground)
            if (new?.above != true) pictures(place, from, now, old, new, open, move.isBack, ground)
            content.alpha = ((open - WORDS_GONE) / 0.42f).coerceIn(0f, 1f)
            content.compositingStrategy = CompositingStrategy.ModulateAlpha
            translate(now.center.x - size.width / 2, now.top) { drawLayer(content) }
            if (new?.above == true) pictures(place, from, now, old, new, open, move.isBack, ground)
            card.words?.let {
                it.alpha = (1 - open / WORDS_GONE).coerceAtLeast(0f)
                withTransform({
                    translate(now.left, now.top)
                    (now.width / from.width.coerceAtLeast(1f)).coerceAtMost(1.6f).let { scale(it, it, Offset.Zero) }
                }) { drawLayer(it) }
            }
        }
        frame.setRoundRectOutline(now.topLeft, now.size, corner)
        frame.clip = true
        frame.alpha = 1f
        drawLayer(frame)
        if (corner > 0f && !card.cover) edge(now, corner, 1 - open)
    }

    /** The picture of the card and the one of the page. If it is the same one, both lie exactly on each other all the way. */
    private fun DrawScope.pictures(place: LayoutCoordinates, from: Rect, now: Rect, old: PictureNode?, new: PictureNode?, open: Float, isBack: Boolean, ground: Color) {
        val oldAt = old?.placeIn(place)
        val newAt = new?.placeIn(place)
        val oldAll = old?.whole?.placeIn(place)
        val newAll = new?.whole?.placeIn(place)
        val isSame = oldAll != null && newAll != null && old.whole?.let { new.whole?.isLike(it) } == true
        val all = if (isSame) lerp(oldAll, newAll, open) else null
        val comes = new?.comes?.value ?: 0f
        // One that fills its card gets smaller around what matters in it, and no longer reaches the edges. So the new one lies behind it from the start.
        val isBehind = isSame && oldAt != null && oldAt.width >= from.width - 1
        fun drawOld() {
            if (old == null || oldAt == null) return
            val stays = if (isBehind) 1 - (open / 0.4f).coerceAtMost(1f) else if (isSame) ((1 - open) / 0.4f).coerceAtMost(1f) else 1 - (open / OTHER_PICTURE).coerceAtMost(1f)
            // One that has nothing to go over into stays until that is there.
            val alpha = if (new == null) (if (isBack) stays else 1f) else maxOf(stays, 1 - comes)
            val scale = if (all != null) all.width / oldAll!!.width else now.width / from.width.coerceAtLeast(1f)
            val at = if (all != null) all.topLeft + (oldAt.topLeft - oldAll!!.topLeft) * scale else now.topLeft + (oldAt.topLeft - from.topLeft) * scale
            show(old, scale, at, alpha)
            ends(Rect(at, oldAt.size * scale), now, isLeft = oldAt.left <= from.left + 1, isRight = oldAt.right >= from.right - 1, isBelow = oldAt.bottom >= from.bottom - 1, ground, if (isBehind) alpha * (1 - comes) else alpha)
        }
        fun drawNew() {
            if (new == null || newAt == null) return
            val alpha = comes * (open / if (isBehind) 0.08f else if (isSame) 0.4f else OTHER_PICTURE).coerceAtMost(1f)
            val scale = if (all != null) all.width / newAll!!.width else now.width / size.width
            val at = if (all != null) all.topLeft + (newAt.topLeft - newAll!!.topLeft) * scale else now.topLeft + newAt.topLeft * scale
            // It ends in the color of its page, and that goes on below it. The one of the card may be higher.
            val end = at.y + newAt.height * scale
            // Beside it as well, where the page has it only in one of its columns.
            if (!new.above && newAt.width < size.width - 1) clipRect(at.x + 1, at.y, at.x + newAt.width * scale - 1, end - 1, ClipOp.Difference) { drawRect(light.page, now.topLeft, now.size, alpha) }
            else if (!new.above && end < now.bottom) drawRect(light.page, Offset(now.left, end - 1), Size(now.width, now.bottom - end + 1), alpha)
            show(new, scale, at, alpha)
            ends(Rect(at, newAt.size * scale), now, isLeft = newAt.left <= 1, isRight = newAt.right >= size.width - 1, isBelow = false, ground, (3 * alpha).coerceAtMost(1f))
        }
        if (isBehind) drawNew()
        drawOld()
        if (!isBehind) drawNew()
    }

    /** A picture that reaches an edge at rest can end before it on the way. There it melts, and less so the nearer it gets, so that nothing jumps at the end. */
    private fun DrawScope.ends(picture: Rect, now: Rect, isLeft: Boolean, isRight: Boolean, isBelow: Boolean, ground: Color, alpha: Float) {
        fun part(gap: Float, all: Float) = if (gap > 1) minOf(3 * gap, 0.4f * all) else 0f
        if (isLeft) part(picture.left - now.left, picture.width).let { if (it > 0f) melt(Brush.horizontalGradient(*BLACK_MELT, startX = picture.left, endX = picture.left + it), ground, Offset(picture.left - 1, picture.top), Size(it + 1, picture.height), alpha) }
        if (isRight) part(now.right - picture.right, picture.width).let { if (it > 0f) melt(Brush.horizontalGradient(*BLACK_MELT, startX = picture.right, endX = picture.right - it), ground, Offset(picture.right - it, picture.top), Size(it + 1, picture.height), alpha) }
        if (isBelow) part(now.bottom - picture.bottom, picture.height).let { if (it > 0f) melt(Brush.verticalGradient(*BLACK_MELT, startY = picture.bottom, endY = picture.bottom - it), ground, Offset(picture.left, picture.bottom - it), Size(picture.width, it + 1), alpha) }
    }

    private fun DrawScope.show(picture: PictureNode, scale: Float, at: Offset, alpha: Float) {
        val layer = picture.layer ?: return
        layer.alpha = alpha.coerceIn(0f, 1f)
        withTransform({
            translate(at.x, at.y)
            scale(scale, scale, Offset.Zero)
        }) { drawLayer(layer) }
    }
}

private data class PageElement(val growth: Growth, val screen: Any, val part: State<Float>, val ground: Ground, val light: Light) : ModifierNodeElement<PageNode>() {
    override fun create() = PageNode(growth, screen, part, ground, light)
    override fun update(node: PageNode) {
        node.growth = growth
        node.screen = screen
        node.part = part
        node.ground = ground
        node.light = light
    }
}

private data class CardElement(val name: String, val corner: Dp, val ground: Color?, val cover: Boolean, val comic: ComicLight?) : ModifierNodeElement<CardNode>() {
    override fun create() = CardNode(name, corner, ground, cover, comic)
    override fun update(node: CardNode) {
        node.name = name
        node.corner = corner
        node.ground = ground
        node.cover = cover
        node.comic = comic
    }
}

private data class PictureElement(val above: Boolean) : ModifierNodeElement<PictureNode>() {
    override fun create() = PictureNode(above)
    override fun update(node: PictureNode) {
        node.above = above
    }
}

private data class WholeElement(val picture: ImageBitmap, val alignment: Alignment, val scale: ContentScale) : ModifierNodeElement<WholeNode>() {
    override fun create() = WholeNode(picture, alignment, scale)
    override fun update(node: WholeNode) {
        node.picture = picture
        node.alignment = alignment
        node.scale = scale
    }
}
