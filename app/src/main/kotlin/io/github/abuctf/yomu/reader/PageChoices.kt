package io.github.abuctf.yomu.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.library.withLicenseInOnePiece
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The small picture of what goes out, or that there is none to be had. */
private class Small(val picture: ImageBitmap?)

/** What somebody can do with the page that they hold: all of it or what they see of it, into their photos or to somebody else. [onOut] gets how to make that picture, which takes a moment. */
@Composable
internal fun PageChoices(around: Around, picked: Picked, onOut: (toOthers: Boolean, make: () -> Taken?) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val light = light
    val mayCut = around.mayCrop && picked.hasMore
    // A page of a strip ends anywhere, so whoever holds one mostly means what they see.
    var isWhole by remember(picked) { mutableStateOf(!mayCut || !picked.isCut) }
    val pages = remember(picked) { PageReader(picked, { around.saidOf(picked, it) }, Ink(light.page.toArgb(), light.text.toArgb(), light.soft.toArgb())) { context.resources.getFont(R.font.archivo) } }
    val small by produceState<Small?>(null, pages, isWhole) { value = Small(withContext(Dispatchers.IO) { orNothing { pages.small(isWhole, with(density) { 240.dp.roundToPx() }) }?.asImageBitmap() }) }
    val credit by produceState<String?>(null, pages, isWhole) {
        value = withContext(Dispatchers.IO) {
            around.saidOf(picked, isWhole).credit?.rights?.withLicenseInOnePiece()?.let { if (!isWhole || orNothing(pages::hasCredit) == true) "The credit goes with it: $it" else "Say who made it when you show it: $it" }
        }
    }
    val window = LocalWindowInfo.current.containerDpSize
    val isLow = window.height < 600.dp && window.width > window.height
    val high = if (isLow) minOf(window.height - 176.dp, 240.dp) else if (window.height < 700.dp) 200.dp else 240.dp
    val shown = @Composable { place: Modifier ->
        Box(place.height(high), Alignment.Center) {
            val now = small
            val picture = now?.picture
            val isLong = isWhole && picked.page.note.size?.let { it.height > it.width * PageReader.LONG } == true
            if (picture != null) Image(
                picture, null, Modifier.aspectRatio(picture.width / picture.height.toFloat(), matchHeightConstraintsFirst = true).clip(Shapes.cover).then(if (isLong) Modifier.edges(bottom = { 1f }) else Modifier),
                contentScale = ContentScale.Fit,
            )
            else if (now != null) Text("This page can’t be read right now", color = light.soft, align = TextAlign.Center)
        }
    }
    val choices = @Composable { place: Modifier ->
        Column(place, Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
            if (mayCut) Choice(listOf(Triple(true, "Whole page", null), Triple(false, if (picked.isCut) "On the screen" else "Both pages", null)), isWhole, even = true) { isWhole = it }
            credit?.let { Text(it, Type.small, light.soft, Modifier.fillMaxWidth(), align = TextAlign.Center) }
            val buttons = @Composable { one: Modifier ->
                Button("Save", one, Icons.download, ButtonKind.QUIET, side = 12.dp) { onOut(false) { if (isWhole) pages.whole(toOthers = false) else pages.screen() } }
                Button("Share", one, Icons.share, side = 12.dp) { onOut(true) { if (isWhole) pages.whole(toOthers = true) else pages.screen() } }
            }
            if (density.fontScale > 1.3f) Column(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
            else Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp)) { buttons(Modifier.weight(1f)) }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
        Heading("${picked.page.chapter.chapter.label()}, ${picked.pageWords(isWhole)}", modifier = Modifier.fillMaxWidth(), align = TextAlign.Center)
        // On a phone on its side the two stand beside each other, and nobody has to look for the buttons.
        if (isLow) Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            shown(Modifier.weight(1f))
            choices(Modifier.weight(1.3f))
        } else {
            shown(Modifier.fillMaxWidth().padding(top = 12.dp))
            choices(Modifier.fillMaxWidth().padding(top = 16.dp))
        }
    }
}

/** Null if the page can't be read, or if this phone has no memory for its picture. */
internal fun <T> orNothing(what: () -> T?): T? = try {
    what()
} catch (_: IOException) {
    null
} catch (_: RuntimeException) {
    // What Android says of a file that it can't make anything of.
    null
} catch (_: OutOfMemoryError) {
    null
}
