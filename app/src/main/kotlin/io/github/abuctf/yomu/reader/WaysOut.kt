package io.github.abuctf.yomu.reader

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** From Android 10 on an app may put a picture among those of the phone without asking for anything. Before that it would have to ask for all files, so there somebody picks the place. */
@get:ChecksSdkIntAtLeast(api = 29)
internal val HAS_PHOTOS: Boolean get() = Build.VERSION.SDK_INT >= 29

/** How a picture leaves Yomu: into the photos of the phone, or to somebody else. Each gets how to make it. */
internal class WaysOut(val save: (make: () -> Taken?) -> Unit, val share: (make: () -> Taken?) -> Unit)

@Composable
internal fun rememberWaysOut(graph: Graph, onNotice: (Notice) -> Unit): WaysOut {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Where the picture lies until somebody has picked a place for it. Android can close the app meanwhile.
    var waits by rememberSaveable { mutableStateOf<String?>(null) }
    fun say(isDone: Boolean) = onNotice(Notice(if (!isDone) "The page couldn’t be saved. Your phone may be full." else if (HAS_PHOTOS) "Saved to your photos" else "Saved"))
    val placing = rememberLauncherForActivityResult(SaveAs()) { place ->
        val from = waits
        waits = null
        if (place != null) graph.scope.launch { say(withContext(Dispatchers.IO) { context.applicationContext.put(from?.let(::File), place) }) }
    }
    suspend fun made(make: () -> Taken?): Taken? = withContext(Dispatchers.IO) { orNothing(make) }.also { if (it == null) onNotice(Notice("This page can’t be read right now")) }
    return WaysOut(
        save = { make ->
            // It is done also if somebody closes the chapter meanwhile.
            if (HAS_PHOTOS) graph.scope.launch { made(make)?.let { say(withContext(Dispatchers.IO) { context.applicationContext.saveToPhotos(it) }) } }
            else scope.launch {
                val taken = made(make) ?: return@launch
                waits = withContext(Dispatchers.IO) { context.lay(taken) }?.path ?: return@launch say(false)
                try {
                    placing.launch(taken)
                } catch (_: ActivityNotFoundException) {
                    waits = null
                    onNotice(Notice("This phone has no app to pick files with. Install a file manager first."))
                }
            }
        },
        share = { make ->
            scope.launch {
                val taken = made(make) ?: return@launch
                val file = withContext(Dispatchers.IO) { context.lay(taken) } ?: return@launch say(false)
                context.startActivity(shareIntent(FileProvider.getUriForFile(context, "${context.packageName}.shared", file), taken))
            }
        },
    )
}

/** Android's own "save as". What kind of picture it is, is only known once there is one. */
private class SaveAs : ActivityResultContract<Taken, Uri?>() {
    override fun createIntent(context: Context, input: Taken): Intent = ActivityResultContracts.CreateDocument(input.mime).createIntent(context, input.fileName)
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = ActivityResultContracts.CreateDocument("image/*").parseResult(resultCode, intent)
}

/** Into the folder Yomu among the pictures, where every gallery finds it. Nobody sees it before all of it is there. */
@RequiresApi(29)
private fun Context.saveToPhotos(taken: Taken): Boolean {
    // A phone numbers pictures of the same name, but not without end. The time makes another name.
    val names = listOf(taken.fileName, "${taken.name} ${System.currentTimeMillis()}.${taken.fileName.substringAfterLast('.')}")
    val place = names.firstNotNullOfOrNull { name ->
        try {
            contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, taken.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Yomu")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })
        } catch (_: RuntimeException) {
            // There is no room for even its name, or this phone doesn't take such a kind of picture.
            null
        }
    } ?: return false
    val isThere = write(place, taken.bytes) && listOf(null, names.last()).any { name ->
        try {
            contentResolver.update(place, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                name?.let { put(MediaStore.MediaColumns.DISPLAY_NAME, it) }
            }, null, null) > 0
        } catch (_: RuntimeException) {
            false
        }
    }
    if (!isThere) contentResolver.delete(place, null, null)
    return isThere
}

/** The picture that lies at [from] into the [place] that somebody has picked. If that fails, nothing empty stays there. An older picture that they wanted to replace isn't Yomu's to delete. */
private fun Context.put(from: File?, place: Uri): Boolean {
    val isNew = orNothing { contentResolver.openFileDescriptor(place, "r")?.use { it.statSize } } == 0L
    val isThere = try {
        from != null && write(place, from.readBytes())
    } catch (_: IOException) {
        false
    }
    if (!isThere && isNew) orNothing { DocumentsContract.deleteDocument(contentResolver, place) }
    return isThere
}

private fun Context.write(place: Uri, bytes: ByteArray): Boolean = try {
    contentResolver.openOutputStream(place)?.use { it.write(bytes) } != null
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
} catch (_: IllegalArgumentException) {
    // The app that had the place is gone.
    false
}

/** Where the other app gets it. Some send it much later, so it stays for a day. */
private fun Context.lay(taken: Taken): File? = try {
    val all = File(cacheDir, "shared")
    val now = System.currentTimeMillis()
    all.listFiles()?.filter { now - it.lastModified() > DAY }?.forEach { it.deleteRecursively() }
    // In a folder of its own, because another one with the same name may still be on its way.
    File(all, "$now").apply { mkdirs() }.resolve(taken.fileName).apply { writeBytes(taken.bytes) }
} catch (_: IOException) {
    null
}

private const val DAY = 24 * 3_600_000L

private fun shareIntent(place: Uri, taken: Taken): Intent {
    val send = Intent(Intent.ACTION_SEND).setType(taken.mime).putExtra(Intent.EXTRA_STREAM, place).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // This is also what the list of the apps shows a small picture of.
    send.clipData = ClipData.newRawUri(taken.name, place)
    taken.words?.let { send.putExtra(Intent.EXTRA_TEXT, it) }
    return Intent.createChooser(send, null)
}
