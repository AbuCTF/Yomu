package io.github.abuctf.yomu.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.gap
import io.github.abuctf.yomu.look.hasTwoSides
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import yomu.source.SeriesKey
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Genres
import yomu.sources.catalog.similarTo
import yomu.sources.open.PARTNERS

/**
 * What the lists of the partners know of one comic, and of those that are like it. [genres] are written as everywhere else in the lists, and [open] are
 * those of them with more comics. As long as there are no lists, the genres stay as the comic's own source writes them.
 */
@Immutable
internal class Around(val entry: Entry?, val genres: List<String>, val open: Set<String>, val isMature: Boolean, private val found: List<Entry>?) {
    val similar get() = found.orEmpty()

    /** Also for the moment that it takes to look for them. A comic with a genre that others have mostly has some, and the head of the page doesn't move for them. */
    val hasSimilar get() = found?.isNotEmpty() ?: open.isNotEmpty()

    /** When its newest chapter came, as far as anybody says, and whether that is so long ago that it may have stopped. [listed] is what its source has just said. */
    fun newest(listed: Instant?, finished: Boolean?): List<String> {
        val newest = listOfNotNull(listed, entry?.newest).maxOrNull() ?: return emptyList()
        return listOfNotNull(agoWords(newest), stoppedWords(newest, entry?.stand, finished))
    }
}

/** [genres] is what the comic's own source says of it. */
@Composable
internal fun aroundOf(graph: Graph, key: SeriesKey?, title: String, genres: List<String>, isMature: Boolean): Around {
    // Nobody is asked for the sake of somebody's own files. What is on the phone already is good enough for those.
    LaunchedEffect(graph, key?.source) { if (key?.source in PARTNERS) graph.lists.begin() else graph.lists.open() }
    val state by graph.lists.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val own = graph.known.owned.collectAsStateWithLifecycle().value
    val showsMature = prefs.showsMature
    val near = remember(state, key, title, genres, isMature, showsMature) {
        val entry = key?.let { state?.get(it) }
        val said = Genres.read(genres)
        val all = (said.genres + entry?.genres.orEmpty()).toList()
        val open = all.filterTo(HashSet()) { state?.has(it, showsMature) == true }
        Around(entry, if (state?.entries.isNullOrEmpty()) genres else all, open, isMature || said.mature || entry?.mature == true, null)
    }
    // Once they are there they stay, or they would be others each time that more of a list has come.
    val similar by produceState<List<Entry>?>(null, key, title, near.genres, state, own == null) {
        val entries = state?.entries
        if (!value.isNullOrEmpty() || entries.isNullOrEmpty() || own == null) return@produceState
        value = withContext(Dispatchers.Default) {
            entries.similarTo(title, near.genres.toSet(), near.entry?.kind ?: Genres.read(genres).kind, mature = near.isMature && showsMature, own = own).takeIf { it.size >= LEAST }.orEmpty()
        }
    }
    return remember(near, similar) { Around(near.entry, near.genres, near.open, near.isMature, similar) }
}

private fun Entry.amount() = chapters?.let { countWords(it, "chapter") }.orEmpty()

/** Below the last chapter, for whoever has come to the end of a comic. */
@Composable
internal fun SimilarRow(graph: Graph, similar: List<Entry>, onOpen: (SeriesKey) -> Unit) {
    if (similar.isEmpty()) return
    // Beside the head of a comic the list has its own margins.
    val side = if (hasTwoSides()) 0.dp else 16.dp
    Column(Modifier.fillMaxWidth()) {
        Section("More like this", top = 24.dp, side = side)
        LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(gap())) {
            items(similar, key = { "${it.key.source} ${it.key.series}" }) { one -> EntryCard(graph, one, isOwn = false, one.amount(), coverWidth()) { onOpen(one.key) } }
        }
    }
}

/** The same comics over the page of a comic, for whoever doesn't want to go to its end for them. */
@Composable
internal fun SimilarSheet(graph: Graph, similar: List<Entry>, isOpen: Boolean, onOpen: (SeriesKey) -> Unit, onGone: () -> Unit) = Sheet(similar.takeIf { isOpen && it.isNotEmpty() }, onGone) { some ->
    val across = if (isWide()) 5 else if (LocalDensity.current.fontScale >= 1.3f) 2 else 3
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
        SheetTitle("More like this", "By their genres, from the lists of our partners.")
        for (row in some.chunked(across)) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
            for (one in row) EntryCard(graph, one, isOwn = false, one.amount(), Modifier.weight(1f), if (across == 3) Type.nameSmall else Type.name, rows = false) { onOpen(one.key) }
            repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Fewer than that aren't worth a row. */
private const val LEAST = 3
