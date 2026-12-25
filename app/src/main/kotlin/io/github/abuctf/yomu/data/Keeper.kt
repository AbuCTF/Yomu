package io.github.abuctf.yomu.data

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.core.net.toUri
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Keeps what can't be downloaded again: in the backup file that somebody has made, and in the [Copies] on this phone. */
class Keeper(context: Context, private val db: Db, private val settings: Settings, private val backup: Backup, private val free: () -> Long, private val copies: Copies = Copies(context), private val now: () -> Long = System::currentTimeMillis) {
    private val resolver = context.contentResolver
    private val saving = Mutex()

    private val _damage = MutableStateFlow(copies.damage()?.takeIf { !it.isSeen })

    /** What to tell somebody whose library was damaged. */
    val damage: StateFlow<Damage?> = _damage

    /** Android only finds a damage when it opens the library, or reads that part of it. That can be long after the app was started. */
    suspend fun lookForDamage() = withContext(Dispatchers.IO) { _damage.value = copies.damage()?.takeIf { !it.isSeen } }

    fun damageSeen() {
        copies.seen()
        _damage.value = null
    }

    /** Somebody has picked a place for the file. From now on it is written again by itself, if Android lets Yomu keep that place. */
    suspend fun saveTo(place: Uri): Boolean = saving.withLock {
        withContext(Dispatchers.IO) {
            val made = backup.make()
            if (!write(place, made.bytes)) return@withContext false
            val isKept = runCatching { resolver.takePersistableUriPermission(place, BOTH_WAYS) }.isSuccess
            settings.prefs.value.kept.to?.takeIf { it != "$place" }?.let(::letGo)
            settings.change { it.copy(savedAt = now(), kept = Kept(to = "$place".takeIf { isKept }, what = made.what)) }
            // It has nothing that the library doesn't have.
            copies.back()
            true
        }
    }

    /** The file stays as it is. */
    fun stopSaving() {
        settings.prefs.value.kept.to?.let(::letGo)
        settings.change { it.copy(kept = it.kept.copy(to = null, failedSince = 0)) }
    }

    private fun letGo(place: String) {
        runCatching { resolver.releasePersistableUriPermission(place.toUri(), BOTH_WAYS) }
    }

    /**
     * Somebody looks for a file to bring back. It may be the very one that Yomu writes, and have what isn't on this phone any more. Android's picker covers the app,
     * which is the same as leaving it, so the file stays as it is for a day. Written down, because Android can end the app behind the picker, and nobody finds a file at the first try.
     */
    fun seek() = settings.change { it.copy(kept = it.kept.copy(soughtAt = now())) }

    /** What is in the file at [place] is in the library again. Null if it can't be read. */
    suspend fun bringBack(place: Uri): Backup.Result? = saving.withLock { withContext(Dispatchers.IO) {
        read(place, withSettings = true).also { if (it is Backup.Result.Done && "$place" == settings.prefs.value.kept.to) copies.back() }
    } }

    /** Nobody looks at the app any more. */
    suspend fun leave() = withContext(Dispatchers.IO) {
        lookForDamage()
        try {
            copies.make(db, now(), free())
        } catch (_: IOException) {
            // Tomorrow, then.
        } catch (_: SQLiteException) {
            // The same.
        }
        try {
            saveByItself()
        } catch (_: SQLiteException) {
            // Nothing was written, and the file is the same as before.
        }
    }

    /** At most once a day, and only if something is different. It never takes the place of more than it has itself: not while the library is empty, and after a damage not before all that was in the file is back. */
    private suspend fun saveByItself() = saving.withLock {
        val kept = settings.prefs.value.kept
        val place = kept.to?.toUri() ?: return@withLock
        if (Copies.day(settings.prefs.value.savedAt) == Copies.day(now()) || !db.library().hasSeries()) return@withLock
        if (now() - kept.soughtAt in 0 until DAY) return@withLock
        val damage = copies.damage()?.takeIf { !it.isBack }
        if (damage != null && db.library().lastRead() < damage.at) return@withLock
        val isBack = damage == null || (read(place, withSettings = false) is Backup.Result.Done).also { if (it) copies.back() }
        val isDone = isBack && backup.make().let { made ->
            if (made.what == kept.what && kept.failedSince == 0L) return@withLock
            // A file that is written anew is empty for a moment, and on a full phone it would stay so.
            (free() > SPARE && write(place, made.bytes)).also { done -> if (done) settings.change { it.copy(savedAt = now(), kept = Kept(kept.to, byItself = true, what = made.what)) } }
        }
        if (!isDone && kept.failedSince == 0L) settings.change { it.copy(kept = it.kept.copy(failedSince = now())) }
    }

    private suspend fun read(place: Uri, withSettings: Boolean): Backup.Result? = try {
        resolver.openInputStream(place)?.use { backup.bringBack(it, withSettings) }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** All of it is in memory by now, so nothing can go wrong halfway but the place itself. "wt", or a shorter file would keep the end of the longer one before it. */
    private fun write(place: Uri, bytes: ByteArray): Boolean = try {
        resolver.openOutputStream(place, "wt")?.use { it.write(bytes) } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        // The app that had the file is gone.
        false
    }

    private companion object {
        const val BOTH_WAYS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val SPARE = 50_000_000L
        const val DAY = 24 * 3_600_000L
    }
}
