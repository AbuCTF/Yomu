package io.github.abuctf.yomu.search

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.downloads.Begun
import io.github.abuctf.yomu.downloads.HowPage
import io.github.abuctf.yomu.downloads.HowState
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Room
import io.github.abuctf.yomu.downloads.Said
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.asksWhich
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.waitWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.Net
import yomu.engine.State
import yomu.source.Problem
import yomu.source.SourceException

/** The room on the phone, asked for again whenever the pace changes. */
@Composable
fun roomNow(graph: Graph): Room {
    val pace by graph.downloads.engine.pace.collectAsStateWithLifecycle()
    val free by produceState(Long.MAX_VALUE, pace) { value = withContext(Dispatchers.IO) { graph.downloads.free() } }
    val waits by remember { graph.downloads.waitsForWifi }.collectAsStateWithLifecycle(false)
    val isOffline by remember { graph.downloads.isOffline }.collectAsStateWithLifecycle(false)
    val speed by graph.downloads.speed.collectAsStateWithLifecycle()
    val promised by remember { graph.downloads.promised }.collectAsStateWithLifecycle(0)
    return Room(free, speed, waits, promised, isOffline)
}

/** What happens to chapters that were just asked for. [isInside] is for those that came with the app, and [waits] for those that may not come over this connection. */
internal fun beginning(net: Net, waits: Boolean, isLocal: Boolean, isInside: Boolean): String = when {
    isInside -> "Downloading "
    // A server at home can only be reached from there.
    isLocal -> if (net.wifi) "Downloading " else "Waiting for Wi-Fi with "
    !net.online -> "Waiting for internet with "
    else -> if (waits) "Waiting for Wi-Fi with " else "Downloading "
}

/** What was chosen begins, and a line at the bottom says so for as long as it can be taken back. [title] and [onSeries] are for where the series itself isn't on the screen. */
fun begin(graph: Graph, wish: Wish, isLocal: Boolean, onNotice: (Notice) -> Unit, title: String? = null, onSeries: ((Long) -> Unit)? = null, start: suspend (Wish) -> Begun): Job =
    graph.scope.launch {
        val downloads = graph.downloads
        val waits = !wish.onMobile && downloads.waitsForWifi.first()
        val isOffline = !isLocal && downloads.isOffline.first()
        val begun = start(wish)
        // A second tap on the same button has begun nothing, and would take away the line with "Undo".
        if (begun.chapters.isEmpty() && !begun.isNew && wish.choice == null) return@launch
        val open = onSeries?.takeIf { begun.isNew }?.let { to -> "Open" to { to(begun.series) } }
        // Who chose to wait in the sheet has just said so.
        val hurry = if (waits && !isLocal && wish.choice == null) "Use mobile data" to { graph.scope.launch { downloads.useMobile(begun.series, begun.chapters) }; Unit } else null
        val words = beginning(downloads.connection.value, waits, isLocal, wish.picked.all { downloads.sources[it.source]?.isInside(it) == true }) + countWords(wish.picked.size, "chapter") + title?.let { " of $it" }.orEmpty()
        onNotice(Notice(words, "Undo", other = hurry ?: open) { graph.scope.launch { downloads.takeBack(begun) } })
    }

/** The sheet for the series that was tapped in a list of a source. [isNamed] says that the screen behind it has its name already. With only a few chapters there is nothing to choose, and they come at once. */
@Composable
fun ChosenSheet(graph: Graph, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onNotice: (Notice) -> Unit, isNamed: Boolean = false) {
    val finder = graph.finder
    val chosen by finder.chosen.collectAsStateWithLifecycle()
    // The sheet still shows what it was about while it leaves.
    var last by remember { mutableStateOf(chosen) }
    chosen?.let { last = it }
    val now = chosen ?: last ?: return
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val offer = (now as? Finder.Chosen.Here)?.offer
    val isLocal = graph.downloads.sources[now.card.key.source]?.limits?.local == true
    val plan = remember(offer) { offer?.let { Plan.of(it, prefs.stayAhead, isLocal) { key -> graph.downloads.status.value[key]?.takeIf { now -> now.state == State.WANTED } } } }
    val why = (now as? Finder.Chosen.Failed)?.why
    val signIn = (why as? SourceException)?.problem == Problem.SIGN_IN
    val shelf = freeComics(graph)
    val isMature = shelf?.firstOrNull { it.key == now.card.key }?.mature == true
    val room = roomNow(graph)
    // What was chosen for a comic is still there when its sheet is opened again, and when somebody takes another source for it.
    val how = rememberSaveable(saver = Kept.Saver) { Kept() }
    val state = how.of((now.cards.firstOrNull() ?: now.card).key.toString(), isOpen = chosen != null)
    val take = { wish: Wish ->
        // A second tap can come before the sheet has heard of the first one. And while another source is asked, there is nothing yet that could begin.
        if (offer != null && finder.chosen.value != null) {
            finder.drop()
            how.isTaken = true
            begin(graph, wish, isLocal, onNotice, now.card.title.takeIf { !isNamed }, onSeries.takeIf { !isNamed }) { graph.downloads.begin(offer, it.picked, it.choice, it.onMobile) }
        }
    }
    val isOpen = chosen != null
    val atOnce = plan?.takeIf { isOpen && shelf != null && !isMature && now.cards.size == 1 && it.isFew(room.left) }
    LaunchedEffect(atOnce) { if (atOnce != null) take(Wish(atOnce.left.mapNotNullTo(HashSet()) { it.key }, null, onMobile = false)) }
    val hasAll = isOpen && offer != null && now.cards.size == 1 && plan?.chapters?.all { it.here } == true
    LaunchedEffect(hasAll) {
        if (!hasAll) return@LaunchedEffect
        finder.drop()
        val home = offer.home
        if (home != null) return@LaunchedEffect onNotice(Notice("Every chapter is on this phone or on its way", "Open".takeIf { !isNamed }) { onSeries(home) })
        // It was taken out of the library, and its files are still there.
        graph.scope.launch {
            val back = graph.downloads.begin(offer, emptySet(), null)
            onNotice(Notice("${now.card.title} is in your library again", "Undo", other = if (isNamed) null else "Open" to { onSeries(back.series) }) { graph.scope.launch { graph.downloads.takeBack(back) } })
        }
    }
    val name = graph.downloads.sources[now.card.key.source]?.name ?: "Its site"
    // Most answers are there before anybody misses them. A sheet that comes and goes again would only flicker.
    var tries by remember(now.card.key, isOpen) { mutableIntStateOf(0) }
    val wait = waitWords(remember(now.card.key, now is Finder.Chosen.Asking, tries) { SystemClock.elapsedRealtime() })
    val said = when {
        why == null -> Said(if (wait == Wait.QUIET) "" else if (wait == Wait.ASKING) "Asking $name for the chapters" else "$name is slow to answer.", "Try again".takeIf { wait == Wait.LONG }) {
            tries++
            finder.choose(now.card, now.cards)
        }
        signIn -> Said("${why.sourceWords()}.", "Sign in again") {
            finder.drop()
            onServer(now.card.key.source)
        }
        else -> Said(if (why is java.io.IOException) "$name didn’t answer." else "${why.sourceWords()}.", "Try again") { finder.choose(now.card, now.cards) }
    }
    val isQuiet = now is Finder.Chosen.Asking && wait == Wait.QUIET
    val isThere = how.isThere(isOpen && atOnce == null && !hasAll, isQuiet)
    val seen = how.held(plan, isQuiet)
    // It grows when the answer comes, and what it said until then fades out as it was.
    Sheet(Asks(seen.asksWhich(state), seen).takeIf { isThere }, finder::drop, page = { it.which to (it.plan == null) }) { (which, plan) -> HowPage(
        which, plan, room, prefs.useMobile, onUseMobile = { on -> graph.settings.change { it.copy(useMobile = on) } }, onTake = take,
        onStorage = {
            finder.drop()
            onStorage()
        },
        state, title = now.card.title.takeIf { !isNamed }, said,
    ) {
        if (isMature) MatureNote(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp), TextAlign.Center)
        // The same title at several places. They are shown as one, and the user says from where.
        if (now.cards.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = if (which) 12.dp else 4.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            for (card in now.cards) Chip(graph.downloads.sources[card.key.source]?.name ?: card.title, card.key == now.card.key) { if (card.key != now.card.key) finder.choose(card, now.cards) }
        }
    } }
}

/** What the sheet is about: which chapters or how many, and of which. Without a [plan] nobody has answered yet. */
private data class Asks(val which: Boolean, val plan: Plan?)

/** What somebody has chosen in the sheet of the last comic, until it is on its way. */
@Stable
private class Kept {
    private var key = ""
    private var how = HowState()
    private var wasOpen = false
    var isTaken = false
    private var isUp = false

    /** A sheet that has come stays, also while another source is asked. */
    fun isThere(isWanted: Boolean, isQuiet: Boolean): Boolean {
        isUp = isWanted && (isUp || !isQuiet)
        return isUp
    }

    private var plan: Plan? = null

    /** What the last source has is still to be seen for a moment. Most answer before anybody misses it. */
    fun held(now: Plan?, isQuiet: Boolean): Plan? {
        if (now != null || !isQuiet) plan = now
        return plan
    }

    /** What was taken is over when the sheet opens the next time. While it leaves it still shows what was chosen. */
    fun of(now: String, isOpen: Boolean): HowState {
        if (now != key || isTaken && isOpen && !wasOpen) {
            how = HowState()
            plan = null
            isTaken = false
        }
        key = now
        wasOpen = isOpen
        return how
    }

    companion object {
        val Saver = listSaver<Kept, Any?>({ listOf(it.key) + it.how.save() }, { from ->
            Kept().apply {
                key = from[0] as String
                how.restore(from.drop(1))
            }
        })
    }
}
