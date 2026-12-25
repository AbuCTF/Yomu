package io.github.abuctf.yomu

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import io.github.abuctf.yomu.background.Background
import io.github.abuctf.yomu.data.Backup
import io.github.abuctf.yomu.data.ComicFiles
import io.github.abuctf.yomu.data.Covers
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Hardware
import io.github.abuctf.yomu.downloads.Line
import io.github.abuctf.yomu.downloads.PhoneVault
import io.github.abuctf.yomu.downloads.Sources
import io.github.abuctf.yomu.downloads.Vault
import io.github.abuctf.yomu.search.Finder
import io.github.abuctf.yomu.search.ServerLists
import io.github.abuctf.yomu.search.SourcePictures
import io.github.abuctf.yomu.widget.Widgets
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.plus
import okhttp3.OkHttpClient
import yomu.engine.Clock
import yomu.engine.FileDisk
import yomu.engine.HttpFetcher
import yomu.sources.open.PepperCarrotSource
import yomu.sources.search.MangaBakaLookup
import yomu.sources.search.TitleLookup
import yomu.sources.shelf.Inside
import yomu.sources.shelf.Shelf

/** Everything that lives as long as the app does. */
class Graph(
    context: Context,
    db: Db = Db.open(context),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Pages go straight to the graphics chip. Tests draw without one. */
    val graphicsMemory: Boolean = true,
    /** Made only when something is downloaded or looked for. */
    hardware: (OkHttpClient) -> Hardware = { phone(context, it) },
    vault: Vault = PhoneVault(),
    /** What is inside the app, and comes without a connection. */
    inside: Inside = Inside(),
    shelf: (OkHttpClient) -> Shelf = { http -> File(context.filesDir, "shelf").let { Shelf(http, it, live = listOf(PepperCarrotSource(http, inside = inside, folder = it)), inside = inside) } },
    lookup: (OkHttpClient) -> TitleLookup = { MangaBakaLookup(it) },
) {
    /** Something couldn't be written, because the phone is full. Whoever started it doesn't have to think of that. */
    val isFull = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val scope: CoroutineScope = scope + CoroutineExceptionHandler { _, e -> if (e is IOException || e is SQLiteException) isFull.tryEmit(Unit) else throw e }

    val settings = Settings(context)
    private val files = ComicFiles(context)
    val library = Library(context, db, files, Covers(context), this.scope)
    val backup = Backup(db.library(), settings)
    val http by lazy { OkHttpClient.Builder().addInterceptor(inside).build() }

    /** The comics that Yomu knows from the start. The first look at it reads the list, so not on the main thread. */
    val shelf by lazy { shelf(http) }
    val downloads: Downloads by lazy {
        Downloads(db, library, Sources(db.downloads(), vault, http, { this.shelf.sources }), settings.prefs, this.scope, hardware(http))
    }

    val finder by lazy { Finder(downloads, settings, this.scope, lookup(http), ServerLists(File(context.filesDir, "servers"))) { this.shelf.elsewhere.value } }
    val pictures by lazy { SourcePictures(File(context.cacheDir, "covers"), library.lights, online = { downloads.connection.map { it.online } }) { downloads.picture(it) } }

    /** The pictures of the comics that Yomu knows from the start. Android empties the other folder when it needs room, and these are what is there to see without internet. */
    val shelfPictures by lazy { SourcePictures(File(context.filesDir, "shelf-pictures"), library.lights, keepsAll = true, online = { downloads.connection.map { it.online } }) { downloads.picture(it) } }

    /** True as soon as there is something that the downloader has to know of. Without that it isn't even made. */
    val hasDownloads: Flow<Boolean> = db.downloads().count().map { it > 0 }.distinctUntilChanged()

    /** Somebody has the app open. Then nothing needs to be said outside of it. */
    val isSeen = MutableStateFlow(false)
    val known = Known(library, db.downloads(), { this.shelf }, isSeen, this.scope)
    val asks = Asks(db.downloads(), db.library(), settings, isSeen, this.scope)
    val background by lazy { Background(context, this) }
    val widgets by lazy { Widgets(context, this) }

    init {
        files.downloads = { downloads.pages(it) }
        files.startDownloads = { downloads.start() }
        library.listed = { origin -> this.shelf.items.value.firstOrNull { it.key.source == origin.source && it.key.series == origin.series } }
    }
}

private fun phone(context: Context, http: OkHttpClient): Hardware {
    // Left out of every backup, see data_extraction_rules.xml.
    val folder = File(context.filesDir, "chapters").apply { mkdirs() }
    return Hardware(
        net = Line(context).net,
        clock = object : Clock {
            override fun running() = SystemClock.elapsedRealtime()
            override fun wall() = System.currentTimeMillis()
        },
        disk = FileDisk(folder.toPath()) { path ->
            // Java's own way to do this doesn't say when it failed.
            val file = Os.open(path.toString(), OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(file)
            } finally {
                Os.close(file)
            }
        },
        folder = folder,
        boot = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0),
        fetcher = HttpFetcher(http),
    )
}

open class YomuApp : Application() {
    open val graph by lazy { Graph(this) }
}
