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
import io.github.abuctf.yomu.data.Keeper
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.downloads.Dates
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Hardware
import io.github.abuctf.yomu.downloads.Line
import io.github.abuctf.yomu.downloads.PhoneVault
import io.github.abuctf.yomu.downloads.Sources
import io.github.abuctf.yomu.downloads.Vault
import io.github.abuctf.yomu.moving.MovingIn
import io.github.abuctf.yomu.search.Finder
import io.github.abuctf.yomu.search.PartnerLists
import io.github.abuctf.yomu.search.ServerLists
import io.github.abuctf.yomu.search.SourcePictures
import io.github.abuctf.yomu.settings.Newer
import io.github.abuctf.yomu.widget.Shortcuts
import io.github.abuctf.yomu.widget.Widgets
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import okhttp3.OkHttpClient
import yomu.engine.Clock
import yomu.engine.FileDisk
import yomu.engine.HttpFetcher
import yomu.sources.catalog.Catalog
import yomu.sources.catalog.Listed
import yomu.sources.open.AsuraScansSource
import yomu.sources.open.ComixSource
import yomu.sources.open.MangaFireSource
import yomu.sources.open.MgekoSource
import yomu.sources.open.PepperCarrotSource
import yomu.sources.open.SiteKeyProvider
import yomu.sources.open.ThunderscansSource
import yomu.sources.release.Releases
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
    siteKeys: SiteKeyProvider = WebSiteKeys(context),
    shelf: (OkHttpClient) -> Shelf = { http -> File(context.filesDir, "shelf").let { Shelf(http, it, live = listOf(PepperCarrotSource(http, inside = inside, folder = it), ThunderscansSource(http), MgekoSource(http), AsuraScansSource(http), ComixSource(http, keys = siteKeys), MangaFireSource(http, keys = siteKeys)), inside = inside) } },
    lookup: (OkHttpClient) -> TitleLookup = { MangaBakaLookup(it) },
    /** Only what was released is replaced by the next release. A build for tests lies beside it. */
    releases: ((OkHttpClient) -> Releases)? = if (BuildConfig.APPLICATION_ID == "io.github.abuctf.yomu") { http -> Releases(http) } else null,
    pauses: PartnerLists.Pauses = PartnerLists.Pauses(),
) {
    /** Something couldn't be written, because the phone is full. Whoever started it doesn't have to think of that. */
    val isFull = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val scope: CoroutineScope = scope + CoroutineExceptionHandler { _, e -> if (e is IOException || e is SQLiteException) isFull.tryEmit(Unit) else throw e }

    val settings = Settings(context)
    private val files = ComicFiles(context)
    val library = Library(context, db, files, Covers(context), this.scope)
    val backup = Backup(db, settings, aim = { id, aim, at -> downloads.aim(id, aim, at) }) { source -> this.shelf.sources.any { it.id == source } }
    val keeper = Keeper(context, db, settings, backup, { files.free() })
    val dates = Dates()
    val http by lazy { OkHttpClient.Builder().addInterceptor(inside).addInterceptor(dates).build() }

    /** The comics that Yomu knows from the start. The first look at it reads the list, so not on the main thread. */
    val shelf by lazy { shelf(http) }
    val downloads: Downloads by lazy {
        Downloads(db, library, Sources(db.downloads(), vault, http, { this.shelf.sources }), settings.prefs, this.scope, hardware(http)).also {
            it.onGone = { gone -> background.forget(gone) }
            it.onSaid = { key, series, list -> lists.learn(key, series, list) }
            it.onNew = { origin, new -> background.tellOut(origin, new) }
        }
    }

    val finder by lazy { Finder(downloads, settings, this.scope, lookup(http), ServerLists(File(context.filesDir, "servers"))) { this.shelf.elsewhere.value } }

    /** Somebody comes from another app with their library. */
    val movingIn by lazy { MovingIn(context, db, library, settings, this.scope) { downloads } }
    val pictures by lazy { SourcePictures(File(context.cacheDir, "covers"), library.lights, online = { downloads.connection.map { it.online } }) { downloads.picture(it) } }

    /** The pictures of the comics that Yomu knows from the start. Android empties the other folder when it needs room, and these are what is there to see without internet. */
    val shelfPictures by lazy { SourcePictures(File(context.filesDir, "shelf-pictures"), library.lights, keepsAll = true, online = { downloads.connection.map { it.online } }) { downloads.picture(it) } }

    /** True as soon as there is something that the downloader has to know of. Without that it isn't even made. */
    val hasDownloads: Flow<Boolean> = db.downloads().count().map { it > 0 }.distinctUntilChanged()

    /** Somebody has the app open. Then nothing needs to be said outside of it. */
    val isSeen = MutableStateFlow(false)

    /** Somebody has a chapter open. */
    val isReading = MutableStateFlow(false)

    /** Everything that the partners have. Kept on the phone and left out of every backup, because it can be asked for again. */
    val lists = PartnerLists({ Catalog(File(context.filesDir, "catalog"), this.shelf.sources.filterIsInstance<Listed>()) }, this.scope, isSeen, isReading, { downloads.connection }, pauses)
    val known = Known(library, db.downloads(), { this.shelf }, isSeen, isReading, this.scope)
    val asks = Asks(db.downloads(), db.library(), settings, isSeen, isReading, this.scope)
    val newer = Newer(context, settings, isSeen, this.scope, releases?.let { make -> { make(http) } })
    val background by lazy { Background(context, this) }
    val widgets by lazy { Widgets(context, this) }
    val shortcuts by lazy { Shortcuts(context, this) }

    init {
        files.downloads = { downloads.pages(it) }
        files.startDownloads = { downloads.start() }
        this.scope.launch {
            isSeen.drop(1).collect { isHere ->
                // The reader writes down its place in the same moment.
                if (!isHere) delay(1000)
                // Whoever is back within that second has not left.
                if (!isHere && !isSeen.value) keeper.leave()
            }
        }
        this.scope.launch {
            // The first question opens the library. If that is damaged, its last copy is in its place before the answer comes.
            db.library().hasSeries()
            keeper.lookForDamage()
        }
        library.listed = { origin -> this.shelf.items.value.firstOrNull { it.key.source == origin.source && it.key.series == origin.series } }
    }
}

private fun phone(context: Context, http: OkHttpClient): Hardware {
    // Left out of every backup, see data_extraction_rules.xml.
    val folder = File(context.filesDir, "chapters").apply { mkdirs() }
    val line = Line(context)
    return Hardware(
        net = line.net,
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
        reach = line.reach,
    )
}

open class YomuApp : Application() {
    private val made = lazy { Graph(this) }
    open val graph by made

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN && made.isInitialized()) graph.library.covers.letGo()
    }
}
