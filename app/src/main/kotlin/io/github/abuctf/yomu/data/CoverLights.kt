package io.github.abuctf.yomu.data

import android.database.sqlite.SQLiteException
import io.github.abuctf.yomu.look.ComicLight
import java.security.MessageDigest
import yomu.source.PageRef

/** What a picture from a source is called on this phone. Not by its address, because that can hold a key. */
fun fileName(ref: PageRef): String = MessageDigest.getInstance("SHA-256").digest(ref.url.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

/** The two colors of covers of series that aren't in the library. Each is worked out once, when it is first shown, and a series that comes into the library has them from its first moment. */
class CoverLights(private val dao: LibraryDao) {
    suspend fun of(cover: PageRef): ComicLight? = dao.coverLight(fileName(cover))?.tones?.takeIf { it.rule == ComicLight.RULE }?.light

    suspend fun keep(cover: PageRef, light: ComicLight) = try {
        dao.save(CoverLight(fileName(cover), light.tones()))
    } catch (_: SQLiteException) {
        // The phone is full. They are worked out again the next time.
    }
}
