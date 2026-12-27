package io.github.abuctf.yomu.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.Shade
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import yomu.sources.catalog.Order

enum class Sort { LAST_READ, TITLE, MOST_READY, ADDED }

enum class Backdrop { BLACK, DARK_GREY }

/** The backup file that Yomu writes again by itself, at [to]. Null if it doesn't. [byItself] is the last time, and [what] was in it then. Since [failedSince] it couldn't be written, 0 if it could. At [soughtAt] somebody has looked for a file to bring back, the last time. */
data class Kept(val to: String? = null, val byItself: Boolean = false, val failedSince: Long = 0, val what: Int = 0, val soughtAt: Long = 0)

@Serializable
data class Prefs(
    /** Up to v0.1.23 the word "look" was for day and night. */
    @SerialName("lit") val look: Look = Look.FULL,
    /** Up to v0.1.25 it was called "sort", and held the last one read for everybody. */
    @SerialName("order") val sort: Sort = Sort.ADDED,
    val newestFirst: Boolean = false,
    /** All chapters are one strip: the next one follows and the one before stands above, without the panel in between. */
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
    /** How fast a strip moves by itself, from 0 to 4. */
    val rollSpeed: Int = 2,
    val onlyWifi: Boolean = true,
    /** How many chapters a new series starts with. */
    val stayAhead: Int = 10,
    /** A chapter that somebody opens without having downloaded it stays on the phone. */
    val keepsOpened: Boolean = true,
    /** What was chosen the last time there was only mobile data. */
    val useMobile: Boolean = false,
    /** Ask MangaBaka as well when searching. It gets the typed words. */
    val lookup: Boolean = true,
    /** Ask GitHub once a day whether there is a newer Yomu. */
    val tellsNewer: Boolean = true,
    /** What was searched for, the last one first. */
    val searches: List<String> = emptyList(),
    /** The popular titles whose official page was opened, the last one first, by their ids in Yomu's list. */
    val titles: List<String> = emptyList(),
    /** Whether Android has asked once if Yomu may show notes. */
    val askedForNotes: Boolean = false,
    /** When the last backup file was written, 0 for never. */
    val savedAt: Long = 0,
    /** Chapters that were read long ago go by themselves when the phone is nearly full. */
    val makesRoom: Boolean = false,
    /** Write down what is read on which day, and for how long. */
    val history: Boolean = true,
    /** What stands first in the lists of the partners' comics. */
    val listOrder: Order = Order.NEWEST,
    /** Those lists leave out what is in the library. */
    val hidesOwn: Boolean = false,
    /** They also have the comics that aren't for children. */
    val showsMature: Boolean = false,
    /** Only means something on this phone, so it is never in the file. */
    @Transient val kept: Kept = Kept(),
) {
    /** They can come from a file that somebody has changed. */
    fun sane() = copy(light = light.coerceIn(0f, 1f), warmth = warmth.coerceIn(0f, 1f), rollSpeed = rollSpeed.coerceIn(0, 4), stayAhead = stayAhead.coerceIn(1, 1000))
}

/** What the user chose, on this phone. Read once at the start, so the first frame already has the right colors. */
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val prefs: StateFlow<Prefs> = state.asStateFlow()

    fun change(block: (Prefs) -> Prefs) {
        val old = state.value
        val new = block(old)
        state.value = new
        store.edit {
            if (old.flow || new.flow) putInt("stripOffers", OFFERS)
            putString("lit", new.look.name)
            putString("order", new.sort.name)
            putBoolean("newestFirst", new.newestFirst)
            putBoolean("flow", new.flow)
            putString("backdrop", new.backdrop.name)
            putBoolean("tapToMove", new.tapToMove)
            putBoolean("twoPages", new.twoPages)
            putBoolean("volumeKeys", new.volumeKeys)
            putBoolean("keepScreenOn", new.keepScreenOn)
            putBoolean("stayUpright", new.stayUpright)
            putBoolean("history", new.history)
            putFloat("light", new.light)
            putFloat("warmth", new.warmth)
            putInt("rollSpeed", new.rollSpeed)
            putBoolean("onlyWifi", new.onlyWifi)
            putInt("stayAhead", new.stayAhead)
            putBoolean("keepsOpened", new.keepsOpened)
            putBoolean("useMobile", new.useMobile)
            putBoolean("lookup", new.lookup)
            putBoolean("tellsNewer", new.tellsNewer)
            putString("searches", new.searches.joinToString("\n"))
            putString("titles", new.titles.joinToString("\n"))
            putBoolean("askedForNotes", new.askedForNotes)
            putLong("savedAt", new.savedAt)
            putBoolean("makesRoom", new.makesRoom)
            putString("listOrder", new.listOrder.name)
            putBoolean("hidesOwn", new.hidesOwn)
            putBoolean("showsMature", new.showsMature)
            putString("savedTo", new.kept.to)
            putBoolean("savedByItself", new.kept.byItself)
            putLong("notSavedSince", new.kept.failedSince)
            putInt("savedWhat", new.kept.what)
            putLong("soughtAt", new.kept.soughtAt)
        }
    }

    /** The colors that the app was closed with. It opens with them, or the first thing to see would be a flash of others. */
    var shade: Shade?
        get() = SHADE.map { store.getInt(it, 0) }.takeIf { all -> all.all { it != 0 } }?.let { (page, lamp, onLamp, onWhite) -> Shade(Color(page), Color(lamp), Color(onLamp), Color(onWhite)) }
        set(new) = store.edit { new?.run { SHADE.zip(listOf(page, lamp, onLamp, onWhite)) { name, color -> putInt(name, color.toArgb()) } } }

    /** Somebody has opened a chapter before, on this phone. */
    var hasRead: Boolean
        get() = store.getBoolean("hasRead", false)
        set(new) = store.edit { putBoolean("hasRead", new) }

    /** At so many ends of a chapter somebody was asked if they want one endless strip. After [OFFERS] of them they know, and so does everybody who has had one. */
    var stripOffers: Int
        get() = store.getInt("stripOffers", 0)
        set(new) = store.edit { putInt("stripOffers", new) }

    /** The chapter that was open when Yomu left the screen, and when that was. Null if it was something else. */
    var leftOpen: Pair<Long, Long>?
        get() = store.getLong("openChapter", 0).takeIf { it != 0L }?.let { it to store.getLong("openAt", 0) }
        set(new) = store.edit {
            putLong("openChapter", new?.first ?: 0)
            putLong("openAt", new?.second ?: 0)
        }

    private fun load(): Prefs {
        val base = Prefs()
        return Prefs(
            // Who wanted it dark all day still does.
            look = pick("lit", if (store.getString("look", null) == "NIGHT") Look.DIMMED else base.look),
            // Who had picked another order than the one from before keeps it.
            sort = pick("order", pick("sort", Sort.LAST_READ).takeIf { it != Sort.LAST_READ } ?: base.sort),
            newestFirst = store.getBoolean("newestFirst", base.newestFirst),
            flow = store.getBoolean("flow", base.flow),
            backdrop = pick("backdrop", base.backdrop),
            tapToMove = store.getBoolean("tapToMove", base.tapToMove),
            twoPages = store.getBoolean("twoPages", base.twoPages),
            volumeKeys = store.getBoolean("volumeKeys", base.volumeKeys),
            keepScreenOn = store.getBoolean("keepScreenOn", base.keepScreenOn),
            stayUpright = store.getBoolean("stayUpright", base.stayUpright),
            history = store.getBoolean("history", base.history),
            light = store.getFloat("light", base.light),
            warmth = store.getFloat("warmth", base.warmth),
            rollSpeed = store.getInt("rollSpeed", base.rollSpeed),
            onlyWifi = store.getBoolean("onlyWifi", base.onlyWifi),
            // Up to v0.1.18 the number only meant something next to this word, and everybody else had 20 without having chosen it.
            stayAhead = store.getInt("stayAhead", if (store.getString("keep", null) == Keep.NEXT.name) store.getInt("ahead", base.stayAhead) else base.stayAhead),
            keepsOpened = store.getBoolean("keepsOpened", base.keepsOpened),
            useMobile = store.getBoolean("useMobile", base.useMobile),
            lookup = store.getBoolean("lookup", base.lookup),
            tellsNewer = store.getBoolean("tellsNewer", base.tellsNewer),
            searches = store.getString("searches", null).orEmpty().split('\n').filter { it.isNotEmpty() },
            titles = store.getString("titles", null).orEmpty().split('\n').filter { it.isNotEmpty() },
            askedForNotes = store.getBoolean("askedForNotes", false),
            savedAt = store.getLong("savedAt", 0),
            makesRoom = store.getBoolean("makesRoom", base.makesRoom),
            listOrder = pick("listOrder", base.listOrder),
            hidesOwn = store.getBoolean("hidesOwn", base.hidesOwn),
            showsMature = store.getBoolean("showsMature", base.showsMature),
            kept = Kept(store.getString("savedTo", null), store.getBoolean("savedByItself", false), store.getLong("notSavedSince", 0), store.getInt("savedWhat", 0), store.getLong("soughtAt", 0)),
        ).sane()
    }

    companion object {
        const val OFFERS = 3
        private val SHADE = listOf("page", "lamp", "onLamp", "onWhite")
    }

    private inline fun <reified T : Enum<T>> pick(name: String, other: T): T =
        store.getString(name, null)?.let { saved -> enumValues<T>().firstOrNull { it.name == saved } } ?: other
}
