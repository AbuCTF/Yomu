package io.github.abuctf.yomu.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.core.content.edit
import io.github.abuctf.yomu.MainActivity
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.downloads.Calm
import io.github.abuctf.yomu.downloads.Queue
import io.github.abuctf.yomu.downloads.Stand
import io.github.abuctf.yomu.downloads.Trouble
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.library.rangeWords
import io.github.abuctf.yomu.library.troubles
import io.github.abuctf.yomu.look.ComicLight
import java.util.UUID
import yomu.engine.Status

/** What a note shows of its comic besides words: the color of its lamp for the buttons and the line, and a picture. */
class Sight(val lamp: Int, val picture: Bitmap? = null)

/** What Yomu says outside of its own screens: what is arriving, which chapters are new here, and that something waits for Wi-Fi. */
class Notes(private val context: Context, private val lamp: () -> Int = { ComicLight.PEPPER_AND_CARROT.shine().lamp }) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(QUIET, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "What is arriving right now"
            setShowBadge(false)
        })
        // Nobody is woken for a comic, unless they asked for it. Whoever had switched the old channel off keeps both of these off.
        val isOff = manager.getNotificationChannel("ready")?.importance == NotificationManager.IMPORTANCE_NONE
        manager.createNotificationChannel(NotificationChannel(NEWS, "Chapters that arrived", if (isOff) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_LOW).apply { description = "Always without a sound" })
        manager.createNotificationChannel(NotificationChannel(ASKED, "What you asked to hear about", if (isOff) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_DEFAULT).apply { description = "“Tell me when it’s ready” and “Get it when I’m online”" })
        manager.deleteNotificationChannel("ready")
    }

    val areAllowed: Boolean get() = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Stands in everything that [open] makes, and nobody else knows it. Any app can open Yomu and say where to, and only this tells it from a tap on a note. */
    private val secret: String by lazy {
        val store = context.getSharedPreferences("background", Context.MODE_PRIVATE)
        store.getString(SECRET, null) ?: UUID.randomUUID().toString().also { store.edit { putString(SECRET, it) } }
    }

    /** From a note or a widget of ours. */
    fun isOurs(intent: Intent): Boolean = intent.getStringExtra(SECRET) == secret

    /** Goes with the job that downloads. Android wants to see it before anything is known. [lastPageAt] is what it counts its age from, so it stays true if the phone freezes the app. */
    fun arriving(calm: Calm? = null, sight: Sight? = null, trouble: Trouble? = null, lastPageAt: Long = 0): Notification {
        val now = calm?.arrives
        val note = note(QUIET, sight).setOngoing(true).setCategory(Notification.CATEGORY_PROGRESS).setContentIntent(open(1) { putExtra(TO, DOWNLOADS) })
        // Android 12 and newer would hold it back for ten seconds, and the user has just pressed Download.
        if (Build.VERSION.SDK_INT >= 31) note.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (now == null) return note.setContentTitle("Downloading").build()
        if (lastPageAt > 0) note.setWhen(lastPageAt).setShowWhen(true)
        // Beside the name of the app there is room for it at any size of text. After the pages it would be cut in the middle.
        val after = Queue(calm.all.values).coming.size - 1
        if (after > 0) note.setSubText("$after more")
        val slow = calm.going.words
        val name = now.label.chapterTitle.ifEmpty { now.words() }
        // Whatever the title leaves out: the number of a chapter that has a name, and the comic if all it has is a number.
        val which = when {
            trouble != null -> "${now.label.seriesTitle}, ${now.lowWords()}"
            slow != null && now.pageWords() != null -> null
            now.label.number != null && now.label.chapterTitle.isNotEmpty() -> now.words()
            else -> now.label.seriesTitle
        }
        note.setContentTitle(trouble?.line ?: name)
        note.says(listOfNotNull(which, now.pageWords(), slow).joinToString(", "))
        if (now.total > 0) note.setProgress(now.total, now.done, false) else note.setProgress(1, 0, true)
        note.addAction(action("Pause", Press.PAUSE))
        note.addAction(action("Stop", Press.STOP))
        return note.build()
    }

    /** It stands right beside "Pause", and a whole queue is gone with one press. So there is a way back, also to the word about those that somebody has [waited] for. */
    fun stopped(chapters: List<Long>, waited: Set<Long> = emptySet(), sight: Sight? = null) = post(
        STOPPED, null,
        note(QUIET, sight).setContentTitle("${countWords(chapters.size, "download")} stopped").says("What has arrived stays").setAutoCancel(true)
            .setContentIntent(open(6) { putExtra(TO, DOWNLOADS) }).addAction(action("Undo", Press.UNDO) { putExtra(CHAPTERS, chapters.toLongArray()).putExtra(WAITED, waited.toLongArray()) }).build(),
    )

    fun show(note: Notification) = post(ARRIVING, null, note)

    /** Something is still missing, and only another network can bring it. It belongs to this [comic], or to several if that is null. */
    fun waitsForWifi(count: Int, canUseMobile: Boolean, comic: String? = null, sight: Sight? = null) = post(
        WAITING, null,
        note(QUIET, sight).setContentTitle("Waiting for Wi-Fi").says(listOfNotNull(comic, "${countWords(count, "chapter")} left").joinToString(", "), "It carries on by itself").setAutoCancel(true)
            .setContentIntent(open(2) { putExtra(TO, DOWNLOADS) }).apply { if (canUseMobile) addAction(action("Use mobile data", Press.MOBILE)) }.build(),
    )

    /** These [came] while nobody was looking. The others of its [rows] were here before. [missing] ones don't come by themselves. */
    fun ready(seriesId: Long, title: String, rows: List<ChapterRow>, came: List<ChapterRow>, missing: Int, sight: Sight? = null) {
        // Where somebody is. If that one isn't here, the first of the new ones.
        val next = rows.next()?.takeIf { it.chapter.isHere } ?: came.first()
        post(
            READY_ID, "$seriesId",
            note(NEWS, sight).setContentTitle("${countWords(came.size, "new chapter")} ${if (came.size == 1) "is" else "are"} here").setAutoCancel(true)
                .says(listOfNotNull(title, whichWords(came.map { it.chapter }, rows)).joinToString(", "), if (missing > 0) "${countWords(missing, "chapter")} ${if (missing == 1) "needs" else "need"} you, see Downloads" else null)
                .setContentIntent(open(3) { putExtra(SERIES, seriesId) }).addAction(read(next.chapter)).build(),
        )
    }

    /** The one that somebody is waiting for. It can have come with a page missing. */
    fun ready(chapter: Chapter, title: String, sight: Sight? = null) {
        if (!chapter.isHere) return
        val more = chapter.troubles().ifEmpty { listOfNotNull(chapter.title.takeIf { it != chapter.label() }) }
        post(
            READY_ID, "chapter ${chapter.id}",
            note(ASKED, sight).setContentTitle("$title, ${chapter.lowLabel()} is ready").says(more.joinToString(", ").replaceFirstChar { it.uppercase() }).setAutoCancel(true)
                .setContentIntent(open(5) { putExtra(SERIES, chapter.seriesId).putExtra(CHAPTER, chapter.id) }).addAction(read(chapter)).build(),
        )
    }

    /** Whoever has the app open sees all of this there. */
    fun clear() {
        manager.cancel(WAITING)
        manager.cancel(STOPPED)
        manager.activeNotifications.filter { it.id == READY_ID }.forEach { manager.cancel(it.tag, it.id) }
    }

    fun stopWaiting() = manager.cancel(WAITING)

    fun forgetStopped() = manager.cancel(STOPPED)

    private fun post(id: Int, tag: String?, note: Notification) {
        if (areAllowed) manager.notify(tag, id, note)
    }

    private fun note(channel: String, sight: Sight?) =
        Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_note).setColor(sight?.lamp ?: lamp()).setLargeIcon(sight?.picture).setOnlyAlertOnce(true)

    /** One or two short sentences. Folded out, the note has room for all of them. */
    private fun Notification.Builder.says(first: String, second: String? = null): Notification.Builder {
        val text = if (second == null) first else "$first. $second."
        return setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
    }

    private fun read(chapter: Chapter) = Notification.Action.Builder(null, "Read ${chapter.lowLabel()}", open(4) { putExtra(SERIES, chapter.seriesId).putExtra(CHAPTER, chapter.id) }).build()

    /** [Intent.filterEquals] doesn't look at extras, so each kind needs a number, and each series and chapter an address. */
    fun open(kind: Int, extras: Intent.() -> Intent): PendingIntent =
        PendingIntent.getActivity(context, kind, intent(extras), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Only for something that no other app can look into, because of what stands in it. */
    fun intent(extras: Intent.() -> Intent): Intent {
        val intent = Intent(context, MainActivity::class.java).setAction("open").extras().putExtra(SECRET, secret).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val series = intent.getLongExtra(SERIES, 0)
        if (series != 0L) intent.setAction("open $series ${intent.getLongExtra(CHAPTER, 0)}")
        return intent
    }

    private fun action(label: String, what: String, extras: Intent.() -> Intent = { this }) = Notification.Action.Builder(null, label, press(what, extras)).build()

    /** What [Press] does. */
    fun press(what: String, extras: Intent.() -> Intent = { this }): PendingIntent =
        PendingIntent.getBroadcast(context, 0, Intent(context, Press::class.java).setAction(what).extras(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    companion object {
        const val ARRIVING = 1
        const val TO = "yomu.to"
        const val DOWNLOADS = "downloads"
        const val DISCOVER = "discover"
        const val LIBRARY = "library"
        const val SEARCH = "search"
        const val GO_ON = "yomu.go on"

        /** In the chapter of a [SERIES] that comes next by then. */
        const val READ_ON = "yomu.read on"
        const val SERIES = "yomu.series"
        const val CHAPTER = "yomu.chapter"
        const val CHAPTERS = "yomu.chapters"
        const val WAITED = "yomu.waited"
        private const val SECRET = "secret"
        private const val WAITING = 2
        private const val READY_ID = 3
        private const val STOPPED = 4
        private const val QUIET = "downloads"
        private const val NEWS = "news"
        private const val ASKED = "asked"
    }
}

/** What arrives, or goes on first. Those that need somebody don't come by themselves, so one that does goes before them. */
internal val Calm.arrives: Status? get() = now?.takeIf { it.why?.needsYou != true } ?: Queue(all.values).now

/** Nothing comes, and nobody knows why. */
internal val Stand.words: String? get() = when (this) {
    Stand.SLOW -> "slow right now"
    Stand.AGAIN -> "starting again"
    Stand.DONE, Stand.GOING, Stand.WAITING -> null
}

/** All of it is on this phone, except for pages that its source has lost. */
internal val Chapter.isHere: Boolean get() = state == State.READY || state == State.FLAWED

private fun Status.lowWords() = words().let { if (label.number != null) it.replaceFirstChar(Char::lowercase) else it }

/** "Chapters 21 to 30", or "chapters 3, 5 and 6". Nothing if there are too many to name them all. */
private fun whichWords(some: List<Chapter>, all: List<ChapterRow>): String? {
    val numbers = some.mapNotNull { it.number }
    return when {
        some.size == 1 -> some.single().lowLabel()
        some.size > 2 && rangeWords(some, all) != null -> "chapters ${rangeWords(some, all)}"
        some.size > 4 || numbers.size < some.size -> null
        else -> "chapters ${numbers.dropLast(1).joinToString(", ")} and ${numbers.last()}"
    }
}
