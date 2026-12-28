package io.github.abuctf.yomu.look

import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.abuctf.yomu.R
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/** One font has all of these letters, from thin to black and from narrow to wide. */
private data class Cut(val weight: Int, val width: Float)

private val families = ConcurrentHashMap<Cut, FontFamily>()
private val cuts = ConcurrentHashMap<FontFamily, Cut>()

private fun archivo(cut: Cut): FontFamily = families.getOrPut(cut) {
    FontFamily(Font(R.font.archivo, FontWeight(cut.weight), variationSettings = FontVariation.Settings(FontVariation.weight(cut.weight), FontVariation.width(cut.width)))).also { cuts[it] = cut }
}

private fun style(size: Int, line: Int, weight: Int, width: Float = 100f): TextStyle = TextStyle(
    fontFamily = archivo(Cut(weight, width)),
    fontWeight = FontWeight(weight),
    // The phone would make them bold by smearing them. See [now].
    fontSynthesis = FontSynthesis.None,
    fontSize = size.sp,
    // A part of the size: the phone makes small text larger by more than large text, and lines have to follow it.
    lineHeight = (line / size.toFloat()).em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

@Immutable
object Type {
    /** Names of comics, headlines and large numbers. [BigText] gives it its size. */
    val big = style(72, 61, 800, 62f)

    /** The one number that a sheet is about. The second is for four digits. */
    val count = style(112, 88, 800, 62f)
    val countSmall = style(88, 70, 800, 62f)

    /** Names on cards. */
    val card = style(26, 24, 800, 62f)

    /** Where a picture would be, the number of the chapter. */
    val number = style(32, 32, 800, 62f)

    /** In the picture of a series. */
    val tile = style(17, 20, 740, 62f)

    /** Parts of a screen, and the title of a sheet or of a quiet screen. */
    val section = style(26, 28, 740, 68f)

    /** In rows and under covers. The second is for three covers side by side. */
    val name = style(17, 20, 640, 80f)
    val nameSmall = style(15, 18, 640, 80f)
    val strong = style(16, 24, 600)
    val body = style(16, 24, 400)
    val small = style(14, 20, 420)
    val chip = style(14, 20, 600)
    val tiny = style(12, 16, 560)
    val tabOn = style(12, 16, 700)
}

/** All corners of the app. */
@Immutable
object Shapes {
    /** Whatever can be pressed. */
    val round = CircleShape
    val card = RoundedCornerShape(20.dp)

    /** For cards that are lower than 70. */
    val lowCard = RoundedCornerShape(17.dp)
    val cover = RoundedCornerShape(12.dp)
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}

/** The same style, but it only follows a larger text size on the phone up to [most] times. For what is large already. */
@Composable
fun TextStyle.upTo(most: Float): TextStyle = with(LocalDensity.current) {
    val size = (fontSize.value * most).dp
    if (fontSize.toDp() <= size) this@upTo else copy(fontSize = size.toSp())
}

/** How high one line is. */
@Composable
fun TextStyle.lineHeight(): Dp = with(LocalDensity.current) { fontSize.toDp() * lineHeight.value }

/** For a number that changes while somebody looks at it: all digits are as wide as each other, so nothing around them shakes. */
fun TextStyle.counting(): TextStyle = copy(fontFeatureSettings = "tnum")

/** With large text, or on a phone on its side, only the button stays at the lower end of a sheet, and what it costs scrolls with the rest. On a low phone that begins earlier. */
@Composable
@ReadOnlyComposable
internal fun costStays(): Boolean = LocalWindowInfo.current.containerDpSize.height >= when (textRoom) {
    TextRoom.USUAL -> 480.dp
    TextRoom.LARGE -> 700.dp
    TextRoom.HUGE -> Dp.Infinity
}

/** How much room text needs on this phone. From 130% on pictures get smaller, and from 180% on they give way. */
enum class TextRoom { USUAL, LARGE, HUGE }
val textRoom: TextRoom @Composable @ReadOnlyComposable get() = LocalDensity.current.fontScale.let { if (it >= 1.8f) TextRoom.HUGE else if (it >= 1.3f) TextRoom.LARGE else TextRoom.USUAL }

/** As this phone shows it: with Android's bold text in a real heavier weight, and a little closer together when the text is large. */
@Composable
@ReadOnlyComposable
internal fun TextStyle.now(): TextStyle {
    val cut = cuts[fontFamily ?: return this] ?: return this
    val by = if (Build.VERSION.SDK_INT >= 31) LocalConfiguration.current.fontWeightAdjustment.takeIf { it != Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED } ?: 0 else 0
    val weight = (cut.weight + by).coerceIn(100, 900)
    val isClose = cut.width == 100f && lineHeight.isEm && lineHeight.value > 1.35f && textRoom != TextRoom.USUAL
    if (weight == cut.weight && !isClose) return this
    return copy(fontFamily = archivo(cut.copy(weight = weight)), fontWeight = FontWeight(weight), lineHeight = if (isClose) 1.35.em else lineHeight)
}

/** If one letter isn't Latin, the phone's own font has to draw all of a name, or it would be a patchwork. */
internal fun TextStyle.forName(text: String): TextStyle {
    val cut = cuts[fontFamily ?: return this]
    if (cut == null || cut.width == 100f || text.isLatin()) return this
    return copy(fontFamily = FontFamily.Default, fontWeight = FontWeight(minOf(700, cut.weight)), lineHeight = 1.25.em, localeList = text.language())
}

/** Without it a phone draws Japanese with the Chinese form of its letters, and breaks Korean in the middle of a word. */
internal fun String.language(): LocaleList? = when {
    codePoints().anyMatch { Character.UnicodeScript.of(it).let { script -> script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA } } -> LocaleList("ja")
    codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HANGUL } -> LocaleList("ko")
    else -> null
}

private val UNITS = Regex("(?<=\\d) (?=(KB|MB|GB|h|min|%|s|chapters?|pages?|files?|comics?|titles?|unread|new|seconds?|minutes?|hours?|days?)\\b)|(?<=\\d h) (?=\\d)|(?<=\\bso) (?=\\d+ stays?\\b)|(?<=\\d) (?=stays?\\b)|(?<=\\d stays?) (?=ready)|(?<=\\b[Cc]hapter|\\b[Pp]age|\\b[Vv]olume) (?=\\d)|(?<=\\d) (?=(of|to) \\d)|(?<=\\d (of|to)) (?=\\d)|(?<=\\d pages?) (?=(read|here)\\b)|(?<=\\d%) (?=read\\b)|(?<=\\d is) (?=next\\b)|(?<=\\bnext) (?=\\d)|(?<=\\b(this|the)) (?=phone\\b)|(?<=\\S) (?=[-–—] )")

/** What belongs together stays on one line: "38 GB", "1 h 36 min", "chapter 13", "1 of 3", "13 to 20", "so 35 stay ready". A dash never begins a line. */
internal fun String.withUnits(): String = replace(UNITS, "\u00A0").inParts()

/** The same for a sentence, and there a short last word isn't left alone. In a name on a narrow card the last two words together could be wider than the card. */
internal fun String.together(): String {
    val joined = withUnits()
    val last = joined.lastIndexOf(' ')
    return if (last > 24 && joined.length - last <= 11) joined.replaceRange(last, last + 1, "\u00A0") else joined
}

/** A word as long as "MiniFantasyTheater" goes on in a new line where one of its parts begins, and not in the middle of one. */
internal fun String.inParts(): String = if (length < 10) this else replace(LONG_WORD) { word -> word.value.replace(PART, "$MAY_BREAK") }

private val LONG_WORD = Regex("[\\p{L}\\p{N}]{10,}")
private val PART = Regex("(?<=\\p{Ll})(?=\\p{Lu})")

/** Lines about as long as each other, for a few words that stand in the middle. */
val TextStyle.even: TextStyle get() = copy(lineBreak = LineBreak.Heading)

/** The narrow letters stand close, so the space between two words has to be a little wider. A name can also go on in a new line after "&". */
internal fun spaced(text: String, by: Float): AnnotatedString = buildAnnotatedString {
    var word = 0
    for ((i, letter) in text.withIndex()) {
        val isSpace = letter == ' ' || letter == '\u00A0'
        if (isSpace) word = i + 1
        if (isSpace) pushStyle(SpanStyle(letterSpacing = by.em))
        append(letter)
        if (isSpace) pop()
        val next = text.getOrNull(i + 1) ?: continue
        val isLong = text.indexOf(' ', i).let { if (it < 0) text.length else it } - word >= 10
        if (letter == '&' && next.isLetterOrDigit() || isLong && (letter == '/' || letter.isLowerCase() && next.isUpperCase())) append(MAY_BREAK)
    }
}

/** A line can end here. It is never read aloud. */
private const val MAY_BREAK = '\u200B'

/** Archivo only has the letters of Latin scripts. For all others the phone's own font is the better one, a little smaller. */
internal fun String.isLatin() = codePoints().allMatch { !Character.isLetter(it) || Character.UnicodeScript.of(it) in LATIN }
private val LATIN = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED)

/** Japanese, Chinese, Thai, Lao, Khmer and Burmese. A space there is only between two parts of a name, and not between its words. */
private fun String.isUnspaced() = codePoints().anyMatch { Character.UnicodeScript.of(it) in UNSPACED }
private val UNSPACED = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR,
)

/** The steps in which the name of a comic gets smaller until it fits. */
val NAME_SIZES = listOf(72, 56, 46, 36, 30)
private val OTHER_SIZES = listOf(38, 34, 28)

/**
 * Something very large, in the first of these [sizes] in which it needs no more than two lines, or four in the last two. A
 * word only breaks in the smallest one. If all of it fits on one line in [oneLine], it stays at that. With [lines] it may have so many in every size.
 */
@Composable
fun BigText(
    text: String, modifier: Modifier = Modifier, sizes: List<Int> = NAME_SIZES, oneLine: Int? = null, line: Float = 0.85f, align: TextAlign = TextAlign.Center,
    color: Color = light.text, isHeading: Boolean = true, lines: Int? = null,
) {
    val measurer = rememberTextMeasurer()
    val base = Type.big.now()
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    Layout(
        {},
        modifier
            .semantics {
                this.text = AnnotatedString(text)
                if (isHeading) heading()
            }
            .drawBehind { laid?.let { drawText(it, color, Offset(if (align == TextAlign.Center) (size.width - it.size.width) / 2 else 0f, 0f)) } },
    ) { _, room ->
        val result = fit(measurer, base, text, sizes, oneLine, line, align, room.maxWidth, lines = lines)
        laid = result
        val width = if (align == TextAlign.Center && room.hasBoundedWidth) room.maxWidth else result.size.width
        layout(room.constrainWidth(width), room.constrainHeight(result.size.height)) {}
    }
}

/** As large as it fits into its place, in one of these [sizes], on as many lines as that takes. The lamp can only be read in large letters, so [small] ones can have another color. */
@Composable
fun FittedText(text: String, modifier: Modifier, sizes: List<Int>, color: Color = light.text, small: Color = color) {
    val measurer = rememberTextMeasurer()
    val base = Type.big.now()
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    Layout({}, modifier.semantics { this.text = AnnotatedString(text) }.drawBehind { laid?.let { drawText(it, if (it.layoutInput.style.fontSize.toPx() < 22.dp.toPx()) small else color) } }) { _, room ->
        laid = fit(measurer, base, text, sizes, null, 0.92f, TextAlign.Start, room.maxWidth, room.maxHeight)
        layout(room.maxWidth, room.maxHeight) {}
    }
}

/** What a name on a card may shrink to, and no further. */
private val CARD_STEPS = listOf(40, 36, 32, 30, 28, 26, 24, 22, 20, 18)

/**
 * The name on a card: in the size of its [style], or in the first smaller one in which no word breaks and nothing is cut off. Only a name that
 * is too long even then ends with "…". With large text on the phone it grows a little, as a [Heading] does.
 */
@Composable
fun CardName(name: String, style: TextStyle, modifier: Modifier = Modifier, lines: Int = 3, color: Color = light.text) {
    val measurer = rememberTextMeasurer()
    val base = style.now().forName(name).copy(lineBreak = LineBreak.Heading)
    val words = remember(name) { spaced(name.withUnits(), 0.08f) }
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    Layout({}, modifier.semantics { text = AnnotatedString(name) }.drawBehind { laid?.let { drawText(it, color) } }) { _, room ->
        fun lay(size: Float) = measurer.measure(words, base.copy(fontSize = (size * minOf(fontScale, 1.2f)).dp.toSp()), TextOverflow.Ellipsis, maxLines = lines, constraints = Constraints(maxWidth = room.maxWidth))
        // Such languages have no spaces between their words, and a line can end without one.
        val hasWords = name.isLatin() || ' ' in name && !name.isUnspaced()
        val first = style.fontSize.value
        val steps = listOf(first) + CARD_STEPS.map { it.toFloat() }.filter { it < first }
        val result = steps.asSequence().map(::lay).firstOrNull { !it.hasVisualOverflow && (it.keepsWords() || !hasWords) } ?: lay(steps.last())
        laid = result
        layout(room.constrainWidth(result.size.width), room.constrainHeight(result.size.height)) {}
    }
}

/** Whether each line ends where a word does, or where one may go on in a new line. The "'" of "Wolf's" is no such place. */
private fun TextLayoutResult.keepsWords() = (1 until lineCount).all { layoutInput.text[getLineStart(it) - 1].let { end -> end.isWhitespace() || end == MAY_BREAK || end in "-–—/、・。" } }

/** "Page 2" and "is missing", and not "Page 2 is" and "missing". */
private val LAST_TWO = Regex("(?<=\\b(is|are)) (?=\\p{L}+$)")

internal fun Density.fit(measurer: TextMeasurer, big: TextStyle, text: String, sizes: List<Int>, oneLine: Int?, line: Float, align: TextAlign, width: Int, height: Int = Int.MAX_VALUE, lines: Int? = null): TextLayoutResult {
    val isLatin = text.isLatin()
    val drawn = if (isLatin) sizes else OTHER_SIZES.filter { it <= sizes.first() }.ifEmpty { listOf(sizes.last()) }
    // A long word on a small card, such as "Adventurous", is better a bit smaller than in two pieces.
    val steps = drawn + listOf(24, 21, 18, 16, 14).filter { it < drawn.last() }
    val base = if (isLatin) big else big.copy(fontFamily = FontFamily.Default, fontWeight = FontWeight(700), localeList = text.language())
    val words = if (isLatin) spaced(text.replace(LAST_TWO, "\u00A0"), 0.06f) else AnnotatedString(text)
    // What is this large already hardly grows with the text of the phone.
    fun size(step: Float) = (step * minOf(fontScale, 1.08f)).dp.toSp()
    // As a part of the size: larger text grows less the larger it is already, so two sizes in sp don't keep their distance.
    fun height(line: Float) = if (isLatin) line else 1.25f
    fun laid(step: Int, lines: Int, line: Float) = measurer.measure(
        words, base.copy(fontSize = size(step.toFloat()), lineHeight = height(line).em, textAlign = align, lineBreak = if (align == TextAlign.Center) LineBreak.Heading else LineBreak.Simple),
        TextOverflow.Ellipsis, maxLines = lines, constraints = Constraints(maxWidth = width),
    )
    fun most(i: Int) = if (height < Int.MAX_VALUE) (height / (size(steps[i].toFloat()).toPx() * height(line))).toInt().coerceAtLeast(1) else lines ?: if (i >= drawn.size - 2) 4 else 2
    if (oneLine != null && isLatin) laid(oneLine, 2, line).let { if (it.lineCount == 1) return it }
    val at = steps.indices.firstOrNull { i -> laid(steps[i], most(i), line).let { !it.hasVisualOverflow && it.keepsWords() } } ?: drawn.lastIndex
    val tight = laid(steps[at], most(at), line)
    if (!isLatin || !tight.touches(line)) return tight
    return LOOSER.asSequence().filter { it > line }.map { it to laid(steps[at], most(at), it) }.firstOrNull { (loose, it) -> !it.touches(loose) && it.size.height <= height }?.second ?: tight
}

private val LOOSER = listOf(0.9f, 0.96f, 1.04f, 1.19f)

/** Whether a letter that hangs down stands right over one that reaches up, so that the two would meet at this [height] of a line. */
private fun TextLayoutResult.touches(height: Float): Boolean {
    val words = layoutInput.text
    for (line in 0 until lineCount - 1) {
        val above = (getLineStart(line) until getLineEnd(line, visibleEnd = true)).filter { words[it].hangs() > 0f }.map { words[it].hangs() to getBoundingBox(it) }
        if (above.isEmpty()) continue
        for (i in getLineStart(line + 1) until getLineEnd(line + 1, visibleEnd = true)) {
            val (stands, box) = words[i].stands() to getBoundingBox(i)
            // The box of a letter is a little wider than what is drawn of it.
            val margin = 0.06f * layoutInput.density.run { layoutInput.style.fontSize.toPx() }
            if (above.any { (hangs, it) -> hangs + stands + 0.018f > height && minOf(it.right, box.right) - maxOf(it.left, box.left) > margin }) return true
        }
    }
    return false
}

/** How far a letter goes below the line, as a part of its size. */
private fun Char.hangs() = when (this) {
    'g', 'j', 'y', 'ç' -> 0.2f
    'p', 'q' -> 0.19f
    ',', ';' -> 0.18f
    '(', ')', '[', ']' -> 0.16f
    'Q' -> 0.13f
    else -> 0f
}

/** How far it goes up. */
private fun Char.stands(): Float {
    val plain = Normalizer.normalize(toString(), Normalizer.Form.NFD)
    val marks = plain.length - 1
    return when (val letter = plain[0]) {
        in "bdfhijkl" -> 0.73f
        't' -> 0.69f
        '(', ')', '[', ']' -> 0.74f
        'g' -> if (marks > 0) 0.74f else 0.62f
        in 'a'..'z' -> if (marks > 0) 0.74f else 0.54f
        ' ', '\u00A0', MAY_BREAK, '.', ',', '-' -> 0f
        else -> if (letter.isUpperCase() && marks > 0) (if (marks > 1) 1.05f else 0.92f) else 0.7f
    }
}

private val SENTENCES = Regex("(?<=[.?!]) (?=[\\p{Lu}\\d“])")

/**
 * A few words in the middle. In up to three lines each has whole sentences, as many as fit, and otherwise all lines are about as
 * long as each other. [spoken] is what is read aloud, if the words that are drawn hold something more. With [apart] every sentence
 * begins on a new line as soon as one of them is too long for one.
 */
@Composable
fun Middle(words: AnnotatedString, style: TextStyle, color: Color, modifier: Modifier = Modifier, spoken: AnnotatedString = words, apart: Boolean = false) {
    val measurer = rememberTextMeasurer()
    val now = style.now().copy(textAlign = TextAlign.Center, lineBreak = LineBreak.Heading)
    val most = if (LocalWindowInfo.current.containerDpSize.width >= 600.dp) 400.dp else 296.dp
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    Layout({}, modifier.semantics { text = spoken }.drawBehind { laid?.let { drawText(it, color, Offset((size.width - it.size.width) / 2, 0f)) } }) { _, room ->
        val few = minOf(room.maxWidth, (most * maxOf(1f, fontScale)).roundToPx())
        fun lay(words: AnnotatedString, width: Int) = measurer.measure(words, now, constraints = Constraints(maxWidth = width))
        val result = bySentence(words, few) { lay(it, Constraints.Infinity).size.width }?.let { lay(it, few) }
            ?: (if (apart) words.apart() else words).let { all -> lay(all, few).let { if (it.lineCount <= 3) it else lay(all, room.maxWidth) } }
        laid = result
        layout(room.constrainWidth(if (room.hasBoundedWidth) maxOf(room.minWidth, result.size.width) else result.size.width), room.constrainHeight(result.size.height)) {}
    }
}

private fun AnnotatedString.apart() = buildAnnotatedString {
    var from = 0
    for (gap in SENTENCES.findAll(this@apart.text)) {
        append(this@apart.subSequence(from, gap.range.first))
        append('\n')
        from = gap.range.last + 1
    }
    append(this@apart.subSequence(from, this@apart.length))
}

/** With a new line wherever the next sentence doesn't fit anymore. Null if one of them alone is too long for a line, or if it takes more than three. */
internal fun bySentence(words: AnnotatedString, width: Int, wide: (AnnotatedString) -> Int): AnnotatedString? {
    val sentences = ArrayList<IntRange>()
    var from = 0
    for (gap in SENTENCES.findAll(words.text).map { it.range.first } + words.length) {
        sentences += from until gap
        from = gap + 1
    }
    if (sentences.size < 2 && '\n' !in words) return null
    val lines = ArrayList<IntRange>()
    for (one in sentences) {
        val longer = lines.lastOrNull()?.let { it.first..one.last }
        if (longer != null && wide(words.subSequence(longer.first, longer.last + 1)) <= width) lines[lines.lastIndex] = longer
        else if (wide(words.subSequence(one.first, one.last + 1)) <= width) lines += one
        else return null
    }
    if (lines.sumOf { line -> 1 + words.subSequence(line.first, line.last + 1).count { it == '\n' } } > 3) return null
    return buildAnnotatedString {
        lines.forEachIndexed { i, line ->
            if (i > 0) append('\n')
            append(words.subSequence(line.first, line.last + 1))
        }
    }
}
