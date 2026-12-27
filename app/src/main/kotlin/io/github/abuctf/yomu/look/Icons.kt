package io.github.abuctf.yomu.look

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Drawn for Yomu: 24 by 24, lines of 1.9 with round ends. */
object Icons {
    val back = lines("M20 12H5M11 5.5 4.5 12l6.5 6.5", mirrored = true)
    val more = lines("M12 5.5v.01M12 12v.01M12 18.5v.01", width = 3f)
    val sort = lines("M8 5v14M4.5 15.5 8 19l3.500-3.500M16 19V5M12.500 8.500 16 5l3.500 3.500")
    val sliders = lines("M4 7h9M18 7h2M4 17h3M12 17h8" + ring(15.5f, 7f, 2.4f) + ring(9.5f, 17f, 2.4f))
    val left = lines("m14.500 6-6 6 6 6")
    val right = lines("m9.500 6 6 6-6 6")
    val up = lines("m6 14.500 6-6 6 6")
    val down = lines("m6 9.500 6 6 6-6")
    val again = lines("M19 12a7 7 0 1 1-2.200-5.100M19 4.500V8h-3.500")
    val chapters = lines("M9 6h11M9 12h11M9 18h11M4.500 6v.01M4.500 12v.01M4.500 18v.01")
    val book = lines("M12 6v13M12 6C9.500 4.500 6.500 4.500 4 5.500v13c2.500-1 5.500-1 8 .5 2.500-1.500 5.500-1.500 8-.5v-13c-2.500-1-5.500-1-8 .5Z")
    val strip = lines("M8 3v18M16 3v18M8 8.500h8M8 15.500h8")
    val light = lines("M12 3v2M12 19v2M3 12h2M19 12h2M5.600 5.600 7 7M17 17l1.400 1.400M18.400 5.600 17 7M7 17l-1.400 1.400" + ring(12f, 12f, 3.8f))
    val roll = lines("M12 4v12M7 11.500l5 5 5-5M7 20.500h1.500M11.250 20.500h1.500M15.500 20.500h1.500")
    val add = lines("M12 5v14M5 12h14")
    val minus = lines("M5 12h14")
    val folder = lines("M3.500 6.500h6l2 2.500h9v10h-17Z")
    val file = lines("M6 20.500V3.500h8l4.500 4.500v12.500ZM14 3.500V8h4.500")
    val close = lines("M6 6l12 12M18 6 6 18")
    val download = lines("M12 4v11M7 10.500 12 15.500l5-5M5 20h14")
    val search = lines("m16 16 4.500 4.500" + ring(11f, 11f, 6.5f))
    val compass = lines("M15.500 8.500 13.300 13.300 8.500 15.500 10.700 10.700Z" + ring(12f, 12f, 8.500f))
    val shelf = lines("M5 4v16M9.500 4v16M14 4.600l5 14.900")
    val pause = lines("M8.500 5.500v13M15.500 5.500v13", width = 2.6f)
    val stop = filled("M7.500 7.500h9v9h-9Z")
    val clock = lines("M12 7.500V12l3 2" + ring(12f, 12f, 8f))
    val history = lines("M5.200 8.200A8 8 0 1 1 4 12M4.500 4v4.500H9M12 7.500V12l3 2")
    val server = lines(box(4.5f) + box(13.5f) + "M8 7.500v.01M8 16.500v.01")
    val bell = lines("M6 16.500V11a6 6 0 0 1 12 0v5.500l1.500 1.500h-15ZM10 20.500h4")
    val bin = lines("M4.500 7h15M9.500 7V4.500h5V7M6.500 7l1 13h9l1-13M10.300 11v5M13.700 11v5")
    val grip = lines("M5 9h14M5 15h14")
    val offline = lines("M3 9.200A14 14 0 0 1 9 5.900M21 9.200a14 14 0 0 0-7.600-3.700M6.500 13a9 9 0 0 1 3.600-2.100M17.500 13a9 9 0 0 0-2-1.400M12 18.500v.01M4 3.500l16 17")
    val wifi = lines("M3.200 9.700a12.500 12.500 0 0 1 17.600 0M6.700 13.300a7.500 7.500 0 0 1 10.600 0M12 17.800v.01")
    val link = lines("M10 5H5.500v13.500H19V14M13.500 5H19v5.500M19 5l-8.500 8.500")
    val share = lines("M8.300 10.800l7.300-4M8.300 13.200l7.300 4" + ring(6f, 12f, 2.500f) + ring(18f, 5.500f, 2.500f) + ring(18f, 18.500f, 2.500f))
    val check = lines("m5.500 12.500 4.300 4.300L18.500 8")
    val choose = lines("M8.300 12.300l2.600 2.600 4.900-5.300" + ring(12f, 12f, 8f))
    val ahead = lines("M5.500 6l6 6-6 6M12.500 6l6 6-6 6", mirrored = true)
    val markRead = lines("M4.500 6h15M4.500 12h8M4.500 18h4.500M13.500 16.800l2.600 2.600 4.900-5.400", mirrored = true)
    val lists = lines("M4.500 6.500h12M4.500 11.500h12M4.500 16.500h6M17 13.500v6M14 16.500h6", mirrored = true)
    val pen = lines("M4.500 19.500l1-4L16 5l3 3L8.500 18.500ZM13.500 7.500l3 3")
    val mark = lines("M6.500 4h11v16l-5.500-4.300L6.500 20Z")
    val takeOut = lines("M5 4v16M9.500 4v16M14.500 12h6.500", mirrored = true)
    val gear = lines("M9.99 5.61 10.35 3.1h3.3L14.01 5.61 15.09 6.06 17.13 4.54 19.46 6.87 17.94 8.91 18.39 9.99 20.9 10.35v3.3L18.39 14.01 17.94 15.09 19.46 17.13 17.13 19.46 15.09 17.94 14.01 18.39 13.65 20.9h-3.3L9.99 18.39 8.91 17.94 6.87 19.46 4.54 17.13 6.06 15.09 5.61 14.01 3.1 13.65v-3.3L5.61 9.99 6.06 8.91 4.54 6.87 6.87 4.54 8.91 6.06Z" + ring(12f, 12f, 2.8f))
    val play = filled("M8 5.200 18.600 12 8 18.800Z")

    /** The chapter before this one, and the one after it. */
    val previous = filled("M18.300 5.600 9.300 12 18.300 18.400ZM5.700 5.500v13")
    val next = filled("M5.700 5.600 14.700 12 5.700 18.400ZM18.300 5.500v13")

    private fun ring(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    /** One of the two halves of a server, 16 wide and 6 high. */
    private fun box(y: Float) = "M5.500 ${y}h13a1.500 1.500 0 0 1 1.500 1.500v3a1.500 1.500 0 0 1-1.500 1.500h-13a1.500 1.500 0 0 1-1.500-1.500v-3a1.500 1.500 0 0 1 1.500-1.500Z"

    private fun lines(path: String, width: Float = 1.9f, mirrored: Boolean = false): ImageVector =
        ImageVector.Builder("line", 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.White),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()

    private fun filled(path: String): ImageVector =
        ImageVector.Builder("shape", 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(path),
            fill = SolidColor(Color.White),
            // So that it is as heavy as the others, and as round.
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
}

/** [description] is what a screen reader says. Leave it out where the text next to the icon already says it. */
@Composable
fun Icon(icon: ImageVector, description: String? = null, color: Color = light.text, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    Image(icon, description, modifier.size(size), colorFilter = ColorFilter.tint(color))
}

/** Moves a sign so that its ink begins or ends at the edge, by what is empty beside it. What can be tapped stays where it is. */
fun Modifier.ink(start: Dp = 0.dp, end: Dp = 0.dp): Modifier = offset(x = end - start)
