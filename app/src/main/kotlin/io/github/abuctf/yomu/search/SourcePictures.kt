package io.github.abuctf.yomu.search

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import io.github.abuctf.yomu.data.CoverLights
import io.github.abuctf.yomu.data.fileName
import io.github.abuctf.yomu.data.lightOf
import io.github.abuctf.yomu.look.ComicLight
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.source.PageRef

/**
 * Covers and scenes of series that aren't in the library. The files are named by a hash, because an address can hold a key.
 * Their colors are kept in [found], also when Android has emptied the folder. The oldest go when there are too many, unless it [keepsAll]. [online] says when it makes sense to ask again for one that didn't come.
 */
class SourcePictures(
    private val folder: File, private val found: CoverLights? = null, private val keepsAll: Boolean = false, private val online: () -> Flow<Boolean> = { flowOf(true) }, private val load: suspend (PageRef) -> ByteArray?,
) {
    /** A phone with little memory keeps fewer of them. On others there is room for everything on Discover, so that nothing is read again on the way back up. */
    private val memory = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 6).coerceIn(16L shl 20, 48L shl 20).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** The large ones are 7 MB each: the one in sight, those beside it, and the page of a comic. */
    private val large = LruCache<String, ImageBitmap>(4)
    private val atOnce = Semaphore(4)
    private val atWork = Semaphore(4)

    private val lights = ConcurrentHashMap<String, ComicLight>()

    /** Whoever needs a picture that somebody else has asked for waits for that one. So none comes twice. */
    private val turns = ConcurrentHashMap<String, Mutex>()
    private suspend fun <T> inTurn(ref: PageRef, what: suspend () -> T): T = turns.getOrPut(pictureName(ref)) { Mutex() }.withLock { what() }

    /** As wide as the widest card that isn't as wide as the screen. */
    private val small = (180 * Resources.getSystem().displayMetrics.density).roundToInt().coerceIn(240, 540)

    /** [wide] is for one as wide as the screen. A cover in a row needs a tenth of that. */
    fun inMemory(ref: PageRef, wide: Boolean = false): ImageBitmap? = (if (wide) large else memory)[pictureName(ref)]

    suspend fun get(ref: PageRef, wide: Boolean = false): ImageBitmap? = inMemory(ref, wide) ?: withContext(Dispatchers.IO) {
        inTurn(ref) {
            inMemory(ref, wide) ?: bytes(ref) { bytes -> decode(bytes, wide)?.also { if (!wide) learn(ref, bytes) } }?.also { (if (wide) large else memory).put(pictureName(ref), it) }
        }
    }

    private suspend fun learn(ref: PageRef, bytes: ByteArray) {
        if (!lights.containsKey(pictureName(ref))) (found?.of(ref) ?: lightOf(bytes)?.also { found?.keep(ref, it) })?.let { lights[pictureName(ref)] = it }
    }

    /** Doesn't give up. It asks again as soon as the phone is back online, and otherwise after a pause that grows. [onMissing] comes after each time that was for nothing. */
    suspend fun await(ref: PageRef, wide: Boolean = false, onMissing: () -> Unit = {}): ImageBitmap {
        var pause = FIRST_PAUSE
        while (true) {
            get(ref, wide)?.let { return it }
            onMissing()
            if (online().first()) {
                withTimeoutOrNull(pause) {
                    online().first { !it }
                    online().first { it }
                }
                pause = minOf(pause * 2, LONGEST_PAUSE)
            } else {
                online().first { it }
                pause = FIRST_PAUSE
            }
        }
    }

    /** The two colors of it, or null if it didn't come. */
    suspend fun light(ref: PageRef): ComicLight? = lights[pictureName(ref)] ?: withContext(Dispatchers.IO) {
        inTurn(ref) { lights[pictureName(ref)] ?: (found?.of(ref) ?: bytes(ref) { lightOf(it) }?.also { found?.keep(ref, it) })?.also { lights[pictureName(ref)] = it } }
    }

    fun knownLight(ref: PageRef): ComicLight? = lights[pictureName(ref)]

    /** What [make] makes of the picture: of the file that is here, or else of the one that comes now, and then that one stays. */
    private suspend fun <T : Any> bytes(ref: PageRef, make: suspend (ByteArray) -> T?): T? {
        val file = File(folder, pictureName(ref))
        atWork.withPermit { runCatching { file.readBytes() }.getOrNull()?.let { make(it) } }?.let { return it }
        if (ref.url.startsWith(KEPT)) return null
        // What is here already, or inside the app, never waits for what a slow network still owes.
        val bytes = (if (".invalid/" in ref.url) load(ref) else atOnce.withPermit { load(ref) }) ?: return null
        return atWork.withPermit { make(bytes) }?.also { save(file, bytes) }
    }

    private fun save(file: File, bytes: ByteArray) {
        try {
            folder.mkdirs()
            val part = File(folder, "${file.name}.part")
            part.writeBytes(bytes)
            part.renameTo(file)
            if (!keepsAll) folder.listFiles()?.takeIf { it.size > MOST }?.sortedBy { it.lastModified() }?.take(MOST / 4)?.forEach { it.delete() }
        } catch (_: IOException) {
            // It comes again the next time.
        }
    }

    /**
     * What is larger than it is shown only costs memory. A server can also have a whole strip as the cover, many times as high as it
     * is wide, and Android ends an app that draws a picture of more than 100 MB.
     */
    private fun decode(bytes: ByteArray, wide: Boolean): ImageBitmap? = try {
        val width = if (wide) WIDE else small
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (options.outWidth / (options.inSampleSize * 2) >= width || options.outHeight / options.inSampleSize > minOf(8 * width, HIGHEST)) options.inSampleSize *= 2
        // Halves are quick. For the many small ones, what is left of the way goes by density, which is the only other scale that Android knows here.
        val half = options.outWidth / options.inSampleSize
        if (!wide && half > width) {
            options.inDensity = half
            options.inTargetDensity = width
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.run {
            density = Bitmap.DENSITY_NONE
            // Or the first frame with it would have to wait for that.
            prepareToDraw()
            asImageBitmap()
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    private companion object {
        const val WIDE = 1080

        /** No phone has to draw anything higher in one piece. */
        const val HIGHEST = 8192
        const val MOST = 400
        const val FIRST_PAUSE = 5_000L
        const val LONGEST_PAUSE = 5 * 60_000L
    }
}

/** Stands for a picture of which only the file is known, and not where it came from. */
private const val KEPT = "https://kept.yomu.invalid/"

internal fun keptPicture(name: String) = PageRef("$KEPT$name")

/** What the file of a picture is called. */
internal fun pictureName(ref: PageRef): String = if (ref.url.startsWith(KEPT)) ref.url.removePrefix(KEPT) else fileName(ref)

/** A picture on its way. [isMissing] is after a try that brought nothing, until it is there after all. */
@Immutable
class Sight(val picture: ImageBitmap?, val isMissing: Boolean = false)

@Composable
fun SourcePictures.sight(ref: PageRef?, wide: Boolean = false): Sight = key(ref) {
    // With a state of its own for each address, one series never has the cover of another while it waits for its own.
    val sight by produceState(Sight(ref?.let { inMemory(it, wide) }, isMissing = ref == null), ref) {
        if (ref != null && value.picture == null) value = Sight(await(ref, wide) { value = Sight(null, isMissing = true) })
    }
    sight
}

/** A picture that comes while somebody looks at its place fades in. One that [isHere] from the start is there at once. */
@Composable
internal fun arriving(ref: PageRef?, isHere: Boolean): Modifier {
    val part = remember(ref) { Animatable(if (isHere) 1f else 0f) }
    LaunchedEffect(part, isHere) { if (isHere) part.animateTo(1f, tween(150)) }
    val isDone by remember(part) { derivedStateOf { part.value == 1f } }
    return if (isDone) Modifier else Modifier.graphicsLayer { alpha = part.value }
}

@Composable
fun SourcePictures.picture(ref: PageRef?, wide: Boolean = false): ImageBitmap? = sight(ref, wide).picture
