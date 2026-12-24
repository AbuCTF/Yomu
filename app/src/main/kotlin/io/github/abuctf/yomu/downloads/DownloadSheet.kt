package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Sheet

/** What the phone has to say about a download: how fast it is and how much room there is. */
class Room(val free: Long, val bytesPerSecond: Long)

/** [plan] is null as long as the source hasn't answered. Then [trouble] says why, once that is known. */
@Composable
fun DownloadSheet(
    title: String, cover: ImageBitmap?, plan: Plan?, trouble: Pair<String, String>?, room: Room, onlyWifi: Boolean,
    onOnlyWifi: (Boolean) -> Unit, onTrouble: () -> Unit, onPick: () -> Unit, onTake: (keep: Keep, ahead: Int, newToo: Boolean) -> Unit, onClose: () -> Unit, whole: Boolean = false, around: Color? = null, more: @Composable () -> Unit = {},
) = Sheet(onClose) {
    // The plan changes while the sheet is open: a chapter arrives, or somebody takes another source. What was chosen stays.
    var keep by remember { mutableStateOf<Keep?>(null) }
    var ahead by remember { mutableStateOf<Int?>(null) }
    var newToo by remember { mutableStateOf<Boolean?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Cover(cover, "", Modifier.width(48.dp).aspectRatio(2 / 3f), whole = whole, around = around)
            Column(Modifier.weight(1f)) {
                Text("Download", Type.small, ink.second)
                Heading(title, lines = 3)
            }
        }
        more()
        when {
            trouble != null -> Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp)) {
                Text(trouble.first, color = ink.second)
                Button(trouble.second, Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = onTrouble)
            }
            plan == null -> Text("Asking for its chapters", color = ink.second, modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
            plan.missing.isEmpty() -> Text(if (plan.chapters.any { it.coming != null }) "Every chapter is on this phone or on its way" else "All ${countWords(plan.chapters.size, "chapter")} are on this phone already", color = ink.second, modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
            else -> Ways(
                plan, keep ?: plan.keep, ahead ?: plan.ahead,
                onKeep = { way, count ->
                    keep = way
                    if (count != null) ahead = count
                },
                newToo ?: plan.newToo, { newToo = it }, room, onlyWifi, onOnlyWifi, onPick, onTake,
            )
        }
    }
}

@Composable
private fun Ways(
    plan: Plan, wished: Keep, wishedAhead: Int, onKeep: (Keep, Int?) -> Unit, newToo: Boolean, onNewToo: (Boolean) -> Unit, room: Room, onlyWifi: Boolean,
    onOnlyWifi: (Boolean) -> Unit, onPick: () -> Unit, onTake: (Keep, Int, Boolean) -> Unit,
) {
    val ahead = plan.count(wishedAhead)
    val keep = if (wished == Keep.NEXT && ahead != null) Keep.NEXT else Keep.ALL
    val count = plan.missing.size
    Column(Modifier.padding(horizontal = 12.dp).selectableGroup(), Arrangement.spacedBy(4.dp)) {
        val all = if (count == plan.chapters.size) "All ${countWords(count, "chapter")}" else if (count == 1) "The one that isn’t here" else "All $count that aren’t here"
        Way(all, plan.first?.let { if (count == 1) it.label else "In order, from ${it.label.replaceFirstChar(Char::lowercase)}" }, plan.bytes(plan.missing), keep == Keep.ALL) { onKeep(Keep.ALL, null) }
        if (ahead != null) Way("Keep the next $ahead ready", "More arrive as you read", plan.bytes(plan.next(ahead)), keep == Keep.NEXT, below = {
            // Only below the way that was chosen. On a small phone the button would have to be scrolled to.
            if (keep == Keep.NEXT && plan.counts.size > 1) Counts(plan.counts, ahead, Modifier.padding(bottom = 4.dp), start = 48.dp) { onKeep(Keep.NEXT, it) }
        }) { onKeep(Keep.NEXT, null) }
        if (count > 1) Way("Pick chapters", "From and to, or one by one", null, false, onClick = onPick)
    }
    Divider(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
    SwitchRow("Only on Wi-Fi", onlyWifi, onChange = onOnlyWifi)
    if (!plan.finished) SwitchRow("Get new chapters too", newToo, onChange = onNewToo)
    val chosen = if (keep == Keep.NEXT && ahead != null) plan.next(ahead) else plan.missing
    TakeButton(plan, chosen, room, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), withSize = false) { onTake(keep, ahead ?: wishedAhead, newToo) }
}

/** How many of the next chapters stay ready. [start] is where the words above it begin. */
@Composable
fun Counts(counts: List<Int>, chosen: Int?, modifier: Modifier = Modifier, start: Dp, onChoose: (Int) -> Unit) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = start, end = 12.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for (count in counts) Chip("$count", count == chosen, Modifier.semantics { contentDescription = "The next $count" }) { onChoose(count) }
    }
}

/** The button that starts it, with how long it takes and how much room there is. [withSize] where nothing above it says how much it is. */
@Composable
fun TakeButton(plan: Plan, chosen: List<Plan.Item>, room: Room, modifier: Modifier = Modifier, withSize: Boolean = true, onTake: () -> Unit) {
    val bytes = plan.bytes(chosen)
    Column(modifier) {
        Button(if (chosen.isEmpty()) "Pick a chapter first" else "Download ${countWords(chosen.size, "chapter")}", Modifier.fillMaxWidth(), Icons.download.takeIf { chosen.isNotEmpty() }, if (chosen.isEmpty()) ButtonKind.QUIET else ButtonKind.MAIN, 56.dp) { if (chosen.isNotEmpty()) onTake() }
        val time = if (bytes != null && room.bytesPerSecond > 0) "about ${timeWords(bytes * 1000 / room.bytesPerSecond)}" else null
        if (bytes != null && bytes > room.free) {
            Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
                NeedsYouMark(description = null)
                Text("That is ${sizeWords(bytes)}, and only ${sizeWords(room.free)} are free", Type.small, ink.needsYou, Modifier.weight(1f))
            }
        } else {
            Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
                Text(listOfNotNull(bytes?.takeIf { withSize }?.let(::sizeWords), time).joinToString(", ").replaceFirstChar(Char::uppercase), Type.small, ink.second, Modifier.weight(1f))
                Text("${sizeWords(room.free)} free", Type.small, ink.second)
            }
        }
    }
}

@Composable
private fun Way(label: String, more: String?, bytes: Long?, chosen: Boolean, below: @Composable () -> Unit = {}, onClick: () -> Unit) = Column(Modifier.clip(RoundedCornerShape(12.dp)).background(if (chosen) ink.pressed else Color.Transparent)) {
    Row(
        Modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 64.dp).padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp).border(if (chosen) 6.dp else 2.dp, if (chosen) ink.ink else ink.third, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(label, Type.strong)
            if (more != null) Text(more, Type.small, ink.second)
        }
        if (bytes != null) Text(sizeWords(bytes), Type.small, ink.second)
    }
    below()
}
