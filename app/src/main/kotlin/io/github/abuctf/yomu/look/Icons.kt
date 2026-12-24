package io.github.abuctf.yomu.look

import androidx.compose.foundation.Image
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
    val chapters = lines("M9 6h11M9 12h11M9 18h11M4.500 6v.01M4.500 12v.01M4.500 18v.01")
    val book = lines("M12 6v13M12 6C9.500 4.500 6.500 4.500 4 5.500v13c2.500-1 5.500-1 8 .5 2.500-1.500 5.500-1.500 8-.5v-13c-2.500-1-5.500-1-8 .5Z")
    val strip = lines("M8 3v18M16 3v18M8 8.500h8M8 15.500h8")
    val light = lines("M12 3v2M12 19v2M3 12h2M19 12h2M5.600 5.600 7 7M17 17l1.400 1.400M18.400 5.600 17 7M7 17l-1.400 1.400" + ring(12f, 12f, 3.8f))
    val add = lines("M12 5v14M5 12h14")
    val folder = lines("M3.500 18V6.500A1.500 1.500 0 0 1 5 5h4.200l2.300 2.500H19A1.500 1.500 0 0 1 20.500 9v9a1.500 1.500 0 0 1-1.500 1.500H5A1.500 1.500 0 0 1 3.500 18Z")
    val file = lines("M6 20.500V3.500h8l4.500 4.500v12.500ZM14 3.500V8h4.500")
    val close = lines("M6 6l12 12M18 6 6 18")
    val download = lines("M12 4v11M7 10.500 12 15.500l5-5M5 20h14")
    val search = lines("m20 20-4.500-4.500" + ring(10.5f, 10.5f, 6.5f))
    val shelf = lines("M5 4.500v15M9.500 4.500v15M14 5l5 14.200")
    val pause = lines("M9 6v12M15 6v12", width = 3f)
    val clock = lines("M12 7.500V12l3 2" + ring(12f, 12f, 8.5f))
    val server = lines("M5 4.500h14v6.500H5ZM5 13h14v6.500H5ZM8.500 7.750v.01M8.500 16.250v.01")
    val bell = lines("M6.500 16.500V11a5.500 5.500 0 0 1 11 0v5.500l1.500 1.500H5ZM10.300 20.500h3.400")
    val bin = lines("M4.500 6.500h15M9 6.500V4.500h6v2M6.500 6.500l.9 13h9.200l.9-13M10.200 10.500v5.500M13.800 10.500v5.500")
    val grip = lines("M5 9.500h14M5 14.500h14")
    val offline = lines("M4 4l16 16M8.500 15.200a5 5 0 0 1 5.200-1.200M5.500 12a9.500 9.500 0 0 1 4-2.300M2.800 8.700A14 14 0 0 1 7 6M12 5a14 14 0 0 1 9.200 3.700M15.200 10.200a9.500 9.500 0 0 1 3.300 1.800M12 18.800v.01")
    val link = lines("M10 5H5.500v13.500H19V14M13.500 5H19v5.500M19 5l-8.500 8.500")
    val check = lines("m5 12.500 4.500 4.500L19 7.500")
    val play = filled("M8 5.200 18.600 12 8 18.800Z")

    private fun ring(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"

    private fun lines(path: String, width: Float = 1.9f, mirrored: Boolean = false): ImageVector =
        ImageVector.Builder("line", 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.White),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()

    private fun filled(path: String): ImageVector =
        ImageVector.Builder("shape", 24.dp, 24.dp, 24f, 24f).addPath(pathData = addPathNodes(path), fill = SolidColor(Color.White)).build()
}

/** [description] is what a screen reader says. Leave it out where the text next to the icon already says it. */
@Composable
fun Icon(icon: ImageVector, description: String? = null, color: Color = ink.ink, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    Image(icon, description, modifier.size(size), colorFilter = ColorFilter.tint(color))
}
