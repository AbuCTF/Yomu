package io.github.abuctf.yomu.settings

import android.content.ActivityNotFoundException
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Backup
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.dayWords
import java.time.LocalDate
import kotlinx.coroutines.launch

class BackupActions(val save: () -> Unit, val bringBack: () -> Unit)

/** Android's own pickers, so that the file goes wherever somebody wants it: another folder, a card, or a cloud of their own. */
@Composable
fun rememberBackup(graph: Graph, onNotice: (Notice) -> Unit): BackupActions {
    fun run(what: () -> Unit) = try {
        what()
    } catch (_: ActivityNotFoundException) {
        onNotice(Notice("This phone has no app to pick files with. Install a file manager first."))
    }
    val saving = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { place ->
        if (place != null) graph.scope.launch {
            val done = graph.keeper.saveTo(place)
            onNotice(Notice(if (!done) "The backup file couldn’t be written. Try another folder." else if (graph.settings.prefs.value.kept.to == null) "Backup file saved" else "Backup file saved. Yomu keeps it up to date from now on."))
        }
    }
    val bringing = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { place ->
        if (place != null) graph.scope.launch {
            val result = graph.keeper.bringBack(place)
            onNotice(Notice(result.words()))
            // Their pictures come from their sources.
            if (result is Backup.Result.Done) graph.downloads.dress(result.comics)
        }
    }
    return BackupActions(
        save = { run { saving.launch("yomu-${LocalDate.now()}.json") } },
        bringBack = {
            run {
                graph.keeper.seek()
                // Not only JSON: many file managers don't know what that is and would show the file greyed out.
                bringing.launch(arrayOf("*/*"))
            }
        },
    )
}

internal fun Backup.Result?.words(): String = when (this) {
    null -> "That file can’t be read. Try picking it again."
    Backup.Result.NotOurs -> "That isn’t a backup file of Yomu"
    Backup.Result.TooNew -> "That file is from a newer Yomu. Update this one first."
    is Backup.Result.Done -> if (newer == 0) "Your settings are back. This phone knew every place already" else "Your settings are back, and your place in ${countWords(newer, "chapter")}${if (wait) ". Add your own comics too, and they go on where you stopped" else ""}"
}

/** "Saved today, by itself", "Saved 3 December", "Couldn’t be saved since 3 December" */
internal fun savedWords(prefs: Prefs): String = when {
    prefs.savedAt == 0L -> "Never saved"
    prefs.kept.failedSince > 0 -> "Couldn’t be saved since ${if (DateUtils.isToday(prefs.kept.failedSince)) "today" else dayWords(prefs.kept.failedSince)}"
    else -> (if (DateUtils.isToday(prefs.savedAt)) "Saved today" else "Saved ${dayWords(prefs.savedAt)}") + if (prefs.kept.byItself) ", by itself" else ""
}
