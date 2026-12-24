package io.github.abuctf.yomu.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import io.github.abuctf.yomu.MainActivity
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.downloads.Queue
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.library.troubles
import yomu.engine.Status

/** What Yomu says outside of its own screens: what is arriving, that a series is ready, and that something waits for Wi-Fi. */
class Notes(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(QUIET, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "What is arriving right now"
            setShowBadge(false)
        })
        manager.createNotificationChannel(NotificationChannel(READY, "Ready to read", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "When all chapters you asked for are on your phone" })
    }

    val areAllowed: Boolean get() = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Goes with the job that downloads. Android wants to see it before anything is known. */
    fun arriving(all: Collection<Status> = emptyList()): Notification {
        val queue = Queue(all)
        val now = queue.now
        val note = note(QUIET).setOngoing(true).setCategory(Notification.CATEGORY_PROGRESS).setContentIntent(open(1) { putExtra(TO, DOWNLOADS) })
        // Android 12 and newer would hold it back for ten seconds, and the user has just pressed Download.
        if (Build.VERSION.SDK_INT >= 31) note.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (now == null) return note.setContentTitle("Downloading").build()
        val after = queue.next.sumOf { it.chapters.size }
        val chapter = now.words().let { if (now.label.number != null) it.replaceFirstChar(Char::lowercase) else it }
        val why = now.why.takeIf { !now.active }
        note.setContentTitle(if (why == null) "Downloading $chapter of ${now.label.seriesTitle}" else why.words("The source", now.until))
        note.setContentText(listOfNotNull(now.pageWords()?.replaceFirstChar(Char::uppercase), if (after > 0) "${countWords(after, "chapter")} after it" else null).joinToString(", "))
        if (now.total > 0) note.setProgress(now.total, now.done, false) else note.setProgress(1, 0, true)
        note.addAction(action("Pause", Press.PAUSE))
        note.addAction(action("Cancel", Press.CANCEL))
        return note.build()
    }

    /** It stands right beside "Pause", and a whole queue is gone with one press. So there is a way back. */
    fun cancelled(chapters: List<Long>) = post(
        CANCELLED, null,
        note(QUIET).setContentTitle("${countWords(chapters.size, "download")} cancelled").setContentText("Chapters that are ready stay").setAutoCancel(true)
            .setContentIntent(open(6) { putExtra(TO, DOWNLOADS) }).addAction(action("Undo", Press.UNDO) { putExtra(CHAPTERS, chapters.toLongArray()) }).build(),
    )

    fun show(note: Notification) = post(ARRIVING, null, note)

    /** Something is still missing, and only another network can bring it. */
    fun waitsForWifi(count: Int, canUseMobile: Boolean) = post(
        WAITING, null,
        note(QUIET).setContentTitle("Waiting for Wi-Fi").setContentText("${countWords(count, "chapter")} left. It carries on by itself.").setAutoCancel(true)
            .setContentIntent(open(2) { putExtra(TO, DOWNLOADS) }).apply { if (canUseMobile) addAction(action("Use mobile data once", Press.MOBILE)) }.build(),
    )

    /** [arrived] of its chapters came while nobody was looking. The others were here before. [missing] ones don't come by themselves. */
    fun ready(seriesId: Long, title: String, rows: List<ChapterRow>, arrived: Int, missing: Int) {
        val here = rows.count { it.chapter.state != io.github.abuctf.yomu.data.State.AWAY }
        val words = countWords(arrived, "chapter")
        val verb = if (arrived == 1) "is" else "are"
        val next = rows.next()
        val note = note(READY).setContentTitle(if (missing == 0) "$title is ready" else "$words of $title arrived").setAutoCancel(true)
            .setContentText(if (missing > 0) "${countWords(missing, "chapter")} ${if (missing == 1) "needs" else "need"} you, see Downloads" else if (arrived > 1 && arrived >= rows.size) "All $words are on your phone" else if (arrived >= here) "$words $verb on your phone" else "${words.replaceFirst(" ", " more ")} $verb on your phone")
            .setContentIntent(open(3) { putExtra(SERIES, seriesId) })
        if (next != null && next.chapter.state != io.github.abuctf.yomu.data.State.AWAY) {
            note.addAction(Notification.Action.Builder(null, "Read ${next.chapter.lowLabel()}", open(4) { putExtra(SERIES, seriesId).putExtra(CHAPTER, next.chapter.id) }).build())
        }
        post(READY_ID, "$seriesId", note.build())
    }

    /** The one that somebody is waiting for. It can have come with a page missing, and then "ready" would be too much. */
    fun ready(chapter: Chapter, title: String) {
        val isWhole = chapter.state == io.github.abuctf.yomu.data.State.READY
        if (!isWhole && chapter.state != io.github.abuctf.yomu.data.State.FLAWED) return
        val text = if (isWhole) "All ${countWords(chapter.pages, "page")} are on your phone" else chapter.troubles().joinToString(". ")
        post(
            READY_ID, "chapter ${chapter.id}",
            note(READY).setContentTitle("${chapter.label()} of $title is ${if (isWhole) "ready" else "here"}").setContentText(text).setAutoCancel(true)
                .setContentIntent(open(5) { putExtra(SERIES, chapter.seriesId).putExtra(CHAPTER, chapter.id) }).build(),
        )
    }

    /** Whoever has the app open sees all of this there. */
    fun clear() {
        manager.cancel(WAITING)
        manager.cancel(CANCELLED)
        manager.activeNotifications.filter { it.id == READY_ID }.forEach { manager.cancel(it.tag, it.id) }
    }

    fun stopWaiting() = manager.cancel(WAITING)

    fun forgetCancelled() = manager.cancel(CANCELLED)

    private fun post(id: Int, tag: String?, note: Notification) {
        if (areAllowed) manager.notify(tag, id, note)
    }

    private fun note(channel: String) = Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_note).setColor(0xFF1F7F72.toInt()).setOnlyAlertOnce(true)

    /** [Intent.filterEquals] doesn't look at extras, so each kind needs a number, and each series and chapter an address. */
    private fun open(kind: Int, extras: Intent.() -> Intent): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).setAction("open").extras().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val series = intent.getLongExtra(SERIES, 0)
        if (series != 0L) intent.setAction("open $series ${intent.getLongExtra(CHAPTER, 0)}")
        return PendingIntent.getActivity(context, kind, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun action(label: String, what: String, extras: Intent.() -> Intent = { this }) = Notification.Action.Builder(
        null, label, PendingIntent.getBroadcast(context, 0, Intent(context, Press::class.java).setAction(what).extras(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
    ).build()

    companion object {
        const val ARRIVING = 1
        const val TO = "yomu.to"
        const val DOWNLOADS = "downloads"
        const val SERIES = "yomu.series"
        const val CHAPTER = "yomu.chapter"
        const val CHAPTERS = "yomu.chapters"
        private const val WAITING = 2
        private const val READY_ID = 3
        private const val CANCELLED = 4
        private const val QUIET = "downloads"
        private const val READY = "ready"
    }
}
