package io.github.abuctf.yomu

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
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
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import yomu.engine.Clock
import yomu.engine.FileDisk
import yomu.engine.HttpFetcher
import yomu.source.ChapterSource
import yomu.sources.open.PepperCarrotSource

/** Everything that lives as long as the app does. */
class Graph(
    context: Context,
    db: Db = Db.open(context),
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Pages go straight to the graphics chip. Tests draw without one. */
    val graphicsMemory: Boolean = true,
    /** Made only when something is downloaded or looked for. */
    hardware: (OkHttpClient) -> Hardware = { phone(context, it) },
    vault: Vault = PhoneVault(),
    everybodys: (OkHttpClient) -> List<ChapterSource> = { listOf(PepperCarrotSource(it)) },
) {
    val settings = Settings(context)
    private val files = ComicFiles(context)
    val library = Library(context, db, files, Covers(context), scope)
    val http by lazy { OkHttpClient() }
    val downloads: Downloads by lazy {
        Downloads(db, library, Sources(db.downloads(), vault, http, everybodys(http)), settings.prefs, scope, hardware(http))
    }

    init {
        files.downloads = { downloads.pages(it) }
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
