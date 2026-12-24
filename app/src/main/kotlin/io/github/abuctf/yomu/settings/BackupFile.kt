package io.github.abuctf.yomu.settings

import android.content.ActivityNotFoundException
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Backup
import io.github.abuctf.yomu.downloads.countWords
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BackupActions(val save: () -> Unit, val bringBack: () -> Unit)

/** Android's own pickers, so that the file goes wherever somebody wants it: another folder, a card, or a cloud of their own. */
@Composable
fun rememberBackup(graph: Graph, onNotice: (Notice) -> Unit): BackupActions {
    val resolver = LocalContext.current.contentResolver
    fun run(what: () -> Unit) = try {
        what()
    } catch (_: ActivityNotFoundException) {
        onNotice(Notice("This phone has no app to pick files with. Install a file manager first."))
    }
    val saving = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { place ->
        if (place != null) graph.scope.launch {
            val done = withContext(Dispatchers.IO) {
                try {
                    // "wt", or a shorter file would keep the end of the longer one it replaces.
                    resolver.openOutputStream(place, "wt")?.use { graph.backup.save(it) } != null
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
            onNotice(Notice(if (done) "Backup file saved" else "The backup file couldn’t be written. Try another folder."))
        }
    }
    val bringing = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { place ->
        if (place != null) graph.scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    resolver.openInputStream(place)?.use { graph.backup.bringBack(it) }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }
            onNotice(Notice(result.words()))
        }
    }
    // Not only JSON: many file managers don't know what that is and would show the file greyed out.
    return BackupActions(save = { run { saving.launch("yomu-${LocalDate.now()}.json") } }, bringBack = { run { bringing.launch(arrayOf("*/*")) } })
}

internal fun Backup.Result?.words(): String = when (this) {
    null -> "That file can’t be read. Try picking it again."
    Backup.Result.NotOurs -> "That isn’t a backup file of Yomu"
    Backup.Result.TooNew -> "That file is from a newer Yomu. Update this one first."
    is Backup.Result.Done -> if (newer == 0) "Your settings are back. This phone knew every place already" else "Your settings are back, and your place in ${countWords(newer, "chapter")}"
}

/** "Saved today", "Saved 3 Dec 2026" */
internal fun savedWords(at: Long): String = when {
    at == 0L -> "Never saved"
    DateUtils.isToday(at) -> "Saved today"
    else -> "Saved ${DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))}"
}
