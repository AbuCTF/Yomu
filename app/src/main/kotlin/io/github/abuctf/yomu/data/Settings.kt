package io.github.abuctf.yomu.data

import android.content.Context
import androidx.core.content.edit
import io.github.abuctf.yomu.look.Look
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

enum class Sort { LAST_READ, TITLE, MOST_READY, ADDED }

enum class Backdrop { BLACK, DARK_GREY }

@Serializable
data class Prefs(
    val look: Look = Look.PHONE,
    val sort: Sort = Sort.LAST_READ,
    val newestFirst: Boolean = false,
    /** Go straight on into the next chapter, without the panel in between. */
    val flow: Boolean = false,
    val backdrop: Backdrop = Backdrop.BLACK,
    val tapToMove: Boolean = false,
    /** A book lies open, two pages side by side. */
    val twoPages: Boolean = false,
    val volumeKeys: Boolean = false,
    val keepScreenOn: Boolean = true,
    val stayUpright: Boolean = true,
    /** 1 is the phone's own brightness, 0 the darkest. */
    val light: Float = 1f,
    /** 0 is off. */
    val warmth: Float = 0f,
    val onlyWifi: Boolean = true,
    /** What a new series starts with. */
    val keep: Keep = Keep.ALL,
    val ahead: Int = 20,
    val newToo: Boolean = true,
    /** Ask MangaBaka as well when searching. It gets the typed words. */
    val lookup: Boolean = true,
    /** What was searched for, the last one first. */
    val searches: List<String> = emptyList(),
    /** Whether Android has asked once if Yomu may show notes. */
    val askedForNotes: Boolean = false,
    /** When the last backup file was written, 0 for never. */
    val savedAt: Long = 0,
) {
    /** They can come from a file that somebody has changed. */
    fun sane() = copy(light = light.coerceIn(0f, 1f), warmth = warmth.coerceIn(0f, 1f), ahead = ahead.coerceIn(1, 1000))
}

/** What the user chose, on this phone. Read once at the start, so the first frame already has the right colors. */
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val prefs: StateFlow<Prefs> = state.asStateFlow()

    fun change(block: (Prefs) -> Prefs) {
        val new = block(state.value)
        state.value = new
        store.edit {
            putString("look", new.look.name)
            putString("sort", new.sort.name)
            putBoolean("newestFirst", new.newestFirst)
            putBoolean("flow", new.flow)
            putString("backdrop", new.backdrop.name)
            putBoolean("tapToMove", new.tapToMove)
            putBoolean("twoPages", new.twoPages)
            putBoolean("volumeKeys", new.volumeKeys)
            putBoolean("keepScreenOn", new.keepScreenOn)
            putBoolean("stayUpright", new.stayUpright)
            putFloat("light", new.light)
            putFloat("warmth", new.warmth)
            putBoolean("onlyWifi", new.onlyWifi)
            putString("keep", new.keep.name)
            putInt("ahead", new.ahead)
            putBoolean("newToo", new.newToo)
            putBoolean("lookup", new.lookup)
            putString("searches", new.searches.joinToString("\n"))
            putBoolean("askedForNotes", new.askedForNotes)
            putLong("savedAt", new.savedAt)
        }
    }

    private fun load(): Prefs {
        val base = Prefs()
        return Prefs(
            look = pick("look", base.look),
            sort = pick("sort", base.sort),
            newestFirst = store.getBoolean("newestFirst", base.newestFirst),
            flow = store.getBoolean("flow", base.flow),
            backdrop = pick("backdrop", base.backdrop),
            tapToMove = store.getBoolean("tapToMove", base.tapToMove),
            twoPages = store.getBoolean("twoPages", base.twoPages),
            volumeKeys = store.getBoolean("volumeKeys", base.volumeKeys),
            keepScreenOn = store.getBoolean("keepScreenOn", base.keepScreenOn),
            stayUpright = store.getBoolean("stayUpright", base.stayUpright),
            light = store.getFloat("light", base.light),
            warmth = store.getFloat("warmth", base.warmth),
            onlyWifi = store.getBoolean("onlyWifi", base.onlyWifi),
            keep = pick("keep", base.keep),
            ahead = store.getInt("ahead", base.ahead),
            newToo = store.getBoolean("newToo", base.newToo),
            lookup = store.getBoolean("lookup", base.lookup),
            searches = store.getString("searches", null).orEmpty().split('\n').filter { it.isNotEmpty() },
            askedForNotes = store.getBoolean("askedForNotes", false),
            savedAt = store.getLong("savedAt", 0),
        ).sane()
    }

    private inline fun <reified T : Enum<T>> pick(name: String, other: T): T =
        store.getString(name, null)?.let { saved -> enumValues<T>().firstOrNull { it.name == saved } } ?: other
}
