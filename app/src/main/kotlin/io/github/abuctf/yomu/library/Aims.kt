package io.github.abuctf.yomu.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.GATHER
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.rememberTouch
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What it is called wherever it stands. */
internal val Aim.label: String get() = when (this) {
    Aim.READING -> "Reading"
    Aim.GATHERS -> "Wait for $GATHER"
    Aim.LATER -> "Later"
    Aim.PAUSED -> "Paused"
    Aim.DROPPED -> "Dropped"
}

/** What it does. For somebody's own files nothing is downloaded, so there it only says where the comic stands. */
private fun Aim.about(isDownload: Boolean): String = when (this) {
    Aim.READING -> if (isDownload) "Chapters come as you’ve chosen" else "It’s with the comics you go on with"
    Aim.GATHERS -> "New chapters come $GATHER at once, over Wi-Fi"
    Aim.LATER -> if (isDownload) "Nothing comes by itself before you begin" else "Until you begin with it"
    Aim.PAUSED -> if (isDownload) "Nothing comes by itself until you go on" else "Until you go on with it"
    Aim.DROPPED -> if (isDownload) "Nothing comes, and it’s last in the library" else "It’s last in the library"
}

/** What somebody means to do with a comic. One tap, and the downloads follow. */
@Composable
internal fun AimPage(now: Aim, origin: Origin?, onAim: (Aim) -> Unit) = ListPage("Your status") {
    // What was tapped shows as chosen at once, while the sheet goes down.
    var tapped by remember { mutableStateOf<Aim?>(null) }
    val touch = rememberTouch()
    val chosen = tapped ?: now
    Column(Modifier.selectableGroup()) {
        // Of somebody's own files, and of a comic that is finished, there is nothing to wait for.
        for (aim in Aim.entries) if (aim != Aim.GATHERS || aim == now || origin != null && origin.finished != true) PickRow(aim.label, aim == chosen, more = aim.about(origin != null)) {
            touch.step()
            tapped = aim
            onAim(aim)
        }
    }
    Text("What’s on this phone stays, whatever you choose.", Type.small, light.soft, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 8.dp), align = TextAlign.Center)
}

/** What follows the newest chapter of a comic, or null if nothing does by itself and nobody hears of it. */
internal fun Origin.comesWords(aim: Aim, canTell: Boolean): String? = when {
    finished == true || aim.isStill -> null
    !newToo -> if (tellNew && canTell) "Yomu tells you when the next one is out" else null
    aim == Aim.GATHERS -> "New ones come when there are $GATHER"
    else -> "The next one downloads by itself"
}

/** One more sentence about how many chapters a comic has, if what somebody means to do with it says more than the chapters do. So many of the new ones have [gathered]. */
internal fun Aim.factWords(gathered: Int): String? = when (this) {
    Aim.GATHERS -> if (gathered < GATHER) "$gathered of $GATHER new ones are out." else "$gathered new ones come over Wi-Fi."
    Aim.LATER -> "Kept for later."
    else -> null
}

/**
 * It stands above the chapters for as long as nothing comes, so that nobody wonders why. Null if there is nothing to go on with.
 * It only names what would come otherwise: new chapters, or others if some were on their way when it began to stand still and still [wait].
 */
internal fun Aim.stillWords(origin: Origin?, wait: Boolean): String? {
    val follows = origin != null && origin.newToo && origin.finished != true
    val comes = origin != null && (wait || origin.keep != Keep.PICKED)
    return when (this) {
        Aim.PAUSED -> if (follows) "Paused. New chapters wait until you go on." else if (comes) "Paused. Nothing comes by itself until you go on." else "Paused"
        Aim.DROPPED -> if (follows) "Dropped. New chapters don’t come." else if (comes) "Dropped. Nothing comes by itself." else "Dropped"
        else -> null
    }
}

/** The [gone] chapters left the line because of it, and so many [came] into it. */
internal fun Aim.changeWords(title: String, gone: Int = 0, came: Int = 0): String = when (this) {
    Aim.READING -> if (came > 0) "$title goes on, with ${countWords(came, "chapter")} on the way" else "$title goes on"
    Aim.GATHERS -> "New chapters of $title come $GATHER at once" + if (came > 0) ". ${countWords(came, "chapter")} ${if (came == 1) "is" else "are"} on the way" else ""
    Aim.LATER -> "$title is kept for later"
    Aim.PAUSED -> "$title is paused"
    Aim.DROPPED -> "$title is dropped"
} + if (gone > 0) ". ${countWords(gone, "chapter")} ${if (gone == 1) "waits" else "wait"}" else ""

/** Somebody has chosen it for a comic of the library, and a line at the bottom says so for as long as that can be taken back. */
internal fun setAim(graph: Graph, series: Series, origin: Origin?, before: Aim, aim: Aim, onNotice: (Notice) -> Unit): Job = graph.scope.launch {
    if (before == aim) return@launch
    if (origin == null) {
        graph.library.aim(series.id, aim)
        onNotice(Notice(aim.changeWords(series.title), "Undo") { graph.scope.launch { graph.library.aim(series.id, before) } })
        return@launch
    }
    val aimed = graph.downloads.aim(series.id, aim) ?: return@launch
    onNotice(Notice(aim.changeWords(series.title, aimed.gone.size, aimed.added.size), "Undo") { graph.scope.launch { graph.downloads.takeBack(aimed) } })
}

/** If new chapters come as well. A comic that stood still goes on because of it, and one that waited for ten has nothing to wait for without them. A line says so. */
internal fun followNew(graph: Graph, series: Series, yes: Boolean, onNotice: (Notice) -> Unit): Job = graph.scope.launch {
    val aimed = graph.downloads.followNew(series.id, yes) ?: return@launch
    onNotice(Notice(if (yes) aimed.after.changeWords(series.title, came = aimed.added.size) else "${series.title} doesn’t wait for $GATHER anymore", "Undo") { graph.scope.launch { graph.downloads.takeBack(aimed) } })
}

/** Somebody wants to hear of new chapters that don't come by themselves. Nobody hears of a comic that stands still, so it goes on then, and a line says so. */
internal fun tellNew(graph: Graph, series: Series, before: Boolean, onNotice: (Notice) -> Unit): Job = graph.scope.launch {
    val aimed = graph.downloads.tellNew(series.id, true) ?: return@launch
    onNotice(Notice(aimed.after.changeWords(series.title, came = aimed.added.size), "Undo") {
        graph.scope.launch {
            graph.downloads.takeBack(aimed)
            if (!before) graph.downloads.tellNew(series.id, false)
        }
    })
}

/** Puts a comic into the library that isn't there yet, and nothing of it is downloaded before somebody begins with it. */
internal fun keepForLater(graph: Graph, offer: Offer, onNotice: (Notice) -> Unit): Job = graph.scope.launch {
    val begun = graph.downloads.begin(offer, emptySet(), null, aim = Aim.LATER)
    onNotice(Notice("${offer.series.card.title} is in your library for later", "Undo") { graph.scope.launch { graph.downloads.takeBack(begun) } })
}

/** The same for one that goes onto a list. If somebody has files of it already, they read it as before. [onKept] is told its number in the library. */
internal fun keepForLists(graph: Graph, offer: Offer, onNotice: (Notice) -> Unit, onKept: (Long) -> Unit): Job = graph.scope.launch {
    val begun = graph.downloads.begin(offer, emptySet(), null, aim = Aim.LATER, onlyNew = true)
    val key = graph.library.seriesNow(begun.series)?.key
    suspend fun listed() = graph.library.lists.first().filter { key in it.keys }.map { it.id }
    val before = listed()
    onKept(begun.series)
    val title = offer.series.card.title
    onNotice(Notice(if (begun.isNew) "$title is in your library for later" else "$title can get its chapters from ${offer.sourceName} now", "Undo") {
        graph.scope.launch {
            graph.downloads.takeBack(begun)
            // It isn't on a list either that somebody has put it on since. Nobody could take it off there any more.
            if (begun.isNew && key != null) for (list in listed() - before.toSet()) graph.library.takeOff(list, key)
        }
    })
}
