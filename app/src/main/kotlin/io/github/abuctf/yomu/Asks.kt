package io.github.abuctf.yomu

import android.database.sqlite.SQLiteException
import android.os.SystemClock
import io.github.abuctf.yomu.data.DownloadDao
import io.github.abuctf.yomu.data.LibraryDao
import io.github.abuctf.yomu.data.Note
import io.github.abuctf.yomu.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What Yomu asks for by itself, without being asked. If several are due, the first one here goes first. */
enum class Ask {
    /** The three steps for a phone that stops downloads. */
    STEPS,

    /** Whether Yomu may show notifications. */
    NOTES,

    /** Android has brought the library to a new phone, and the chapters aren't there yet. */
    MOVED,
}

/** Under this it is written down that it was asked. */
internal val Ask.key get() = "asked $name"

/**
 * Lets one question through in a visit, and each of them once in all. A visit ends when Yomu was out of sight for half an hour.
 * Who has no turn asks again in the next visit, if it is still due then.
 */
class Asks(
    private val dao: DownloadDao, private val rows: LibraryDao, private val settings: Settings, isSeen: StateFlow<Boolean>, private val isReading: StateFlow<Boolean>, private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis, private val running: () -> Long = SystemClock::elapsedRealtime,
) {
    private val turn = Mutex()
    private val due = HashSet<Ask>()

    /** Whether something was asked in this visit. Null until that was looked up, because the visit can have begun before Android closed Yomu. */
    private var hasAsked: Boolean? = null
    private var leftAt = 0L

    init {
        scope.launch {
            isSeen.drop(1).collect { isHere ->
                turn.withLock {
                    if (!isHere) {
                        leftAt = running()
                        if (hasAsked == true) write(VISIT, now().toString())
                    } else if (leftAt > 0 && running() - leftAt >= VISIT_ENDS) hasAsked = false
                }
            }
        }
    }

    /** True if this may be asked now. Then it counts as asked. */
    suspend fun mayAsk(what: Ask): Boolean {
        if (wasAsked(what)) return false
        turn.withLock { due += what }
        try {
            // Whatever else is due in the same moment.
            delay(TOGETHER)
            return turn.withLock { isItsTurn(what).also { if (it) asked(what) } }
        } finally {
            turn.withLock { due -= what }
        }
    }

    /**
     * True once, for somebody who has just switched on what only a notification can tell. That is its own reason to ask, whatever else was asked in this visit.
     * It counts as the one time that [Ask.NOTES] is asked.
     */
    suspend fun mayAskNow(): Boolean = turn.withLock { !wasAsked(Ask.NOTES).also { if (!it) asked(Ask.NOTES) } }

    private suspend fun isItsTurn(what: Ask): Boolean {
        if (hasAsked == null) hasAsked = dao.note(VISIT)?.toLongOrNull()?.let { now() - it in 0 until VISIT_ENDS } == true
        // The three steps belong to the download that somebody has just started.
        return hasAsked == false && due.none { it < what } && !isReading.value && (what == Ask.STEPS || rows.hasRead())
    }

    private suspend fun asked(what: Ask) {
        hasAsked = true
        if (what == Ask.NOTES) settings.change { it.copy(askedForNotes = true) } else write(what.key, now().toString())
        write(VISIT, now().toString())
    }

    private suspend fun wasAsked(what: Ask) = if (what == Ask.NOTES) settings.prefs.value.askedForNotes else dao.note(what.key) != null

    private suspend fun write(key: String, value: String) = withContext(Dispatchers.IO) {
        try {
            dao.write(listOf(Note(key, value)))
        } catch (_: SQLiteException) {
            // The phone is full. Then it is only known until Yomu is closed.
        }
    }

    private companion object {
        const val VISIT = "asked"
        const val VISIT_ENDS = 30 * 60_000L
        const val TOGETHER = 300L
    }
}
