package io.github.abuctf.yomu.settings

import androidx.compose.animation.core.animate
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.BuildConfig
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.library.asOneName
import io.github.abuctf.yomu.library.besideWords
import io.github.abuctf.yomu.library.higher
import io.github.abuctf.yomu.library.licenseName
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.focus
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.meltsToEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.upTo
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.search.picture
import io.github.abuctf.yomu.search.shelfLight
import io.github.abuctf.yomu.search.show
import kotlinx.coroutines.delay
import yomu.source.Permission
import yomu.sources.open.PARTNERS
import yomu.sources.shelf.ShelfItem

/** Whose work is in this app. The licenses of the comics ask for most of it, and all of these people have earned it. */
@Composable
fun CreditsScreen(graph: Graph, onBack: () -> Unit) {
    val comics = freeComics(graph)
    val (partners, free) = remember(comics) { comics.orEmpty().partition { it.series.rights.permission == Permission.CREATOR_SAYS_YES } }
    val safe = safeArea()
    val direction = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().page().padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction), top = safe.calculateTopPadding())) {
        TopBar("Credits and licenses", onBack)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = maxOf(16.dp, (maxWidth - 640.dp) / 2)
            val list = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize().edges(list, top = true), list, PaddingValues(start = side, end = side, top = 8.dp, bottom = listEnd())) {
                item(key = "comics") { Text("These people made the free comics in Yomu. A tap opens their own site.", color = light.soft, modifier = Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 296.dp).padding(bottom = 16.dp), align = TextAlign.Center) }
                items(free, key = { "${it.key}" }) { ComicCredit(graph, it, Modifier.padding(bottom = 8.dp)) }
                if (partners.isNotEmpty()) item(key = "partners") { Heading("From our partners", Type.chip, light.soft, Modifier.padding(start = 18.dp, top = 20.dp, bottom = 8.dp)) }
                items(partners, key = { "${it.key}" }) { ComicCredit(graph, it, Modifier.padding(bottom = 8.dp)) }
                item(key = "art") { Text("The pictures for the moods and the empty library are by David Revoy, CC BY 4.0.", Type.small, light.soft, Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 296.dp).padding(top = 12.dp), align = TextAlign.Center) }
                item(key = "with") {
                    Column {
                        Heading("Made with", Type.chip, light.soft, Modifier.padding(start = 18.dp, top = 28.dp, bottom = 8.dp))
                        Group {
                            Credit("Archivo", "The typeface, by Omnibus-Type. SIL Open Font License 1.1")
                            Credit("AndroidX and Jetpack Compose", "The Android Open Source Project. Apache License 2.0")
                            Credit("Kotlin, coroutines and serialization", "JetBrains. Apache License 2.0")
                            Credit("OkHttp and Okio", "Square. Apache License 2.0")
                            Credit("MangaBaka", "Titles and official links in the search, from mangabaka.org and its data providers. MangaBaka’s own data is under this license:", "https://creativecommons.org/licenses/by-nc-sa/4.0/")
                        }
                        Text("Yomu ${BuildConfig.VERSION_NAME}. Its code is free to use under the MIT License.", Type.small, light.soft, Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 296.dp).padding(top = 24.dp), align = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/** One comic with its makers, in its own light. */
@Composable
private fun ComicCredit(graph: Graph, item: ShelfItem, modifier: Modifier) {
    val comic = shelfLight(graph, item) ?: return Box(modifier.height(112.dp))
    val browser = LocalUriHandler.current
    val series = item.series
    Lit(comic) {
        val press = series.webUrl?.let { url -> Modifier.clickable(role = Role.Button, onClickLabel = "Open their site") { browser.show(url) } } ?: Modifier
        Row(modifier.fillMaxWidth().heightIn(min = 76.dp).height(IntrinsicSize.Min).clip(Shapes.card).page().edge().then(press), verticalAlignment = Alignment.CenterVertically) {
            val scene = (item.scene ?: item.cover).takeIf { item.mayCrop }
            val picture = graph.shelfPictures.picture(scene?.page ?: item.cover?.page, wide = scene != null)
            Box(Modifier.besideWords(if (textRoom == TextRoom.USUAL) 104.dp else 80.dp), Alignment.Center) {
                if (picture == null) FirstLetter(series.card.title)
                // One that may not be changed stands whole and alone.
                if (picture != null && scene == null) Image(picture, null, Modifier.fillMaxSize().padding(horizontal = if (textRoom == TextRoom.USUAL) 0.dp else 8.dp, vertical = 6.dp), contentScale = ContentScale.Fit)
                else if (picture != null) Image(picture, null, Modifier.fillMaxSize().meltsToEnd(), alignment = focus(scene!!.focusX, scene.focusY), contentScale = ContentScale.Crop)
            }
            Column(Modifier.weight(1f).padding(start = 14.dp, top = 16.dp)) {
                Text(series.card.title, Type.name)
                // Where nobody knows who made it, its credit says whose site it is from.
                val makers = series.authors.joinToString(", ") { it.asOneName() }.ifEmpty { series.rights.credit.orEmpty().removePrefix(series.card.title).trim() }
                if (makers.isNotEmpty()) Text(makers, Type.small, light.soft, Modifier.padding(top = 1.dp))
                val url = series.rights.licenseUrl
                val partner = PARTNERS[item.key.source].takeIf { series.rights.permission == Permission.CREATOR_SAYS_YES }
                if (url == null) Spacer(Modifier.height(16.dp)) else if (partner != null) Underlined(partner, "Open their site", url) else License(url)
            }
            if (series.webUrl != null) Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.link) }
        }
    }
}

/** For as long as there is no picture. Most come before anybody would see it. */
@Composable
private fun FirstLetter(title: String) {
    val seen by produceState(0f) {
        delay(600)
        animate(0f, 1f) { now, _ -> value = now }
    }
    Text(title.removePrefix("The ").trim().take(1).uppercase(), Type.big.upTo(1f), light.lamp, Modifier.graphicsLayer { alpha = seen }.clearAndSetSemantics {})
}

@Composable
private fun License(url: String) = Underlined(licenseName(url), "Read the license", url)

@Composable
private fun Underlined(words: String, does: String, url: String) {
    val browser = LocalUriHandler.current
    Box(Modifier.higher(12.dp).clickable(role = Role.Button, onClickLabel = does) { browser.show(url) }.padding(top = 12.dp, bottom = 16.dp)) {
        Text(words, Type.small.copy(textDecoration = TextDecoration.Underline), light.soft)
    }
}

/** @param license only of what somebody can look up in the app. That of a library is in its words */
@Composable
private fun Credit(name: String, more: String, license: String? = null) = Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = if (license == null) 10.dp else 0.dp)) {
    Text(name, Type.name)
    Text(more, Type.small, light.soft, Modifier.padding(top = 2.dp))
    if (license != null) License(license)
}
