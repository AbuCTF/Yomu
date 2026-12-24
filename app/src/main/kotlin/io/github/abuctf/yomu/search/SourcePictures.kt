package io.github.abuctf.yomu.search

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import yomu.source.PageRef

/** Covers of series that aren't in the library. The files are named by a hash, because an address can hold a key. */
class SourcePictures(private val folder: File, private val load: suspend (PageRef) -> ByteArray?) {
    private val memory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val atOnce = Semaphore(4)

    fun inMemory(ref: PageRef): ImageBitmap? = memory[name(ref)]

    suspend fun get(ref: PageRef): ImageBitmap? = inMemory(ref) ?: atOnce.withPermit {
        withContext(Dispatchers.IO) {
            val name = name(ref)
            val file = File(folder, name)
            val kept = decode(runCatching { file.readBytes() }.getOrNull())
            val picture = kept ?: load(ref)?.let { bytes -> decode(bytes)?.also { save(file, bytes) } }
            picture?.also { memory.put(name, it) }
        }
    }

    private fun save(file: File, bytes: ByteArray) = try {
        folder.mkdirs()
        val part = File(folder, "${file.name}.part")
        part.writeBytes(bytes)
        part.renameTo(file)
        folder.listFiles()?.takeIf { it.size > MOST }?.sortedBy { it.lastModified() }?.take(MOST / 4)?.forEach { it.delete() }
    } catch (_: IOException) {
        // It comes again the next time.
    }

    private fun decode(bytes: ByteArray?): ImageBitmap? = try {
        bytes?.let {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, options)
            if (options.outWidth <= 0) return null
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (options.outWidth / (options.inSampleSize * 2) >= WIDTH) options.inSampleSize *= 2
            BitmapFactory.decodeByteArray(it, 0, it.size, options)?.asImageBitmap()
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun name(ref: PageRef) = MessageDigest.getInstance("SHA-256").digest(ref.url.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    private companion object {
        const val WIDTH = 320
        const val MOST = 400
    }
}

@Composable
fun SourcePictures.picture(ref: PageRef?): ImageBitmap? = key(ref) {
    // With a state of its own for each address, one series never has the cover of another while it waits for its own.
    val picture by produceState(ref?.let(::inMemory), ref) { value = ref?.let { get(it) } }
    picture
}
